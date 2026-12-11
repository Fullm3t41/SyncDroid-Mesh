package com.syncdroid.shared.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

data class StablePeerProof(
    val groupId: String,
    val deviceId: String,
    val publicKeyBase64: String,
    val tlsPublicKeyBase64: String,
    val nonceBase64: String,
    val signatureBase64: String,
) {
    fun payload(): ByteArray = canonicalBytes {
        string("syncdroid-tls-identity-proof-v1")
        string(groupId)
        string(deviceId)
        string(publicKeyBase64)
        string(tlsPublicKeyBase64)
        string(nonceBase64)
    }
}

/**
 * The peer skips empty frames, so it can be sent one as a keep-alive during slow local work.
 * Versions without this treat an empty frame as a broken message and fail the sync.
 */
const val PEER_CAPABILITY_KEEP_ALIVE = "ka"

/** What this version of the apps can do beyond the original version 2 session protocol. */
val LOCAL_PEER_CAPABILITIES: Set<String> = setOf(PEER_CAPABILITY_KEEP_ALIVE)

private const val CAPABILITY_MARK = ';'
private val CAPABILITY_NAME = Regex("[a-z0-9-]{1,16}")

/**
 * Builds the proof's nonce field with this device's capabilities appended.
 *
 * The proof is exchanged before anything else and every version checks it field for field, so it
 * has no room for a new field. The nonce is the exception: it is signed, but no version has ever
 * looked inside it. Capabilities therefore travel after the random part, set off by a character
 * Base64 never produces. A version that knows nothing of them sees a longer nonce and carries on.
 */
fun stablePeerProofNonce(randomBase64: String, capabilities: Set<String> = LOCAL_PEER_CAPABILITIES): String {
    require(CAPABILITY_MARK !in randomBase64) { "The random part of a nonce must be plain Base64" }
    require(capabilities.all(CAPABILITY_NAME::matches)) { "Capability names are short lowercase words" }
    return if (capabilities.isEmpty()) randomBase64
    else randomBase64 + CAPABILITY_MARK + capabilities.sorted().joinToString(",")
}

/** The capabilities the peer that made this proof announced; empty for versions that predate them. */
val StablePeerProof.capabilities: Set<String>
    get() = nonceBase64.substringAfter(CAPABILITY_MARK, "")
        .split(',')
        .filterTo(mutableSetOf(), CAPABILITY_NAME::matches)

object StablePeerProofWireCodec {
    fun encode(value: StablePeerProof): ByteArray = ByteArrayOutputStream().use { bytes ->
        DataOutputStream(bytes).use { output ->
            output.writeInt(MAGIC)
            listOf(
                value.groupId, value.deviceId, value.publicKeyBase64, value.tlsPublicKeyBase64,
                value.nonceBase64, value.signatureBase64,
            ).forEach { output.writeString(it) }
        }
        bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): StablePeerProof = DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        require(input.readInt() == MAGIC) { "Invalid stable identity proof" }
        StablePeerProof(
            input.readString(), input.readString(), input.readString(), input.readString(), input.readString(), input.readString(),
        ).also { require(input.available() == 0) { "Trailing stable identity proof data" } }
    }

    private fun DataOutputStream.writeString(value: String) {
        val encoded = value.toByteArray(Charsets.UTF_8)
        require(encoded.size <= MAX_FIELD_BYTES)
        writeInt(encoded.size)
        write(encoded)
    }
    private fun DataInputStream.readString(): String {
        val size = readInt().also { require(it in 0..MAX_FIELD_BYTES) }
        return String(ByteArray(size).also(::readFully), Charsets.UTF_8)
    }

    private const val MAGIC = 0x53445049
    private const val MAX_FIELD_BYTES = 16 * 1024
}
