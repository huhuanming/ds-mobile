package com.dsmobile.app.network

import android.net.Uri
import com.dsmobile.app.crypto.DeviceIdentityHelper
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class PairingOffer(
    val serverURL: String,
    val hostDeviceId: String,
    val hostPublicKey: String,
    val pairingCode: String,
    val hostName: String,
) {
    companion object {
        fun parse(rawURI: String): PairingOffer {
            val uri = Uri.parse(rawURI.trim())
            require(uri.scheme == "dsbot" && uri.host == "pair") { "不是有效的 DS Bot 配对码" }
            require(uri.getQueryParameter("v") == "1") { "不支持的配对协议版本" }
            val server = uri.getQueryParameter("server").orEmpty()
            val host = uri.getQueryParameter("host").orEmpty()
            val key = uri.getQueryParameter("key").orEmpty()
            val code = uri.getQueryParameter("code").orEmpty()
            require(server.isNotEmpty() && host.isNotEmpty() && key.isNotEmpty() && code.isNotEmpty()) {
                "配对码缺少必要参数"
            }
            val computed = DeviceIdentityHelper.deviceId(key)
            require(computed == host) { "配对码公钥指纹校验失败" }
            return PairingOffer(
                serverURL = server,
                hostDeviceId = host,
                hostPublicKey = key,
                pairingCode = code,
                hostName = uri.getQueryParameter("name").orEmpty().ifEmpty { "Mac" },
            )
        }
    }
}

@Serializable
data class ControlFrame(
    val v: Int = 1,
    val id: String,
    val type: String,
    val timestamp: Long,
    val payload: JsonObject,
)

@Serializable
data class SecureMessage(
    val v: Int = 1,
    val id: String,
    val type: String,
    val timestamp: Long,
    val payload: JsonObject,
)
