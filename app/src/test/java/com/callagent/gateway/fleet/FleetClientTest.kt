package com.callagent.gateway.fleet

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * The panel's side of the conversation, faked.
 *
 * The JDK's own com.sun.net.httpserver is not usable here: AGP compiles unit
 * tests against android.jar, which has no jdk.httpserver module, so a test
 * importing it stops every test in the module from compiling.  java.net
 * ServerSocket is in android.jar, so the same panel is faked with it and no
 * dependency is added.
 *
 * The fake speaks just enough HTTP/1.1 for the four calls the client makes: it
 * reads the request line, the headers and the body — chunked or not — and
 * answers with a status code and a body of its own.
 */
class FleetClientTest {

    private lateinit var server: FakePanel
    private var lastPath: String = ""
    private var lastAuth: String? = null
    private var lastBody: String = ""
    private var statusResponse: String = "{\"ok\":true}"
    private var statusCode: Int = 200

    @Before
    fun setUp() {
        server = FakePanel()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun client() = FleetClient(
        "http://127.0.0.1:${server.port}", "gw-test", "secret-value"
    )

    @Test
    fun `the status goes to the status endpoint with the secret`() {
        assertTrue(client().postStatus("""{"battery":50}"""))
        assertEquals("/agent/status", lastPath)
        assertEquals("Bearer secret-value", lastAuth)
        assertTrue(lastBody.contains("battery"))
    }

    @Test
    fun `a failed status is reported as a failure`() {
        statusCode = 500
        assertTrue(!client().postStatus("{}"))
    }

    @Test
    fun `nothing to do is reported as null`() {
        statusResponse = ""
        assertNull(client().pollCommand(1000))
    }

    @Test
    fun `a refused poll is still nothing`() {
        // The panel does not know this device any more: the poll must not
        // throw and must not come back with a command.  It is written in the
        // log, so the reason is not lost.
        statusCode = 401
        assertNull(client().pollCommand(1000))
    }

    @Test
    fun `a command comes back as text`() {
        statusResponse = """{"command":"listen_start"}"""
        assertEquals("""{"command":"listen_start"}""", client().pollCommand(1000))
        assertEquals("/agent/poll", lastPath)
    }

    @Test
    fun `a pairing answer fills in the device id`() {
        statusResponse = """{"device_id":"gw-1"}"""
        val client = client()
        assertEquals("gw-1", client.pair("123456", "Bandit-1001", "Pixel 4a", "13", "1.4.29"))
        assertTrue(client.hello("Bandit-1001", "Pixel 4a", "13", "1.4.29"))
        assertTrue(lastBody.contains("\"device_id\":\"gw-1\""))
    }

    @Test
    fun `a refused pairing carries the panel's reason`() {
        statusCode = 400
        statusResponse = """{"detail":"bad or expired code"}"""
        val thrown = assertThrows(IllegalStateException::class.java) {
            client().pair("123456", "Bandit-1001", "Pixel 4a", "13", "1.4.29")
        }
        assertTrue(thrown.message!!.contains("bad or expired code"))
    }

    /**
     * The panel, on a loopback socket.
     *
     * Every test gets its own server and its own port, and the server is
     * stopped afterwards, so no test can depend on another one.  The socket
     * has a timeout, so a client that never speaks cannot keep the accept
     * loop waiting forever, and the thread is a daemon, so a forgotten
     * server cannot keep the test run alive.
     */
    private inner class FakePanel {

        private val socket = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
        private var closed = false

        val port: Int = socket.localPort

        init {
            socket.soTimeout = 500
            Thread {
                while (!closed) {
                    val client = try {
                        socket.accept()
                    } catch (e: SocketTimeoutException) {
                        continue
                    } catch (e: Exception) {
                        break
                    }
                    try {
                        answer(client)
                    } catch (e: Exception) {
                        // A half-read request is answered with a closed
                        // connection: the client must fail fast, not wait.
                    } finally {
                        try {
                            client.close()
                        } catch (e: Exception) {
                            // already closed
                        }
                    }
                }
            }.apply {
                isDaemon = true
                start()
            }
        }

        fun stop() {
            closed = true
            try {
                socket.close()
            } catch (e: Exception) {
                // already closed
            }
        }

        private fun answer(client: Socket) {
            client.soTimeout = 10_000
            val input = client.getInputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            val path = parts.getOrElse(1) { "" }
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }
            lastPath = path.substringBefore('?')
            lastAuth = headers["authorization"]
            lastBody = readBody(input, headers)

            val payload = statusResponse.toByteArray(Charsets.UTF_8)
            val out = client.getOutputStream()
            if (statusCode == 200) {
                out.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.UTF_8)
                )
                out.write(payload)
            } else {
                // A refusal keeps its own code and its own body: the client
                // has to be able to read the panel's reason from it.
                val reason = if (statusCode == 400) "Bad Request" else "Internal Server Error"
                out.write(
                    ("HTTP/1.1 $statusCode $reason\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n")
                        .toByteArray(Charsets.UTF_8)
                )
                out.write(payload)
            }
            out.flush()
        }

        /** A line without the CRLF, read byte by byte so no bytes are lost. */
        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b == -1) return if (out.size() == 0) null else out.toString("ISO-8859-1")
                if (b == '\n'.code) break
                out.write(b)
            }
            return out.toString("ISO-8859-1").removeSuffix("\r")
        }

        /** The request body: chunked when the client streams it, else sized. */
        private fun readBody(input: InputStream, headers: Map<String, String>): String {
            val text = StringBuilder()
            val chunked =
                headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
            if (chunked) {
                while (true) {
                    val sizeLine = readLine(input) ?: break
                    val size = sizeLine.trim().split(";")[0].toInt(16)
                    if (size == 0) {
                        readLine(input)
                        break
                    }
                    val chunk = ByteArray(size)
                    var read = 0
                    while (read < size) {
                        val n = input.read(chunk, read, size - read)
                        if (n < 0) break
                        read += n
                    }
                    text.append(String(chunk, 0, read, Charsets.UTF_8))
                    readLine(input)
                }
            } else {
                val length = headers["content-length"]?.toIntOrNull() ?: 0
                val buffer = ByteArray(length)
                var read = 0
                while (read < length) {
                    val n = input.read(buffer, read, length - read)
                    if (n < 0) break
                    read += n
                }
                text.append(String(buffer, 0, read, Charsets.UTF_8))
            }
            return text.toString()
        }
    }
}
