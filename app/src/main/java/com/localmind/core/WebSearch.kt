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
import java.util.Locale

data class WebResult(val title: String, val url: String, val snippet: String)

/**
 * Keyless web search used to ground answers.
 * News-style questions try Google News first; everything else tries DuckDuckGo first.
 * Falls back through Bing, Google News and Wikipedia. Only called when the Web switch is on.
 */
object WebSearch {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private const val PROMPT_CHAR_BUDGET = 1500

    private val NEWS_RE = Regex("\\b(news|headlines?|breaking|latest)\\b")
    private val TITLE_RE =
        Regex("""<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val SNIPPET_RE =
        Regex("""<a[^>]*class="result__snippet"[^>]*>(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val ITEM_RE = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)

    /** Never throws; returns an empty list when nothing could be fetched. */
    suspend fun search(query: String): List<WebResult> = withContext(Dispatchers.IO) {
        val q = query.trim().take(200)
        if (q.isEmpty()) return@withContext emptyList<WebResult>()
        val newsy = NEWS_RE.containsMatchIn(q.lowercase())
        val order = if (newsy) listOf("gnews", "ddg", "bing", "wiki") else listOf("ddg", "bing", "gnews", "wiki")
        for (name in order) {
            val r = try {
                when (name) {
                    "gnews" -> googleNews(q)
                    "ddg" -> duckDuckGo(q)
                    "bing" -> bing(q)
                    else -> wikipedia(q)
                }
            } catch (e: Exception) {
                emptyList()
            }
            if (r.isNotEmpty()) return@withContext r
        }
        emptyList<WebResult>()
    }

    /** Results that fit in the prompt budget. */
    private fun fit(results: List<WebResult>): List<WebResult> {
        val out = ArrayList<WebResult>()
        var used = 0
        for (r in results.take(5)) {
            val len = r.title.length + minOf(r.snippet.length, 250) + 8
            if (out.isNotEmpty() && used + len > PROMPT_CHAR_BUDGET) break
            out.add(r)
            used += len
        }
        return out
    }

    /** The prompt sent to the model: date, results, then the question last. */
    fun buildPrompt(question: String, results: List<WebResult>, now: String): String {
        val sb = StringBuilder()
        sb.append("Current date and time: ").append(now).append("\n\n")
        val used = fit(results)
        if (used.isNotEmpty()) {
            sb.append("Web search results:\n")
            used.forEachIndexed { i, r ->
                sb.append('[').append(i + 1).append("] ").append(r.title).append(": ")
                    .append(r.snippet.take(250)).append('\n')
            }
            sb.append("\nAnswer the question below using these results. Be concise and cite sources like [1]. ")
            sb.append("If the results do not help, say so briefly.\n")
        } else {
            sb.append("Answer the question below. Be concise.\n")
        }
        sb.append("Question: ").append(question)
        return sb.toString()
    }

    fun sourcesLine(results: List<WebResult>): String =
        "Sources: " + fit(results).mapIndexed { i, r -> "[${i + 1}] ${host(r.url)}" }.joinToString("   ")

    // ---- providers --------------------------------------------------------

    private fun googleNews(q: String): List<WebResult> {
        val loc = Locale.getDefault()
        val lang = loc.language.ifEmpty { "en" }
        val country = loc.country.ifEmpty { "US" }
        val url = "https://news.google.com/rss/search?q=" + URLEncoder.encode(q, "UTF-8") +
            "&hl=$lang-$country&gl=$country&ceid=$country:$lang"
        return rss(get(url, "application/rss+xml"), 5)
    }

    private fun bing(q: String): List<WebResult> {
        val url = "https://www.bing.com/search?format=rss&q=" + URLEncoder.encode(q, "UTF-8")
        return rss(get(url, "application/rss+xml"), 5)
    }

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
            if (out.size >= 5) break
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

    private fun rss(xml: String, max: Int): List<WebResult> {
        val out = ArrayList<WebResult>()
        for (m in ITEM_RE.findAll(xml)) {
            val block = m.groupValues[1]
            val title = clean(tag(block, "title"))
            if (title.isEmpty()) continue
            val link = clean(tag(block, "link"))
            val srcUrl = Regex("<source[^>]*url=\"([^\"]+)\"").find(block)?.groupValues?.get(1)
            val desc = clean(tag(block, "description"))
            val date = tag(block, "pubDate").trim()
            val parts = ArrayList<String>()
            if (desc.isNotEmpty() && !desc.startsWith(title)) parts.add(desc)
            if (date.isNotEmpty()) parts.add(date)
            out.add(WebResult(title, srcUrl ?: link, parts.joinToString(" · ")))
            if (out.size >= max) break
        }
        return out
    }

    private fun tag(block: String, name: String): String {
        val raw = Regex("<$name[^>]*>(.*?)</$name>", RegexOption.DOT_MATCHES_ALL)
            .find(block)?.groupValues?.get(1) ?: return ""
        return raw.replace("<![CDATA[", "").replace("]]>", "")
    }

    private fun get(url: String, accept: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 6000
            c.readTimeout = 6000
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
