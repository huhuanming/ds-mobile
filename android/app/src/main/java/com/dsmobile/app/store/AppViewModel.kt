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
import com.dsmobile.app.network.ConnectionState
import com.dsmobile.app.network.PairingOffer
import com.dsmobile.app.network.RelayClient
import com.dsmobile.app.network.arrayOrNull
import com.dsmobile.app.network.objectOrNull
import com.dsmobile.app.network.primitiveOrNull
import com.dsmobile.app.network.requireBotValue
import com.dsmobile.app.network.requireObject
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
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
    val backgroundConnectionActive: Boolean = false,
    val activeTransportLabel: String = "公网隧道",
    val bannerError: String? = null,
    val teamSyncError: String? = null,
    val chatLoadError: String? = null,
    val earlierLoadFailed: Boolean = false,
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
    private val diagnostics = DiagnosticLog.get(application)
    private val keyStore = SecureKeyStore(application)
    private val cache = LocalCacheStore(application)
    private val readPrefs = application.getSharedPreferences("dsmobile_read_state", Context.MODE_PRIVATE)

    private val _state: MutableStateFlow<UiState>
    val state: StateFlow<UiState>

    @Volatile private var client: RelayClient? = null
    val hasRelayClient: Boolean get() = client != null
    private var startedActivities = 0
    private var resumedActivities = 0
    private var resumeSyncJob: Job? = null
    private var noticeSyncJob: Job? = null
    private var refreshJob: Job? = null
    private var reconnectJob: Job? = null
    private var livePollJob: Job? = null
    private var reconnectAttempts = 0
    private var lastRevision: Int? = null
    private var lastLiveKey: String? = null
    private var activeCursor: JsonElement? = null
    private var conversationGeneration = 0
    private val fetchingAvatars = mutableSetOf<String>()

    init {
        diagnostics.record("app.started")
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
        val offer = try {
            PairingOffer.parse(rawURI)
        } catch (failure: Exception) {
            diagnostics.record("pairing.invalid_offer", failure)
            throw failure
        }
        val serverRaw = customServerOverride?.trim().takeIf { !it.isNullOrEmpty() } ?: offer.serverURL
        val config = PairedHostConfig(
            serverURL = normalizeServerURL(serverRaw),
            hostDeviceId = offer.hostDeviceId,
            hostPublicKey = offer.hostPublicKey,
            hostName = offer.hostName,
            pendingPairingCode = offer.pairingCode,
        )
        keyStore.savePairedHost(config)
        diagnostics.record("pairing.started")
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
        if (startedActivities == 0) resumeSyncJob?.cancel()
        reconcileLivePolling()
        disconnectIfIdle()
    }

    fun onMessageServiceStarted() {
        _state.update { it.copy(backgroundConnectionActive = true) }
        ensureRelayClient()
    }

    fun onMessageServiceStopped() {
        _state.update { it.copy(backgroundConnectionActive = false) }
        disconnectIfIdle()
    }

    fun onServiceNetworkAvailable() {
        viewModelScope.launch {
            val current = _state.value
            if (!current.backgroundConnectionActive) return@launch
            when (current.connectionState) {
                ConnectionState.Disconnected, is ConnectionState.Failed -> reconnect()
                else -> Unit
            }
        }
    }

    private fun ensureRelayClient() {
        val host = _state.value.pairedHost ?: return
        if (client == null) startClient(host)
    }

    private fun disconnectIfIdle() {
        if (startedActivities > 0 || _state.value.backgroundConnectionActive) return
        disconnectRelay()
        _state.update { it.copy(connectionState = ConnectionState.Disconnected) }
    }

    private fun disconnectRelay() {
        reconnectJob?.cancel()
        refreshJob?.cancel()
        resumeSyncJob?.cancel()
        noticeSyncJob?.cancel()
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
            is ConnectionState.Connected -> {
                syncMissedNotices()
                if (resumeSyncJob?.isActive == true) return
                resumeSyncJob = viewModelScope.launch {
                    val active = client
                    refreshState()
                    if (client === active) {
                        _state.value.activeConversation?.let { loadMessages(it, silent = true) }
                    }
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
                teamSyncError = null,
                chatLoadError = null,
                earlierLoadFailed = false,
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
        resumeSyncJob?.cancel()
        noticeSyncJob?.cancel()
        val prev = client
        var created: RelayClient? = null
        val newClient = RelayClient(
            identity = _state.value.identity,
            host = host,
            diagnostics = diagnostics,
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
                diagnostics.record(if (isLAN) "connection.lan" else "connection.public_relay")
                newClient.connect(chosenURL)
            }
        }
    }

    private fun handleConnectionState(cs: ConnectionState) {
        _state.update {
            it.copy(
                connectionState = cs,
                isLoadingEarlier = it.isLoadingEarlier && cs is ConnectionState.Connected,
            )
        }
        when (cs) {
            is ConnectionState.Connected -> {
                reconnectJob?.cancel()
                reconnectAttempts = 0
                _state.update { it.copy(bannerError = null) }
                syncMissedNotices()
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
                val botId = obj?.get("botId")?.primitiveOrNull?.contentOrNull
                val sessionId = obj?.get("sessionId")?.primitiveOrNull?.contentOrNull
                if (botId != conv.id && sessionId != conv.sessionId) return
                val phase = obj?.get("phase")?.primitiveOrNull?.contentOrNull
                if (phase == "start") {
                    _state.update { it.copy(streamingText = "", isStreaming = true) }
                } else if (phase == "end") {
                    _state.update { it.copy(streamingText = "", isStreaming = false) }
                    scheduleRefresh(includeActiveChat = true)
                } else {
                    val delta = obj?.get("text")?.primitiveOrNull?.contentOrNull.orEmpty()
                    if (delta.isNotEmpty()) {
                        _state.update { it.copy(isStreaming = true, streamingText = it.streamingText + delta) }
                    }
                }
            }
            "message" -> {
                val conv = _state.value.activeConversation
                val botId = obj?.get("botId")?.primitiveOrNull?.contentOrNull
                val sessionId = obj?.get("sessionId")?.primitiveOrNull?.contentOrNull
                if (conv != null && (botId == conv.id || sessionId == conv.sessionId)) {
                    val itemObj = obj?.get("item") as? JsonObject
                    val parsed = itemObj?.let { ChatMessageParser.parseSingleMessage(it, _state.value.messages.size) }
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
                val roomId = obj?.get("roomId")?.primitiveOrNull?.contentOrNull
                val isCurrentRoom = conv != null && conv.kind == ConversationKind.ROOM && (roomId == null || roomId == conv.id)
                scheduleRefresh(includeActiveChat = isCurrentRoom)
            }
            "revision", "live", "state" -> scheduleRefresh(includeActiveChat = _state.value.activeConversation != null)
            "notice" -> {
                val notice = obj?.let(RelayNotice::parse) ?: return
                _state.value.pairedHost?.hostDeviceId?.let { hostId ->
                    app.relayNotices.handleLive(hostId, notice, ::shouldNotify)
                }
                scheduleRefresh(includeActiveChat = notice.isFor(_state.value.activeConversation))
            }
        }
    }

    private fun syncMissedNotices() {
        val activeClient = client ?: return
        val hostId = _state.value.pairedHost?.hostDeviceId ?: return
        if (noticeSyncJob?.isActive == true) return
        noticeSyncJob = viewModelScope.launch {
            app.relayNotices.sync(activeClient, hostId, { client === activeClient }, ::shouldNotify)
        }
    }

    private fun shouldNotify(notice: RelayNotice): Boolean =
        notice.needsAttention || resumedActivities == 0 || !notice.isFor(_state.value.activeConversation)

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
            val value = activeClient.callBot("state", payload).requireBotValue()
            if (client !== activeClient) return false
            parseState(value)
            if (forceFull) diagnostics.record("state.loaded")
            _state.update { it.copy(teamSyncError = null) }
            return true
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            diagnostics.record("state.load_failed", failure)
            if (client === activeClient) _state.update { it.copy(teamSyncError = "团队列表同步失败，请重试。") }
            return false
        }
    }

    fun openConversation(conv: ActiveConversation) {
        conversationGeneration++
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
                isLoadingEarlier = false,
                chatLoadError = null,
                earlierLoadFailed = false,
            )
        }
        viewModelScope.launch { loadMessages(conv, silent = cached.isNotEmpty()) }
        reconcileLivePolling()
    }

    fun closeConversation() {
        conversationGeneration++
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
        if (!_state.value.isConnected || _state.value.activeConversation != conv) return
        val generation = conversationGeneration
        if (!silent) _state.update { it.copy(isLoadingMessages = true, chatLoadError = null) }
        try {
            val value = fetchChatPage(activeClient, conv, null).requireBotValue()
            val parsed = ChatMessageParser.parseMessages(value)
            if (generation != conversationGeneration || client !== activeClient) return

            val nextCursor = value["cursor"]?.takeUnless { it is JsonNull }
            activeCursor = nextCursor
            _state.update {
                it.copy(
                    messages = parsed,
                    hasMoreMessages = nextCursor != null,
                    isLoadingMessages = false,
                    chatLoadError = null,
                    earlierLoadFailed = false,
                )
            }
            _state.value.pairedHost?.hostDeviceId?.let { hostId ->
                cache.saveMessages(parsed, hostId, conv.id)
            }
            if (!silent) diagnostics.record("chat.page_loaded", metric = parsed.size)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            diagnostics.record("chat.page_failed", failure)
            if (generation == conversationGeneration && client === activeClient &&
                (!silent || _state.value.messages.isEmpty())
            ) {
                _state.update { it.copy(chatLoadError = "消息加载失败，请重试。") }
            }
        } finally {
            if (generation == conversationGeneration && client === activeClient) {
                _state.update { it.copy(isLoadingMessages = false) }
            }
        }
    }

    fun refreshConversation() {
        val conv = _state.value.activeConversation ?: return
        viewModelScope.launch { loadMessages(conv) }
    }

    fun loadEarlierMessages() {
        val conv = _state.value.activeConversation ?: return
        val cursor = activeCursor ?: return
        val activeClient = client ?: return
        if (_state.value.isLoadingEarlier || !_state.value.isConnected) return
        val generation = conversationGeneration

        viewModelScope.launch {
            _state.update { it.copy(isLoadingEarlier = true, earlierLoadFailed = false) }
            try {
                val value = fetchChatPage(activeClient, conv, cursor).requireBotValue()
                val older = ChatMessageParser.parseMessages(value)
                if (generation != conversationGeneration || client !== activeClient || activeCursor != cursor) return@launch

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
                diagnostics.record("chat.earlier_page_loaded", metric = uniqueOlder.size)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                diagnostics.record("chat.earlier_page_failed", failure)
                if (generation == conversationGeneration && client === activeClient && activeCursor == cursor) {
                    _state.update { it.copy(earlierLoadFailed = true) }
                }
            } finally {
                if (generation == conversationGeneration && client === activeClient) {
                    _state.update { it.copy(isLoadingEarlier = false) }
                }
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
                        }).requireObject()
                        val id = stageRes["value"]?.objectOrNull?.get("id")?.primitiveOrNull?.contentOrNull
                        if (stageRes["ok"]?.primitiveOrNull?.booleanOrNull != true || id.isNullOrEmpty()) {
                            val err = stageRes["error"]?.objectOrNull?.get("message")?.primitiveOrNull?.contentOrNull ?: "图片上传失败"
                            _state.update { st -> st.copy(bannerError = err, messages = st.messages.filterNot { it.id == localId }) }
                            onFailed?.invoke()
                            return@launch
                        }
                        stagedImageIds.add(id)
                    } else {
                        val stageRes = activeClient.callBot("stage-file", buildJsonObject {
                            put("name", JsonPrimitive(att.name))
                            put("data", JsonPrimitive(b64))
                        }).requireObject()
                        val id = stageRes["value"]?.objectOrNull?.get("id")?.primitiveOrNull?.contentOrNull
                        if (stageRes["ok"]?.primitiveOrNull?.booleanOrNull != true || id.isNullOrEmpty()) {
                            val err = stageRes["error"]?.objectOrNull?.get("message")?.primitiveOrNull?.contentOrNull ?: "文件上传失败"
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
                }).requireObject()
                if (res["ok"]?.primitiveOrNull?.booleanOrNull != true) {
                    val err = res["error"]?.objectOrNull?.get("message")?.primitiveOrNull?.contentOrNull ?: "发送失败"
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
                runCatching { activeClient.callBot("memory-view", buildJsonObject { put("botId", JsonPrimitive(botId)) }).requireObject() }.getOrNull()
            }
            val usageDeferred = async {
                runCatching { activeClient.callBot("usage-summary", buildJsonObject { put("botId", JsonPrimitive(botId)) }).requireObject() }.getOrNull()
            }
            val mv = memDeferred.await()?.get("value")?.objectOrNull
            val uv = usageDeferred.await()?.get("value")?.objectOrNull

            val memSummary = mv?.get("summary")?.primitiveOrNull?.contentOrNull
            val memCount = mv?.get("count")?.primitiveOrNull?.intOrNull ?: mv?.get("entries")?.arrayOrNull?.size ?: 0
            val tokens24h = uv?.get("day")?.objectOrNull?.get("total")?.primitiveOrNull?.intOrNull
                ?: uv?.get("tokens24h")?.primitiveOrNull?.intOrNull
                ?: uv?.get("total")?.primitiveOrNull?.intOrNull ?: 0
            val tokensTotal = uv?.get("total")?.objectOrNull?.get("tokens")?.primitiveOrNull?.intOrNull
                ?: uv?.get("total")?.primitiveOrNull?.intOrNull
                ?: uv?.get("allTime")?.objectOrNull?.get("total")?.primitiveOrNull?.intOrNull ?: tokens24h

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
                    }).requireObject()
                    if (res["ok"]?.primitiveOrNull?.booleanOrNull == true) {
                        val value = res["value"]?.objectOrNull
                        val dataStr = value?.get("data")?.primitiveOrNull?.contentOrNull ?: value?.get("image")?.primitiveOrNull?.contentOrNull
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
        val legacyArr = value["work"]?.objectOrNull?.get("running")?.arrayOrNull ?: value["running"]?.arrayOrNull ?: emptyList()
        for (elem in legacyArr) {
            elem.primitiveOrNull?.contentOrNull?.let { ids.add(it) }
            (elem as? JsonObject)?.get("sessionId")?.primitiveOrNull?.contentOrNull?.let { ids.add(it) }
            (elem as? JsonObject)?.get("botId")?.primitiveOrNull?.contentOrNull?.let { ids.add(it) }
        }
        val work = value["work"] as? JsonObject
        if (work != null) {
            for (dictKey in listOf("bots", "agents", "rooms", "turns")) {
                val mapObj = work[dictKey] as? JsonObject ?: continue
                for ((k, v) in mapObj) {
                    if (v is JsonNull) continue
                    if (v is JsonPrimitive && v.booleanOrNull == false) continue
                    if (v is JsonArray && v.isEmpty()) continue
                    if (v is JsonObject && v.isEmpty()) continue
                    ids.add(k)
                    (v as? JsonObject)?.get("sessionId")?.primitiveOrNull?.contentOrNull?.let { ids.add(it) }
                    (v as? JsonObject)?.get("botId")?.primitiveOrNull?.contentOrNull?.let { ids.add(it) }
                }
            }
            work["activeRooms"]?.arrayOrNull?.forEach { it.primitiveOrNull?.contentOrNull?.let { ids.add(it) } }
        }
        return ids
    }

    private fun parseState(value: JsonObject) {
        value["revision"]?.primitiveOrNull?.intOrNull?.let { lastRevision = it }
        value["liveKey"]?.primitiveOrNull?.contentOrNull?.let { lastLiveKey = it }

        val running = extractWorkingIds(value)

        if (value.containsKey("work") || value.containsKey("approvals")) {
            val arr = value["work"]?.objectOrNull?.get("approvals")?.arrayOrNull ?: value["approvals"]?.arrayOrNull ?: emptyList()
            val approvals = arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj["id"]?.primitiveOrNull?.contentOrNull ?: return@mapNotNull null
                val tool = obj["tool"]?.primitiveOrNull?.contentOrNull ?: obj["toolName"]?.primitiveOrNull?.contentOrNull ?: obj["kind"]?.primitiveOrNull?.contentOrNull
                ApprovalItem(
                    id = id,
                    botId = obj["botId"]?.primitiveOrNull?.contentOrNull,
                    sessionId = obj["sessionId"]?.primitiveOrNull?.contentOrNull,
                    title = obj["title"]?.primitiveOrNull?.contentOrNull ?: tool ?: "需要审批",
                    detail = obj["summary"]?.primitiveOrNull?.contentOrNull ?: obj["command"]?.primitiveOrNull?.contentOrNull ?: obj["description"]?.primitiveOrNull?.contentOrNull ?: obj["text"]?.primitiveOrNull?.contentOrNull ?: "",
                    toolName = tool,
                )
            }
            _state.update { it.copy(approvals = approvals) }
        }

        if (value["unchanged"]?.primitiveOrNull?.booleanOrNull == true) {
            _state.update { st ->
                st.copy(
                    bots = st.bots.map { it.copy(isWorking = it.id in running || it.sessionId in running) },
                    rooms = st.rooms.map { it.copy(isWorking = it.id in running || it.sessionId in running) },
                    agents = st.agents.map { it.copy(isWorking = it.id in running || it.sessionId in running) },
                )
            }
            return
        }

        val mainIds = value["mainBotIds"]?.arrayOrNull?.mapNotNull { it.primitiveOrNull?.contentOrNull }?.toSet() ?: emptySet()

        val bots = value["bots"]?.arrayOrNull?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.primitiveOrNull?.contentOrNull ?: return@mapNotNull null
            val name = obj["name"]?.primitiveOrNull?.contentOrNull ?: id
            val model = obj["model"]?.primitiveOrNull?.contentOrNull ?: obj["appliedModel"]?.primitiveOrNull?.contentOrNull
            val sessionId = obj["sessionId"]?.primitiveOrNull?.contentOrNull ?: obj["chat"]?.primitiveOrNull?.contentOrNull ?: id
            val isMain = id in mainIds || (obj["main"]?.primitiveOrNull?.booleanOrNull == true) || (obj["isMain"]?.primitiveOrNull?.booleanOrNull == true)
            BotItem(
                id = id,
                name = name,
                role = obj["role"]?.primitiveOrNull?.contentOrNull ?: model ?: "DS Bot",
                model = model,
                engine = obj["engine"]?.primitiveOrNull?.contentOrNull,
                instructions = obj["instructions"]?.primitiveOrNull?.contentOrNull ?: obj["systemPrompt"]?.primitiveOrNull?.contentOrNull,
                workspace = obj["workspace"]?.primitiveOrNull?.contentOrNull ?: obj["cwd"]?.primitiveOrNull?.contentOrNull,
                avatarRef = obj["avatarRef"]?.primitiveOrNull?.contentOrNull ?: obj["photoRef"]?.primitiveOrNull?.contentOrNull ?: obj["avatar"]?.objectOrNull?.get("imageRef")?.primitiveOrNull?.contentOrNull
                    ?: obj["avatar"]?.objectOrNull?.get("image")?.primitiveOrNull?.contentOrNull,
                avatarShape = obj["avatar"]?.objectOrNull?.get("shape")?.primitiveOrNull?.contentOrNull ?: obj["shape"]?.primitiveOrNull?.contentOrNull,
                preview = obj["preview"]?.primitiveOrNull?.contentOrNull,
                lastAt = obj["lastAt"]?.primitiveOrNull?.doubleOrNull,
                colorHex = obj["color"]?.primitiveOrNull?.contentOrNull,
                sessionId = sessionId,
                isMain = isMain,
                isPrivate = obj["private"]?.primitiveOrNull?.booleanOrNull == true,
                isWorking = id in running || sessionId in running || (obj["working"]?.primitiveOrNull?.booleanOrNull == true),
            )
        } ?: _state.value.bots

        val rooms = value["rooms"]?.arrayOrNull?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.primitiveOrNull?.contentOrNull ?: return@mapNotNull null
            val sessionId = obj["sessionId"]?.primitiveOrNull?.contentOrNull ?: id
            RoomItem(
                id = id,
                name = obj["name"]?.primitiveOrNull?.contentOrNull ?: "群聊",
                preview = obj["preview"]?.primitiveOrNull?.contentOrNull,
                lastAt = obj["lastAt"]?.primitiveOrNull?.doubleOrNull,
                memberIds = obj["members"]?.arrayOrNull?.mapNotNull { it.primitiveOrNull?.contentOrNull } ?: emptyList(),
                sessionId = sessionId,
                isWorking = id in running || sessionId in running || (obj["working"]?.primitiveOrNull?.booleanOrNull == true),
            )
        } ?: _state.value.rooms

        val agents = value["agents"]?.arrayOrNull?.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val id = obj["id"]?.primitiveOrNull?.contentOrNull ?: return@mapNotNull null
            val sessionId = obj["sessionId"]?.primitiveOrNull?.contentOrNull ?: id
            AgentItem(
                id = id,
                name = obj["name"]?.primitiveOrNull?.contentOrNull ?: obj["title"]?.primitiveOrNull?.contentOrNull ?: "DSH Agent",
                sessionId = sessionId,
                preset = obj["preset"]?.primitiveOrNull?.contentOrNull ?: obj["agentPreset"]?.primitiveOrNull?.contentOrNull ?: "dsh",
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
}
