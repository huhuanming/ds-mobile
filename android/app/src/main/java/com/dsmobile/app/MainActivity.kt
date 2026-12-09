package com.dsmobile.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dsmobile.app.model.DSColors
import com.dsmobile.app.store.AppViewModel
import com.dsmobile.app.store.MessageConnectionService
import com.dsmobile.app.store.NotificationHelper
import com.dsmobile.app.store.UiState
import com.dsmobile.app.ui.ApkUpdatePrompt
import com.dsmobile.app.ui.ApprovalsScreen
import com.dsmobile.app.ui.ChatScreen
import com.dsmobile.app.ui.PairingScreen
import com.dsmobile.app.ui.SettingsScreen
import com.dsmobile.app.ui.SidebarScreen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val app get() = application as DSMobileApplication
    private val viewModel: AppViewModel get() = app.viewModel

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        NotificationHelper.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 33) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleDeepLink(intent)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                viewModel.state.map { state ->
                    val host = state.pairedHost
                    host != null && host.pendingPairingCode == null
                }.distinctUntilChanged().collect { paired ->
                    if (paired) MessageConnectionService.start(this@MainActivity)
                }
            }
        }

        setContent {
            DSMobileTheme {
                DSMobileRoot(viewModel)
                ApkUpdatePrompt(app.apkUpdater)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onActivityResumed()
        app.apkUpdater.check(automatic = true)
    }

    override fun onPause() {
        viewModel.onActivityPaused()
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        viewModel.onActivityStarted()
    }

    override fun onStop() {
        viewModel.onActivityStopped()
        super.onStop()
    }

    private fun handleDeepLink(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "dsbot") {
            runCatching { viewModel.pair(data.toString()) }
        }
    }
}

@Composable
private fun DSMobileTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) {
        darkColorScheme(primary = DSColors.AccentDark)
    } else {
        lightColorScheme(primary = DSColors.Accent)
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun DSMobileRoot(viewModel: AppViewModel) {
    val state by viewModel.state.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }

    if (state.pairedHost == null) {
        Scaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                PairingScreen(onPair = { uri, relay -> viewModel.pair(uri, relay) })
            }
        }
        return
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        PairedContent(
            state = state,
            viewModel = viewModel,
            showBothPanes = maxWidth >= 840.dp && maxHeight >= 480.dp,
            selectedTab = selectedTab,
            onSelectTab = { selectedTab = it },
        )
    }
}

@Composable
private fun PairedContent(
    state: UiState,
    viewModel: AppViewModel,
    showBothPanes: Boolean,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
) {
    val viewingChat = selectedTab == 0 && state.activeConversation != null
    BackHandler(enabled = viewingChat, onBack = viewModel::closeConversation)

    Scaffold(
        bottomBar = {
            if (!viewingChat || showBothPanes) NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { onSelectTab(0) },
                    icon = {
                        BadgedBox(badge = { if (state.totalUnreadCount > 0) Badge { Text("${state.totalUnreadCount}") } }) {
                            Icon(Icons.Filled.ChatBubble, contentDescription = "对话")
                        }
                    },
                    label = { Text("对话") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        viewModel.closeConversation()
                        onSelectTab(1)
                    },
                    icon = {
                        BadgedBox(badge = { if (state.approvals.isNotEmpty()) Badge { Text("${state.approvals.size}") } }) {
                            Icon(Icons.Filled.VerifiedUser, contentDescription = "审批")
                        }
                    },
                    label = { Text("审批") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = {
                        viewModel.closeConversation()
                        onSelectTab(2)
                    },
                    icon = { Icon(Icons.Filled.Lock, contentDescription = "连接") },
                    label = { Text("连接") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            when (selectedTab) {
                0 -> ConversationPanes(
                    state = state,
                    viewModel = viewModel,
                    showBothPanes = showBothPanes,
                )
                1 -> ApprovalsScreen(
                    approvals = state.approvals,
                    onAnswer = { item, allow -> viewModel.answerApproval(item, allow) },
                )
                else -> SettingsScreen(
                    state = state,
                    onReconnect = { viewModel.reconnect() },
                    onUpdateRelay = { viewModel.updateServerURL(it) },
                    onUpdateLanRelay = { viewModel.updateLanServerURL(it) },
                    onClearCache = { viewModel.clearCache() },
                    onUnpair = { viewModel.unpair() },
                )
            }
        }
    }
}

@Composable
private fun ConversationPanes(state: UiState, viewModel: AppViewModel, showBothPanes: Boolean) {
    val conversation = state.activeConversation
    val sidebarState = rememberSaveableStateHolder()
    Row(Modifier.fillMaxSize()) {
        if (showBothPanes || conversation == null) {
            val sidebarWidth = if (showBothPanes) Modifier.width(320.dp) else Modifier.weight(1f)
            Box(sidebarWidth.fillMaxHeight()) {
                sidebarState.SaveableStateProvider("conversation-list") {
                    SidebarScreen(
                        state = state,
                        onOpenConversation = { if (it != conversation) viewModel.openConversation(it) },
                        onReconnect = { viewModel.reconnect() },
                        onRefresh = { viewModel.refreshStateAsync(forceFull = true) },
                        isSidebar = showBothPanes,
                    )
                }
            }
        }
        if (showBothPanes) VerticalDivider()
        if (conversation != null || showBothPanes) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                if (conversation != null) {
                    key(conversation.kind, conversation.id, conversation.sessionId) {
                        ChatScreen(
                            state = state,
                            conversation = conversation,
                            onBack = if (showBothPanes) null else viewModel::closeConversation,
                            onSend = viewModel::sendMessage,
                            onReportError = viewModel::reportError,
                            onStop = viewModel::stopCurrentWork,
                            onLoadEarlier = viewModel::loadEarlierMessages,
                            onRefresh = viewModel::refreshConversation,
                            onToggleFlatLayout = viewModel::toggleFlatLayout,
                            onAnswerApproval = viewModel::answerApproval,
                            onLoadBotDetail = viewModel::loadBotDetail,
                        )
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Filled.ChatBubble, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("选择会话", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}
