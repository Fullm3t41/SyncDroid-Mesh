package com.syncdroid.app.mesh

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MeshMessageFramingTest {
    private fun frames(vararg messages: ByteArray): DataInputStream {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { output ->
            messages.forEach { output.writeInt(it.size); output.write(it) }
        }
        return DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
    }

    @Test
    fun keepAlivesBeforeAMessageArePassedOver() {
        val input = frames(ByteArray(0), ByteArray(0), "catalog".toByteArray(), ByteArray(0), "index".toByteArray())

        assertArrayEquals("catalog".toByteArray(), readMeshMessage(input))
        assertArrayEquals("index".toByteArray(), readMeshMessage(input))
    }

    @Test
    fun aPeerThatHangsUpAfterKeepAlivesIsStillSeenToHaveGone() {
        val input = frames(ByteArray(0), ByteArray(0))

        assertThrows(EOFException::class.java) { readMeshMessage(input) }
    }

    @Test
    fun anOversizedFrameIsRefused() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.writeInt(64 * 1024 * 1024) }

        assertThrows(IllegalArgumentException::class.java) {
            readMeshMessage(DataInputStream(ByteArrayInputStream(bytes.toByteArray())))
        }
    }
}
