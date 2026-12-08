package com.dsmobile.app.ui

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsmobile.app.model.ApprovalItem
import com.dsmobile.app.model.BotItem
import com.dsmobile.app.model.BotRuntimeDetail
import com.dsmobile.app.model.DSColors
import com.dsmobile.app.network.ConnectionState
import com.dsmobile.app.store.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ApprovalsScreen(
    approvals: List<ApprovalItem>,
    onAnswer: (ApprovalItem, Boolean) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("权限审批", fontWeight = FontWeight.Bold) })
        if (approvals.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("暂无待审批操作", style = MaterialTheme.typography.titleMedium)
                    Text("当 Bot 或 DSH Agent 请求执行命令时会实时推送到这里", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(approvals, key = { it.id }) { item ->
                    Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(item.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color(0xFFFF9800))
                            if (item.detail.isNotEmpty()) {
                                Text(item.detail, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(onClick = { onAnswer(item, false) }, modifier = Modifier.weight(1f)) {
                                    Text("拒绝", color = MaterialTheme.colorScheme.error)
                                }
                                Button(onClick = { onAnswer(item, true) }, modifier = Modifier.weight(1f)) {
                                    Text("仅允许本次")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: UiState,
    onReconnect: () -> Unit,
    onUpdateRelay: (String) -> Unit,
    onUpdateLanRelay: (String) -> Unit,
    onClearCache: () -> Unit,
    onUnpair: () -> Unit,
) {
    val context = LocalContext.current
    var editingRelay by remember(state.pairedHost?.serverURL) { mutableStateOf(state.pairedHost?.serverURL.orEmpty()) }
    var editingLanRelay by remember(state.pairedHost?.lanServerURL) { mutableStateOf(state.pairedHost?.lanServerURL.orEmpty()) }
    var showUnpairDialog by remember { mutableStateOf(false) }

    val statusLabel = when (val cs = state.connectionState) {
        is ConnectionState.Disconnected -> "未连接"
        is ConnectionState.Connecting -> "连接中"
        is ConnectionState.Handshaking -> "Noise 握手中"
        is ConnectionState.Connected -> "已端到端加密连接"
        is ConnectionState.Failed -> "失败：${cs.message}"
    }

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("安全与连接", fontWeight = FontWeight.Bold) })
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ApkUpdateCard()

            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("连接状态", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    KeyValueRow("主机名称", state.hostDisplayName)
                    KeyValueRow("当前通道", state.activeTransportLabel)
                    KeyValueRow("加密协议", "Noise_IK_25519_ChaChaPoly_SHA256")
                    KeyValueRow("当前状态", statusLabel)
                    KeyValueRow("后台接收", if (state.backgroundConnectionActive) "已启用" else "未运行")
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            )
                            try {
                                context.startActivity(intent)
                            } catch (_: android.content.ActivityNotFoundException) {
                                Toast.makeText(context, "请在系统设置中打开 DS Mobile 的应用信息", Toast.LENGTH_SHORT).show()
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("系统通知与电池设置") }
                    Button(onClick = onReconnect, modifier = Modifier.fillMaxWidth()) { Text("立即重连") }
                    ExportDiagnosticsButton()
                }
            }

            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("自建中继地址 (Cloudflare Tunnel)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = editingRelay,
                        onValueChange = { editingRelay = it },
                        placeholder = { Text("wss://ds.yourdomain.com/v1/link", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = { onUpdateRelay(editingRelay) },
                        enabled = editingRelay.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("保存并切换 Relay") }
                }
            }

            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("局域网加速地址 (LAN Fast-Path，可选)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "同一 Wi-Fi 下会先用 450ms 探测局域网直连，不可达时自动无缝回退到公网隧道；留空则自动尝试主机 .local 地址。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = editingLanRelay,
                        onValueChange = { editingLanRelay = it },
                        placeholder = { Text("ws://192.168.1.10:8787/v1/link", fontFamily = FontFamily.Monospace, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedButton(
                        onClick = { onUpdateLanRelay(editingLanRelay) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (editingLanRelay.isBlank()) "清空并恢复自动探测" else "保存并优先直连") }
                }
            }

            Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("设备身份指纹 (Keystore)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    KeyValueRow("本机 Device ID", state.identity.deviceId, mono = true)
                    state.pairedHost?.let { KeyValueRow("Mac Device ID", it.hostDeviceId, mono = true) }
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    KeyValueRow("同步模式", "增量同步 (revision + liveKey)")
                    OutlinedButton(onClick = onClearCache, modifier = Modifier.fillMaxWidth()) {
                        Text("清除本地缓存并重新同步")
                    }
                }
            }

            Button(
                onClick = { showUnpairDialog = true },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("解除配对") }
        }
    }

    if (showUnpairDialog) {
        AlertDialog(
            onDismissRequest = { showUnpairDialog = false },
            title = { Text("解除配对") },
            text = { Text("确定要解除与当前 Mac 的配对并清空本地缓存吗？") },
            confirmButton = {
                TextButton(onClick = { showUnpairDialog = false; onUnpair() }) {
                    Text("解除配对", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUnpairDialog = false }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BotDetailSheet(
    bot: BotItem,
    avatarBitmap: Bitmap?,
    detail: BotRuntimeDetail?,
    onLoadDetail: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(bot.id) { onLoadDetail() }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                BotAvatarView(bot, avatarBitmap, size = 56.dp, showMainStar = true)
                Column {
                    Text(bot.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(bot.role, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            HorizontalDivider()
            bot.model?.takeIf { it.isNotEmpty() }?.let { KeyValueRow("模型", it) }
            bot.engine?.takeIf { it.isNotEmpty() }?.let { KeyValueRow("本地引擎", it) }
            bot.workspace?.takeIf { it.isNotEmpty() }?.let { KeyValueRow("工作目录", it, mono = true) }
            KeyValueRow("Bot ID", bot.id, mono = true)

            if (!bot.instructions.isNullOrEmpty()) {
                HorizontalDivider()
                Text("角色指令", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(bot.instructions, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            HorizontalDivider()
            Text("记忆与用量", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            if (detail == null || detail.isLoading) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.padding(2.dp))
                    Text("正在从本机读取记忆与用量...", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                KeyValueRow("记忆条目", "${detail.memoryCount} 条")
                detail.memorySummary?.takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (detail.tokens24h > 0 || detail.tokensTotal > 0) {
                    KeyValueRow("24 小时 Token", formatTokens(detail.tokens24h))
                    KeyValueRow("累计 Token", formatTokens(detail.tokensTotal))
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun KeyValueRow(label: String, value: String, mono: Boolean = false) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(12.dp))
        Text(
            value,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun formatTokens(count: Int): String = when {
    count >= 1_000_000 -> String.format("%.2fM", count / 1_000_000.0)
    count >= 1_000 -> String.format("%.1fK", count / 1_000.0)
    else -> count.toString()
}
