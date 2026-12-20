package com.localmind.core

import android.text.Html
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

data class WebResult(val title: String, val url: String, val snippet: String)

/**
 * Keyless web search used to ground answers. Tries DuckDuckGo first, then Wikipedia.
 * Only called when the Web switch is on.
 */
object WebSearch {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    private val TITLE_RE =
        Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val SNIPPET_RE =
        Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)

    /** Never throws; returns an empty list when nothing could be fetched. */
    suspend fun search(query: String): List<WebResult> = withContext(Dispatchers.IO) {
        val q = query.trim().take(200)
        if (q.isEmpty()) return@withContext emptyList<WebResult>()
        val primary = try {
            duckDuckGo(q)
        } catch (e: Exception) {
            emptyList()
        }
        if (primary.isNotEmpty()) return@withContext primary
        try {
            wikipedia(q)
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** The prompt sent to the model: results first, question last. */
    fun buildPrompt(question: String, results: List<WebResult>): String {
        val sb = StringBuilder()
        sb.append("Use the web search results below to answer the question. ")
        sb.append("Mention the source number like [1] when you use it. ")
        sb.append("If the results do not help, say so and answer from your own knowledge.\n\n")
        results.take(3).forEachIndexed { i, r ->
            sb.append('[').append(i + 1).append("] ").append(r.title).append(": ")
                .append(r.snippet.take(300)).append('\n')
        }
        sb.append("\nQuestion: ").append(question)
        return sb.toString()
    }

    fun sourcesLine(results: List<WebResult>): String =
        "Sources: " + results.take(3).mapIndexed { i, r -> "[${i + 1}] ${host(r.url)}" }.joinToString("   ")

    // ---- providers --------------------------------------------------------

    private fun duckDuckGo(q: String): List<WebResult> {
        val html = get("https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(q, "UTF-8"), "text/html")
        val titles = TITLE_RE.findAll(html).toList()
        val snippets = SNIPPET_RE.findAll(html).map { clean(it.groupValues[1]) }.toList()
        val out = ArrayList<WebResult>()
        for ((i, m) in titles.withIndex()) {
            val url = realUrl(m.groupValues[1])
            if (url.contains("duckduckgo.com")) continue
            val title = clean(m.groupValues[2])
            if (title.isEmpty()) continue
            out.add(WebResult(title, url, snippets.getOrNull(i) ?: ""))
            if (out.size >= 4) break
        }
        return out
    }

    private fun wikipedia(q: String): List<WebResult> {
        val url = "https://en.wikipedia.org/w/api.php?action=query&generator=search" +
            "&gsrsearch=" + URLEncoder.encode(q, "UTF-8") +
            "&gsrlimit=3&prop=extracts&exintro=1&explaintext=1&exchars=500&format=json&formatversion=2"
        val pages = JSONObject(get(url, "application/json"))
            .optJSONObject("query")?.optJSONArray("pages") ?: return emptyList()
        val rows = ArrayList<Triple<Int, String, String>>()
        for (i in 0 until pages.length()) {
            val p = pages.getJSONObject(i)
            rows.add(Triple(p.optInt("index", i), p.optString("title"), p.optString("extract")))
        }
        return rows.sortedBy { it.first }
            .filter { it.third.isNotBlank() }
            .map {
                WebResult(it.second, "https://en.wikipedia.org/wiki/" + it.second.replace(' ', '_'), clean(it.third))
            }
    }

    // ---- helpers ----------------------------------------------------------

    private fun get(url: String, accept: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 8000
            c.setRequestProperty("User-Agent", USER_AGENT)
            c.setRequestProperty("Accept", accept)
            c.setRequestProperty("Accept-Language", "en")
            if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun realUrl(href: String): String {
        val m = Regex("uddg=([^&]+)").find(href)
        if (m != null) return URLDecoder.decode(m.groupValues[1], "UTF-8")
        return if (href.startsWith("//")) "https:$href" else href
    }

    private fun clean(s: String): String =
        Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("\\s+"), " ").trim()

    private fun host(url: String): String = try {
        URI(url).host?.removePrefix("www.") ?: url
    } catch (e: Exception) {
        url
    }
}
