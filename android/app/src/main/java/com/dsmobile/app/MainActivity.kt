package com.dsmobile.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dsmobile.app.model.DSColors
import com.dsmobile.app.store.AppViewModel
import com.dsmobile.app.store.NotificationHelper
import com.dsmobile.app.ui.ApprovalsScreen
import com.dsmobile.app.ui.ChatScreen
import com.dsmobile.app.ui.PairingScreen
import com.dsmobile.app.ui.SettingsScreen
import com.dsmobile.app.ui.SidebarScreen

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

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

        setContent {
            DSMobileTheme {
                DSMobileRoot(viewModel)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.onForeground()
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
            Box(Modifier.fillMaxSize().padding(padding)) {
                PairingScreen(onPair = { uri, relay -> viewModel.pair(uri, relay) })
            }
        }
        return
    }

    val activeConv = state.activeConversation
    if (activeConv != null) {
        Scaffold { padding ->
            Box(Modifier.fillMaxSize().padding(padding)) {
                ChatScreen(
                    state = state,
                    conversation = activeConv,
                    onBack = { viewModel.closeConversation() },
                    onSend = { text, attachments, onFailed -> viewModel.sendMessage(text, attachments, onFailed) },
                    onReportError = { viewModel.reportError(it) },
                    onStop = { viewModel.stopCurrentWork() },
                    onLoadEarlier = { viewModel.loadEarlierMessages() },
                    onRefresh = { viewModel.openConversation(activeConv) },
                    onToggleFlatLayout = { viewModel.toggleFlatLayout() },
                    onAnswerApproval = { item, allow -> viewModel.answerApproval(item, allow) },
                    onLoadBotDetail = { viewModel.loadBotDetail(it) },
                )
            }
        }
        return
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {
                        BadgedBox(badge = { if (state.totalUnreadCount > 0) Badge { Text("${state.totalUnreadCount}") } }) {
                            Icon(Icons.Filled.ChatBubble, contentDescription = "对话")
                        }
                    },
                    label = { Text("对话") },
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        BadgedBox(badge = { if (state.approvals.isNotEmpty()) Badge { Text("${state.approvals.size}") } }) {
                            Icon(Icons.Filled.VerifiedUser, contentDescription = "审批")
                        }
                    },
                    label = { Text("审批") },
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Filled.Lock, contentDescription = "连接") },
                    label = { Text("连接") },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (selectedTab) {
                0 -> SidebarScreen(
                    state = state,
                    onOpenConversation = { viewModel.openConversation(it) },
                    onReconnect = { viewModel.reconnect() },
                    onRefresh = { viewModel.refreshStateAsync(forceFull = true) },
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
