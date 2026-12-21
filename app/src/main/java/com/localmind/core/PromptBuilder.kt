package com.localmind.core

import com.localmind.Msg
import java.util.ArrayDeque

/** Formats chat history for stateless engines and keeps it inside the context window. */
object PromptBuilder {

    enum class Template { GEMMA, CHATML, LLAMA3, PHI3, PLAIN }

    fun detect(modelName: String): Template {
        val n = modelName.lowercase()
        return when {
            "gemma" in n -> Template.GEMMA
            "qwen" in n || "smollm" in n || "hermes" in n || "chatml" in n -> Template.CHATML
            "llama-3" in n || "llama3" in n || "llama_3" in n -> Template.LLAMA3
            "phi-3" in n || "phi3" in n -> Template.PHI3
            else -> Template.PLAIN
        }
    }

    fun build(
        history: List<Msg>,
        template: Template,
        charBudget: Int,
        modelName: String = "",
        think: Boolean = false,
        system: String = "",
    ): String {
        val qwen3 = "qwen3" in modelName.lowercase()
        val picked = ArrayDeque<Msg>()
        var used = 0
        for (m in history.asReversed()) {
            if (picked.isEmpty() && m.text.length > charBudget) {
                // Keep the end: the question always comes last.
                picked.addFirst(m.copy(text = m.text.takeLast(charBudget)))
                used = charBudget
                break
            }
            if (picked.isNotEmpty() && used + m.text.length > charBudget) break
            picked.addFirst(m)
            used += m.text.length
        }
        while (picked.isNotEmpty() && !picked.first.fromUser) picked.removeFirst()

        val sb = StringBuilder()
        if (system.isNotBlank()) {
            when (template) {
                Template.CHATML -> sb.append("<|im_start|>system\n").append(system).append("<|im_end|>\n")
                Template.LLAMA3 ->
                    sb.append("<|start_header_id|>system<|end_header_id|>\n\n").append(system).append("<|eot_id|>")
                Template.PHI3 -> sb.append("<|system|>\n").append(system).append("<|end|>\n")
                Template.PLAIN -> sb.append(system).append("\n\n")
                Template.GEMMA -> {} // no system role: merged into the first user turn below
            }
        }

        var firstUser = true
        for (m in picked.toList()) {
            var text = m.text.trim()
            if (!m.fromUser) text = stripThink(text)
            if (m.fromUser) {
                if (template == Template.GEMMA && firstUser && system.isNotBlank()) text = system + "\n\n" + text
                firstUser = false
            }
            when (template) {
                Template.GEMMA ->
                    sb.append("<start_of_turn>").append(if (m.fromUser) "user" else "model")
                        .append('\n').append(text).append("<end_of_turn>\n")
                Template.CHATML ->
                    sb.append("<|im_start|>").append(if (m.fromUser) "user" else "assistant")
                        .append('\n').append(text).append("<|im_end|>\n")
                Template.LLAMA3 ->
                    sb.append("<|start_header_id|>").append(if (m.fromUser) "user" else "assistant")
                        .append("<|end_header_id|>\n\n").append(text).append("<|eot_id|>")
                Template.PHI3 ->
                    sb.append(if (m.fromUser) "<|user|>\n" else "<|assistant|>\n")
                        .append(text).append("<|end|>\n")
                Template.PLAIN ->
                    sb.append(if (m.fromUser) "User: " else "Assistant: ").append(text).append('\n')
            }
        }
        when (template) {
            Template.GEMMA -> sb.append("<start_of_turn>model\n")
            Template.CHATML -> {
                sb.append("<|im_start|>assistant\n")
                // Qwen3 family: an empty think block switches thinking off.
                if (qwen3) sb.append(if (think) "<think>\n" else "<think>\n\n</think>\n\n")
            }
            Template.LLAMA3 -> sb.append("<|start_header_id|>assistant<|end_header_id|>\n\n")
            Template.PHI3 -> sb.append("<|assistant|>\n")
            Template.PLAIN -> sb.append("Assistant:")
        }
        return sb.toString()
    }

    /** Removes reasoning from earlier assistant turns before they go back into the prompt. */
    private fun stripThink(t: String): String {
        var s = t
        val close = s.lastIndexOf("</think>")
        if (close >= 0) s = s.substring(close + 8)
        val open = s.indexOf("<think>")
        if (open >= 0) s = s.substring(0, open)
        return s.trim()
    }
}
