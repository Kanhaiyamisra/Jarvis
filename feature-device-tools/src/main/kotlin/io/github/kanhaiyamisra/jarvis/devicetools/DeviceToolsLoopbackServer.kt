package io.github.kanhaiyamisra.jarvis.devicetools

import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceContextSnapshot
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolExecutor
import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolResult
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Java HTTP/1.1 loopback bridge bound strictly to `127.0.0.1:0` with a
 * cryptographically random 32-byte hex Bearer token checked in constant time.
 *
 * Endpoints (all require `Authorization: Bearer <token>`):
 * - `GET /health`
 * - `GET /tools`
 * - `GET /context`
 * - `POST /execute` (`{"name":"...","arguments":{...}}`)
 */
class DeviceToolsLoopbackServer(
    private val executor: DeviceToolExecutor,
    private val bindHost: String = LOOPBACK_HOST
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val running = AtomicBoolean(false)

    val bearerToken: String = generateHexToken(32)

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var workerPool: ExecutorService? = null

    val port: Int
        get() = serverSocket?.localPort ?: -1

    val baseUrl: String
        get() = "http://$LOOPBACK_HOST:$port"

    val isRunning: Boolean
        get() = running.get()

    @Synchronized
    fun start(): Int {
        if (running.get()) return port

        val addr = InetAddress.getByName(bindHost)
        require(addr.isLoopbackAddress) { "DeviceToolsLoopbackServer must bind strictly to a loopback address." }

        val socket = ServerSocket(0, 16, addr)
        val pool = Executors.newFixedThreadPool(4) { r ->
            Thread(r, "jarvis-tools-loopback-worker").apply { isDaemon = true }
        }
        serverSocket = socket
        workerPool = pool
        running.set(true)

        val thread = Thread({
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    if (!running.get()) break else continue
                }
                if (!running.get()) {
                    runCatching { client.close() }
                    break
                }
                runCatching {
                    pool.execute { handleClient(client) }
                }.onFailure {
                    runCatching { client.close() }
                }
            }
        }, "jarvis-tools-loopback-accept").apply { isDaemon = true }

        acceptThread = thread
        thread.start()
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        workerPool?.shutdownNow()
        workerPool = null
        acceptThread?.interrupt()
        acceptThread = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { client ->
            client.soTimeout = SOCKET_TIMEOUT_MS
            val input = client.getInputStream()
            val output = client.getOutputStream()

            val request = try {
                readHttpRequest(input)
            } catch (_: PayloadTooLargeException) {
                writeJsonResponse(output, 413, "Payload Too Large", errorJson("Request body exceeds limit."))
                return
            } catch (_: Exception) {
                writeJsonResponse(output, 400, "Bad Request", errorJson("Malformed HTTP request."))
                return
            } ?: return

            if (!isAuthorized(request.headers["authorization"])) {
                writeJsonResponse(
                    output,
                    401,
                    "Unauthorized",
                    errorJson("Missing or invalid Bearer token."),
                    extraHeaders = mapOf("WWW-Authenticate" to "Bearer realm=\"jarvis-device-tools\"")
                )
                return
            }

            val path = request.target.substringBefore('?')
            when (path) {
                "/health" -> {
                    if (request.method != "GET") {
                        writeJsonResponse(output, 405, "Method Not Allowed", errorJson("Use GET /health."))
                        return
                    }
                    val body = buildJsonObject {
                        put("ok", true)
                        put("service", "jarvis-device-tools")
                        put("port", port)
                    }.toString()
                    writeJsonResponse(output, 200, "OK", body)
                }

                "/tools" -> {
                    if (request.method != "GET") {
                        writeJsonResponse(output, 405, "Method Not Allowed", errorJson("Use GET /tools."))
                        return
                    }
                    writeJsonResponse(output, 200, "OK", executor.listToolDefinitionsJson())
                }

                "/context" -> {
                    if (request.method != "GET") {
                        writeJsonResponse(output, 405, "Method Not Allowed", errorJson("Use GET /context."))
                        return
                    }
                    val body = json.encodeToString(
                        DeviceContextSnapshot.serializer(),
                        executor.getDeviceContextSnapshot()
                    )
                    writeJsonResponse(output, 200, "OK", body)
                }

                "/execute" -> {
                    if (request.method != "POST") {
                        writeJsonResponse(output, 405, "Method Not Allowed", errorJson("Use POST /execute."))
                        return
                    }
                    val parsed = runCatching {
                        json.parseToJsonElement(request.body).jsonObject
                    }.getOrNull() ?: run {
                        writeJsonResponse(output, 400, "Bad Request", errorJson("Body must be valid JSON object."))
                        return
                    }

                    val name = (parsed["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                    if (name.isEmpty()) {
                        writeJsonResponse(output, 400, "Bad Request", errorJson("Missing required string field 'name'."))
                        return
                    }

                    val arguments = when (val argElem = parsed["arguments"]) {
                        null, is kotlinx.serialization.json.JsonNull -> JsonObject(emptyMap())
                        is JsonObject -> argElem
                        else -> {
                            writeJsonResponse(output, 400, "Bad Request", errorJson("Field 'arguments' must be a JSON object."))
                            return
                        }
                    }

                    val result = runCatching {
                        runBlocking { executor.execute(name, arguments) }
                    }.getOrElse { err ->
                        DeviceToolResult(
                            ok = false,
                            summary = "Tool execution error: ${err.message ?: err.javaClass.simpleName}"
                        )
                    }
                    writeJsonResponse(output, 200, "OK", encodeToolResult(result))
                }

                else -> writeJsonResponse(output, 404, "Not Found", errorJson("Unknown endpoint: $path"))
            }
        }
    }

    private fun isAuthorized(authHeader: String?): Boolean {
        if (authHeader == null) return false
        val prefix = "Bearer "
        if (!authHeader.startsWith(prefix, ignoreCase = true)) return false
        val provided = authHeader.substring(prefix.length).trim()
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(StandardCharsets.UTF_8),
            bearerToken.toByteArray(StandardCharsets.UTF_8)
        )
    }

    private data class HttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val body: String
    )

    private class PayloadTooLargeException : RuntimeException()

    private fun readHttpRequest(input: InputStream): HttpRequest? {
        val requestLine = readAsciiLine(input, MAX_LINE_BYTES) ?: return null
        if (requestLine.isEmpty()) return null
        val parts = requestLine.split(' ')
        if (parts.size < 3) throw IllegalArgumentException("Invalid request line")

        val method = parts[0].uppercase(Locale.ROOT)
        val target = parts[1]

        val headers = mutableMapOf<String, String>()
        var headerCount = 0
        while (true) {
            val line = readAsciiLine(input, MAX_LINE_BYTES) ?: break
            if (line.isEmpty()) break
            headerCount++
            if (headerCount > MAX_HEADERS) throw IllegalArgumentException("Too many headers")
            val sep = line.indexOf(':')
            if (sep <= 0) throw IllegalArgumentException("Malformed header")
            val name = line.substring(0, sep).trim().lowercase(Locale.ROOT)
            val value = line.substring(sep + 1).trim()
            headers[name] = value
        }

        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (contentLength < 0) throw IllegalArgumentException("Negative content length")
        if (contentLength > MAX_BODY_BYTES) throw PayloadTooLargeException()

        val bodyBytes = if (contentLength > 0) readExactBytes(input, contentLength) else ByteArray(0)
        return HttpRequest(
            method = method,
            target = target,
            headers = headers,
            body = String(bodyBytes, StandardCharsets.UTF_8)
        )
    }

    private fun readAsciiLine(input: InputStream, maxBytes: Int): String? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buf.size() == 0) null else String(buf.toByteArray(), StandardCharsets.US_ASCII)
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (buf.size() >= maxBytes) throw IllegalArgumentException("Line too long")
                buf.write(b)
            }
        }
        return String(buf.toByteArray(), StandardCharsets.US_ASCII)
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray {
        val data = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(data, offset, length - offset)
            if (read == -1) throw IllegalArgumentException("Unexpected EOF while reading body")
            offset += read
        }
        return data
    }

    private fun writeJsonResponse(
        output: java.io.OutputStream,
        statusCode: Int,
        reason: String,
        jsonBody: String,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bodyBytes = jsonBody.toByteArray(StandardCharsets.UTF_8)
        val headerText = buildString {
            append("HTTP/1.1 $statusCode $reason\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n")
            for ((k, v) in extraHeaders) {
                append("$k: $v\r\n")
            }
            append("\r\n")
        }
        output.write(headerText.toByteArray(StandardCharsets.US_ASCII))
        output.write(bodyBytes)
        output.flush()
    }

    private fun encodeToolResult(result: DeviceToolResult): String = buildJsonObject {
        put("ok", result.ok)
        put("summary", result.summary)
        put("tierUsed", result.tierUsed.name)
        put("fallbackApplied", result.fallbackApplied)
        put("requiresConfirmation", result.requiresConfirmation)
        putJsonObject("data") {
            for ((k, v) in result.data) {
                put(k, v)
            }
        }
    }.toString()

    private fun errorJson(message: String): String = buildJsonObject {
        put("ok", false)
        put("error", message)
    }.toString()

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
        private const val SOCKET_TIMEOUT_MS = 10_000
        private const val MAX_HEADERS = 64
        private const val MAX_LINE_BYTES = 8_192
        private const val MAX_BODY_BYTES = 1_048_576

        internal fun generateHexToken(numBytes: Int): String {
            val bytes = ByteArray(numBytes)
            SecureRandom().nextBytes(bytes)
            val hex = CharArray(numBytes * 2)
            val alphabet = "0123456789abcdef"
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                hex[i * 2] = alphabet[v ushr 4]
                hex[i * 2 + 1] = alphabet[v and 0x0F]
            }
            return String(hex)
        }
    }
}
