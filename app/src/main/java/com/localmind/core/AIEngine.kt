package com.localmind.core

import com.localmind.Msg

/** Which runtime a model file needs. */
enum class EngineKind(val label: String) {
    MEDIAPIPE("MediaPipe .task"),
    LITERT_LM("LiteRT-LM"),
    LLAMA_CPP("GGUF · llama.cpp");

    companion object {
        fun forFile(name: String): EngineKind? {
            val n = name.lowercase()
            return when {
                n.endsWith(".gguf") -> LLAMA_CPP
                n.endsWith(".litertlm") -> LITERT_LM
                n.endsWith(".task") || n.endsWith(".bin") -> MEDIAPIPE
                else -> null
            }
        }

        fun labelFor(name: String): String = forFile(name)?.label ?: "Unknown"
    }
}

/** Common API for every inference backend. */
interface AIEngine {
    /** How many characters of chat history may be sent per request. */
    val historyCharBudget: Int

    fun isLoaded(): Boolean

    /** Loads a model file. Throws on failure. */
    suspend fun load(modelPath: String)

    /**
     * Starts streaming generation. The last item of [history] is the user turn to answer.
     * Callbacks may arrive on a background thread.
     */
    fun generate(
        history: List<Msg>,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    )

    /** Forget conversation state (engines that keep their own). */
    fun reset() {}

    fun unload()
}
