package com.dsmobile.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dsmobile.app.model.ActiveConversation
import com.dsmobile.app.model.ApprovalItem
import com.dsmobile.app.model.BotItem
import com.dsmobile.app.model.ChatMessageItem
import com.dsmobile.app.model.ConversationKind
import com.dsmobile.app.model.DSColors
import com.dsmobile.app.model.PendingAttachment
import com.dsmobile.app.model.PendingAttachmentKind
import com.dsmobile.app.store.AttachmentHelper
import com.dsmobile.app.store.UiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    state: UiState,
    conversation: ActiveConversation,
    onBack: (() -> Unit)?,
    onSend: (String, List<PendingAttachment>, () -> Unit) -> Unit,
    onReportError: (String) -> Unit,
    onStop: () -> Unit,
    onLoadEarlier: () -> Unit,
    onRefresh: () -> Unit,
    onToggleFlatLayout: () -> Unit,
    onAnswerApproval: (ApprovalItem, Boolean) -> Unit,
    onLoadBotDetail: (String) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var draft by rememberSaveable { mutableStateOf("") }
    var pendingAttachments by remember { mutableStateOf<List<PendingAttachment>>(emptyList()) }
    var isPreparingAttachment by remember { mutableStateOf(false) }
    var showAttachMenu by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var showBotDetail by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    fun ingestUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        coroutineScope.launch {
            isPreparingAttachment = true
            try {
                for (uri in uris) {
                    val prepared = withContext(Dispatchers.IO) {
                        runCatching { AttachmentHelper.prepareFromUri(context, uri) }
                    }
                    prepared.onSuccess { att ->
                        pendingAttachments = pendingAttachments + att
                    }.onFailure { err ->
                        onReportError(err.message ?: "无法读取所选附件")
                    }
                }
            } finally {
                isPreparingAttachment = false
            }
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(6),
    ) { uris -> ingestUris(uris) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> ingestUris(uris) }

    val activeBot = remember(state.bots, conversation) {
        if (conversation.kind == ConversationKind.BOT) state.bots.firstOrNull { it.id == conversation.id } else null
    }
    val isWorking = when (conversation.kind) {
        ConversationKind.BOT -> activeBot?.isWorking == true
        ConversationKind.ROOM -> state.rooms.firstOrNull { it.id == conversation.id }?.isWorking == true
        ConversationKind.AGENT -> state.agents.firstOrNull { it.id == conversation.id }?.isWorking == true
    }
    val relatedApprovals = remember(state.approvals, conversation) {
        state.approvals.filter { it.botId == conversation.id || it.sessionId == conversation.sessionId }
    }

    LaunchedEffect(conversation.id, state.isLoadingMessages) {
        val total = state.messages.size + (if (state.isStreaming && state.streamingText.isNotEmpty()) 1 else 0)
        if (!state.isLoadingMessages && total > 0) {
            listState.scrollToItem(total - 1)
        }
    }

    LaunchedEffect(state.messages.lastOrNull()?.id, state.streamingText.length) {
        val total = state.messages.size + (if (state.isStreaming && state.streamingText.isNotEmpty()) 1 else 0)
        if (total > 0) {
            listState.animateScrollToItem(total - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        TopAppBar(
            navigationIcon = {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            },
            title = { Text(conversation.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            actions = {
                if (activeBot != null) {
                    IconButton(onClick = { showBotDetail = true }) {
                        Icon(Icons.Filled.Info, contentDescription = "Bot 详情")
                    }
                }
                Box {
                    IconButton(onClick = { showMenu = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "更多")
                    }
                    DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (state.flatLayout) "切换气泡布局" else "切换扁平布局") },
                            onClick = { showMenu = false; onToggleFlatLayout() },
                        )
                        DropdownMenuItem(
                            text = { Text("刷新对话") },
                            onClick = { showMenu = false; onRefresh() },
                        )
                    }
                }
            },
        )

        // Reconnecting / syncing banner
        val reconnectBanner = when {
            state.connectionState is com.dsmobile.app.network.ConnectionState.Connecting -> "正在重连 Relay..."
            state.connectionState is com.dsmobile.app.network.ConnectionState.Handshaking -> "Noise_IK 加密握手中..."
            state.connectionState is com.dsmobile.app.network.ConnectionState.Failed -> "连接已断开，正在自动重连..."
            else -> null
        }
        if (reconnectBanner != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Text(reconnectBanner, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        state.chatLoadError?.let { error ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    error,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = onRefresh, enabled = state.isConnected) { Text("重试") }
            }
        }

        // Header Island (working capsule)
        if (isWorking || state.isStreaming) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("${conversation.title} 正在思考与执行...", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onStop) {
                        Text("停止", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        // Inline approvals
        if (relatedApprovals.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (approval in relatedApprovals) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFFF9800).copy(alpha = 0.12f)),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(Icons.Filled.PanTool, contentDescription = null, tint = Color(0xFFFF9800), modifier = Modifier.size(18.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(approval.title, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                if (approval.detail.isNotEmpty()) {
                                    Text(approval.detail, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 2)
                                }
                            }
                            OutlinedButton(onClick = { onAnswerApproval(approval, false) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                Text("拒绝", fontSize = 12.sp)
                            }
                            Button(onClick = { onAnswerApproval(approval, true) }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) {
                                Text("允许", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }

        // Messages list
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).align(Alignment.CenterHorizontally).widthIn(max = 760.dp).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (state.flatLayout) 16.dp else 12.dp),
        ) {
            if (state.hasMoreMessages) {
                item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        if (state.isLoadingEarlier) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            TextButton(onClick = onLoadEarlier) {
                                Text(if (state.earlierLoadFailed) "重试加载更早消息" else "加载更早消息")
                            }
                        }
                    }
                }
            }

            if (state.isLoadingMessages && state.messages.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(top = 48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            } else if (state.messages.isEmpty() && state.chatLoadError == null) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(top = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (activeBot != null) {
                            BotAvatarView(activeBot, activeBot.avatarRef?.let { state.avatars[it] }, size = 68.dp, showMainStar = true)
                        }
                        Text(conversation.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(conversation.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                items(state.messages, key = { it.id }) { msg ->
                    MessageRow(
                        message = msg,
                        defaultColor = conversation.colorName,
                        flatLayout = state.flatLayout,
                        activeBot = activeBot,
                        state = state,
                    )
                }

                if (state.isStreaming && state.streamingText.isNotEmpty()) {
                    item(key = "streaming-live") {
                        MessageRow(
                            message = ChatMessageItem(
                                id = "streaming-live",
                                kind = "bot",
                                senderName = conversation.title,
                                senderColor = conversation.colorName,
                                text = state.streamingText + " ▍",
                            ),
                            defaultColor = conversation.colorName,
                            flatLayout = state.flatLayout,
                            activeBot = activeBot,
                            state = state,
                        )
                    }
                }
            }
        }

        HorizontalDivider()

        // Pending attachments preview strip (sent together with text)
        if (pendingAttachments.isNotEmpty() || isPreparingAttachment) {
            LazyRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(pendingAttachments, key = { it.id }) { att ->
                    Box(modifier = Modifier.padding(top = 4.dp, end = 4.dp)) {
                        if (att.thumbnail != null) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Image(
                                    bitmap = att.thumbnail.asImageBitmap(),
                                    contentDescription = att.name,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                if (att.kind == PendingAttachmentKind.VIDEO) {
                                    Icon(
                                        Icons.Filled.PlayCircleFilled,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .height(60.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = if (att.kind == PendingAttachmentKind.VIDEO) Icons.Filled.Videocam else Icons.Filled.Description,
                                    contentDescription = null,
                                    tint = DSColors.Accent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.widthIn(max = 120.dp)) {
                                    Text(att.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        AttachmentHelper.formatByteCount(att.bytes.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(20.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.65f))
                                .clickable { pendingAttachments = pendingAttachments.filterNot { it.id == att.id } },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "移除", tint = Color.White, modifier = Modifier.size(13.dp))
                        }
                    }
                }
                if (isPreparingAttachment) {
                    item(key = "att-loading") {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Text("处理中...", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }

        // Floating Composer
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                IconButton(
                    onClick = { showAttachMenu = true },
                    enabled = !state.isSending && !isPreparingAttachment,
                    modifier = Modifier.size(44.dp),
                ) {
                    Icon(
                        Icons.Filled.AddCircle,
                        contentDescription = "添加附件",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp),
                    )
                }
                DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("照片 / 视频") },
                        leadingIcon = { Icon(Icons.Filled.Image, contentDescription = null) },
                        onClick = {
                            showAttachMenu = false
                            mediaPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("选择文件") },
                        leadingIcon = { Icon(Icons.Filled.Description, contentDescription = null) },
                        onClick = {
                            showAttachMenu = false
                            filePicker.launch(arrayOf("*/*"))
                        },
                    )
                }
            }

            OutlinedTextField(
                value = draft,
                onValueChange = { draft = it },
                placeholder = { Text("给 ${conversation.title} 发消息...") },
                maxLines = 5,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.weight(1f),
            )
            if (isWorking) {
                IconButton(
                    onClick = onStop,
                    modifier = Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = "停止", tint = Color.White)
                }
            } else {
                val canSend = (draft.isNotBlank() || pendingAttachments.isNotEmpty()) && !state.isSending && !isPreparingAttachment
                IconButton(
                    onClick = {
                        val txt = draft
                        val atts = pendingAttachments
                        draft = ""
                        pendingAttachments = emptyList()
                        onSend(txt, atts) {
                            if (draft.isEmpty() && pendingAttachments.isEmpty()) {
                                draft = txt
                                pendingAttachments = atts
                            }
                        }
                    },
                    enabled = canSend,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (canSend) DSColors.Accent else MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    if (state.isSending) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                    } else {
                        Icon(
                            Icons.Filled.ArrowUpward,
                            contentDescription = "发送",
                            tint = if (canSend) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    if (showBotDetail && activeBot != null) {
        BotDetailSheet(
            bot = activeBot,
            avatarBitmap = activeBot.avatarRef?.let { state.avatars[it] },
            detail = state.botDetails[activeBot.id],
            onLoadDetail = { onLoadBotDetail(activeBot.id) },
            onDismiss = { showBotDetail = false },
        )
    }
}

@Composable
private fun MessageRow(
    message: ChatMessageItem,
    defaultColor: String,
    flatLayout: Boolean,
    activeBot: BotItem?,
    state: UiState,
) {
    var showThinking by remember { mutableStateOf(false) }
    var showSteps by remember { mutableStateOf(false) }
    var expandEvent by remember { mutableStateOf(false) }

    if (message.isEvent) {
        val isLong = message.text.length > 44 || message.text.contains("\n")
        if (isLong) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                    .clickable { expandEvent = !expandEvent }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Filled.Schedule, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = message.text.lineSequence().firstOrNull().orEmpty(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = if (expandEvent) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (expandEvent) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Text(
                        message.text,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                    )
                }
            }
        }
        return
    }

    if (message.kind == "user") {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.widthIn(max = 300.dp),
            ) {
                if (message.attachments.isNotEmpty()) {
                    message.attachments.forEach { att ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(DSColors.Accent.copy(alpha = 0.85f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = when (att.kind) {
                                    "image" -> Icons.Filled.Image
                                    "video" -> Icons.Filled.Videocam
                                    else -> Icons.Filled.Description
                                },
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = att.name,
                                color = Color.White,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (att.bytes != null && att.bytes > 0) {
                                Text(
                                    text = AttachmentHelper.formatByteCount(att.bytes),
                                    color = Color.White.copy(alpha = 0.8f),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
                if (message.text.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(DSColors.Accent)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(message.text, color = Color.White, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        return
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start, verticalAlignment = Alignment.Top) {
        if (flatLayout && activeBot != null) {
            BotAvatarView(activeBot, activeBot.avatarRef?.let { state.avatars[it] }, size = 28.dp, animate = false)
            Spacer(Modifier.width(8.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (!message.senderName.isNullOrEmpty()) {
                Text(
                    message.senderName,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = DSColors.ink(message.senderColor ?: defaultColor),
                )
            }

            if (!message.thinking.isNullOrEmpty()) {
                val label = if ((message.thinkingMs ?: 0) > 0) String.format("思考过程 (%.1fs)", message.thinkingMs!! / 1000.0) else "思考过程"
                Row(
                    modifier = Modifier.clickable { showThinking = !showThinking },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.Psychology, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Icon(if (showThinking) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (showThinking) {
                    Text(
                        message.thinking,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                            .padding(10.dp),
                    )
                }
            }

            if (message.steps.isNotEmpty()) {
                Row(
                    modifier = Modifier.clickable { showSteps = !showSteps },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(13.dp), tint = DSColors.Accent)
                    Text("调用了 ${message.steps.size} 个工具步骤", style = MaterialTheme.typography.labelSmall, color = DSColors.Accent)
                    Icon(if (showSteps) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, contentDescription = null, modifier = Modifier.size(14.dp), tint = DSColors.Accent)
                }
                if (showSteps) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (step in message.steps) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = if (step.status == "error") Icons.Filled.Error else Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = if (step.status == "error") MaterialTheme.colorScheme.error else DSColors.Green,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(step.name, fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                if (step.summary.isNotEmpty()) {
                                    Text(step.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }

            if (flatLayout) {
                MarkdownMessageView(message.text)
            } else {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    MarkdownMessageView(message.text)
                }
            }
        }
    }
}
