package com.dsmobile.app.store

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dsmobile.app.DSMobileApplication
import com.dsmobile.app.crypto.LocalDeviceIdentity
import com.dsmobile.app.crypto.PairedHostConfig
import com.dsmobile.app.crypto.SecureKeyStore
import com.dsmobile.app.model.ActiveConversation
import com.dsmobile.app.model.AgentItem
import com.dsmobile.app.model.ApprovalItem
import com.dsmobile.app.model.BotItem
import com.dsmobile.app.model.BotRuntimeDetail
import com.dsmobile.app.model.ChatMessageItem
import com.dsmobile.app.model.ConversationKind
import com.dsmobile.app.model.MessageAttachmentSummary
import com.dsmobile.app.model.PendingAttachment
import com.dsmobile.app.model.PendingAttachmentKind
import com.dsmobile.app.model.RoomItem
import com.dsmobile.app.model.ToolStepItem
import com.dsmobile.app.network.ConnectionState
import com.dsmobile.app.network.PairingOffer
import com.dsmobile.app.network.RelayClient
import com.dsmobile.app.ui.DSCharacterPack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID
import kotlin.math.min
import kotlin.math.pow

data class UiState(
    val identity: LocalDeviceIdentity,
    val pairedHost: PairedHostConfig? = null,
    val connectionState: ConnectionState = ConnectionState.Disconnected,
    val bots: List<BotItem> = emptyList(),
    val rooms: List<RoomItem> = emptyList(),
    val agents: List<AgentItem> = emptyList(),
    val approvals: List<ApprovalItem> = emptyList(),
    val avatars: Map<String, Bitmap> = emptyMap(),
    val activeConversation: ActiveConversation? = null,
    val messages: List<ChatMessageItem> = emptyList(),
    val streamingText: String = "",
    val isStreaming: Boolean = false,
    val isLoadingMessages: Boolean = false,
    val isLoadingEarlier: Boolean = false,
    val hasMoreMessages: Boolean = false,
    val isSending: Boolean = false,
    val isSyncing: Boolean = false,
    val activeTransportLabel: String = "公网隧道",
    val bannerError: String? = null,
    val botDetails: Map<String, BotRuntimeDetail> = emptyMap(),
    val lastReadAt: Map<String, Double> = emptyMap(),
    val flatLayout: Boolean = false,
) {
    val isConnected: Boolean get() = connectionState is ConnectionState.Connected
    val hostDisplayName: String
        get() = (connectionState as? ConnectionState.Connected)?.hostName ?: pairedHost?.hostName ?: "未配对"

    fun hasUnread(id: String, lastAt: Double?): Boolean {
        if (lastAt == null || lastAt <= 0.0) return false
        if (activeConversation?.id == id) return false
        return lastAt > (lastReadAt[id] ?: 0.0)
    }

    val totalUnreadCount: Int
        get() = bots.count { hasUnread(it.id, it.lastAt) } + rooms.count { hasUnread(it.id, it.lastAt) }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as DSMobileApplication
    private val keyStore = SecureKeyStore(application)
    private val cache = LocalCacheStore(application)
    private val readPrefs = application.getSharedPreferences("dsmobile_read_state", Context.MODE_PRIVATE)

    private val _state: MutableStateFlow<UiState>
    val state: StateFlow<UiState>

    @Volatile private var client: RelayClient? = null
    val hasRelayClient: Boolean get() = client != null
    private var startedActivities = 0
    private var resumedActivities = 0
    private var messageServiceRunning = false
    private var refreshJob: Job? = null
    private var reconnectJob: Job? = null
    private var livePollJob: Job? = null
    private var reconnectAttempts = 0
    private var lastRevision: Int? = null
    private var lastLiveKey: String? = null
    private var activeCursor: JsonElement? = null
    private val fetchingAvatars = mutableSetOf<String>()

    init {
        DSCharacterPack.ensureLoaded(application)
        val identity = keyStore.loadOrCreateIdentity()
        val host = keyStore.loadPairedHost()
        val readMap = readPrefs.all.mapNotNull { (k, v) ->
            (v as? Long)?.let { k to Double.fromBits(it) }
        }.toMap()

        var initBots = emptyList<BotItem>()
        var initRooms = emptyList<RoomItem>()
        var initAgents = emptyList<AgentItem>()
        val initAvatars = mutableMapOf<String, Bitmap>()

        if (host != null) {
            cache.loadTeam(host.hostDeviceId)?.let { snap ->
                initBots = snap.bots
                initRooms = snap.rooms
                initAgents = snap.agents
                lastRevision = snap.revision
                lastLiveKey = snap.liveKey
                for (b in snap.bots) {
                    val ref = b.avatarRef ?: continue
                    cache.loadAvatar(ref)?.let { initAvatars[ref] = it }
                }
            }
        }

        _state = MutableStateFlow(
            UiState(
                identity = identity,
                pairedHost = host,
                bots = initBots,
                rooms = initRooms,
                agents = initAgents,
                avatars = initAvatars,
                lastReadAt = readMap,
            ),
        )
        state = _state.asStateFlow()

        if (host != null) {
            BackgroundSyncWorker.schedule(application)
        }
    }

    fun pair(rawURI: String, customServerOverride: String? = null) {
        val offer = PairingOffer.parse(rawURI)
        val serverRaw = customServerOverride?.trim().takeIf { !it.isNullOrEmpty() } ?: offer.serverURL
        val config = PairedHostConfig(
            serverURL = normalizeServerURL(serverRaw),
            hostDeviceId = offer.hostDeviceId,
            hostPublicKey = offer.hostPublicKey,
            hostName = offer.hostName,
            pendingPairingCode = offer.pairingCode,
        )
        keyStore.savePairedHost(config)
        lastRevision = null
        lastLiveKey = null
        _state.update { it.copy(pairedHost = config, bannerError = null) }
        startClient(config)
        BackgroundSyncWorker.schedule(getApplication())
    }

    fun updateServerURL(newURL: String) {
        val current = _state.value.pairedHost ?: return
        val updated = current.copy(serverURL = normalizeServerURL(newURL))
        keyStore.savePairedHost(updated)
        _state.update { it.copy(pairedHost = updated) }
        startClient(updated)
    }

    fun updateLanServerURL(newURL: String) {
        val current = _state.value.pairedHost ?: return
        val trimmed = newURL.trim()
        val normalized = if (trimmed.isEmpty()) {
            null
        } else {
            val withScheme = if (trimmed.startsWith("ws://") || trimmed.startsWith("wss://")) trimmed else "ws://$trimmed"
            normalizeServerURL(withScheme)
        }
        val updated = current.copy(lanServerURL = normalized)
        keyStore.savePairedHost(updated)
        _state.update { it.copy(pairedHost = updated) }
        startClient(updated)
    }

    fun reconnect() {
        reconnectJob?.cancel()
        reconnectAttempts = 0
        _state.update { it.copy(bannerError = null) }
        val host = _state.value.pairedHost ?: return
        startClient(host)
    }

    fun onActivityStarted() {
        startedActivities++
        ensureRelayClient()
        reconcileLivePolling()
    }

    fun onActivityStopped() {
        startedActivities--
        reconcileLivePolling()
        disconnectIfIdle()
    }

    fun onMessageServiceStarted() {
        messageServiceRunning = true
        ensureRelayClient()
    }

    fun onMessageServiceStopped() {
        messageServiceRunning = false
        disconnectIfIdle()
    }

    private fun ensureRelayClient() {
        val host = _state.value.pairedHost ?: return
        if (client == null) startClient(host)
    }

    private fun disconnectIfIdle() {
        if (startedActivities > 0 || messageServiceRunning) return
        disconnectRelay()
        _state.update { it.copy(connectionState = ConnectionState.Disconnected, isSyncing = false) }
    }

    private fun disconnectRelay() {
        reconnectJob?.cancel()
        refreshJob?.cancel()
        val previous = client
        client = null
        previous?.disconnect()
    }

    fun onActivityPaused() {
        resumedActivities--
    }

    fun onActivityResumed() {
        resumedActivities++
        val s = _state.value
        if (s.pairedHost == null) return
        when (s.connectionState) {
            ConnectionState.Disconnected, is ConnectionState.Failed -> reconnect()
            ConnectionState.Connecting, ConnectionState.Handshaking -> Unit
            is ConnectionState.Connected -> viewModelScope.launch {
                _state.update { it.copy(isSyncing = true) }
                val activeClient = client
                try {
                    val ok = withTimeoutOrNull(6000L) {
                        if (!refreshState(forceFull = true)) return@withTimeoutOrNull false
                        _state.value.activeConversation?.let { loadMessages(it, silent = true) }
                        true
                    } == true
                    if (!ok && client === activeClient) reconnect()
                } finally {
                    _state.update { it.copy(isSyncing = false) }
                }
            }
        }
    }

    fun toggleFlatLayout() {
        _state.update { it.copy(flatLayout = !it.flatLayout) }
    }

    fun clearCache() {
        cache.clearAll()
        lastRevision = null
        lastLiveKey = null
        _state.update { it.copy(avatars = emptyMap()) }
        viewModelScope.launch { refreshState(forceFull = true) }
    }

    fun unpair() {
        keyStore.clearPairedHost()
        disconnectRelay()
        MessageConnectionService.stop(app)
        BackgroundSyncWorker.cancel(app)
        closeConversation()
        cache.clearAll()
        lastRevision = null
        lastLiveKey = null
        _state.update {
            it.copy(
                pairedHost = null,
                connectionState = ConnectionState.Disconnected,
                bots = emptyList(),
                rooms = emptyList(),
                agents = emptyList(),
                approvals = emptyList(),
                messages = emptyList(),
                avatars = emptyMap(),
                activeConversation = null,
                bannerError = null,
            )
        }
    }

    private fun normalizeServerURL(raw: String): String {
        var s = raw.trim().trimEnd('/')
        if (s.startsWith("ws://") || s.startsWith("wss://")) {
            val pathStart = s.indexOf('/', startIndex = s.indexOf("://") + 3)
            if (pathStart == -1) s += "/v1/link"
        }
        return s
    }

    private fun lanCandidateURL(host: PairedHostConfig): String? {
        val explicit = host.lanServerURL?.trim()
        if (!explicit.isNullOrEmpty()) return normalizeServerURL(explicit)
        val name = host.hostName.trim()
        if (name.endsWith(".local") && !name.contains(" ")) return "ws://$name:8787/v1/link"
        return null
    }

    private suspend fun resolveFastestURL(host: PairedHostConfig): Pair<String, Boolean> {
        if (host.serverURL.startsWith("ws://127.0.0.1") || host.serverURL.startsWith("ws://localhost")) {
            return host.serverURL to true
        }
        val lanWS = lanCandidateURL(host) ?: return host.serverURL to false
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            try {
                val uri = java.net.URI(lanWS)
                val port = if (uri.port > 0) uri.port else 8787
                val probeClient = okhttp3.OkHttpClient.Builder()
                    .connectTimeout(450, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .readTimeout(450, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .callTimeout(500, java.util.concurrent.TimeUnit.MILLISECONDS)
                    .build()
                val req = okhttp3.Request.Builder().url("http://${uri.host}:$port/healthz").build()
                probeClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) return@withContext lanWS to true
                }
            } catch (_: Exception) {
            }
            host.serverURL to false
        }
    }

    private fun startClient(host: PairedHostConfig) {
        reconnectJob?.cancel()
        val prev = client
        var created: RelayClient? = null
        val newClient = RelayClient(
            identity = _state.value.identity,
            host = host,
            onStateChange = { newState ->
                viewModelScope.launch {
                    if (client !== created) return@launch
                    handleConnectionState(newState)
                }
            },
            onEvent = { name, data ->
                viewModelScope.launch {
                    if (client !== created) return@launch
                    handleFeedEvent(name, data)
                }
            },
            onPairingCompleted = { resolvedName ->
                viewModelScope.launch {
                    if (client !== created) return@launch
                    val cfg = _state.value.pairedHost?.copy(hostName = resolvedName, pendingPairingCode = null) ?: return@launch
                    keyStore.savePairedHost(cfg)
                    _state.update { it.copy(pairedHost = cfg) }
                }
            },
        )
        created = newClient
        client = newClient
        _state.update { it.copy(connectionState = ConnectionState.Connecting) }
        prev?.disconnect()
        viewModelScope.launch {
            val (chosenURL, isLAN) = resolveFastestURL(host)
            app.relayAccess.withLock {
                if (client !== newClient) return@withLock
                _state.update { it.copy(activeTransportLabel = if (isLAN) "局域网直连 (LAN)" else "公网隧道 (Cloudflare)") }
                newClient.connect(chosenURL)
            }
        }
    }

    private fun handleConnectionState(cs: ConnectionState) {
        _state.update { it.copy(connectionState = cs) }
        when (cs) {
            is ConnectionState.Connected -> {
                reconnectJob?.cancel()
                reconnectAttempts = 0
                _state.update { it.copy(bannerError = null) }
                viewModelScope.launch {
                    refreshState(forceFull = true)
                    if (startedActivities > 0) {
                        _state.value.activeConversation?.let { loadMessages(it, silent = true) }
                    }
                }
            }
            is ConnectionState.Failed -> {
                _state.update { it.copy(bannerError = if (reconnectAttempts >= 3) cs.message else null) }
                scheduleAutoReconnect()
            }
            is ConnectionState.Disconnected -> {
                if (_state.value.pairedHost != null) scheduleAutoReconnect()
            }
            is ConnectionState.Connecting, is ConnectionState.Handshaking -> {
                _state.update { it.copy(bannerError = null) }
            }
        }
    }

    private fun scheduleAutoReconnect() {
        val host = _state.value.pairedHost ?: return
        reconnectJob?.cancel()
        val attempt = reconnectAttempts
        reconnectAttempts = min(reconnectAttempts + 1, 6)
        val delayMs = if (attempt == 0) 300L else (min(2.0.pow((attempt - 1).toDouble()), 15.0) * 1000.0).toLong()
        reconnectJob = viewModelScope.launch {
            delay(delayMs)
            if (_state.value.pairedHost != null && !_state.value.isConnected) {
                startClient(host)
            }
        }
    }

    private fun handleFeedEvent(name: String, data: JsonElement) {
        val obj = data as? JsonObject
        when (name) {
            "stream" -> {
                val conv = _state.value.activeConversation ?: return
                val botId = obj?.get("botId")?.jsonPrimitive?.content
                val sessionId = obj?.get("sessionId")?.jsonPrimitive?.content
                if (botId != conv.id && sessionId != conv.sessionId) return
                val phase = obj?.get("phase")?.jsonPrimitive?.content
                if (phase == "start") {
                    _state.update { it.copy(streamingText = "", isStreaming = true) }
                } else if (phase == "end") {
                    _state.update { it.copy(streamingText = "", isStreaming = false) }
                    scheduleRefresh(includeActiveChat = true)
                } else {
                    val delta = obj?.get("text")?.jsonPrimitive?.content.orEmpty()
                    if (delta.isNotEmpty()) {
                        _state.update { it.copy(isStreaming = true, streamingText = it.streamingText + delta) }
                    }
                }
            }
            "message" -> {
                val conv = _state.value.activeConversation
                val botId = obj?.get("botId")?.jsonPrimitive?.content
                val sessionId = obj?.get("sessionId")?.jsonPrimitive?.content
                if (conv != null && (botId == conv.id || sessionId == conv.sessionId)) {
                    val itemObj = obj?.get("item") as? JsonObject
                    val parsed = itemObj?.let { parseSingleMessage(it, _state.value.messages.size) }
                    if (parsed != null) {
                        _state.update { st ->
                            val list = st.messages.toMutableList()
                            val idx = list.indexOfFirst { it.id == parsed.id }
                            if (idx >= 0) {
                                list[idx] = parsed
                            } else if (parsed.kind == "user") {
                                val localIdx = list.indexOfLast { it.id.startsWith("local-") && it.text == parsed.text }
                                if (localIdx >= 0) list[localIdx] = parsed else list.add(parsed)
                            } else {
                                list.add(parsed)
                            }
                            st.copy(messages = list, isStreaming = false, streamingText = "")
                        }
                        _state.value.pairedHost?.hostDeviceId?.let { hostId ->
                            cache.saveMessages(_state.value.messages, hostId, conv.id)
                        }
                    } else {
                        _state.update { it.copy(isStreaming = false, streamingText = "") }
                        scheduleRefresh(includeActiveChat = true)
                    }
                    return
                }
                scheduleRefresh(includeActiveChat = false)
            }
            "room" -> {
                val conv = _state.value.activeConversation
                val roomId = obj?.get("roomId")?.jsonPrimitive?.content
                val isCurrentRoom = conv != null && conv.kind == ConversationKind.ROOM && (roomId == null || roomId == conv.id)
                scheduleRefresh(includeActiveChat = isCurrentRoom)
            }
            "revision", "live", "state" -> scheduleRefresh(includeActiveChat = _state.value.activeConversation != null)
            "notice" -> {
                val sender = obj?.get("name")?.jsonPrimitive?.content ?: "DS Bot"
                val text = obj?.get("text")?.jsonPrimitive?.content ?: "收到新消息"
                val targetId = obj?.get("botId")?.jsonPrimitive?.content ?: obj?.get("roomId")?.jsonPrimitive?.content
                if (resumedActivities == 0 || targetId == null || targetId != _state.value.activeConversation?.id) {
                    NotificationHelper.notify(getApplication(), sender.hashCode(), sender, text)
                }
                scheduleRefresh(includeActiveChat = targetId != null && targetId == _state.value.activeConversation?.id)
            }
        }
    }

    private fun scheduleRefresh(includeActiveChat: Boolean, forceFullState: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            delay(200)
            refreshState(forceFull = forceFullState)
            if (includeActiveChat) {
                _state.value.activeConversation?.let { loadMessages(it, silent = true) }
            }
        }
    }

    fun refreshStateAsync(forceFull: Boolean = false) {
        viewModelScope.launch { refreshState(forceFull) }
    }

    suspend fun refreshState(forceFull: Boolean = false): Boolean {
        val activeClient = client ?: return false
        if (!_state.value.isConnected) return false
        val payload = buildJsonObject {
            put("avatars", JsonPrimitive("ref"))
            if (!forceFull) {
                lastRevision?.let { put("since", JsonPrimitive(it)) }
                lastLiveKey?.let { put("live", JsonPrimitive(it)) }
            }
        }
        try {
            val res = activeClient.callBot("state", payload).jsonObject
            if (client !== activeClient || res["ok"]?.jsonPrimitive?.booleanOrNull != true) return false
            val value = res["value"] as? JsonObject ?: return false
            parseState(value)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (client === activeClient) _state.update { it.copy(bannerError = e.message) }
            return false
        }
    }

    fun openConversation(conv: ActiveConversation) {
        activeCursor = null
        val hostId = _state.value.pairedHost?.hostDeviceId
        val cached = if (hostId != null) cache.loadMessages(hostId, conv.id) else emptyList()
        val lastAt = _state.value.bots.firstOrNull { it.id == conv.id }?.lastAt
            ?: _state.value.rooms.firstOrNull { it.id == conv.id }?.lastAt
        markRead(conv.id, lastAt)
        _state.update {
            it.copy(
                activeConversation = conv,
                messages = cached,
                streamingText = "",
                isStreaming = false,
                hasMoreMessages = false,
                isLoadingMessages = cached.isEmpty(),
            )
        }
        viewModelScope.launch { loadMessages(conv, silent = cached.isNotEmpty()) }
        reconcileLivePolling()
    }

    fun closeConversation() {
        livePollJob?.cancel()
        livePollJob = null
        _state.update { it.copy(activeConversation = null) }
    }

    private fun isConversationWorking(conv: ActiveConversation): Boolean {
        val st = _state.value
        return when (conv.kind) {
            ConversationKind.BOT -> st.bots.firstOrNull { it.id == conv.id }?.isWorking == true
            ConversationKind.ROOM -> st.rooms.firstOrNull { it.id == conv.id }?.isWorking == true
            ConversationKind.AGENT -> st.agents.firstOrNull { it.id == conv.id }?.isWorking == true
        }
    }

    private fun reconcileLivePolling() {
        val conv = _state.value.activeConversation
        if (startedActivities == 0 || conv == null || !_state.value.isConnected || (!isConversationWorking(conv) && !_state.value.isSending)) {
            livePollJob?.cancel()
            livePollJob = null
            return
        }
        if (livePollJob?.isActive == true) return
        livePollJob = viewModelScope.launch {
            while (true) {
                delay(1500L)
                val active = _state.value.activeConversation ?: break
                if (!_state.value.isConnected) break
                if (!_state.value.isStreaming) loadMessages(active, silent = true)
                refreshState(forceFull = false)
                if (!isConversationWorking(active) && !_state.value.isStreaming && !_state.value.isSending) break
            }
            livePollJob = null
        }
    }

    private fun markRead(id: String, lastAt: Double?) {
        val ts = maxOf(lastAt ?: 0.0, System.currentTimeMillis().toDouble())
        readPrefs.edit().putLong(id, ts.toRawBits()).apply()
        _state.update { it.copy(lastReadAt = it.lastReadAt + (id to ts)) }
    }

    suspend fun loadMessages(conv: ActiveConversation, silent: Boolean = false) {
        val activeClient = client ?: return
        if (!_state.value.isConnected) return
        if (!silent) _state.update { it.copy(isLoadingMessages = true) }
        try {
            val res = fetchChatPage(activeClient, conv, null).jsonObject
            if (res["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                val value = res["value"]?.jsonObject ?: return
                if (_state.value.activeConversation?.id == conv.id) {
                    val parsed = parseMessages(value)
                    val nextCursor = value["cursor"]?.takeUnless { it is JsonNull }
                    activeCursor = nextCursor
                    _state.update {
                        it.copy(
                            messages = parsed,
                            hasMoreMessages = nextCursor != null,
                            isLoadingMessages = false,
                        )
                    }
                    _state.value.pairedHost?.hostDeviceId?.let { hostId ->
                        cache.saveMessages(parsed, hostId, conv.id)
                    }
                }
            }
        } catch (e: Exception) {
            if (!silent) _state.update { it.copy(bannerError = e.message, isLoadingMessages = false) }
        } finally {
            if (!silent) _state.update { it.copy(isLoadingMessages = false) }
        }
    }

    fun loadEarlierMessages() {
        val conv = _state.value.activeConversation ?: return
        val cursor = activeCursor ?: return
        val activeClient = client ?: return
        if (_state.value.isLoadingEarlier || !_state.value.isConnected) return

        viewModelScope.launch {
            _state.update { it.copy(isLoadingEarlier = true) }
            try {
                val res = fetchChatPage(activeClient, conv, cursor).jsonObject
                if (res["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                    val value = res["value"]?.jsonObject ?: return@launch
                    if (_state.value.activeConversation?.id == conv.id) {
                        val older = parseMessages(value)
                        val existing = _state.value.messages.map { it.id }.toSet()
                        val uniqueOlder = older.filter { it.id !in existing }
                        val nextCursor = value["cursor"]?.takeUnless { it is JsonNull }
                        activeCursor = nextCursor
                        _state.update {
                            it.copy(
                                messages = uniqueOlder + it.messages,
                                hasMoreMessages = nextCursor != null,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(bannerError = e.message) }
            } finally {
                _state.update { it.copy(isLoadingEarlier = false) }
            }
        }
    }

    private suspend fun fetchChatPage(activeClient: RelayClient, conv: ActiveConversation, cursor: JsonElement?): JsonElement {
        val payload = buildJsonObject {
            if (cursor != null) put("cursor", cursor)
            when (conv.kind) {
                ConversationKind.BOT -> {
                    put("botId", JsonPrimitive(conv.id))
                    put("steps", JsonPrimitive(true))
                }
                ConversationKind.ROOM -> put("roomId", JsonPrimitive(conv.id))
                ConversationKind.AGENT -> {
                    put("agentId", JsonPrimitive(conv.id))
                    put("steps", JsonPrimitive(true))
                }
            }
        }
        val ep = when (conv.kind) {
            ConversationKind.BOT -> "chat"
            ConversationKind.ROOM -> "room-chat"
            ConversationKind.AGENT -> "agent-chat"
        }
        return activeClient.callBot(ep, payload)
    }

    fun sendMessage(
        text: String,
        attachments: List<PendingAttachment> = emptyList(),
        onFailed: (() -> Unit)? = null,
    ) {
        val trimmed = text.trim()
        val conv = _state.value.activeConversation ?: return
        val activeClient = client ?: return
        if ((trimmed.isEmpty() && attachments.isEmpty()) || !_state.value.isConnected) return

        val localId = "local-${UUID.randomUUID()}"
        val localAttachments = attachments.map {
            MessageAttachmentSummary(
                id = it.id,
                kind = it.kind.name.lowercase(),
                name = it.name,
                bytes = it.bytes.size,
            )
        }
        val localMsg = ChatMessageItem(
            id = localId,
            kind = "user",
            text = trimmed,
            attachments = localAttachments,
            timestampMs = System.currentTimeMillis(),
        )
        _state.update { it.copy(isSending = true, messages = it.messages + localMsg) }

        viewModelScope.launch {
            try {
                val stagedImageIds = mutableListOf<String>()
                val stagedFileIds = mutableListOf<String>()

                for (att in attachments) {
                    val b64 = Base64.encodeToString(att.bytes, Base64.NO_WRAP)
                    if (att.kind == PendingAttachmentKind.IMAGE) {
                        val stageRes = activeClient.callBot("stage-image", buildJsonObject {
                            put("mediaType", JsonPrimitive(att.mediaType))
                            put("data", JsonPrimitive(b64))
                            put("name", JsonPrimitive(att.name))
                        }).jsonObject
                        val id = stageRes["value"]?.jsonObject?.get("id")?.jsonPrimitive?.content
                        if (stageRes["ok"]?.jsonPrimitive?.booleanOrNull != true || id.isNullOrEmpty()) {
                            val err = stageRes["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content ?: "图片上传失败"
                            _state.update { st -> st.copy(bannerError = err, messages = st.messages.filterNot { it.id == localId }) }
                            onFailed?.invoke()
                            return@launch
                        }
                        stagedImageIds.add(id)
                    } else {
                        val stageRes = activeClient.callBot("stage-file", buildJsonObject {
                            put("name", JsonPrimitive(att.name))
                            put("data", JsonPrimitive(b64))
                        }).jsonObject
                        val id = stageRes["value"]?.jsonObject?.get("id")?.jsonPrimitive?.content
                        if (stageRes["ok"]?.jsonPrimitive?.booleanOrNull != true || id.isNullOrEmpty()) {
                            val err = stageRes["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content ?: "文件上传失败"
                            _state.update { st -> st.copy(bannerError = err, messages = st.messages.filterNot { it.id == localId }) }
                            onFailed?.invoke()
                            return@launch
                        }
                        stagedFileIds.add(id)
                    }
                }

                val res = activeClient.callBot("send", buildJsonObject {
                    put("sessionId", JsonPrimitive(conv.sessionId))
                    put("text", JsonPrimitive(trimmed))
                    if (stagedImageIds.isNotEmpty()) {
                        put("images", kotlinx.serialization.json.JsonArray(stagedImageIds.map { JsonPrimitive(it) }))
                    }
                    if (stagedFileIds.isNotEmpty()) {
                        put("files", kotlinx.serialization.json.JsonArray(stagedFileIds.map { JsonPrimitive(it) }))
                    }
                }).jsonObject
                if (res["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                    val err = res["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content ?: "发送失败"
                    _state.update { st -> st.copy(bannerError = err, messages = st.messages.filterNot { it.id == localId }) }
                    onFailed?.invoke()
                    return@launch
                }
                refreshState(forceFull = false)
                loadMessages(conv, silent = true)
                reconcileLivePolling()
            } catch (e: Exception) {
                _state.update { st -> st.copy(bannerError = e.message, messages = st.messages.filterNot { it.id == localId }) }
                onFailed?.invoke()
            } finally {
                _state.update { it.copy(isSending = false) }
            }
        }
    }

    fun reportError(message: String) {
        _state.update { it.copy(bannerError = message) }
    }

    fun stopCurrentWork() {
        val conv = _state.value.activeConversation ?: return
        val activeClient = client ?: return
        if (!_state.value.isConnected) return
        viewModelScope.launch {
            runCatching {
                when (conv.kind) {
                    ConversationKind.BOT -> activeClient.callBot("stop-chat", buildJsonObject { put("botId", JsonPrimitive(conv.id)) })
                    ConversationKind.ROOM -> activeClient.callBot("stop-room-work", buildJsonObject { put("roomId", JsonPrimitive(conv.id)) })
                    ConversationKind.AGENT -> activeClient.callBot("stop-agent", buildJsonObject {
                        put("agentId", JsonPrimitive(conv.id))
                        put("sessionId", JsonPrimitive(conv.sessionId))
                    })
                }
                refreshState(forceFull = false)
            }
        }
    }

    fun answerApproval(approval: ApprovalItem, allow: Boolean) {
        val activeClient = client ?: return
        if (!_state.value.isConnected) return
        viewModelScope.launch {
            try {
                activeClient.callBot("approval-answer", buildJsonObject {
                    put("id", JsonPrimitive(approval.id))
                    put("choice", JsonPrimitive(if (allow) "once" else "deny"))
                })
                _state.update { st -> st.copy(approvals = st.approvals.filterNot { it.id == approval.id }) }
                refreshState(forceFull = false)
            } catch (e: Exception) {
                _state.update { it.copy(bannerError = e.message) }
            }
        }
    }

    fun loadBotDetail(botId: String) {
        val activeClient = client ?: return
        if (!_state.value.isConnected) return
        _state.update { st ->
            val prev = st.botDetails[botId] ?: BotRuntimeDetail()
            st.copy(botDetails = st.botDetails + (botId to prev.copy(isLoading = true)))
        }
        viewModelScope.launch {
            val memDeferred = async {
                runCatching { activeClient.callBot("memory-view", buildJsonObject { put("botId", JsonPrimitive(botId)) }).jsonObject }.getOrNull()
            }
            val usageDeferred = async {
                runCatching { activeClient.callBot("usage-summary", buildJsonObject { put("botId", JsonPrimitive(botId)) }).jsonObject }.getOrNull()
            }
            val mv = memDeferred.await()?.get("value")?.jsonObject
            val uv = usageDeferred.await()?.get("value")?.jsonObject

            val memSummary = mv?.get("summary")?.jsonPrimitive?.content
            val memCount = mv?.get("count")?.jsonPrimitive?.intOrNull ?: mv?.get("entries")?.jsonArray?.size ?: 0
            val tokens24h = uv?.get("day")?.jsonObject?.get("total")?.jsonPrimitive?.intOrNull
                ?: uv?.get("tokens24h")?.jsonPrimitive?.intOrNull
                ?: uv?.get("total")?.jsonPrimitive?.intOrNull ?: 0
            val tokensTotal = uv?.get("total")?.jsonObject?.get("tokens")?.jsonPrimitive?.intOrNull
                ?: uv?.get("allTime")?.jsonObject?.get("total")?.jsonPrimitive?.intOrNull ?: tokens24h

            _state.update { st ->
                st.copy(
                    botDetails = st.botDetails + (botId to BotRuntimeDetail(
                        memorySummary = memSummary,
                        memoryCount = memCount,
                        tokens24h = tokens24h,
                        tokensTotal = tokensTotal,
                        isLoading = false,
                    )),
                )
            }
        }
    }

    private fun fetchMissingAvatars(bots: List<BotItem>) {
        val activeClient = client ?: return
        if (!_state.value.isConnected) return
        for (bot in bots) {
            val ref = bot.avatarRef?.takeIf { it.isNotEmpty() } ?: continue
            if (_state.value.avatars.containsKey(ref) || ref in fetchingAvatars) continue
            cache.loadAvatar(ref)?.let { bmp ->
                _state.update { it.copy(avatars = it.avatars + (ref to bmp)) }
                continue
            }
            fetchingAvatars.add(ref)
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    val res = activeClient.callBot("avatar", buildJsonObject {
                        put("botId", JsonPrimitive(bot.id))
                        put("ref", JsonPrimitive(ref))
                    }).jsonObject
                    if (res["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                        val value = res["value"]?.jsonObject
                        val dataStr = value?.get("data")?.jsonPrimitive?.content ?: value?.get("image")?.jsonPrimitive?.content
                        if (dataStr != null) {
                            val rawB64 = dataStr.substringAfterLast(",")
                            val bytes = Base64.decode(rawB64, Base64.DEFAULT)
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) {
                                cache.saveAvatar(bytes, ref)
                                _state.update { it.copy(avatars = it.avatars + (ref to bmp)) }
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    fetchingAvatars.remove(ref)
                }
            }
        }
    }

    private fun extractWorkingIds(value: JsonObject): Set<String> {
        val ids = mutableSetOf<String>()
        val legacyArr = value["work"]?.jsonObject?.get("running")?.jsonArray ?: value["running"]?.jsonArray ?: emptyList()
        for (elem in legacyArr) {
            (elem as? JsonPrimitive)?.content?.let { ids.add(it) }
            (elem as? JsonObject)?.get("sessionId")?.jsonPrimitive?.content?.let { ids.add(it) }
            (elem as? JsonObject)?.get("botId")?.jsonPrimitive?.content?.let { ids.add(it) }
        }
        val work = value["work"] as? JsonObject
        if (work != null) {
            for (dictKey in listOf("bots", "agents", "rooms", "turns")) {
                val mapObj = work[dictKey] as? JsonObject ?: continue
                for ((k, v) in mapObj) {
                    if (v is JsonNull) continue
                    if (v is JsonPrimitive && v.booleanOrNull == false) continue
                    if (v is kotlinx.serialization.json.JsonArray && v.isEmpty()) continue
                    if (v is JsonObject && v.isEmpty()) continue
                    ids.add(k)
                    (v as? JsonObject)?.get("sessionId")?.jsonPrimitive?.content?.let { ids.add(it) }
                    (v as? JsonObject)?.get("botId")?.jsonPrimitive?.content?.let { ids.add(it) }
                }
            }
            work["activeRooms"]?.jsonArray?.forEach { (it as? JsonPrimitive)?.content?.let { ids.add(it) } }
        }
        return ids
    }

    private fun parseState(value: JsonObject) {
        value["revision"]?.jsonPrimitive?.intOrNull?.let { lastRevision = it }
        value["liveKey"]?.jsonPrimitive?.content?.let { lastLiveKey = it }

        val running = extractWorkingIds(value)

        if (value.containsKey("work") || value.containsKey("approvals")) {
            val arr = value["work"]?.jsonObject?.get("approvals")?.jsonArray ?: value["approvals"]?.jsonArray ?: emptyList()
            val approvals = arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
                val tool = obj["tool"]?.jsonPrimitive?.content ?: obj["toolName"]?.jsonPrimitive?.content ?: obj["kind"]?.jsonPrimitive?.content
                ApprovalItem(
                    id = id,
                    botId = obj["botId"]?.jsonPrimitive?.content,
                    sessionId = obj["sessionId"]?.jsonPrimitive?.content,
                    title = obj["title"]?.jsonPrimitive?.content ?: tool ?: "需要审批",
                    detail = obj["summary"]?.jsonPrimitive?.content ?: obj["command"]?.jsonPrimitive?.content ?: obj["description"]?.jsonPrimitive?.content ?: obj["text"]?.jsonPrimitive?.content ?: "",
                    toolName = tool,
                )
            }
            _state.update { it.copy(approvals = approvals) }
        }

        if (value["unchanged"]?.jsonPrimitive?.booleanOrNull == true) {
            _state.update { st ->
                st.copy(
                    bots = st.bots.map { it.copy(isWorking = it.id in running || it.sessionId in running) },
                    rooms = st.rooms.map { it.copy(isWorking = it.id in running || it.sessionId in running) },
                    agents = st.agents.map { it.copy(isWorking = it.id in running || it.sessionId in running) },
                )
            }
            return
        }

        val mainIds = value["mainBotIds"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content }?.toSet() ?: emptySet()

        val bots = value["bots"]?.jsonArray?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val name = obj["name"]?.jsonPrimitive?.content ?: id
            val model = obj["model"]?.jsonPrimitive?.content ?: obj["appliedModel"]?.jsonPrimitive?.content
            val sessionId = obj["sessionId"]?.jsonPrimitive?.content ?: obj["chat"]?.jsonPrimitive?.content ?: id
            val isMain = id in mainIds || (obj["main"]?.jsonPrimitive?.booleanOrNull == true) || (obj["isMain"]?.jsonPrimitive?.booleanOrNull == true)
            BotItem(
                id = id,
                name = name,
                role = obj["role"]?.jsonPrimitive?.content ?: model ?: "DS Bot",
                model = model,
                engine = obj["engine"]?.jsonPrimitive?.content,
                instructions = obj["instructions"]?.jsonPrimitive?.content ?: obj["systemPrompt"]?.jsonPrimitive?.content,
                workspace = obj["workspace"]?.jsonPrimitive?.content ?: obj["cwd"]?.jsonPrimitive?.content,
                avatarRef = obj["avatarRef"]?.jsonPrimitive?.content ?: obj["photoRef"]?.jsonPrimitive?.content ?: obj["avatar"]?.jsonObject?.get("image")?.jsonPrimitive?.content,
                avatarShape = obj["avatar"]?.jsonObject?.get("shape")?.jsonPrimitive?.content ?: obj["shape"]?.jsonPrimitive?.content,
                preview = obj["preview"]?.jsonPrimitive?.content,
                lastAt = obj["lastAt"]?.jsonPrimitive?.doubleOrNull,
                colorHex = obj["color"]?.jsonPrimitive?.content,
                sessionId = sessionId,
                isMain = isMain,
                isPrivate = obj["private"]?.jsonPrimitive?.booleanOrNull == true,
                isWorking = id in running || sessionId in running || (obj["working"]?.jsonPrimitive?.booleanOrNull == true),
            )
        } ?: _state.value.bots

        val rooms = value["rooms"]?.jsonArray?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val sessionId = obj["sessionId"]?.jsonPrimitive?.content ?: id
            RoomItem(
                id = id,
                name = obj["name"]?.jsonPrimitive?.content ?: "群聊",
                preview = obj["preview"]?.jsonPrimitive?.content,
                lastAt = obj["lastAt"]?.jsonPrimitive?.doubleOrNull,
                memberIds = obj["members"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList(),
                sessionId = sessionId,
                isWorking = id in running || sessionId in running || (obj["working"]?.jsonPrimitive?.booleanOrNull == true),
            )
        } ?: _state.value.rooms

        val agents = value["agents"]?.jsonArray?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val sessionId = obj["sessionId"]?.jsonPrimitive?.content ?: id
            AgentItem(
                id = id,
                name = obj["name"]?.jsonPrimitive?.content ?: obj["title"]?.jsonPrimitive?.content ?: "DSH Agent",
                sessionId = sessionId,
                preset = obj["preset"]?.jsonPrimitive?.content ?: obj["agentPreset"]?.jsonPrimitive?.content ?: "dsh",
                isWorking = id in running || sessionId in running,
            )
        } ?: _state.value.agents

        _state.update { it.copy(bots = bots, rooms = rooms, agents = agents) }
        fetchMissingAvatars(bots)

        _state.value.pairedHost?.hostDeviceId?.let { hostId ->
            cache.saveTeam(
                CachedTeamSnapshot(
                    hostDeviceId = hostId,
                    revision = lastRevision,
                    liveKey = lastLiveKey,
                    bots = bots,
                    rooms = rooms,
                    agents = agents,
                ),
            )
        }
    }

    private fun parseMessages(value: JsonObject): List<ChatMessageItem> {
        val rawList = value["items"]?.jsonArray ?: value["messages"]?.jsonArray ?: value["turns"]?.jsonArray ?: value["rows"]?.jsonArray ?: emptyList()
        return rawList.mapIndexedNotNull { idx, elem ->
            (elem as? JsonObject)?.let { parseSingleMessage(it, idx) }
        }
    }

    private fun parseSingleMessage(obj: JsonObject, idx: Int): ChatMessageItem? {
        val seqId = obj["seq"]?.jsonPrimitive?.intOrNull?.let { seq ->
            val blk = obj["block"]?.jsonPrimitive?.intOrNull ?: 0
            "seq-$seq-$blk"
        }
        val id = obj["id"]?.jsonPrimitive?.content ?: seqId ?: "msg-$idx"
        val kind = obj["kind"]?.jsonPrimitive?.content ?: obj["role"]?.jsonPrimitive?.content ?: "bot"
        val text = extractText(obj)
        val attachments = extractAttachments(obj, id)
        if (text.isEmpty() && attachments.isEmpty() && kind != "event") return null
        val steps = obj["steps"]?.jsonArray?.mapIndexedNotNull { sIdx, sElem ->
            val sObj = sElem as? JsonObject ?: return@mapIndexedNotNull null
            ToolStepItem(
                id = "$id-s$sIdx",
                name = sObj["name"]?.jsonPrimitive?.content ?: sObj["tool"]?.jsonPrimitive?.content ?: sObj["kind"]?.jsonPrimitive?.content ?: "tool",
                summary = sObj["summary"]?.jsonPrimitive?.content ?: sObj["input"]?.jsonPrimitive?.content ?: sObj["text"]?.jsonPrimitive?.content ?: "",
                status = sObj["status"]?.jsonPrimitive?.content ?: "ok",
            )
        } ?: emptyList()

        val ts = obj["time"]?.jsonPrimitive?.doubleOrNull ?: obj["timestamp"]?.jsonPrimitive?.doubleOrNull
        return ChatMessageItem(
            id = id,
            kind = kind,
            senderName = obj["name"]?.jsonPrimitive?.content ?: obj["senderName"]?.jsonPrimitive?.content,
            senderColor = obj["color"]?.jsonPrimitive?.content,
            text = text.ifEmpty { obj["event"]?.jsonPrimitive?.content ?: "" },
            thinking = obj["thinking"]?.jsonPrimitive?.content ?: obj["reasoning"]?.jsonPrimitive?.content,
            thinkingMs = obj["thinkingMs"]?.jsonPrimitive?.intOrNull ?: obj["duration"]?.jsonPrimitive?.intOrNull,
            steps = steps,
            attachments = attachments,
            timestampMs = ts?.let { if (it > 1e12) it.toLong() else (it * 1000).toLong() },
            isEvent = kind == "event",
        )
    }

    private fun extractAttachments(obj: JsonObject, messageId: String): List<MessageAttachmentSummary> {
        val out = mutableListOf<MessageAttachmentSummary>()
        obj["images"]?.jsonArray?.forEachIndexed { i, elem ->
            val img = elem as? JsonObject ?: return@forEachIndexed
            val attId = img["attachmentId"]?.jsonPrimitive?.content ?: "$messageId-img-$i"
            val name = img["name"]?.jsonPrimitive?.content ?: "图片 ${i + 1}"
            out.add(MessageAttachmentSummary(attId, "image", name, img["bytes"]?.jsonPrimitive?.intOrNull))
        }
        obj["files"]?.jsonArray?.forEachIndexed { i, elem ->
            val f = elem as? JsonObject ?: return@forEachIndexed
            val attId = f["attachmentId"]?.jsonPrimitive?.content ?: "$messageId-file-$i"
            val name = f["name"]?.jsonPrimitive?.content ?: "文件 ${i + 1}"
            val lower = name.lowercase()
            val isVideo = lower.endsWith(".mp4") || lower.endsWith(".mov") || lower.endsWith(".m4v") || lower.endsWith(".webm")
            out.add(MessageAttachmentSummary(attId, if (isVideo) "video" else "file", name, f["bytes"]?.jsonPrimitive?.intOrNull))
        }
        return out
    }

    private fun extractText(obj: JsonObject): String {
        obj["text"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }?.let { return it }
        (obj["content"] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }?.let { return it }
        (obj["content"] as? kotlinx.serialization.json.JsonArray)?.let { arr ->
            val joined = arr.mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content }.joinToString("\n")
            if (joined.isNotEmpty()) return joined
        }
        obj["reply"]?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }?.let { return it }
        return ""
    }
}
