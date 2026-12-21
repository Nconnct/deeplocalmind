package com.localmind.core

import org.json.JSONObject

data class ToolCall(val name: String, val args: Map<String, String>)

/**
 * Finds and displays tool calls written by the model.
 * Plain string scanning (no regular expressions), so very long replies cannot overflow the regex engine.
 */
object ToolCalls {

    private const val OPEN = "<tool_call>"
    private const val CLOSE = "</tool_call>"

    /** The model's reply without its reasoning. Tool calls inside reasoning never run. */
    fun visible(text: String): String {
        val close = text.lastIndexOf("</think>")
        var t = if (close >= 0) text.substring(close + 8) else text
        val open = t.indexOf("<think>")
        if (open >= 0) t = t.substring(0, open)
        return t
    }

    fun parse(text: String): List<ToolCall> {
        val t = visible(text)
        val out = ArrayList<ToolCall>()
        var pos = 0
        while (true) {
            val s = t.indexOf(OPEN, pos)
            if (s < 0) break
            val e = t.indexOf(CLOSE, s + OPEN.length)
            if (e < 0) break
            val call = parseBlock(t.substring(s + OPEN.length, e))
            if (call != null) out.add(call)
            pos = e + CLOSE.length
        }
        return out
    }

    /** Text with tool-call blocks removed, plus one short label per call. */
    fun display(text: String): Pair<String, List<String>> {
        val labels = ArrayList<String>()
        val sb = StringBuilder()
        var pos = 0
        while (true) {
            val s = text.indexOf(OPEN, pos)
            if (s < 0) {
                sb.append(text, pos, text.length)
                break
            }
            sb.append(text, pos, s)
            val e = text.indexOf(CLOSE, s + OPEN.length)
            if (e < 0) {
                labels.add("Calling a tool…")
                break
            }
            val call = parseBlock(text.substring(s + OPEN.length, e))
            if (call != null) labels.add(label(call))
            pos = e + CLOSE.length
        }
        return sb.toString().trim() to labels
    }

    fun label(c: ToolCall): String {
        val detail = c.args["path"] ?: c.args["text"]?.let { "\"" + it.take(30) + "\"" }
        return if (detail != null) c.name + " · " + detail else c.name
    }

    private fun parseBlock(body: String): ToolCall? {
        val fs = body.indexOf("<function=")
        if (fs >= 0) {
            val nameEnd = body.indexOf('>', fs)
            if (nameEnd < 0) return null
            val name = body.substring(fs + 10, nameEnd).trim()
            if (name.isEmpty() || !name.all { it.isLetterOrDigit() || it == '_' }) return null
            var fe = body.indexOf("</function>", nameEnd)
            if (fe < 0) fe = body.length
            val inner = body.substring(nameEnd + 1, fe)
            val args = LinkedHashMap<String, String>()
            var p = 0
            while (true) {
                val ps = inner.indexOf("<parameter=", p)
                if (ps < 0) break
                val keyEnd = inner.indexOf('>', ps)
                if (keyEnd < 0) break
                val key = inner.substring(ps + 11, keyEnd).trim()
                var pe = inner.indexOf("</parameter>", keyEnd)
                val missingEnd = pe < 0
                if (missingEnd) pe = inner.length
                args[key] = trimOneNewline(inner.substring(keyEnd + 1, pe))
                p = if (missingEnd) inner.length else pe + 12
            }
            return ToolCall(name, args)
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
