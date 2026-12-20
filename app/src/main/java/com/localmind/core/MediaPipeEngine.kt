package com.localmind.core

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.localmind.Msg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Runs MediaPipe .task models (e.g. Gemma 3 1B int4) on the CPU. */
class MediaPipeEngine(context: Context) : AIEngine {

    private val appContext = context.applicationContext
    private var llm: LlmInference? = null
    private var modelName = ""

    @Volatile private var tokenCb: ((String) -> Unit)? = null
    @Volatile private var doneCb: (() -> Unit)? = null
    @Volatile private var errorCb: ((String) -> Unit)? = null

    override val historyCharBudget: Int = 2600

    override fun isLoaded(): Boolean = llm != null

    override suspend fun load(modelPath: String) {
        withContext(Dispatchers.Default) {
            unload()
            modelName = File(modelPath).name
            val options = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(modelPath)
                .setMaxTokens(MAX_TOKENS)
                .setPreferredBackend(LlmInference.Backend.CPU)
                .setResultListener { partial, done ->
                    if (!partial.isNullOrEmpty()) tokenCb?.invoke(partial)
                    if (done) doneCb?.invoke()
                }
                .setErrorListener { e ->
                    errorCb?.invoke(e.message ?: "Generation failed")
                }
                .build()
            llm = LlmInference.createFromOptions(appContext, options)
        }
    }

    override fun generate(
        history: List<Msg>,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val engine = llm
        if (engine == null) {
            onError("Model is not loaded.")
            return
        }
        tokenCb = onToken
        doneCb = onDone
        errorCb = onError
        val prompt = PromptBuilder.build(history, PromptBuilder.detect(modelName), historyCharBudget)
        try {
            engine.generateResponseAsync(prompt)
        } catch (e: Exception) {
            onError(e.message ?: "Generation failed")
        }
    }

    override fun unload() {
        try {
            llm?.close()
        } catch (e: Throwable) {
            // Closing is best-effort.
        }
        llm = null
        tokenCb = null
        doneCb = null
        errorCb = null
    }

    companion object {
        /** Input + output tokens. 1280 fits every common .task build. */
        const val MAX_TOKENS = 1280
    }
}
