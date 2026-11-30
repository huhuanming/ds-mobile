package com.dsmobile.app.crypto

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

object Base64Url {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(data: ByteArray): String = encoder.encodeToString(data)

    fun decode(value: String): ByteArray {
        val stripped = value.trimEnd('=')
        require(stripped.length % 4 != 1) { "Invalid base64url length" }
        return decoder.decode(stripped)
    }
}

object DeviceIdentityHelper {
    private val secureRandom = SecureRandom()

    /** Matches ds-bot link.js: `d-${toBase64Url(sha256(publicKeyBytes).slice(0, 16))}` */
    fun deviceId(publicKeyBase64Url: String): String {
        val bytes = Base64Url.decode(publicKeyBase64Url)
        require(bytes.size == 32) { "X25519 public key must be 32 bytes" }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return "d-${Base64Url.encode(digest.copyOfRange(0, 16))}"
    }

    fun randomToken(bytes: Int = 32): String {
        val buf = ByteArray(bytes)
        secureRandom.nextBytes(buf)
        return Base64Url.encode(buf)
    }
}
