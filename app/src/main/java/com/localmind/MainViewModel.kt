package com.localmind

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.localmind.core.AIEngine
import com.localmind.core.Diagnostics
import com.localmind.core.EngineKind
import com.localmind.core.FolderTools
import com.localmind.core.LiteRtLmEngine
import com.localmind.core.ModelStore
import com.localmind.core.NativeLlamaEngine
import com.localmind.core.ToolCall
import com.localmind.core.ToolCalls
import com.localmind.core.WebSearch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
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
    /** A tool result sent back to the model (shown as a small note, not a bubble). */
    val tool: Boolean = false,
    val note: String? = null,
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
    val canStop: Boolean = false,
    val searching: Boolean = false,
    val webEnabled: Boolean = false,
    val thinkEnabled: Boolean = false,
    val folderName: String? = null,
    /** Why the app last stopped, plus its last steps (shown until dismissed). */
    val report: String? = null,
    val messages: List<Msg> = emptyList(),
    val notice: String? = null,
)

/**
 * The app's brain. It lives in the Application (see LocalMindApp), not in an Activity, so a
 * running task keeps going when the screen closes, and resumes after the process is restarted.
 */
class MainViewModel(private val app: Application) {

    // An unexpected error becomes a retry instead of crashing the app.
    private val errorHandler = CoroutineExceptionHandler { _, t ->
        Diagnostics.log(app, "Internal error", t)
        failGeneration("internal error: ${t.javaClass.simpleName} ${t.message ?: ""}".trim())
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + errorHandler)

    private val store = ModelStore(app)
    private val prefs = app.getSharedPreferences("localmind", Context.MODE_PRIVATE)
    private val chatFile = File(app.filesDir, "chat.json")
    private val notesFile = File(app.filesDir, "notes.md")

    // Engines are created on demand so unused native libraries are never loaded.
    private val engines = mutableMapOf<EngineKind, AIEngine>()
    private var current: AIEngine? = null
    private var currentKind: EngineKind? = null

    private var foreground = true
    private var idleJob: Job? = null

    private var folderTools: FolderTools? = null
    @Volatile private var stopRequested = false
    private var resumePending = false
    private var lastCallSig = ""
    private var repeatCount = 0
    private var failures = 0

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
        // Read this before the work-state watcher below clears it.
        val wasWorking = prefs.getBoolean("resume", false)
        restoreFolder()
        refreshModels()

        val problem = Diagnostics.lastProblem(app, prefs)
        if (problem != null) {
            val steps = Diagnostics.recentSteps(18)
            _state.update {
                it.copy(report = problem + if (steps.isNotBlank()) "\n\nLast steps before it stopped:\n$steps" else "")
            }
        }
        Diagnostics.step("app started (resume flag: $wasWorking)")

        // Background keep-alive and "resume after restart" follow the generating flag.
        scope.launch {
            _state.map { it.generating }.distinctUntilChanged().drop(1).collect { working ->
                prefs.edit().putBoolean("resume", working).apply()
                try {
                    if (working) KeepAliveService.start(app) else KeepAliveService.stop(app)
                } catch (e: Exception) {
                    // The task still runs; it just may not survive the app being closed.
                }
            }
        }

