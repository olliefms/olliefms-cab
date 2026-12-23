package org.olliefms.cab

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads what the tablet offers a server before anything is agreed. */
class TlsTest {
    @Test
    fun `offers post-quantum key exchange first, and the older ways after it`() {
        val groups = offered(OkHttpClient.Builder().postQuantum().build())
        assertEquals(X25519MLKEM768, groups.first())
        assertTrue("$groups", X25519 in groups)
    }

    private fun offered(client: OkHttpClient): List<Int> = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
        val hello = CompletableFuture.supplyAsync {
            server.accept().use { socket ->
                val input = DataInputStream(socket.getInputStream())
                input.skipBytes(3)
                ByteArray(input.readUnsignedShort()).also(input::readFully)
            }
        }
        assertThrows(IOException::class.java) {
            client.newCall(Request.Builder().url("https://localhost:${server.localPort}/").build()).execute()
        }
        supportedGroups(ByteBuffer.wrap(hello.get(10, TimeUnit.SECONDS)))
    }

    private fun supportedGroups(hello: ByteBuffer): List<Int> {
        fun short() = hello.getShort().toInt() and 0xffff
        fun skip(bytes: Int) = hello.position(hello.position() + bytes)
        skip(4 + 2 + 32) // Its type and length, the version, the random
        skip(hello.get().toInt() and 0xff) // The session
        skip(short()) // Ciphers
        skip(hello.get().toInt() and 0xff) // Compression
        short()
        while (hello.hasRemaining()) {
            val type = short()
            val length = short()
            if (type == SUPPORTED_GROUPS) return List(short() / 2) { short() }.filterNot { it and 0x0f0f == 0x0a0a }
            skip(length)
        }
        return emptyList()
    }

    private companion object {
        const val SUPPORTED_GROUPS = 10
        const val X25519 = 0x001d
        const val X25519MLKEM768 = 0x11ec
    }
}
