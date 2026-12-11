package com.syncdroid.shared.protocol

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PeerCapabilityTest {
    private val random = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })

    private fun proof(nonce: String) = StablePeerProof("group", "device", "identity-key", "tls-key", nonce, "signature")

    @Test
    fun thisVersionAnnouncesKeepAlives() {
        val nonce = stablePeerProofNonce(random)

        assertTrue(nonce.startsWith(random), "The random part still leads, so the nonce stays unpredictable")
        assertEquals(setOf(PEER_CAPABILITY_KEEP_ALIVE), proof(nonce).capabilities)
    }

    @Test
    fun aProofFromAnOlderVersionAnnouncesNothing() {
        // Every release so far sends plain Base64 here. None of them may be sent a keep-alive.
        assertEquals(emptySet(), proof(random).capabilities)
        assertEquals(emptySet(), proof("").capabilities)
    }

    @Test
    fun capabilitiesSurviveTheWireAndUnknownOnesAreKept() {
        val sent = proof(stablePeerProofNonce(random, setOf("ka", "future-thing")))

        val received = StablePeerProofWireCodec.decode(StablePeerProofWireCodec.encode(sent))

        assertEquals(sent, received)
        assertEquals(setOf("ka", "future-thing"), received.capabilities)
    }

    @Test
    fun malformedCapabilityTextIsIgnoredRatherThanTrusted() {
        assertEquals(setOf("ka"), proof("$random;ka,,NOT VALID,../x").capabilities)
        assertFailsWith<IllegalArgumentException> { stablePeerProofNonce(random, setOf("Not Valid")) }
        assertFailsWith<IllegalArgumentException> { stablePeerProofNonce("abc;def") }
    }

    @Test
    fun anOlderVersionStillAcceptsAProofThatCarriesCapabilities() {
        // Older versions do exactly two things with a proof: decode it, and check the signature
        // over its fields as text. Neither looks inside the nonce.
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val unsigned = proof(stablePeerProofNonce(random)).copy(signatureBase64 = "")
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private)
            update(unsigned.payload())
            Base64.getEncoder().encodeToString(sign())
        }

        val received = StablePeerProofWireCodec.decode(StablePeerProofWireCodec.encode(unsigned.copy(signatureBase64 = signature)))

        assertTrue(verifyEcdsaSha256(keys.public, received.payload(), received.signatureBase64))
    }
}