        if (wasWorking && _state.value.messages.isNotEmpty() && _state.value.modelName != null) {
            val tries = prefs.getInt("resumeTries", 0)
            if (tries >= MAX_RESUMES) {
                prefs.edit().putInt("resumeTries", 0).putBoolean("resume", false).apply()
                notice("The task kept stopping unexpectedly, so I did not resume it again. Send a message to continue.")
            } else {
                prefs.edit().putInt("resumeTries", tries + 1).apply()
                resumePending = true
                val prior = _state.value.notice
                _state.update {
                    it.copy(
                        screen = Screen.Chat,
                        notice = (if (prior != null) prior + "\n" else "") + "Resuming your task where it left off…",
                    )
                }
                // Carry on even if no screen is open (the app was restarted in the background).
                scope.launch(Dispatchers.Main) { load() }
            }
        }
        // A service restarted by Android with nothing to resume should not linger.
        if (!resumePending) KeepAliveService.stop(app)
    }

    private fun createEngine(kind: EngineKind): AIEngine = when (kind) {
        EngineKind.LITERT_LM -> LiteRtLmEngine(app)
        EngineKind.LLAMA_CPP -> NativeLlamaEngine()
    }

    private fun unloadAll() {
        engines.values.forEach { it.unload() }
        current = null
        currentKind = null
    }

    private fun busy(s: UiState) = s.generating || s.loading || s.importProgress != null

    private fun notice(text: String) = _state.update { it.copy(notice = text) }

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

    // ---- chat history and notes on disk ---------------------------------------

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
                    tool = o.optBoolean("k", false),
                    note = if (o.isNull("n")) null else o.optString("n"),
                )
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun saveChat() {
        val msgs = _state.value.messages.filter { it.text.isNotBlank() }
        scope.launch(Dispatchers.IO) {
            try {
                val arr = JSONArray()
                for (m in msgs) {
                    val o = JSONObject()
                    o.put("id", m.id)
                    o.put("u", m.fromUser)
                    o.put("t", m.text)
                    o.put("s", m.sources ?: JSONObject.NULL)
                    o.put("k", m.tool)
                    o.put("n", m.note ?: JSONObject.NULL)
                    arr.put(o)
                }
                chatFile.writeText(arr.toString())
            } catch (e: Exception) {
                // Saving history is best-effort.
            }
        }
    }

    private fun loadNotes(): String = try {
        if (notesFile.exists()) notesFile.readText().take(2500) else ""
    } catch (e: Exception) {
        ""
    }

    private fun saveNotes(text: String): FolderTools.Outcome {
        notesFile.writeText(text.take(4000))
        return FolderTools.Outcome("OK: notes saved (${text.length} characters)", "✓ notes saved")
    }

    // ---- project folder -----------------------------------------------------

    private fun restoreFolder() {
        val saved = prefs.getString("folder", null) ?: return
        try {
            val uri = Uri.parse(saved)
            val granted = app.contentResolver.persistedUriPermissions.any {
                it.uri == uri && it.isReadPermission && it.isWritePermission
            }
            if (!granted) {
                prefs.edit().remove("folder").apply()
                return
            }
            val tools = FolderTools(app, uri)
            if (tools.isUsable()) {
                folderTools = tools
                _state.update { it.copy(folderName = tools.rootName) }
            }
        } catch (e: Exception) {
            // Folder stays off.
        }
    }

    fun setFolder(uri: Uri) {
        try {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            val tools = FolderTools(app, uri)
            if (!tools.isUsable()) {
                notice("Can't read and write that folder. Pick a different one.")
                return
            }
            prefs.edit().putString("folder", uri.toString()).apply()
            folderTools = tools
            _state.update {
                it.copy(
                    folderName = tools.rootName,
                    notice = "Project folder: ${tools.rootName}. The AI can now read, create, edit and delete files in it (GGUF models only).",
                )
            }
        } catch (e: Exception) {
            notice("Couldn't open that folder: ${e.message}")
        }
    }

    fun clearFolder() {
        folderTools = null
        prefs.edit().remove("folder").apply()
        _state.update { it.copy(folderName = null, notice = "Folder access turned off.") }
    }

    private fun folderActive() = folderTools != null && currentKind == EngineKind.LLAMA_CPP

    private fun systemPrompt(): String {
        val base = "You are LocalMind, a helpful assistant running privately on the user's phone. " +
            "Answer accurately and concisely. If you are not sure, say so instead of guessing."
        val tools = folderTools
        if (tools == null || currentKind != EngineKind.LLAMA_CPP) return base
        val notes = loadNotes()
        val notesPart = if (notes.isBlank()) "" else "\n\nYour saved notes from earlier (continue from them):\n$notes"
        return base + "\n\n" + FolderTools.instructions(tools.rootName) + notesPart
    }

    // ---- app visibility -----------------------------------------------------

    /** Keep the model loaded for a while in the background, then free its RAM. */
    fun onBackgrounded() {
        foreground = false
        saveChat()
        idleJob?.cancel()
        idleJob = scope.launch {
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
            notice("Import a model first.")
            return
        }
        _state.update { it.copy(screen = Screen.Chat) }
    }

    fun goHome() = _state.update { it.copy(screen = Screen.Home) }

    fun dismissNotice() = _state.update { it.copy(notice = null) }

    fun dismissReport() = _state.update { it.copy(report = null) }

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
        scope.launch {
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
        Diagnostics.step("loading ${file.name} (${file.length() / 1_048_576} MB), ${Diagnostics.memory()}")
        val earlier = s.messages
        scope.launch {
            try {
                val engine = engines.getOrPut(kind) { createEngine(kind) }
                engines.forEach { (k, e) -> if (k != kind) e.unload() }
                current = engine
                currentKind = kind
                engine.setSafeLevel(prefs.getInt("resumeTries", 0).coerceAtMost(3))
                engine.seedHistory(earlier)
                engine.load(file.absolutePath)
                Diagnostics.step("model loaded, ${Diagnostics.memory()}")
                _state.update { it.copy(ready = true, loading = false, canStop = engine.canStop) }
                if (resumePending) {
                    resumePending = false
                    resumeWork()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Diagnostics.step("load failed: ${t.javaClass.simpleName} ${t.message?.take(100)}")
                current = null
                currentKind = null
                resumePending = false
                _state.update {
                    it.copy(loading = false, ready = false, generating = false, loadError = friendly(t, kind))
                }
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
        val detail = t.message?.take(160) ?: t.javaClass.simpleName
        return "Couldn't load this model with ${kind.label}. Check that the file is valid " +
            "and fits in memory. ($detail)"
    }

    // ---- chat -------------------------------------------------------------

    fun send(text: String) {
        val clean = text.trim()
        val s = _state.value
        val engine = current
        if (clean.isEmpty() || !s.ready || s.generating || engine == null) return

        stopRequested = false
        lastCallSig = ""
        repeatCount = 0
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

        scope.launch {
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
            startEngine(engine, input)
        }
    }

    private suspend fun startEngine(engine: AIEngine, input: List<Msg>) {
        val think = _state.value.thinkEnabled
        val system = systemPrompt()
        Diagnostics.step("generating, ${input.size} messages, ${Diagnostics.memory()}")
        withContext(Dispatchers.Default) {
            engine.setThinking(think)
            engine.setSystemPrompt(system)
            engine.generate(
                history = input,
                onToken = this@MainViewModel::appendToken,
                onDone = this@MainViewModel::finishGeneration,
                onError = this@MainViewModel::failGeneration,
            )
        }
    }

    /** Asks the model to carry on after tool results were added to the chat. */
    private fun continueGeneration() {
        val engine = current
        if (engine == null) {
            _state.update { it.copy(generating = false) }
            return
        }
        val input = _state.value.messages
        _state.update { it.copy(messages = it.messages + Msg(nextId++, false, ""), generating = true) }
        scope.launch { startEngine(engine, input) }
    }

    /** After a restart or reload: carry on with the interrupted task. */
    private fun resumeWork() {
        stopRequested = false
        val msg = Msg(
            nextId++, true,
            "Continue the task from where you left off. Check your saved notes and the project files, then carry on until it is finished.",
            tool = true,
            note = "↻ Resumed after an interruption",
        )
        _state.update { it.copy(messages = it.messages + msg, notice = null) }
        saveChat()
        continueGeneration()
    }

    fun stop() {
        if (!_state.value.generating) return
        stopRequested = true
        current?.stopGeneration()
    }

    fun newChat() {
        if (_state.value.generating) return
        current?.reset()
        lastCallSig = ""
        repeatCount = 0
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
        val last = _state.value.messages.lastOrNull()
        val replyText = if (last != null && !last.fromUser) last.text else ""
        val canRunTools = folderActive() && !stopRequested
        val calls = if (canRunTools) ToolCalls.parse(replyText) else emptyList()
        val cutOff = canRunTools && calls.isEmpty() && ToolCalls.visible(replyText).contains("<tool_call>")
        val proceed = calls.isNotEmpty() || cutOff
        failures = 0

        _state.update { s ->
            val l = s.messages.lastOrNull()
            val empty = l != null && !l.fromUser && l.text.isBlank()
            s.copy(
                generating = proceed,
                searching = false,
                messages = if (empty) s.messages.dropLast(1) else s.messages,
                notice = if (empty && !proceed) "The model returned an empty reply. Try rephrasing." else s.notice,
            )
        }
        saveChat()
        if (proceed) {
            runTools(calls, cutOff)
        } else {
            lastCallSig = ""
            repeatCount = 0
            prefs.edit().putInt("resumeTries", 0).apply()
        }
    }

    private fun runTools(calls: List<ToolCall>, cutOff: Boolean) {
        val tools = folderTools
        if (tools == null) {
            _state.update { it.copy(generating = false) }
            return
        }
        Diagnostics.step("tools: " + calls.joinToString { it.name } + if (cutOff) " (cut off)" else "")
        scope.launch {
            val outcomes = withContext(Dispatchers.IO) {
                calls.map { c -> if (c.name == "save_notes") saveNotes(c.args["text"] ?: "") else tools.execute(c) }
            }
            val outputs = ArrayList<String>()
            val notes = ArrayList<String>()
            for (o in outcomes) {
                outputs.add(o.output.take(6000))
                notes.add(o.summary)
            }
            if (cutOff) {
                outputs.add(
                    "Error: your tool call was cut off because it was too long. " +
                        "Write smaller files, or build the file in several steps with edit_file."
                )
                notes.add("✗ tool call was cut off (too long)")
            }

            // Guard against endless identical steps (the only time the app stops by itself).
            val sig = calls.joinToString("|") { it.name + it.args.toString() }
            if (sig.isNotEmpty() && sig == lastCallSig) repeatCount++ else {
                repeatCount = 0
                lastCallSig = sig
            }
            if (repeatCount >= 3) {
                outputs.add(
                    "Warning: you have made this exact call ${repeatCount + 1} times in a row. " +
                        "It is not getting anywhere. Try a different approach, or finish and tell the user what is blocking you."
                )
            }
            if (repeatCount >= 12) {
                stopRequested = true
                notice("Stopped: the AI repeated the same step 12 times in a row.")
            }

            val body = outputs.joinToString("\n") { "<tool_response>\n$it\n</tool_response>" }
            val toolMsg = Msg(nextId++, true, body, tool = true, note = notes.joinToString("\n"))
            _state.update { it.copy(messages = it.messages + toolMsg) }
            saveChat()
            if (stopRequested) {
                _state.update { it.copy(generating = false) }
            } else {
                continueGeneration()
            }
        }
    }

    private fun failGeneration(message: String) {
        Diagnostics.step("error: ${message.take(120)}")
        failures++
        val retry = folderActive() && !stopRequested && failures <= MAX_RETRIES
        _state.update { s ->
            val last = s.messages.lastOrNull()
            val empty = last != null && !last.fromUser && last.text.isBlank()
            s.copy(
                generating = retry,
                searching = false,
                messages = if (empty) s.messages.dropLast(1) else s.messages,
                notice = if (retry) {
                    "Hit a problem ($message). Retrying ($failures/$MAX_RETRIES)…"
                } else {
                    "Generation stopped: $message"
                },
            )
        }
        saveChat()
        if (!retry) return
        scope.launch {
            delay(minOf(2000L * failures, 15000L))
            if (stopRequested) {
                _state.update { it.copy(generating = false) }
                return@launch
            }
            val engine = current
            if (engine == null || !engine.isLoaded()) {
                // The model was unloaded or crashed: reload it and carry on.
                _state.update { it.copy(ready = false, loading = false) }
                resumePending = true
                load()
            } else {
                continueGeneration()
            }
        }
    }

    /** Android is short of memory: let the engine give back pages it can re-read later. */
    fun onTrimMemory(level: Int) {
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) current?.trimMemory()
    }

    companion object {
        /** How long the model stays in RAM after you leave the app while idle. */
        private const val IDLE_UNLOAD_MS = 10 * 60 * 1000L
        private const val MAX_RETRIES = 8
        private const val MAX_RESUMES = 10
    }
}
