package com.localmind.core

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.localmind.Msg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs LiteRT-LM .litertlm models on the CPU. The runtime keeps the chat history itself. */
class LiteRtLmEngine(@Suppress("UNUSED_PARAMETER") context: Context) : AIEngine {

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    override val historyCharBudget: Int = 6000

    override fun isLoaded(): Boolean = engine != null && conversation != null

    override suspend fun load(modelPath: String) {
        withContext(Dispatchers.Default) {
            unload()
            val e = Engine(EngineConfig(modelPath = modelPath, backend = Backend.CPU()))
            try {
                e.initialize()
                conversation = e.createConversation()
                engine = e
            } catch (t: Throwable) {
                try {
                    e.close()
                } catch (x: Throwable) {
                    // ignore
                }
                throw t
            }
        }
    }

    override fun generate(
        history: List<Msg>,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val conv = conversation
        val text = history.lastOrNull { it.fromUser }?.text
        if (conv == null || text == null) {
            onError("Model is not loaded.")
            return
        }
        job?.cancel()
        job = scope.launch {
            try {
                conv.sendMessageAsync(text).collect { msg -> onToken(msg.toString()) }
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                // Most likely the context window filled up: start a fresh conversation.
                reset()
                onError((t.message ?: "Generation failed") + " (chat memory was reset)")
            }
        }
    }

    override fun reset() {
        try {
            conversation?.close()
        } catch (t: Throwable) {
            // ignore
        }
        conversation = try {
            engine?.createConversation()
        } catch (t: Throwable) {
            null
        }
    }

    override fun unload() {
        job?.cancel()
        job = null
        try {
            conversation?.close()
        } catch (t: Throwable) {
            // ignore
        }
        try {
            engine?.close()
        } catch (t: Throwable) {
            // ignore
        }
        conversation = null
        engine = null
    }
}
