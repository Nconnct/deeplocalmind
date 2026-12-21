package com.localmind

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.localmind.ui.Banner
import com.localmind.ui.ReportCard
import com.localmind.ui.ChatScreen
import com.localmind.ui.HomeScreen
import com.localmind.ui.LocalMindTheme
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {

    private val vm: MainViewModel get() = (application as LocalMindApp).brain

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { LocalMindTheme { App(vm) } }
    }

    override fun onStart() {
        super.onStart()
        vm.onForegrounded()
    }

    override fun onStop() {
        super.onStop()
        vm.onBackgrounded()
    }
}

@Composable
fun App(vm: MainViewModel) {
    val state by vm.state.collectAsState()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importModel(uri)
    }
    val context = LocalContext.current
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        // Needed on Android 13+ to show the "AI is working" notification.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setFolder(uri)
    }

    // Load the model when the chat opens.
    LaunchedEffect(state.screen, state.ready, state.loading, state.loadError, state.modelName) {
        if (state.screen == Screen.Chat && state.modelName != null &&
            !state.ready && !state.loading && state.loadError == null
        ) vm.load()
    }

    // Auto-dismiss notices.
    LaunchedEffect(state.notice) {
        if (state.notice != null) {
            delay(if ((state.notice?.length ?: 0) > 80) 15000L else 6000L)
            vm.dismissNotice()
        }
    }

    BackHandler(enabled = state.screen == Screen.Chat) { vm.goHome() }

    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .systemBarsPadding(),
    ) {
        when (state.screen) {
            Screen.Home -> HomeScreen(
                state = state,
                onImport = { picker.launch(arrayOf("*/*")) },
                onStart = vm::openChat,
                onToggleWeb = vm::toggleWeb,
                onToggleThink = vm::toggleThink,
                onPickFolder = { folderPicker.launch(null) },
                onClearFolder = vm::clearFolder,
                onSelectModel = vm::selectModel,
                onDeleteModel = vm::deleteModel,
            )
            Screen.Chat -> ChatScreen(
                state = state,
                onBack = vm::goHome,
                onNew = vm::newChat,
                onToggleWeb = vm::toggleWeb,
                onToggleThink = vm::toggleThink,
                onPickFolder = { folderPicker.launch(null) },
                onClearFolder = vm::clearFolder,
                onSend = vm::send,
                onStop = vm::stop,
                onRetry = vm::retryLoad,
            )
        }
        val report = state.report
        if (report != null) {
            ReportCard(report, onDismiss = vm::dismissReport, modifier = Modifier.align(Alignment.BottomCenter))
        }
        val notice = state.notice
        if (notice != null) {
            Banner(notice, onDismiss = vm::dismissNotice, modifier = Modifier.align(Alignment.TopCenter))
        }
    }
}
