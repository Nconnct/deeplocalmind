package com.localmind.core

import android.content.Context
import android.net.Uri
import com.localmind.Msg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.nehuatl.llamacpp.LlamaHelper
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Runs GGUF models through llama.cpp (Kotlin-LlamaCpp). */
class LlamaCppEngine(context: Context) : AIEngine {

    private val resolver = context.applicationContext.contentResolver
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val flow = MutableSharedFlow<LlamaHelper.LLMEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private var helper: LlamaHelper? = null
    private var loaded = false
    private var modelName = ""

    @Volatile private var tokenCb: ((String) -> Unit)? = null
    @Volatile private var doneCb: (() -> Unit)? = null
    @Volatile private var errorCb: ((String) -> Unit)? = null

    override val historyCharBudget: Int = 4500

    init {
        // One long-lived collector routes engine events to the current request.
        scope.launch {
            flow.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Ongoing -> tokenCb?.invoke(event.word)
                    is LlamaHelper.LLMEvent.Done -> {
                        doneCb?.invoke()
                        helper?.stopPrediction()
                    }
                    is LlamaHelper.LLMEvent.Error -> {
                        errorCb?.invoke("Generation interrupted: ${event.message}")
                        helper?.stopPrediction()
                    }
                    else -> {}
                }
            }
        }
    }

    override fun isLoaded(): Boolean = loaded

    override suspend fun load(modelPath: String) {
        withContext(Dispatchers.Default) {
            unload()
            modelName = File(modelPath).name
            val h = LlamaHelper(contentResolver = resolver, scope = scope, sharedFlow = flow)
            helper = h
            val uri = Uri.fromFile(File(modelPath)).toString()
            val ok = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { cont ->
                    try {
                        h.load(path = uri, contextLength = CONTEXT) {
                            if (cont.isActive) cont.resume(true)
                        }
                    } catch (t: Throwable) {
                        if (cont.isActive) cont.resumeWithException(t)
                    }
                }
            }
            if (ok != true) {
                unload()
                throw IllegalStateException("Loading timed out. The model may be too large for this phone.")
            }
            loaded = true
        }
    }

    override fun generate(
        history: List<Msg>,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val h = helper
        if (h == null || !loaded) {
            onError("Model is not loaded.")
            return
        }
        tokenCb = onToken
        doneCb = onDone
        errorCb = onError
        val prompt = PromptBuilder.build(history, PromptBuilder.detect(modelName), historyCharBudget, modelName)
        scope.launch {
            try {
                h.predict(prompt)
            } catch (t: Throwable) {
                onError(t.message ?: "Generation failed")
            }
        }
    }

    override fun unload() {
        loaded = false
        val h = helper
        helper = null
        try {
            h?.abort()
        } catch (t: Throwable) {
            // ignore
        }
        try {
            h?.release()
        } catch (t: Throwable) {
            // ignore
        }
        tokenCb = null
        doneCb = null
        errorCb = null
    }

    companion object {
        const val CONTEXT = 2048
        const val LOAD_TIMEOUT_MS = 120_000L
    }
}
