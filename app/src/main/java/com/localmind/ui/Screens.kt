package com.localmind.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localmind.ModelInfo
import com.localmind.Msg
import com.localmind.UiState
import com.localmind.core.EngineKind
import com.localmind.core.ToolCalls

/** The "⋮" menu: web access, thinking, project folder (and New chat inside a chat). */
@Composable
private fun SettingsMenu(
    state: UiState,
    onToggleWeb: () -> Unit,
    onToggleThink: () -> Unit,
    onPickFolder: () -> Unit,
    onClearFolder: () -> Unit,
    onNew: (() -> Unit)? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) {
            Text("⋮", fontSize = 24.sp, color = MaterialTheme.colorScheme.onBackground)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Web access") },
                onClick = onToggleWeb,
                trailingIcon = { Switch(checked = state.webEnabled, onCheckedChange = { onToggleWeb() }) },
            )
            DropdownMenuItem(
                text = { Text("Think") },
                onClick = onToggleThink,
                trailingIcon = { Switch(checked = state.thinkEnabled, onCheckedChange = { onToggleThink() }) },
            )
            HorizontalDivider()
            if (state.folderName == null) {
                DropdownMenuItem(
                    text = { Text("Project folder…") },
                    onClick = {
                        open = false
                        onPickFolder()
                    },
                )
            } else {
                DropdownMenuItem(
                    text = { Text("Folder: ${state.folderName} (change)") },
                    onClick = {
                        open = false
                        onPickFolder()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Stop folder access") },
                    onClick = {
                        open = false
                        onClearFolder()
                    },
                )
            }
            if (onNew != null) {
                HorizontalDivider()
                DropdownMenuItem(
                    text = { Text("New chat") },
                    enabled = !state.generating && state.messages.isNotEmpty(),
                    onClick = {
                        open = false
                        onNew()
                    },
                )
            }
        }
    }
}

@Composable
fun HomeScreen(
    state: UiState,
    onImport: () -> Unit,
    onStart: () -> Unit,
    onToggleWeb: () -> Unit,
    onToggleThink: () -> Unit,
    onPickFolder: () -> Unit,
    onClearFolder: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
) {
    val progress = state.importProgress
    val name = state.modelName
    val busy = progress != null
    var showModels by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                "LocalMind",
                fontSize = 38.sp,
                fontWeight = FontWeight.Light,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Private AI that runs on your phone",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(36.dp))

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp)) {
                    when {
                        progress != null -> {
                            Text("Importing model… $progress%", fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(12.dp))
                            LinearProgressIndicator(
                                progress = { progress / 100f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        name != null -> {
                            Text(
                                name,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "${EngineKind.labelFor(name)} · ${state.modelSizeMb} MB",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        else -> {
                            Text("No model yet", fontWeight = FontWeight.Medium)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Import a .gguf or .litertlm model to begin.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            val status = statusLine(state)
            if (status.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(22.dp))

            Button(
                onClick = onStart,
                enabled = name != null && !busy,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text(if (state.messages.isEmpty()) "Start chat" else "Continue chat")
            }
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onImport,
                enabled = !busy,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) {
                Text("Import model")
            }
            if (state.models.isNotEmpty() && !busy) {
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { showModels = true }) {
                    Text(
                        "Manage models (${state.models.size})",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(Modifier.align(Alignment.TopEnd).padding(end = 4.dp, top = 4.dp)) {
            SettingsMenu(state, onToggleWeb, onToggleThink, onPickFolder, onClearFolder)
        }
    }

    if (showModels) {
        ModelsDialog(
            models = state.models,
            active = name,
            onSelect = onSelectModel,
            onDelete = onDeleteModel,
            onDismiss = { showModels = false },
        )
    }
}

/** A short line showing which options are on, since they now live in the menu. */
private fun statusLine(state: UiState): String {
    val parts = ArrayList<String>()
    if (state.webEnabled) parts.add("Web on")
    if (state.thinkEnabled) parts.add("Think on")
    if (state.folderName != null) parts.add("Folder: ${state.folderName}")
    return parts.joinToString("  ·  ")
}

@Composable
private fun ModelsDialog(
    models: List<ModelInfo>,
    active: String?,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text("Models") },
        text = {
            if (models.isEmpty()) {
                Text("No models imported.")
            } else {
                LazyColumn {
                    items(models, key = { it.name }) { m ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelect(m.name)
                                    onDismiss()
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    m.name,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = if (m.name == active) FontWeight.Bold else FontWeight.Normal,
                                )
                                Text(
                                    (if (m.name == active) "Active · " else "") +
                                        "${EngineKind.labelFor(m.name)} · ${m.sizeMb} MB",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { onDelete(m.name) }) { Text("Delete") }
                        }
                    }
                }
            }
        },
    )
}

@Composable
fun ChatScreen(
    state: UiState,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onToggleWeb: () -> Unit,
    onToggleThink: () -> Unit,
    onPickFolder: () -> Unit,
    onClearFolder: () -> Unit,
    onSend: (String) -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val lastId = state.messages.lastOrNull()?.id
    val lower = state.modelName?.lowercase() ?: ""
    val reasoningModel = listOf("qwen3", "qwq", "deepseek", "r1").any { it in lower }
    val startsInThink = state.thinkEnabled && reasoningModel

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("← Home") }
            Spacer(Modifier.weight(1f))
            SettingsMenu(state, onToggleWeb, onToggleThink, onPickFolder, onClearFolder, onNew)
        }
        val status = statusLine(state)
        if (status.isNotEmpty()) {
            Text(
                status,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.loadError != null -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        state.loadError,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    OutlinedButton(onClick = onRetry) { Text("Try again") }
                }

                state.loading || !state.ready -> Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(28.dp))
                    Spacer(Modifier.height(14.dp))
                    Text(
                        "Loading model…",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                state.messages.isEmpty() -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        if (state.folderName != null) "Ask anything, or describe what to build.\nThe AI can work in your project folder."
                        else if (state.webEnabled) "Ask anything.\nWeb search is on."
                        else "Ask anything.\nEverything stays on your device.",
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    reverseLayout = true,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(state.messages.asReversed(), key = { it.id }) { m ->
                        if (m.tool) {
                            ToolNote(m)
                        } else {
                            val streaming = state.generating && m.id == lastId
                            val waiting = streaming && m.text.isEmpty()
                            Bubble(
                                m,
                                waitingLabel = if (waiting) (if (state.searching) "Searching the web…" else "…") else null,
                                streaming = streaming,
                                startsInThink = startsInThink,
                            )
                        }
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message") },
                maxLines = 5,
                enabled = state.ready,
                shape = RoundedCornerShape(24.dp),
            )
            Spacer(Modifier.width(8.dp))
            if (state.generating && state.canStop) {
                Button(
                    onClick = onStop,
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(52.dp),
                ) {
                    Text("■", fontSize = 18.sp)
                }
            } else {
                Button(
                    onClick = {
                        onSend(input)
                        input = ""
                    },
                    enabled = state.ready && !state.generating && input.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(0.dp),
                    modifier = Modifier.size(52.dp),
                ) {
                    Text(if (state.generating) "…" else "↑", fontSize = 20.sp)
                }
            }
        }
    }
}

