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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localmind.ModelInfo
import com.localmind.Msg
import com.localmind.UiState
import com.localmind.core.EngineKind

@Composable
fun HomeScreen(
    state: UiState,
    onImport: () -> Unit,
    onStart: () -> Unit,
    onToggleWeb: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDeleteModel: (String) -> Unit,
) {
    val progress = state.importProgress
    val name = state.modelName
    val busy = progress != null
    var showModels by remember { mutableStateOf(false) }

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

        Spacer(Modifier.height(16.dp))

        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Web access", fontWeight = FontWeight.Medium)
                Text(
                    if (state.webEnabled) "On · answers use live web search" else "Off · fully offline",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = state.webEnabled, onCheckedChange = { onToggleWeb() })
        }

        Spacer(Modifier.height(20.dp))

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
    onSend: (String) -> Unit,
    onRetry: () -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val lastId = state.messages.lastOrNull()?.id
    val startsInThink = state.thinkEnabled && state.modelName?.lowercase()?.contains("qwen3") == true

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("← Home") }
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onNew,
                enabled = !state.generating && state.messages.isNotEmpty(),
            ) { Text("New chat") }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Web",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Switch(checked = state.webEnabled, onCheckedChange = { onToggleWeb() })
            Spacer(Modifier.width(20.dp))
            Text(
                "Think",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(6.dp))
            Switch(checked = state.thinkEnabled, onCheckedChange = { onToggleThink() })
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
                        if (state.webEnabled) "Ask anything.\nWeb search is on."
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
                        if (thinkingNow) "Thinking…" else "Thought process",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (open || thinkingNow) "▾" else "▸",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
            if (parts.answer.isNotEmpty()) {
                SelectionContainer {
                    Text(
                        parts.answer,
                        color = MaterialTheme.colorScheme.onBackground,
                        lineHeight = 22.sp,
                    )
                }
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
