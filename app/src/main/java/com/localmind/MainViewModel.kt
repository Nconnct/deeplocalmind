package com.localmind

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localmind.core.AIEngine
import com.localmind.core.EngineKind
import com.localmind.core.LiteRtLmEngine
import com.localmind.core.LlamaCppEngine
import com.localmind.core.MediaPipeEngine
import com.localmind.core.ModelStore
import com.localmind.core.WebSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val messages: List<Msg> = emptyList(),
    val notice: String? = null,
)

class MainViewModel(private val app: Application) : AndroidViewModel(app) {

    private val store = ModelStore(app)
    private val prefs = app.getSharedPreferences("localmind", Context.MODE_PRIVATE)

    // Engines are created on demand so unused native libraries are never loaded.
    private val engines = mutableMapOf<EngineKind, AIEngine>()
    private var current: AIEngine? = null

    private val _state = MutableStateFlow(UiState(webEnabled = prefs.getBoolean("web", false)))
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var nextId = 0L

    init {
        refreshModels()
    }

    private fun createEngine(kind: EngineKind): AIEngine = when (kind) {
        EngineKind.MEDIAPIPE -> MediaPipeEngine(app)
        EngineKind.LITERT_LM -> LiteRtLmEngine(app)
        EngineKind.LLAMA_CPP -> LlamaCppEngine(app)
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
    }

    fun deleteModel(name: String) {
        val s = _state.value
        if (busy(s)) return
        if (name == s.modelName) {
            unloadAll()
            _state.update {
                it.copy(ready = false, loadError = null, messages = emptyList(), screen = Screen.Home)
            }
        }
        store.delete(name)
        refreshModels()
    }

    // ---- loading ----------------------------------------------------------

    fun load() {
        val s = _state.value
        if (s.ready || s.loading) return
        val file = store.activeFile() ?: return
        val kind = EngineKind.forFile(file.name)
        if (kind == null) {
            _state.update { it.copy(loadError = "Unsupported model file type.") }
            return
        }
        _state.update { it.copy(loading = true, loadError = null) }
        viewModelScope.launch {
            try {
                val engine = engines.getOrPut(kind) { createEngine(kind) }
                engines.forEach { (k, e) -> if (k != kind) e.unload() }
                current = engine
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

    /** Frees the model's RAM when the app goes to the background. */
    fun unloadIfIdle() {
        val s = _state.value
        if (busy(s) || !s.ready) return
        unloadAll()
        _state.update { it.copy(ready = false, screen = Screen.Home) }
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
                if (results.isNotEmpty()) {
                    input = s.messages + userMsg.copy(text = WebSearch.buildPrompt(clean, results))
                    val src = WebSearch.sourcesLine(results)
                    _state.update { st -> st.copy(searching = false, messages = withLastSources(st.messages, src)) }
                } else {
                    _state.update {
                        it.copy(searching = false, notice = "Web search found nothing, so I answered offline.")
                    }
                }
            }
            withContext(Dispatchers.Default) {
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
    }

    override fun onCleared() {
        unloadAll()
    }
}
