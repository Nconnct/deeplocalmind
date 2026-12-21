package com.localmind.core

import com.localmind.Msg

/** Which runtime a model file needs. */
enum class EngineKind(val label: String) {
    LITERT_LM("LiteRT-LM"),
    LLAMA_CPP("GGUF · llama.cpp");

    companion object {
        fun forFile(name: String): EngineKind? {
            val n = name.lowercase()
            return when {
                n.endsWith(".gguf") -> LLAMA_CPP
                n.endsWith(".litertlm") -> LITERT_LM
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

    /** True if [stopGeneration] can interrupt a running reply. */
    val canStop: Boolean get() = false

    fun isLoaded(): Boolean

    /** Loads a model file. Throws on failure. */
    suspend fun load(modelPath: String)

    /**
     * Starts streaming generation. The last item of [history] is the turn to answer.
     * Callbacks may arrive on a background thread.
     */
    fun generate(
        history: List<Msg>,
        onToken: (String) -> Unit,
        onDone: () -> Unit,
        onError: (String) -> Unit,
    )

    /** Interrupts a running reply; onDone is still called. */
    fun stopGeneration() {}

    /** Instructions placed at the start of every prompt (engines without their own memory). */
    fun setSystemPrompt(text: String) {}

    /** Turn the model's "thinking" mode on or off (engines that support it). */
    fun setThinking(enabled: Boolean) {}

    /** Give engines that keep their own chat memory the earlier messages (call before load). */
    fun seedHistory(history: List<Msg>) {}

    /** 0 = normal; higher values use less memory (used after the app was killed mid-task). */
    fun setSafeLevel(level: Int) {}

    /** Release memory that can be re-read later (called when Android is short of RAM). */
    fun trimMemory() {}

    /** Forget conversation state (engines that keep their own). */
    fun reset() {}

    fun unload()
}
