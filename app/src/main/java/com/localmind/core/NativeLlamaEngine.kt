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
 * in memory and reads the rest from storage. Works best with mixture-of-experts models.
 */
class NativeLlamaEngine : AIEngine {

    private val lock = Any()
    @Volatile private var handle = 0L
    @Volatile private var think = false
    @Volatile private var system = ""
    private var modelName = ""
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override val historyCharBudget: Int = 12000
    override val canStop: Boolean = true

    override fun isLoaded(): Boolean = handle != 0L

    override fun setThinking(enabled: Boolean) {
        think = enabled
    }

    override fun setSystemPrompt(text: String) {
        system = text
    }

    override fun stopGeneration() {
        val h = handle
        if (h != 0L) NativeLlama.nativeStop(h)
    }

    override suspend fun load(modelPath: String) {
        withContext(Dispatchers.Default) {
            unload()
            modelName = File(modelPath).name
            val threads = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 6)
            val h = synchronized(lock) { NativeLlama.nativeLoad(modelPath, CONTEXT, threads, BATCH) }
            if (h == 0L) {
                throw IllegalStateException(
                    "llama.cpp could not load this file. " + NativeLlama.nativeLastError().trim()
                )
            }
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
        val prompt = PromptBuilder.build(
            history, PromptBuilder.detect(modelName), historyCharBudget, modelName, thinkNow, sys
        )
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
                val rc = synchronized(lock) {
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
                when {
                    rc >= 0 || rc == -9 -> onDone()
                    rc == -3 -> onError("The conversation is too long for the model's context window. Start a new chat.")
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

    companion object {
        const val CONTEXT = 8192
        const val BATCH = 512
    }
}
