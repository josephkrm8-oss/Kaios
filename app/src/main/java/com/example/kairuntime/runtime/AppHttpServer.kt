package com.example.kairuntime.runtime

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class AppHttpServer(
    private val root: File,
    port: Int,
    private val runtimeScript: ByteArray,
    runtimeConfigJson: String = "{}",
) : Closeable {
    private val server = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), SERVER_BACKLOG)
    }
    private val acceptor = Executors.newSingleThreadExecutor()
    private val workers = ThreadPoolExecutor(
        CORE_WORKERS,
        MAX_WORKERS,
        30L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(MAX_QUEUED_CONNECTIONS),
        ThreadPoolExecutor.AbortPolicy(),
    )
    private val safeRoot = root.canonicalFile
    private val safeRuntimeConfigJson = runtimeConfigJson
        .ifBlank { "{}" }
        .replace("<", "\\u003c")
        .replace(">", "\\u003e")
        .replace("&", "\\u0026")
    private val legacyViewport = LEGACY_VIEWPORT_REGEX.containsMatchIn(runtimeConfigJson)
    private val legacyViewportWidth = LEGACY_VIEWPORT_WIDTH_REGEX.find(runtimeConfigJson)
        ?.groupValues?.getOrNull(1)?.toIntOrNull()?.takeIf { it in 120..2048 } ?: 240
    @Volatile private var running = true

    init {
        acceptor.execute {
            while (running) {
                try {
                    val socket = server.accept()
                    try {
                        workers.execute { handle(socket) }
                    } catch (_: RejectedExecutionException) {
                        socket.use { rejected ->
                            runCatching {
                                respondBytes(
                                    rejected,
                                    503,
                                    "text/plain; charset=utf-8",
                                    "Server is busy".toByteArray(),
                                    false,
                                )
                            }
                        }
                    } catch (_: Exception) {
                        runCatching { socket.close() }
                    }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
    }

    private fun handle(socket: Socket) = socket.use { client ->
        client.soTimeout = SOCKET_TIMEOUT_MS
        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
        val requestLineText = try {
            readLineLimited(reader, MAX_REQUEST_LINE_CHARS)
        } catch (_: LineTooLongException) {
            respondBytes(client, 414, "text/plain; charset=utf-8", "Request target too long".toByteArray(), false)
            return@use
        } ?: return@use

        val requestLine = requestLineText.split(' ')
        val method = requestLine.firstOrNull().orEmpty()
        if (requestLine.size < 2 || method !in ALLOWED_METHODS) {
            respondBytes(client, 405, "text/plain; charset=utf-8", "Method not allowed".toByteArray(), method == "HEAD")
            return@use
        }
        if (requestLine[1].length > MAX_REQUEST_TARGET_CHARS) {
            respondBytes(client, 414, "text/plain; charset=utf-8", "Request target too long".toByteArray(), method == "HEAD")
            return@use
        }

        val headers = linkedMapOf<String, String>()
        var headerCount = 0
        var totalHeaderChars = 0
        while (true) {
            val line = try {
                readLineLimited(reader, MAX_HEADER_LINE_CHARS)
            } catch (_: LineTooLongException) {
                respondBytes(client, 431, "text/plain; charset=utf-8", "Request headers too large".toByteArray(), method == "HEAD")
                return@use
            } ?: break
            if (line.isEmpty()) break
            headerCount++
            totalHeaderChars += line.length
            if (headerCount > MAX_HEADER_COUNT || totalHeaderChars > MAX_TOTAL_HEADER_CHARS) {
                respondBytes(client, 431, "text/plain; charset=utf-8", "Request headers too large".toByteArray(), method == "HEAD")
                return@use
            }
            val separator = line.indexOf(':')
            if (separator > 0) {
                headers[line.substring(0, separator).trim().lowercase(Locale.ROOT)] = line.substring(separator + 1).trim()
            }
        }

        val rawPath = requestLine[1].substringBefore('?').substringBefore('#')
        val decoded = runCatching {
            // URLDecoder treats '+' as a form-space, which is incorrect for URL paths.
            URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
        }.getOrElse {
            respondBytes(client, 400, "text/plain; charset=utf-8", "Bad request".toByteArray(), method == "HEAD")
            return@use
        }
        val relative = decoded.removePrefix("/").ifBlank { "index.html" }
        if (relative == RUNTIME_SCRIPT_PATH) {
            respondBytes(client, 200, "text/javascript; charset=utf-8", runtimeScript, method == "HEAD")
            return@use
        }

        val file = File(safeRoot, relative).canonicalFile
        if (!file.path.startsWith(safeRoot.path + File.separator) || !file.isFile) {
            respondBytes(client, 404, "text/plain; charset=utf-8", "Not found".toByteArray(), method == "HEAD")
            return@use
        }

        if (isHtml(file) && file.length() <= MAX_INJECTABLE_HTML_BYTES) {
            val body = injectRuntime(file.readText(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
            respondBytes(client, 200, mimeType(file), body, method == "HEAD")
            return@use
        }

        respondFile(client, file, headers["range"], method == "HEAD")
    }

    private fun readLineLimited(reader: BufferedReader, maxChars: Int): String? {
        val result = StringBuilder(minOf(128, maxChars))
        while (true) {
            val value = reader.read()
            if (value < 0) return if (result.isEmpty()) null else result.toString()
            val character = value.toChar()
            if (character == '\n') return result.toString()
            if (character == '\r') continue
            if (result.length >= maxChars) throw LineTooLongException()
            result.append(character)
        }
    }

    private fun respondFile(socket: Socket, file: File, rangeHeader: String?, headOnly: Boolean) {
        val length = file.length()
        val range = parseRange(rangeHeader, length)
        if (rangeHeader != null && range == null) {
            val output = socket.getOutputStream()
            writeHeaders(output, 416, mimeType(file), 0, mapOf("Content-Range" to "bytes */$length"))
            output.flush()
            return
        }

        val start = range?.first ?: 0L
        val end = range?.last ?: (length - 1L).coerceAtLeast(-1L)
        val bodyLength = if (length == 0L) 0L else end - start + 1L
        val extra = linkedMapOf("Accept-Ranges" to "bytes")
        if (range != null) extra["Content-Range"] = "bytes $start-$end/$length"
        val output = socket.getOutputStream()
        writeHeaders(output, if (range == null) 200 else 206, mimeType(file), bodyLength, extra)
        if (!headOnly && bodyLength > 0L) {
            FileInputStream(file).use { input ->
                var skipped = 0L
                while (skipped < start) {
                    val count = input.skip(start - skipped)
                    if (count <= 0L) break
                    skipped += count
                }
                val buffer = ByteArray(STREAM_BUFFER_BYTES)
                var remaining = bodyLength
                while (remaining > 0L) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    remaining -= count
                }
            }
        }
        output.flush()
    }

    private fun parseRange(header: String?, length: Long): LongRange? {
        if (header.isNullOrBlank() || length <= 0L) return null
        val match = RANGE_REGEX.matchEntire(header.trim()) ?: return null
        val first = match.groupValues[1]
        val second = match.groupValues[2]
        val start: Long
        val end: Long
        if (first.isBlank()) {
            val suffixLength = second.toLongOrNull()?.coerceAtMost(length) ?: return null
            if (suffixLength <= 0L) return null
            start = length - suffixLength
            end = length - 1L
        } else {
            start = first.toLongOrNull() ?: return null
            end = if (second.isBlank()) length - 1L else second.toLongOrNull() ?: return null
        }
        if (start < 0L || start >= length || end < start) return null
        return start..minOf(end, length - 1L)
    }

    private fun injectRuntime(html: String): String {
        val viewport = if (legacyViewport) {
            "width=$legacyViewportWidth,initial-scale=1,maximum-scale=1,user-scalable=no,viewport-fit=cover"
        } else {
            "width=device-width,initial-scale=1,viewport-fit=cover"
        }
        val viewportTag = "<meta name=\"viewport\" content=\"$viewport\">"
        var document = html
        var viewportAlreadyHandled = false
        if (legacyViewport) {
            val existingViewport = VIEWPORT_META_TAG_REGEX.find(document)
            if (existingViewport != null) {
                document = document.replaceRange(existingViewport.range, viewportTag)
                viewportAlreadyHandled = true
            }
        }

        val tags = buildString {
            if (!viewportAlreadyHandled && !VIEWPORT_META_REGEX.containsMatchIn(document)) {
                append(viewportTag)
            }
            if (!document.contains(RUNTIME_SCRIPT_PATH)) {
                val encodedConfig = safeRuntimeConfigJson
                    .replace("&", "&amp;")
                    .replace("\"", "&quot;")
                append("<script src=\"/$RUNTIME_SCRIPT_PATH\" data-kai-runtime-config=\"")
                append(encodedConfig)
                append("\"></script>")
            }
        }
        if (tags.isEmpty()) return document
        val head = HEAD_REGEX.find(document)
        return if (head != null) {
            document.replaceRange(head.range.last + 1, head.range.last + 1, tags)
        } else {
            tags + document
        }
    }

    private fun respondBytes(socket: Socket, status: Int, type: String, body: ByteArray, headOnly: Boolean) {
        val output = socket.getOutputStream()
        writeHeaders(output, status, type, body.size.toLong())
        if (!headOnly) output.write(body)
        output.flush()
    }

    private fun writeHeaders(output: OutputStream, status: Int, type: String, length: Long, extra: Map<String, String> = emptyMap()) {
        val reason = when (status) {
            200 -> "OK"
            206 -> "Partial Content"
            400 -> "Bad Request"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Content Too Large"
            414 -> "URI Too Long"
            416 -> "Range Not Satisfiable"
            431 -> "Request Header Fields Too Large"
            503 -> "Service Unavailable"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 $status $reason\r\n")
            append("Content-Type: $type\r\n")
            append("Content-Length: $length\r\n")
            append("Cache-Control: no-cache\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Cross-Origin-Resource-Policy: cross-origin\r\n")
            extra.forEach { (name, value) -> append("$name: $value\r\n") }
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(Charsets.ISO_8859_1))
    }

    private fun isHtml(file: File) = file.extension.equals("html", true) || file.extension.equals("htm", true)

    private fun mimeType(file: File): String = when (file.extension.lowercase(Locale.ROOT)) {
        "html", "htm" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "js", "mjs" -> "text/javascript; charset=utf-8"
        "json", "map" -> "application/json; charset=utf-8"
        "webapp" -> "application/x-web-app-manifest+json; charset=utf-8"
        "webmanifest" -> "application/manifest+json; charset=utf-8"
        "xml" -> "application/xml; charset=utf-8"
        "txt" -> "text/plain; charset=utf-8"
        "vtt" -> "text/vtt; charset=utf-8"
        "m3u8" -> "application/vnd.apple.mpegurl"
        "m3u" -> "audio/x-mpegurl"
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "ico" -> "image/x-icon"
        "bmp" -> "image/bmp"
        "mp3" -> "audio/mpeg"
        "ogg", "oga" -> "audio/ogg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "flac" -> "audio/flac"
        "mp4", "m4v" -> "video/mp4"
        "webm" -> "video/webm"
        "ogv" -> "video/ogg"
        "ts", "m2ts" -> "video/mp2t"
        "woff" -> "font/woff"
        "woff2" -> "font/woff2"
        "ttf" -> "font/ttf"
        "otf" -> "font/otf"
        "wasm" -> "application/wasm"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    override fun close() {
        running = false
        runCatching { server.close() }
        acceptor.shutdownNow()
        workers.shutdownNow()
    }

    private class LineTooLongException : Exception()

    companion object {
        private const val RUNTIME_SCRIPT_PATH = "__kai_runtime__/page-runtime.js"
        private const val SERVER_BACKLOG = 32
        private const val CORE_WORKERS = 4
        private const val MAX_WORKERS = 8
        private const val MAX_QUEUED_CONNECTIONS = 64
        private const val SOCKET_TIMEOUT_MS = 10_000
        private const val MAX_REQUEST_LINE_CHARS = 8 * 1024
        private const val MAX_REQUEST_TARGET_CHARS = 4 * 1024
        private const val MAX_HEADER_LINE_CHARS = 8 * 1024
        private const val MAX_TOTAL_HEADER_CHARS = 32 * 1024
        private const val MAX_HEADER_COUNT = 100
        private const val MAX_INJECTABLE_HTML_BYTES = 8L * 1024 * 1024
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val ALLOWED_METHODS = setOf("GET", "HEAD")
        private val RANGE_REGEX = Regex("bytes=(\\d*)-(\\d*)", RegexOption.IGNORE_CASE)
        private val HEAD_REGEX = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
        private val VIEWPORT_META_REGEX = Regex("<meta[^>]+name\\s*=\\s*['\"]?viewport['\"]?", RegexOption.IGNORE_CASE)
        private val VIEWPORT_META_TAG_REGEX = Regex("<meta[^>]+name\\s*=\\s*['\"]?viewport['\"]?[^>]*>", RegexOption.IGNORE_CASE)
        private val LEGACY_VIEWPORT_REGEX = Regex("\"viewport_profile\"\\s*:\\s*\"legacy\"", RegexOption.IGNORE_CASE)
        private val LEGACY_VIEWPORT_WIDTH_REGEX = Regex("\"viewport_width\"\\s*:\\s*(\\d{2,4})", RegexOption.IGNORE_CASE)
    }
}
