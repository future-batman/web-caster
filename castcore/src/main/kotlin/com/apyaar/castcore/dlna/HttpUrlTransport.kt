package com.apyaar.castcore.dlna

import android.net.Network
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Real HTTP for talking to a TV. If [network] (the Wi-Fi network) is given, requests
 * are sent over it even when mobile data is also on. Redirects are not followed, so
 * a device cannot send us to another address.
 */
class HttpUrlTransport(private val network: Network?) : HttpTransport {

    override fun get(url: String, maxBytes: Int): HttpResult =
        request(url, "GET", emptyMap(), null, maxBytes)

    override fun post(url: String, headers: Map<String, String>, body: String): HttpResult =
        request(url, "POST", headers, body, MAX_REPLY_BYTES)

    private fun request(
        url: String,
        method: String,
        headers: Map<String, String>,
        body: String?,
        maxBytes: Int,
    ): HttpResult {
        if (!UpnpUrl.isHttp(url)) throw IOException("Only http and https addresses are allowed")
        val target = URL(url)
        val connection = (network?.openConnection(target) ?: target.openConnection()) as HttpURLConnection
        try {
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.requestMethod = method
            connection.setRequestProperty("User-Agent", "Android/1.0 UPnP/1.1 APYAAR/0.2")
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }
            val code = connection.responseCode
            val stream = if (code >= 400) connection.errorStream else connection.inputStream
            val text = stream?.use { readCapped(it, maxBytes) } ?: ""
            return HttpResult(code, text)
        } finally {
            connection.disconnect()
        }
    }

    private fun readCapped(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (out.size() + n > maxBytes) throw IOException("The reply is too large")
            out.write(buffer, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val MAX_DESCRIPTION_BYTES = 512 * 1024
        private const val MAX_REPLY_BYTES = 256 * 1024
        private const val CONNECT_TIMEOUT_MS = 3_000
        private const val READ_TIMEOUT_MS = 5_000
    }
}