private data class Split(val thinking: String?, val answer: String)

/** Separates the model's reasoning (<think>…</think>) from its final answer. */
private fun splitThinking(text: String, startsInThink: Boolean, streaming: Boolean): Split {
    val open = text.indexOf("<think>")
    val close = text.indexOf("</think>")
    return when {
        close >= 0 -> {
            val start = if (open in 0 until close) open + 7 else 0
            Split(text.substring(start, close).trim(), text.substring(close + 8).trim())
        }
        open >= 0 -> Split(text.substring(open + 7).trim(), "")
        startsInThink && streaming -> Split(text.trim(), "")
        else -> Split(null, text)
    }
}

@Composable
private fun ToolNote(m: Msg) {
    Text(
        (m.note ?: "tool result").lines().joinToString("\n") { "🛠 $it" },
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Bubble(m: Msg, waitingLabel: String?, streaming: Boolean, startsInThink: Boolean) {
    if (m.fromUser) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
                Text(
                    m.text,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }
        return
    }

    val parts = splitThinking(m.text, startsInThink, streaming)
    var open by remember(m.id) { mutableStateOf(false) }
    val thinkingNow = parts.thinking != null && parts.answer.isEmpty() && streaming
    val thinkingText = parts.thinking
    val shown = ToolCalls.display(parts.answer)
    val answerText = shown.first
    val toolLabels = shown.second

    Column {
        if (waitingLabel != null) {
            Text(waitingLabel, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            if (thinkingText != null) {
                Row(
                    Modifier.clickable { open = !open }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (thinkingNow) "Reasoning…" else "Reasoning",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (open || thinkingNow) "▾" else "▸",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (open || thinkingNow) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            thinkingText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            if (answerText.isNotEmpty()) {
                SelectionContainer {
                    Text(
                        answerText,
                        color = MaterialTheme.colorScheme.onBackground,
                        lineHeight = 22.sp,
                    )
                }
            }
            for (label in toolLabels) {
                Text(
                    "🛠 $label",
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            val src = m.sources
            if (src != null && !thinkingNow) {
                Text(
                    src,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

@Composable
fun Banner(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.padding(12.dp).fillMaxWidth().clickable(onClick = onDismiss),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shadowElevation = 4.dp,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(14.dp),
        )
    }
}

/** Explains why the app last stopped. Copy it to send to the developer. */
@Composable
fun ReportCard(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    Surface(
        modifier = modifier.padding(12.dp).fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(14.dp)) {
            Text("Why LocalMind stopped", fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Text(
                text,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                maxLines = 14,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row {
                TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Text("Copy") }
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
        }
    }
}
