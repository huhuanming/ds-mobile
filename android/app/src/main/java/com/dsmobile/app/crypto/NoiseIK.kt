package com.dsmobile.app.crypto

import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Exact Noise_IK_25519_ChaChaPoly_SHA256 initiator matching ds-bot/link.js & iOS NoiseIK.swift.
 */
class NoiseIKInitiator(
    localPrivateKeyBase64Url: String,
    remotePublicKeyBase64Url: String,
    prologue: ByteArray,
) {
    companion object {
        const val PROTOCOL_NAME = "Noise_IK_25519_ChaChaPoly_SHA256"
        private val secureRandom = SecureRandom()

        fun generateKeyPair(): Pair<String, String> {
            val priv = ByteArray(32)
            X25519.generatePrivateKey(secureRandom, priv)
            val pub = ByteArray(32)
            X25519.generatePublicKey(priv, 0, pub, 0)
            return Base64Url.encode(priv) to Base64Url.encode(pub)
        }

        fun makePrologue(connectionId: String, hostDeviceId: String, clientDeviceId: String): ByteArray {
            for (v in listOf(connectionId, hostDeviceId, clientDeviceId)) {
                require(v.isNotEmpty() && !v.contains('\u0000')) { "Invalid Noise prologue value" }
            }
            return "DS-BOT-LINK\u0000v=1\u0000connection=$connectionId\u0000host=$hostDeviceId\u0000client=$clientDeviceId"
                .toByteArray(Charsets.UTF_8)
        }
    }

    private class CipherState {
        private var key: ByteArray? = null
        private var nonce: Long = 0L

        fun initializeKey(rawKey: ByteArray) {
            key = rawKey.copyOf()
            nonce = 0L
        }

        private fun nextNonce(): ByteArray {
            val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(0) // 4 leading zero bytes
            buf.putLong(nonce)
            nonce += 1L
            return buf.array()
        }

        fun encryptWithAd(ad: ByteArray, plaintext: ByteArray): ByteArray {
            val k = key ?: return plaintext
            val cipher = ChaCha20Poly1305()
            cipher.init(true, AEADParameters(KeyParameter(k), 128, nextNonce(), ad))
            val out = ByteArray(cipher.getOutputSize(plaintext.size))
            val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
            val fin = cipher.doFinal(out, len)
            return out.copyOf(len + fin)
        }

        fun decryptWithAd(ad: ByteArray, ciphertext: ByteArray): ByteArray {
            val k = key ?: return ciphertext
            require(ciphertext.size >= 16) { "Noise ciphertext too short" }
            val cipher = ChaCha20Poly1305()
            cipher.init(false, AEADParameters(KeyParameter(k), 128, nextNonce(), ad))
            val out = ByteArray(cipher.getOutputSize(ciphertext.size))
            val len = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
            val fin = cipher.doFinal(out, len)
            return out.copyOf(len + fin)
        }
    }

    private val localStaticPriv: ByteArray = Base64Url.decode(localPrivateKeyBase64Url).also {
        require(it.size == 32) { "Local private key must be 32 bytes" }
    }
    private val localStaticPub: ByteArray = ByteArray(32).also {
        X25519.generatePublicKey(localStaticPriv, 0, it, 0)
    }
    private val remoteStaticPub: ByteArray = Base64Url.decode(remotePublicKeyBase64Url).also {
        require(it.size == 32) { "Remote public key must be 32 bytes" }
    }

    private var ephemeralPriv: ByteArray? = null
    private var h: ByteArray
    private var ck: ByteArray
    private val hsCipher = CipherState()
    private var sendCipher: CipherState? = null
    private var recvCipher: CipherState? = null
    private var step = 0
    private var destroyed = false

    val isComplete: Boolean
        get() = sendCipher != null && recvCipher != null && !destroyed

    init {
        val nameBytes = PROTOCOL_NAME.toByteArray(Charsets.UTF_8)
        h = if (nameBytes.size <= 32) {
            ByteArray(32).also { nameBytes.copyInto(it) }
        } else {
            sha256(nameBytes)
        }
        ck = h.copyOf()
        mixHash(prologue)
        // IK pre-message: <- s => MixHash(rs)
        mixHash(remoteStaticPub)
    }

    /** Handshake message 1: -> e, es, s, ss */
    fun writeHandshakeMessage1(payload: ByteArray): ByteArray {
        check(!destroyed) { "Noise session is closed" }
        check(step == 0) { "Handshake message 1 already sent" }

        val ePriv = ByteArray(32)
        X25519.generatePrivateKey(secureRandom, ePriv)
        val ePub = ByteArray(32)
        X25519.generatePublicKey(ePriv, 0, ePub, 0)
        ephemeralPriv = ePriv

        // e
        mixHash(ePub)
        // es = DH(e, rs)
        mixKey(dh(ePriv, remoteStaticPub))
        // s = EncryptAndHash(s.pub)
        val encS = encryptAndHash(localStaticPub)
        // ss = DH(s, rs)
        mixKey(dh(localStaticPriv, remoteStaticPub))
        // payload
        val encPayload = encryptAndHash(payload)

        step = 1
        return ePub + encS + encPayload
    }

    /** Handshake message 2: <- e, ee, se */
    fun readHandshakeMessage2(message: ByteArray): ByteArray {
        check(!destroyed) { "Noise session is closed" }
        val ePriv = ephemeralPriv
        check(step == 1 && ePriv != null) { "Unexpected handshake message 2" }
        require(message.size >= 32) { "Handshake message 2 too short" }

        val rePub = message.copyOfRange(0, 32)
        mixHash(rePub)

        // ee = DH(e, re)
        mixKey(dh(ePriv, rePub))
        // se = DH(s, re)
        mixKey(dh(localStaticPriv, rePub))

        val payload = decryptAndHash(message.copyOfRange(32, message.size))

        val (k1, k2) = hkdf2(ck, ByteArray(0))
        sendCipher = CipherState().apply { initializeKey(k1) }
        recvCipher = CipherState().apply { initializeKey(k2) }
        ephemeralPriv?.fill(0)
        ephemeralPriv = null
        step = 2
        return payload
    }

    fun encrypt(plaintext: ByteArray): ByteArray {
        check(!destroyed) { "Noise session is closed" }
        val sc = checkNotNull(sendCipher) { "Noise transport not ready" }
        return sc.encryptWithAd(ByteArray(0), plaintext)
    }

    fun decrypt(ciphertext: ByteArray): ByteArray {
        check(!destroyed) { "Noise session is closed" }
        val rc = checkNotNull(recvCipher) { "Noise transport not ready" }
        return rc.decryptWithAd(ByteArray(0), ciphertext)
    }

    fun destroy() {
        destroyed = true
        ephemeralPriv?.fill(0)
        ephemeralPriv = null
        sendCipher = null
        recvCipher = null
    }

    private fun mixHash(data: ByteArray) {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(h)
        md.update(data)
        h = md.digest()
    }

    private fun mixKey(ikm: ByteArray) {
        val (nextCk, tempK) = hkdf2(ck, ikm)
        ck = nextCk
        hsCipher.initializeKey(tempK)
    }

    private fun encryptAndHash(plaintext: ByteArray): ByteArray {
        val ct = hsCipher.encryptWithAd(h, plaintext)
        mixHash(ct)
        return ct
    }

    private fun decryptAndHash(ciphertext: ByteArray): ByteArray {
        val pt = hsCipher.decryptWithAd(h, ciphertext)
        mixHash(ciphertext)
        return pt
    }

    private fun dh(priv: ByteArray, pub: ByteArray): ByteArray {
        val shared = ByteArray(32)
        X25519.scalarMult(priv, 0, pub, 0, shared, 0)
        return shared
    }

    private fun hkdf2(chainingKey: ByteArray, ikm: ByteArray): Pair<ByteArray, ByteArray> {
        val tempKey = hmacSha256(chainingKey, ikm)
        val out1 = hmacSha256(tempKey, byteArrayOf(0x01))
        val out2 = hmacSha256(tempKey, out1 + byteArrayOf(0x02))
        return out1 to out2
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)
}
