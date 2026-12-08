package com.dsmobile.app.network

import android.os.Build
import com.dsmobile.app.crypto.Base64Url
import com.dsmobile.app.crypto.LocalDeviceIdentity
import com.dsmobile.app.crypto.NoiseIKInitiator
import com.dsmobile.app.crypto.PairedHostConfig
import com.dsmobile.app.crypto.SecureFragmentCodec
import com.dsmobile.app.store.DiagnosticLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data object Connecting : ConnectionState()
    data object Handshaking : ConnectionState()
    data class Connected(val hostName: String) : ConnectionState()
    data class Failed(val message: String) : ConnectionState()
}

internal class RelayClient(
    private val identity: LocalDeviceIdentity,
    private var host: PairedHostConfig,
    private val diagnostics: DiagnosticLog,
    private val onStateChange: (ConnectionState) -> Unit,
    private val onEvent: (String, JsonElement) -> Unit,
    private val onPairingCompleted: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val okHttp = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile private var ws: WebSocket? = null
    @Volatile private var noise: NoiseIKInitiator? = null
    @Volatile private var connectionId: String? = null
    private val running = AtomicBoolean(false)

    private val incomingCodec = SecureFragmentCodec()
    private val outgoingCodec = SecureFragmentCodec()
    private val sendCounter = AtomicInteger(0)
    @Volatile private var recvLastCounter = -1
    private val sendLock = Any()
    private val pendingRPCs = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    @Volatile private var pingJob: Job? = null
    @Volatile private var handshakeDeadline: Job? = null

    fun connect(resolvedURL: String? = null) {
        disconnect()
        running.set(true)
        onStateChange(ConnectionState.Connecting)

        val request = try {
            Request.Builder().url(resolvedURL ?: host.serverURL).build()
        } catch (e: Exception) {
            running.set(false)
            diagnostics.record("relay.invalid_url", e)
            onStateChange(ConnectionState.Failed("无效的 Relay 地址"))
            return
        }

        ws = okHttp.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!running.get()) return
                diagnostics.record("relay.websocket_open")
                sendHello(webSocket)
                pingJob?.cancel()
                pingJob = scope.launch {
                    while (isActive && running.get()) {
                        delay(20_000)
                        sendControl(webSocket, "ping", buildJsonObject {
                            put("ts", JsonPrimitive(System.currentTimeMillis()))
                        })
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!running.get()) return
                try {
                    val frame = json.decodeFromString<ControlFrame>(text)
                    handleControlFrame(webSocket, frame)
                } catch (e: Exception) {
                    if (finish(ConnectionState.Failed("Relay 协议解析失败"), IOException("Relay 协议解析失败", e))) {
                        diagnostics.record("relay.protocol_failed", e)
                        webSocket.cancel()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (finish(ConnectionState.Failed("Relay 连接中断"), t)) {
                    diagnostics.record("relay.websocket_failed", t, response?.code)
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (finish(ConnectionState.Disconnected, IOException("连接已关闭"))) {
                    diagnostics.record("relay.websocket_closed", metric = code)
                }
            }
        })
        handshakeDeadline = scope.launch {
            delay(25_000L)
            val error = IOException("Relay 建连超时")
            if (noise?.isComplete != true && finish(ConnectionState.Failed("Relay 建连超时"), error)) {
                diagnostics.record("relay.handshake_timeout")
                ws?.cancel()
            }
        }
    }

    private fun finish(state: ConnectionState, error: Throwable): Boolean {
        if (!running.compareAndSet(true, false)) return false
        pingJob?.cancel()
        handshakeDeadline?.cancel()
        failAllPending(error)
        onStateChange(state)
        return true
    }

    fun disconnect() {
        running.set(false)
        pingJob?.cancel()
        pingJob = null
        handshakeDeadline?.cancel()
        handshakeDeadline = null
        ws?.cancel()
        ws = null
        noise?.destroy()
        noise = null
        connectionId = null
        sendCounter.set(0)
        recvLastCounter = -1
        incomingCodec.reset()
        outgoingCodec.reset()
        failAllPending(Exception("连接已断开"))
    }

    suspend fun callBot(endpoint: String, payload: JsonObject = buildJsonObject {}): JsonElement {
        val cid = connectionId ?: error("Tunnel not connected")
        val activeNoise = noise?.takeIf { it.isComplete } ?: error("Noise not ready")
        val reqId = UUID.randomUUID().toString()
        val msg = SecureMessage(
            v = 1,
            id = reqId,
            type = "rpc.request",
            timestamp = System.currentTimeMillis(),
            payload = buildJsonObject {
                put("method", JsonPrimitive("bot"))
                put("params", buildJsonObject {
                    put("endpoint", JsonPrimitive(endpoint))
                    put("payload", payload)
                })
            },
        )
        val deferred = CompletableDeferred<JsonElement>()
        pendingRPCs[reqId] = deferred
        try {
            val plain = json.encodeToString(msg).toByteArray(Charsets.UTF_8)
            sendEncrypted(activeNoise, cid, plain)
            val result = when (endpoint) {
                "notices" -> withTimeoutOrNull(12_000L) { deferred.await() } ?: throw IOException("通知同步超时")
                "state", "chat", "room-chat", "agent-chat" ->
                    withTimeoutOrNull(30_000L) { deferred.await() } ?: throw IOException("请求超时")
                else -> deferred.await()
            }
            if (result.objectOrNull?.get("ok")?.primitiveOrNull?.booleanOrNull == false) {
                diagnostics.record("rpc.$endpoint.rejected")
            }
            return result
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            diagnostics.record("rpc.$endpoint.failed", failure)
            throw failure
        } finally {
            pendingRPCs.remove(reqId)
        }
    }

    private fun failAllPending(error: Throwable) {
        val entries = pendingRPCs.entries.toList()
        pendingRPCs.clear()
        for ((_, d) in entries) {
            d.completeExceptionally(error)
        }
    }

    private fun sendControl(socket: WebSocket?, type: String, payload: JsonObject) {
        socket ?: return
        val frame = ControlFrame(
            v = 1,
            id = UUID.randomUUID().toString(),
            type = type,
            timestamp = System.currentTimeMillis(),
            payload = payload,
        )
        socket.send(json.encodeToString(frame))
    }

    private fun sendHello(socket: WebSocket) {
        sendControl(socket, "hello", buildJsonObject {
            put("role", JsonPrimitive("client"))
            put("deviceId", JsonPrimitive(identity.deviceId))
            put("identityKey", JsonPrimitive(identity.publicKey))
            put("accessToken", JsonPrimitive(identity.accessToken))
            put("protocols", JsonArray(listOf(JsonPrimitive(1))))
            put("capabilities", JsonArray(listOf(JsonPrimitive("transport.relay"))))
        })
    }

    private fun sendEncrypted(activeNoise: NoiseIKInitiator, cid: String, plaintext: ByteArray) {
        synchronized(sendLock) {
            val socket = ws ?: error("Socket closed")
            for (chunk in outgoingCodec.encode(plaintext)) {
                val ct = activeNoise.encrypt(chunk)
                val counter = sendCounter.getAndIncrement()
                sendControl(socket, "relay", buildJsonObject {
                    put("connectionId", JsonPrimitive(cid))
                    put("targetDeviceId", JsonPrimitive(host.hostDeviceId))
                    put("counter", JsonPrimitive(counter))
                    put("ciphertext", JsonPrimitive(Base64Url.encode(ct)))
                })
            }
        }
    }

    private fun handleControlFrame(socket: WebSocket, frame: ControlFrame) {
        val p = frame.payload
        when (frame.type) {
            "hello.ack" -> {
                sendControl(socket, "connect.request", buildJsonObject {
                    put("hostDeviceId", JsonPrimitive(host.hostDeviceId))
                })
            }

            "ping" -> sendControl(socket, "pong", p)

            "connect.accepted" -> {
                val cid = p["connectionId"]?.jsonPrimitive?.content ?: return
                connectionId = cid
                diagnostics.record("relay.noise_started")
                onStateChange(ConnectionState.Handshaking)

                val prologue = NoiseIKInitiator.makePrologue(cid, host.hostDeviceId, identity.deviceId)
                val session = NoiseIKInitiator(
                    localPrivateKeyBase64Url = identity.privateKey,
                    remotePublicKeyBase64Url = host.hostPublicKey,
                    prologue = prologue,
                )
                noise = session

                val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".take(64)
                val helloJson = buildJsonObject {
                    put("name", JsonPrimitive(deviceName))
                    host.pendingPairingCode?.takeIf { it.isNotEmpty() }?.let {
                        put("pairingCode", JsonPrimitive(it))
                    }
                }
                val hs1 = session.writeHandshakeMessage1(json.encodeToString(helloJson).toByteArray(Charsets.UTF_8))
                sendControl(socket, "secure.handshake", buildJsonObject {
                    put("connectionId", JsonPrimitive(cid))
                    put("targetDeviceId", JsonPrimitive(host.hostDeviceId))
                    put("step", JsonPrimitive(1))
                    put("data", JsonPrimitive(Base64Url.encode(hs1)))
                })
            }

            "connect.rejected", "error" -> {
                val code = p["code"]?.jsonPrimitive?.content ?: "ERROR"
                val msg = p["message"]?.jsonPrimitive?.content ?: code
                diagnostics.record(if (frame.type == "connect.rejected") "relay.connect_rejected" else "relay.error")
                if (finish(ConnectionState.Failed("$code: $msg"), IOException("Relay 拒绝连接"))) {
                    socket.close(1000, null)
                }
            }

            "secure.handshake" -> {
                val step = p["step"]?.jsonPrimitive?.intOrNull
                val dataStr = p["data"]?.jsonPrimitive?.content ?: return
                val activeNoise = noise ?: return
                if (step != 2) return
                val hostHelloBytes = activeNoise.readHandshakeMessage2(Base64Url.decode(dataStr))
                val hostHello = runCatching {
                    json.decodeFromString<JsonObject>(hostHelloBytes.toString(Charsets.UTF_8))
                }.getOrNull()
                val resolvedName = hostHello?.get("name")?.jsonPrimitive?.content ?: host.hostName
                host = host.copy(hostName = resolvedName, pendingPairingCode = null)
                handshakeDeadline?.cancel()
                diagnostics.record("relay.noise_connected")
                onPairingCompleted(resolvedName)
                onStateChange(ConnectionState.Connected(resolvedName))
            }

            "relay" -> {
                val activeNoise = noise?.takeIf { it.isComplete } ?: return
                val counter = p["counter"]?.jsonPrimitive?.intOrNull ?: return
                if (counter <= recvLastCounter) return
                val ctStr = p["ciphertext"]?.jsonPrimitive?.content ?: return
                recvLastCounter = counter
                val chunk = activeNoise.decrypt(Base64Url.decode(ctStr))
                val full = incomingCodec.decode(chunk) ?: return
                val msg = json.decodeFromString<SecureMessage>(full.toString(Charsets.UTF_8))
                handleSecureMessage(msg)
            }
        }
    }

    private fun handleSecureMessage(msg: SecureMessage) {
        when (msg.type) {
            "rpc.response" -> {
                val reqId = msg.payload["requestId"]?.jsonPrimitive?.content ?: return
                pendingRPCs.remove(reqId)?.complete(msg.payload["result"] ?: JsonNull)
            }
            "rpc.error" -> {
                val reqId = msg.payload["requestId"]?.jsonPrimitive?.content ?: return
                val errMsg = msg.payload["message"]?.jsonPrimitive?.content
                    ?: msg.payload["code"]?.jsonPrimitive?.content ?: "RPC error"
                pendingRPCs.remove(reqId)?.completeExceptionally(Exception(errMsg))
            }
            "event" -> {
                val name = msg.payload["event"]?.jsonPrimitive?.content ?: return
                onEvent(name, msg.payload["data"] ?: JsonNull)
            }
        }
    }
}
