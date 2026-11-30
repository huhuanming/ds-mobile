package com.dsmobile.app

import com.dsmobile.app.crypto.Base64Url
import com.dsmobile.app.crypto.DeviceIdentityHelper
import com.dsmobile.app.crypto.NoiseIKInitiator
import com.dsmobile.app.crypto.SecureFragmentCodec
import com.dsmobile.app.ui.DSCharacterPack
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseIKTest {
    @Test
    fun deviceIdFormatMatchesDsBot() {
        val (_, pub) = NoiseIKInitiator.generateKeyPair()
        val id = DeviceIdentityHelper.deviceId(pub)
        assertTrue(id.startsWith("d-"))
        assertEquals(24, id.length) // "d-" + 22 base64url chars of 16 bytes
    }

    @Test
    fun fragmentCodecRoundTripsLargeMessage() {
        val codec = SecureFragmentCodec()
        val payload = ByteArray(120 * 1024) { (it % 251).toByte() }
        val frames = codec.encode(payload)
        assertEquals(3, frames.size)
        var assembled: ByteArray? = null
        for (f in frames) {
            assembled = codec.decode(f)
        }
        assertArrayEquals(payload, assembled)
    }

    @Test
    fun fnv1aShapeAndColorMatchDsBotDeterministicAlgorithm() {
        assertEquals("bunny", DSCharacterPack.defaultShape("session-ba81ede7-0507-4ed1-a4cf-26838f75adb7"))
        assertEquals("magenta", DSCharacterPack.defaultColor("session-ba81ede7-0507-4ed1-a4cf-26838f75adb7"))
        assertEquals("spark", DSCharacterPack.defaultShape("session-04bdd650-5080-4c83-8f6a-5bce416a82c7"))
        assertEquals("yellow", DSCharacterPack.defaultColor("session-04bdd650-5080-4c83-8f6a-5bce416a82c7"))
    }

    @Test
    fun noiseIKMessage1HasExpectedLength() {
        val (clientPriv, clientPub) = NoiseIKInitiator.generateKeyPair()
        val (_, hostPub) = NoiseIKInitiator.generateKeyPair()
        val prologue = NoiseIKInitiator.makePrologue(
            "conn-1",
            DeviceIdentityHelper.deviceId(hostPub),
            DeviceIdentityHelper.deviceId(clientPub),
        )
        val initiator = NoiseIKInitiator(clientPriv, hostPub, prologue)
        val payload = """{"name":"Android"}""".toByteArray(Charsets.UTF_8)
        val hs1 = initiator.writeHandshakeMessage1(payload)
        // e(32) + enc(s:32+16) + enc(payload+16)
        assertEquals(32 + 48 + payload.size + 16, hs1.size)
        assertEquals(32, Base64Url.decode(clientPub).size)
    }
}
