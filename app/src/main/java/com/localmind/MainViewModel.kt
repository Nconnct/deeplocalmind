package com.localmind

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.core.AIEngine
import com.localmind.core.EngineKind
import com.localmind.core.LiteRtLmEngine
import com.localmind.core.NativeLlamaEngine
import com.localmind.core.ModelStore
import com.localmind.core.WebSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class Screen { Home, Chat }

data class Msg(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    val sources: String? = null,
)

data class ModelInfo(val name: String, val sizeMb: Int)

data class UiState(
    val screen: Screen = Screen.Home,
    val modelName: String? = null,
    val modelSizeMb: Int = 0,
    val models: List<ModelInfo> = emptyList(),
    val importProgress: Int? = null,
    val loading: Boolean = false,
    val ready: Boolean = false,
    val loadError: String? = null,
    val generating: Boolean = false,
    val searching: Boolean = false,
    val webEnabled: Boolean = false,
    val thinkEnabled: Boolean = false,
    val messages: List<Msg> = emptyList(),
    val notice: String? = null,
)

class MainViewModel(private val app: Application) : AndroidViewModel(app) {

    private val store = ModelStore(app)
    private val prefs = app.getSharedPreferences("localmind", Context.MODE_PRIVATE)
    private val chatFile = File(app.filesDir, "chat.json")

    // Engines are created on demand so unused native libraries are never loaded.
    private val engines = mutableMapOf<EngineKind, AIEngine>()
    private var current: AIEngine? = null

    private var foreground = true
    private var idleJob: Job? = null

    private val _state = MutableStateFlow(
        UiState(
            webEnabled = prefs.getBoolean("web", false),
            thinkEnabled = prefs.getBoolean("think", false),
            messages = loadChat(),
        )
    )
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var nextId = (_state.value.messages.maxOfOrNull { it.id } ?: -1L) + 1

    init {
        refreshModels()
    }

    private fun createEngine(kind: EngineKind): AIEngine = when (kind) {
        EngineKind.LITERT_LM -> LiteRtLmEngine(app)
        EngineKind.LLAMA_CPP -> NativeLlamaEngine()
    }

    private fun unloadAll() {
        engines.values.forEach { it.unload() }
        current = null
    }

    private fun busy(s: UiState) = s.generating || s.loading || s.importProgress != null

    private fun refreshModels() {
        val files = store.list()
        val active = store.activeFile()
        _state.update {
            it.copy(
                models = files.map { f -> ModelInfo(f.name, (f.length() / 1_048_576L).toInt()) },
                modelName = active?.name,
                modelSizeMb = ((active?.length() ?: 0L) / 1_048_576L).toInt(),
            )
        }
    }

    // ---- chat history on disk ----------------------------------------------

    private fun loadChat(): List<Msg> = try {
        if (!chatFile.exists()) {
            emptyList()
        } else {
            val arr = JSONArray(chatFile.readText())
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Msg(
                    id = o.getLong("id"),
                    fromUser = o.getBoolean("u"),
                    text = o.getString("t"),
                    sources = if (o.isNull("s")) null else o.getString("s"),
                )
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun saveChat() {
        val msgs = _state.value.messages.filter { it.text.isNotBlank() }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val arr = JSONArray()
                for (m in msgs) {
                    val o = JSONObject()
                    o.put("id", m.id)
                    o.put("u", m.fromUser)
                    o.put("t", m.text)
                    o.put("s", m.sources ?: JSONObject.NULL)
                    arr.put(o)
                }
                chatFile.writeText(arr.toString())
            } catch (e: Exception) {
                // Saving history is best-effort.
            }
        }
    }

    // ---- app visibility -----------------------------------------------------

    /** Keep the model loaded for a while in the background, then free its RAM. */
    fun onBackgrounded() {
        foreground = false
        saveChat()
        idleJob?.cancel()
        idleJob = viewModelScope.launch {
            delay(IDLE_UNLOAD_MS)
            val s = _state.value
            if (!foreground && !busy(s) && s.ready) {
                unloadAll()
                _state.update { it.copy(ready = false) }
            }
        }
    }

    fun onForegrounded() {
        foreground = true
        idleJob?.cancel()
        idleJob = null
        val s = _state.value
        if (s.screen == Screen.Chat && !s.ready && !s.loading && s.modelName != null && s.loadError == null) load()
    }

    // ---- navigation / settings -------------------------------------------

    fun openChat() {
        if (_state.value.modelName == null) {
            _state.update { it.copy(notice = "Import a model first.") }
            return
        }
        _state.update { it.copy(screen = Screen.Chat) }
    }

    fun goHome() = _state.update { it.copy(screen = Screen.Home) }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    /** Web access switch. When off, the app makes no network requests at all. */
    fun toggleWeb() {
        val enabled = !_state.value.webEnabled
        prefs.edit().putBoolean("web", enabled).apply()
        _state.update { it.copy(webEnabled = enabled) }
    }

    /** Thinking mode: the model reasons first (slower, often smarter). Off by default for speed. */
    fun toggleThink() {
        val enabled = !_state.value.thinkEnabled
        prefs.edit().putBoolean("think", enabled).apply()
        _state.update { it.copy(thinkEnabled = enabled) }
    }

    // ---- models -----------------------------------------------------------

