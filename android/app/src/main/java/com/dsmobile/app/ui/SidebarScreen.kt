package com.dsmobile.app.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsmobile.app.model.ActiveConversation
import com.dsmobile.app.model.ConversationKind
import com.dsmobile.app.model.DSColors
import com.dsmobile.app.store.UiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SidebarScreen(
    state: UiState,
    onOpenConversation: (ActiveConversation) -> Unit,
    onReconnect: () -> Unit,
    onRefresh: () -> Unit,
    isSidebar: Boolean = false,
) {
    var search by rememberSaveable { mutableStateOf("") }
    val mainBot = remember(state.bots) { state.bots.firstOrNull { it.isMain } }
    val otherBots = remember(state.bots, mainBot, search) {
        state.bots
            .filter { it.id != mainBot?.id && (search.isBlank() || it.name.contains(search, true)) }
            .sortedByDescending { it.lastAt ?: 0.0 }
    }
    val rooms = remember(state.rooms, search) {
        state.rooms
            .filter { search.isBlank() || it.name.contains(search, true) }
            .sortedByDescending { it.lastAt ?: 0.0 }
    }
    val agents = remember(state.agents, search) {
        state.agents.filter { search.isBlank() || it.name.contains(search, true) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("DS Bot", fontWeight = FontWeight.Bold) },
            actions = {
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                }
                Surface(
                    onClick = { if (!state.isConnected) onReconnect() else onRefresh() },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.padding(end = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        val busyConn = state.connectionState is com.dsmobile.app.network.ConnectionState.Connecting || state.connectionState is com.dsmobile.app.network.ConnectionState.Handshaking
                        if (busyConn) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 2.dp)
                            Text(
                                if (state.connectionState is com.dsmobile.app.network.ConnectionState.Handshaking) "握手中" else "重连中",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (state.isConnected) DSColors.Green else Color(0xFFFF9800)),
                            )
                            Icon(
                                Icons.Filled.Lock,
                                contentDescription = "E2EE",
                                modifier = Modifier.size(12.dp),
                            )
                        }
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("搜索 Bot、群聊或 Agent") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            val busyConnNow = state.connectionState is com.dsmobile.app.network.ConnectionState.Connecting || state.connectionState is com.dsmobile.app.network.ConnectionState.Handshaking
            val bannerError = state.bannerError ?: state.teamSyncError
            if (bannerError != null && !busyConnNow) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFF9800).copy(alpha = 0.14f)),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Warning, contentDescription = null, tint = Color(0xFFFF9800), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(bannerError, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 2)
                            if (state.isConnected) {
                                TextButton(onClick = onRefresh) { Text("刷新") }
                            } else {
                                TextButton(onClick = onReconnect) { Text("重连") }
                            }
                        }
                    }
                }
            }

            if (state.approvals.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFF9800).copy(alpha = 0.14f)),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.PanTool, contentDescription = null, tint = Color(0xFFFF9800))
                            Spacer(Modifier.width(10.dp))
                            Column {
                                Text("${state.approvals.size} 项待审批操作", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text("点击底部「审批」标签快速放行或拒绝", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            if (mainBot != null && (search.isBlank() || mainBot.name.contains(search, true))) {
                item(key = "main-${mainBot.id}") {
                    val selected = state.isSelected(ConversationKind.BOT, mainBot.id)
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = conversationCardColors(selected),
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected) {
                            onOpenConversation(
                                ActiveConversation(
                                    kind = ConversationKind.BOT,
                                    id = mainBot.id,
                                    sessionId = mainBot.sessionId,
                                    title = mainBot.name,
                                    subtitle = mainBot.role,
                                    colorName = DSCharacterPack.resolveColor(mainBot.colorHex, mainBot.id, true),
                                ),
                            )
                        },
                    ) {
                        if (isSidebar) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                BotAvatarView(
                                    bot = mainBot,
                                    avatarBitmap = mainBot.avatarRef?.let { state.avatars[it] },
                                    size = 42.dp,
                                    showMainStar = true,
                                    showWorkingDot = true,
                                )
                                Column {
                                    Text(mainBot.name, style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(mainBot.preview ?: mainBot.role, style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        } else {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                BotAvatarView(
                                    bot = mainBot,
                                    avatarBitmap = mainBot.avatarRef?.let { state.avatars[it] },
                                    size = 68.dp,
                                    showMainStar = true,
                                )
                                Text(mainBot.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                ) {
                                    Text(
                                        mainBot.role,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (otherBots.isNotEmpty()) {
                item { SectionHeader("DS Bot 团队") }
                items(otherBots, key = { "bot-${it.id}" }) { bot ->
                    val selected = state.isSelected(ConversationKind.BOT, bot.id)
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = conversationCardColors(selected),
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected) {
                            onOpenConversation(
                                ActiveConversation(
                                    kind = ConversationKind.BOT,
                                    id = bot.id,
                                    sessionId = bot.sessionId,
                                    title = bot.name,
                                    subtitle = bot.role,
                                    colorName = DSCharacterPack.resolveColor(bot.colorHex, bot.id, bot.isMain),
                                ),
                            )
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BotAvatarView(
                                bot = bot,
                                avatarBitmap = bot.avatarRef?.let { state.avatars[it] },
                                size = 42.dp,
                                showWorkingDot = true,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(bot.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                    if (bot.isPrivate) {
                                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                Text(
                                    text = if (bot.isWorking) "在做了..." else (bot.preview ?: bot.role),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (bot.isWorking) DSColors.Green else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (state.hasUnread(bot.id, bot.lastAt)) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(DSColors.Accent))
                            }
                        }
                    }
                }
            }

            if (rooms.isNotEmpty()) {
                item { SectionHeader("群聊") }
                items(rooms, key = { "room-${it.id}" }) { room ->
                    val selected = state.isSelected(ConversationKind.ROOM, room.id)
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = conversationCardColors(selected),
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected) {
                            onOpenConversation(
                                ActiveConversation(
                                    kind = ConversationKind.ROOM,
                                    id = room.id,
                                    sessionId = room.sessionId,
                                    title = room.name,
                                    subtitle = "${room.memberIds.size} 位成员",
                                    colorName = "violet",
                                ),
                            )
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RoomAvatarGridView(room.memberIds, state.bots, state.avatars, size = 42.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(room.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(
                                    text = room.preview ?: "${room.memberIds.size} 位 Bot 成员",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (room.isWorking) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else if (state.hasUnread(room.id, room.lastAt)) {
                                Box(Modifier.size(8.dp).clip(CircleShape).background(DSColors.Accent))
                            }
                        }
                    }
                }
            }

            if (agents.isNotEmpty()) {
                item { SectionHeader("DSH Agent 会话") }
                items(agents, key = { "agent-${it.id}" }) { agent ->
                    val selected = state.isSelected(ConversationKind.AGENT, agent.id)
                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = conversationCardColors(selected),
                        modifier = Modifier.fillMaxWidth().selectable(selected = selected) {
                            onOpenConversation(
                                ActiveConversation(
                                    kind = ConversationKind.AGENT,
                                    id = agent.id,
                                    sessionId = agent.sessionId,
                                    title = agent.name,
                                    subtitle = agent.preset,
                                    colorName = "green",
                                ),
                            )
                        },
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(11.dp)).background(DSColors.Green.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Filled.Terminal, contentDescription = null, tint = DSColors.Green)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(agent.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(agent.preset, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (agent.isWorking) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }

            if (state.bots.isEmpty() && state.rooms.isEmpty() && state.agents.isEmpty()) {
                item {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                        if (state.isConnected) {
                            Text("暂无会话", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator()
                                Text("正在连接本机 DSH...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

private fun UiState.isSelected(kind: ConversationKind, id: String): Boolean =
    activeConversation?.let { it.kind == kind && it.id == id } == true

@Composable
private fun conversationCardColors(selected: Boolean) = if (selected) {
    CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
} else {
    CardDefaults.cardColors()
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp, start = 4.dp),
    )
}
