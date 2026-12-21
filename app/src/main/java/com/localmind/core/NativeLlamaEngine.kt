package com.localmind.core

import com.localmind.Msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs GGUF models through a current llama.cpp build.
 * Weights are memory-mapped, so models larger than RAM can run: the OS keeps the hot parts
 * in memory and reads the rest from storage. For files bigger than half of RAM the engine also
 * avoids copying weights into RAM and drops mapped pages again when memory gets tight.
 */
class NativeLlamaEngine : AIEngine {

    private val lock = Any()
    @Volatile private var handle = 0L
    @Volatile private var think = false
    @Volatile private var system = ""
    @Volatile private var ctxSize = 8192
    private var safeLevel = 0
    private var modelName = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** About 1.3 characters of history per context token, leaving room for the system prompt and the answer. */
    override val historyCharBudget: Int get() = (ctxSize * 1.3).toInt()
    override val canStop: Boolean = true

    override fun isLoaded(): Boolean = handle != 0L

    override fun setThinking(enabled: Boolean) {
        think = enabled
    }

    override fun setSystemPrompt(text: String) {
        system = text
    }

    override fun setSafeLevel(level: Int) {
        safeLevel = level.coerceIn(0, 3)
    }

    override fun stopGeneration() {
        val h = handle
        if (h != 0L) NativeLlama.nativeStop(h)
    }

    override fun trimMemory() {
        val h = handle
        if (h != 0L) NativeLlama.nativeTrim(h)
    }

    override suspend fun load(modelPath: String) {
        withContext(Dispatchers.Default) {
            unload()
            val file = File(modelPath)
            modelName = file.name
            val ram = totalRamBytes()
            val big = ram > 0 && file.length() > ram / 2
            // Safer settings after the app was killed in the middle of a task.
            val ctx = (if (big) 4096 else 8192 shr safeLevel).coerceAtLeast(4096)
            val batch = ((if (big) 256 else 512) shr safeLevel).coerceAtLeast(64)
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
            Diagnostics.step("engine load: big=$big ctx=$ctx batch=$batch threads=$threads safe=$safeLevel ram=${ram / 1_048_576} MB")
            val h = synchronized(lock) { NativeLlama.nativeLoad(modelPath, ctx, threads, batch, big) }
            if (h == 0L) {
                throw IllegalStateException(
                    "llama.cpp could not load this file. " + NativeLlama.nativeLastError().trim()
                )
            }
            ctxSize = ctx
            handle = h
        }
    }

    override fun generate(
        history: List<Msg>,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val h = handle
        if (h == 0L) {
            onError("Model is not loaded.")
            return
        }
        val thinkNow = think
        val sys = system
        val usingTools = sys.contains("<tool_call>")
        val template = PromptBuilder.detect(modelName)
        // Lower temperature = more reliable answers and tool calls.
        val temp = when {
            thinkNow -> 1.0f
            usingTools -> 0.3f
            else -> 0.6f
        }
        val topP = if (thinkNow) 0.95f else 0.85f
        val maxNew = when {
            thinkNow -> 4000
            usingTools -> 3000
            else -> 1024
        }
        scope.launch {
            try {
                var budget = historyCharBudget
                var attempts = 0
                var rc = 0
                while (true) {
                    val prompt = PromptBuilder.build(history, template, budget, modelName, thinkNow, sys)
                    Diagnostics.step("native generate: ${prompt.length} chars, attempt ${attempts + 1}")
                    rc = synchronized(lock) {
                        if (handle != h) {
                            -9
                        } else {
                            NativeLlama.nativeGenerate(
                                h,
                                prompt.toByteArray(Charsets.UTF_8),
                                maxNew,
                                temp,
                                20,
                                topP,
                                TokenSink { bytes -> onToken(String(bytes, Charsets.UTF_8)) },
                            )
                        }
                    }
                    attempts++
                    // Prompt too long or failed before any text: retry with less history.
                    if ((rc == -3 || rc == -2) && attempts < 5 && budget > 1200) {
                        budget = budget * 2 / 3
                        continue
                    }
                    break
                }
                Diagnostics.step("native generate finished: code $rc, ${Diagnostics.memory()}")
                when {
                    rc >= 0 || rc == -9 -> onDone()
                    rc == -3 -> onError("The prompt is too long for the model's context window. Start a new chat.")
                    else -> onError("Generation failed (code $rc). " + NativeLlama.nativeLastError().trim())
                }
            } catch (t: Throwable) {
                onError(t.message ?: "Generation failed")
            }
        }
    }

    override fun unload() {
        val h = handle
        handle = 0L
        if (h != 0L) {
            NativeLlama.nativeStop(h)
            // Free after any running generation has stopped.
            scope.launch { synchronized(lock) { NativeLlama.nativeFree(h) } }
        }
    }

    private fun totalRamBytes(): Long = try {
        File("/proc/meminfo").useLines { lines ->
            val line = lines.firstOrNull { it.startsWith("MemTotal:") }
            (line?.filter { it.isDigit() }?.toLongOrNull() ?: 0L) * 1024L
        }
    } catch (e: Exception) {
        0L
    }
}