    fun importModel(uri: Uri) {
        val s = _state.value
        if (busy(s)) return
        viewModelScope.launch {
            unloadAll()
            _state.update {
                it.copy(importProgress = 0, ready = false, loadError = null, notice = null)
            }
            try {
                store.import(uri) { p -> _state.update { st -> st.copy(importProgress = p) } }
                refreshModels()
                _state.update {
                    it.copy(importProgress = null, messages = emptyList(), notice = "Model imported. Tap Start chat.")
                }
                saveChat()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(importProgress = null, notice = e.message ?: "Import failed.")
                }
            }
        }
    }

    fun selectModel(name: String) {
        val s = _state.value
        if (busy(s) || name == s.modelName) return
        unloadAll()
        store.setActive(name)
        refreshModels()
        _state.update { it.copy(ready = false, loadError = null, messages = emptyList()) }
        saveChat()
    }

    fun deleteModel(name: String) {
        val s = _state.value
        if (busy(s)) return
        if (name == s.modelName) {
            unloadAll()
            _state.update {
                it.copy(ready = false, loadError = null, messages = emptyList(), screen = Screen.Home)
            }
            saveChat()
        }
        store.delete(name)
        refreshModels()
    }

    // ---- loading ----------------------------------------------------------

    fun load() {
        val s = _state.value
        if (s.ready || s.loading || !foreground) return
        val file = store.activeFile() ?: return
        val kind = EngineKind.forFile(file.name)
        if (kind == null) {
            _state.update { it.copy(loadError = "Unsupported model file type.") }
            return
        }
        _state.update { it.copy(loading = true, loadError = null) }
        val earlier = s.messages
        viewModelScope.launch {
            try {
                val engine = engines.getOrPut(kind) { createEngine(kind) }
                engines.forEach { (k, e) -> if (k != kind) e.unload() }
                current = engine
                engine.seedHistory(earlier)
                engine.load(file.absolutePath)
                _state.update { it.copy(ready = true, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                current = null
                _state.update { it.copy(loading = false, ready = false, loadError = friendly(t, kind)) }
            }
        }
    }

    fun retryLoad() {
        _state.update { it.copy(loadError = null) }
        load()
    }

    private fun friendly(t: Throwable, kind: EngineKind): String {
        if (t is OutOfMemoryError) {
            return "Not enough memory to load this model. Close other apps or choose a smaller model."
        }
        val detail = t.message?.take(140) ?: t.javaClass.simpleName
        return "Couldn't load this model with ${kind.label}. Check that the file is valid " +
            "and fits in memory. ($detail)"
    }

    // ---- chat -------------------------------------------------------------

    fun send(text: String) {
        val clean = text.trim()
        val s = _state.value
        val engine = current
        if (clean.isEmpty() || !s.ready || s.generating || engine == null) return

        val userMsg = Msg(nextId++, true, clean)
        val history = s.messages + userMsg
        val web = s.webEnabled
        _state.update {
            it.copy(
                messages = history + Msg(nextId++, false, ""),
                generating = true,
                searching = web,
                notice = null,
            )
        }

        viewModelScope.launch {
            var input = history
            if (web) {
                val results = try {
                    WebSearch.search(clean)
                } catch (e: Exception) {
                    emptyList()
                }
                input = s.messages + userMsg.copy(text = WebSearch.buildPrompt(clean, results, nowText()))
                if (results.isNotEmpty()) {
                    val src = WebSearch.sourcesLine(results)
                    _state.update { st -> st.copy(searching = false, messages = withLastSources(st.messages, src)) }
                } else {
                    _state.update {
                        it.copy(
                            searching = false,
                            notice = "Web search found nothing (no connection?), so I answered from my own knowledge.",
                        )
                    }
                }
            }
            withContext(Dispatchers.Default) {
                engine.setThinking(s.thinkEnabled)
                engine.generate(
                    history = input,
                    onToken = this@MainViewModel::appendToken,
                    onDone = this@MainViewModel::finishGeneration,
                    onError = this@MainViewModel::failGeneration,
                )
            }
        }
    }

    fun newChat() {
        if (_state.value.generating) return
        current?.reset()
        _state.update { it.copy(messages = emptyList()) }
        saveChat()
    }

    private fun nowText(): String {
        val f = SimpleDateFormat("EEEE, d MMMM yyyy, HH:mm", Locale.getDefault())
        return f.format(Date()) + " (" + TimeZone.getDefault().id + ")"
    }

    private fun withLastSources(msgs: List<Msg>, src: String): List<Msg> {
        val last = msgs.lastOrNull() ?: return msgs
        return if (last.fromUser) msgs else msgs.dropLast(1) + last.copy(sources = src)
    }

    private fun appendToken(token: String) {
        _state.update { s ->
            val last = s.messages.lastOrNull()
            if (last == null || last.fromUser) s
            else s.copy(messages = s.messages.dropLast(1) + last.copy(text = last.text + token))
        }
    }

    private fun finishGeneration() {
        _state.update { s ->
            val last = s.messages.lastOrNull()
            val empty = last != null && !last.fromUser && last.text.isBlank()
            s.copy(
                generating = false,
                searching = false,
                messages = if (empty) s.messages.dropLast(1) else s.messages,
                notice = if (empty) "The model returned an empty reply. Try rephrasing." else s.notice,
            )
        }
        saveChat()
    }

    private fun failGeneration(message: String) {
        _state.update { s ->
            val last = s.messages.lastOrNull()
            val empty = last != null && !last.fromUser && last.text.isBlank()
            s.copy(
                generating = false,
                searching = false,
                messages = if (empty) s.messages.dropLast(1) else s.messages,
                notice = "Generation stopped: $message",
            )
        }
        saveChat()
    }

    override fun onCleared() {
        unloadAll()
    }

    companion object {
        /** How long the model stays in RAM after you leave the app. */
        private const val IDLE_UNLOAD_MS = 10 * 60 * 1000L
    }
}
