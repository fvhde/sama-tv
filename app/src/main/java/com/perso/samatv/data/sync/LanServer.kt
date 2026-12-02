package com.perso.samatv.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket

/**
 * Minimal HTTP/1.1 server for the Wi-Fi sync: one request per connection, small JSON bodies.
 * [handle] gets (method, path, lower-cased headers, body) and returns (status, JSON body).
 */
class LanServer(private val handle: (String, String, Map<String, String>, String) -> Pair<Int, String>) {

    private var socket: ServerSocket? = null

    val port: Int get() = socket?.localPort ?: 0

    /** Listens on [preferredPort], or any free port if it is taken. */
    fun start(scope: CoroutineScope, preferredPort: Int) {
        if (socket != null) return
        val server = runCatching { ServerSocket(preferredPort) }.getOrElse { ServerSocket(0) }
        socket = server
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                launch { runCatching { serve(client) } }
            }
        }
    }

    private fun serve(client: Socket) {
        client.use { connection -> respond(connection) }
    }

    private fun respond(connection: Socket) {
        connection.soTimeout = 15_000
        val input = connection.getInputStream().buffered()
        val requestLine = readLine(input) ?: return
        val parts = requestLine.split(' ')
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        val length = (headers["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, MAX_BODY)
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        val (status, response) = handle(parts.getOrElse(0) { "" }, parts.getOrElse(1) { "/" }, headers, String(body, 0, read, Charsets.UTF_8))
        val bytes = response.toByteArray(Charsets.UTF_8)
        connection.getOutputStream().apply {
            write(
                ("HTTP/1.1 $status ${if (status == 200) "OK" else "Error"}\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
            )
            write(bytes)
            flush()
        }
    }

    private fun readLine(input: InputStream): String? {
        val line = StringBuilder()
        while (line.length < MAX_LINE) {
            val c = input.read()
            if (c < 0) return if (line.isEmpty()) null else line.toString()
            if (c == '\n'.code) return line.toString().trimEnd('\r')
            line.append(c.toChar())
        }
        return line.toString()
    }

    private companion object {
        const val MAX_LINE = 8 * 1024
        const val MAX_BODY = 8 * 1024 * 1024
    }
}
