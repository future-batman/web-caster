package com.apyaar.castcore.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/** A video file on the phone that the user picked. */
data class LocalVideo(val uri: Uri, val name: String, val mimeType: String, val size: Long)

/**
 * A tiny web server inside the app that lets the TV download a video the user picked
 * from the phone. Only files that were explicitly shared get an address, and each
 * address contains a long random token, so nothing else on the phone is reachable.
 */
class LocalVideoServer(context: Context) {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver = appContext.contentResolver
    private val shared = ConcurrentHashMap<String, LocalVideo>()
    private val pool = Executors.newCachedThreadPool()
    private val random = SecureRandom()

    @Volatile private var server: ServerSocket? = null
    private var boundHost: String? = null

    // At most this many TV connections at once. Stops a flood from using up the phone.
    private val slots = Semaphore(MAX_CONNECTIONS)

    /** Describes the picked file, or null if it cannot be read. */
    fun describe(uri: Uri, fallbackMime: String?): LocalVideo? = try {
        var name: String? = null
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0)
                size = if (c.isNull(1)) -1L else c.getLong(1)
            }
        }
        if (size <= 0) {
            resolver.openFileDescriptor(uri, "r")?.use { size = it.statSize }
        }
        val mime = (resolver.getType(uri) ?: fallbackMime)?.takeIf { it.startsWith("video/") } ?: "video/mp4"
        if (size <= 0) null else LocalVideo(uri, (name ?: "Video").take(100), mime, size)
    } catch (e: Exception) {
        null
    }

    /** Starts sharing [video] and returns the address for the TV, or null if there is no Wi-Fi address. */
    @Synchronized
    fun share(video: LocalVideo, hostAddress: String?): String? {
        val host = hostAddress ?: return null
        if (server == null || boundHost != host || server?.isClosed == true) {
            closeServer()
            // Listen on the Wi-Fi address only, not on mobile data or a hotspot.
            val fresh = ServerSocket().also {
                it.reuseAddress = true
                it.bind(InetSocketAddress(InetAddress.getByName(host), 0))
            }
            server = fresh
            boundHost = host
            pool.execute { acceptLoop(fresh) }
        }
        val s = server ?: return null
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        shared.clear() // one video at a time
        shared[token] = video
        return "http://$host:${s.localPort}/v/$token"
    }

    @Synchronized
    fun stop() {
        shared.clear()
        closeServer()
    }

    private fun closeServer() {
        try {
            server?.close()
        } catch (e: Exception) {
            // already closed
        }
        server = null
        boundHost = null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val socket = try {
                s.accept()
            } catch (e: Exception) {
                return
            }
            if (!slots.tryAcquire()) {
                try { socket.close() } catch (e: Exception) { /* ignore */ }
                continue
            }
            pool.execute {
                try {
                    handle(socket)
                } finally {
                    slots.release()
                }
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: return
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0 && headers.size < 50) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                val out = sock.getOutputStream()
                if (parts.size < 2 || (parts[0] != "GET" && parts[0] != "HEAD" && parts[0] != "OPTIONS")) {
                    respond(out, 405, "Method Not Allowed", emptyMap(), null)
                    return
                }
                if (parts[0] == "OPTIONS") {
                    respond(out, 204, "No Content", cors(), null)
                    return
                }
                val token = parts[1].substringBefore('?').removePrefix("/v/")
                val video = if (parts[1].startsWith("/v/")) shared[token] else null
                if (video == null) {
                    respond(out, 404, "Not Found", emptyMap(), null)
                    return
                }
                send(out, video, headers["range"], parts[0] == "HEAD")
            } catch (e: Exception) {
                // The TV closed the connection (normal when seeking). Nothing to do.
            }
        }
    }

    private fun send(out: OutputStream, video: LocalVideo, rangeHeader: String?, headOnly: Boolean) {
        val base = cors() + mapOf("Content-Type" to video.mimeType, "Accept-Ranges" to "bytes")
        when (val r = HttpRange.parse(rangeHeader, video.size)) {
            HttpRange.Result.Invalid ->
                respond(out, 416, "Range Not Satisfiable", base + ("Content-Range" to "bytes */${video.size}"), null)
            HttpRange.Result.Whole ->
                stream(out, video, 200, "OK", base, 0L, video.size, headOnly)
            is HttpRange.Result.Partial -> {
                val h = base + ("Content-Range" to "bytes ${r.range.start}-${r.range.end}/${video.size}")
                stream(out, video, 206, "Partial Content", h, r.range.start, r.range.length, headOnly)
            }
        }
    }

    private fun stream(
        out: OutputStream, video: LocalVideo, code: Int, text: String,
        headers: Map<String, String>, start: Long, length: Long, headOnly: Boolean,
    ) {
        val h = headers + ("Content-Length" to length.toString())
        if (headOnly) {
            respond(out, code, text, h, null)
            return
        }
        val pfd = resolver.openFileDescriptor(video.uri, "r") ?: run {
            respond(out, 404, "Not Found", emptyMap(), null)
            return
        }
        // AutoCloseInputStream closes the file exactly once (closing it twice can crash on Android 10+).
        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            val channel = input.channel
            channel.position(start)
            writeHead(out, code, text, h)
            val buffer = java.nio.ByteBuffer.allocate(64 * 1024)
            var left = length
            while (left > 0) {
                buffer.clear()
                if (left < buffer.capacity()) buffer.limit(left.toInt())
                val n = channel.read(buffer)
                if (n < 0) break
                out.write(buffer.array(), 0, n)
                left -= n
            }
            out.flush()
        }
    }

    private fun cors() = mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Allow-Headers" to "Range, Content-Type",
        "Access-Control-Expose-Headers" to "Content-Length, Content-Range, Accept-Ranges",
    )

    private fun respond(out: OutputStream, code: Int, text: String, headers: Map<String, String>, body: ByteArray?) {
        writeHead(out, code, text, headers + ("Content-Length" to (body?.size ?: 0).toString()))
        if (body != null) out.write(body)
        out.flush()
    }

    private fun writeHead(out: OutputStream, code: Int, text: String, headers: Map<String, String>) {
        val sb = StringBuilder("HTTP/1.1 $code $text\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
        return null
    }

    companion object {
        private const val MAX_CONNECTIONS = 16

        /** The phone's IPv4 address on Wi-Fi, or null when not on Wi-Fi. */
        fun wifiAddress(context: Context): String? {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return null
            val network = com.apyaar.castcore.dlna.SsdpDiscovery.findWifiNetwork(context) ?: return null
            val props = cm.getLinkProperties(network) ?: return null
            return props.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress }?.hostAddress
        }
    }
}
