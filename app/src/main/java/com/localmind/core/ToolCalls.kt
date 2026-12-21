package com.localmind.core

import org.json.JSONObject

data class ToolCall(val name: String, val args: Map<String, String>)

/** Finds and displays tool calls written by the model. */
object ToolCalls {

    private val BLOCK = Regex("<tool_call>(.*?)</tool_call>", RegexOption.DOT_MATCHES_ALL)
    private val FUNC = Regex("<function=([A-Za-z0-9_]+)>(.*?)(?:</function>|$)", RegexOption.DOT_MATCHES_ALL)
    private val PARAM = Regex("<parameter=([A-Za-z0-9_]+)>(.*?)</parameter>", RegexOption.DOT_MATCHES_ALL)

    /** The model's reply without its reasoning. Tool calls inside reasoning never run. */
    fun visible(text: String): String {
        val close = text.lastIndexOf("</think>")
        var t = if (close >= 0) text.substring(close + 8) else text
        val open = t.indexOf("<think>")
        if (open >= 0) t = t.substring(0, open)
        return t
    }

    fun parse(text: String): List<ToolCall> {
        val out = ArrayList<ToolCall>()
        for (m in BLOCK.findAll(visible(text))) {
            val call = parseBlock(m.groupValues[1])
            if (call != null) out.add(call)
        }
        return out
    }

    /** Text with tool-call blocks removed, plus one short label per call. */
    fun display(text: String): Pair<String, List<String>> {
        val labels = ArrayList<String>()
        var clean = BLOCK.replace(text) { m ->
            val call = parseBlock(m.groupValues[1])
            if (call != null) labels.add(label(call))
            ""
        }
        val open = clean.indexOf("<tool_call>")
        if (open >= 0) {
            clean = clean.substring(0, open)
            labels.add("Calling a tool…")
        }
        return clean.trim() to labels
    }

    fun label(c: ToolCall): String {
        val detail = c.args["path"] ?: c.args["text"]?.let { "\"" + it.take(30) + "\"" }
        return if (detail != null) c.name + " · " + detail else c.name
    }

    private fun parseBlock(body: String): ToolCall? {
        val f = FUNC.find(body)
        if (f != null) {
            val args = LinkedHashMap<String, String>()
            for (p in PARAM.findAll(f.groupValues[2])) {
                args[p.groupValues[1]] = trimOneNewline(p.groupValues[2])
            }
            return ToolCall(f.groupValues[1], args)
        }
        return try {
            val o = JSONObject(body.trim())
            val name = o.getString("name")
            val raw = o.opt("arguments")
            val a = when (raw) {
                is JSONObject -> raw
                is String -> JSONObject(raw)
                else -> JSONObject()
            }
            val args = LinkedHashMap<String, String>()
            for (k in a.keys()) args[k] = a.get(k).toString()
            ToolCall(name, args)
        } catch (e: Exception) {
            null
        }
    }

    private fun trimOneNewline(s: String): String {
        var r = s
        r = if (r.startsWith("\r\n")) r.substring(2) else if (r.startsWith("\n")) r.substring(1) else r
        r = if (r.endsWith("\r\n")) r.dropLast(2) else if (r.endsWith("\n")) r.dropLast(1) else r
        return r
    }
}
