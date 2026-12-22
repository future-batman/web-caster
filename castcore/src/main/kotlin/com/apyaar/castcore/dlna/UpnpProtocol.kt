package com.apyaar.castcore.dlna

import com.apyaar.castcore.detection.MediaType
import java.util.Locale

/**
 * Pure helpers for the UPnP / DLNA protocol: reading SSDP answers, building SOAP
 * commands and DIDL metadata, time formats and error texts. No Android classes,
 * so they are fully unit-tested.
 *
 * Everything a TV sends back is untrusted input from the local network.
 */

/** Addresses handed out by devices. We only talk to the device that answered. */
object UpnpUrl {
    private val ORIGIN = Regex("^(https?://[^/?#]+)([^?#]*)", RegexOption.IGNORE_CASE)

    fun isHttp(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** The host name or IP of an http(s) address, lower-case, without port. */
    fun host(url: String): String? {
        val origin = ORIGIN.find(url)?.groupValues?.get(1) ?: return null
        val authority = origin.substringAfter("://").substringAfterLast('@')
        val host = if (authority.startsWith("[")) {
            authority.substringBefore(']') + "]"
        } else {
            authority.substringBefore(':')
        }
        return host.lowercase().ifEmpty { null }
    }

    fun sameHost(a: String, b: String): Boolean {
        val ha = host(a) ?: return false
        return ha == host(b)
    }

    /**
     * Resolves a (possibly relative) address from a device description against [base].
     * Done by hand because control addresses such as `_urn:schemas-upnp-org:service:AVTransport_control`
     * are legal for devices but rejected by java.net.URI.
     */
    fun resolve(base: String, ref: String): String? {
        val r = ref.trim()
        if (r.isEmpty()) return null
        if (isHttp(r)) return r
        val m = ORIGIN.find(base) ?: return null
        val origin = m.groupValues[1]
        val path = m.groupValues[2]
        return if (r.startsWith("/")) origin + r else origin + path.substringBeforeLast('/', "") + "/" + r
    }
}

object SsdpParser {
    const val MAX_PACKET_CHARS = 4096

    /** Reads an SSDP search answer ("HTTP/1.1 200 OK" with a LOCATION header). Null for anything else. */
    fun parseResponse(text: String): SsdpResponse? {
        if (text.length > MAX_PACKET_CHARS) return null
        val lines = text.split("\r\n", "\n")
        val first = lines.firstOrNull()?.trim()?.uppercase() ?: return null
        if (!first.startsWith("HTTP/1.1 200") && !first.startsWith("HTTP/1.0 200")) return null
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val i = line.indexOf(':')
            if (i <= 0) continue
            headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val location = headers["location"] ?: return null
        if (!UpnpUrl.isHttp(location)) return null
        val server = headers["server"]?.filterNot { it.isISOControl() }?.take(100)
        return SsdpResponse(location = location, usn = headers["usn"], st = headers["st"], server = server)
    }

    /** The search message we multicast to find TVs. */
    fun searchMessage(searchTarget: String, maxWaitSeconds: Int = 2): String =
        "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: $maxWaitSeconds\r\n" +
            "ST: $searchTarget\r\n" +
            "USER-AGENT: Android/1.0 UPnP/1.1 APYAAR/0.2\r\n\r\n"
}

object XmlEscape {
    /** Escapes text for use inside XML, and drops control characters. */
    fun escape(s: String): String = buildString {
        for (c in s) {
            when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '"' -> append("&quot;")
                c == '\'' -> append("&apos;")
                c.isISOControl() && c != '\n' && c != '\t' && c != '\r' -> Unit
                else -> append(c)
            }
        }
    }
}

object Soap {
    /** A SOAP request body. Argument order matters to TVs, so it is kept as given. */
    fun envelope(serviceType: String, action: String, args: List<Pair<String, String>>): String {
        val body = args.joinToString("") { (name, value) -> "<$name>${XmlEscape.escape(value)}</$name>" }
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"${XmlEscape.escape(serviceType)}\">$body</u:$action></s:Body></s:Envelope>"
    }

    fun actionHeader(serviceType: String, action: String): String = "\"$serviceType#$action\""
}

/** The "what is this video" description a TV wants together with the address. */
object Didl {
    const val MAX_TITLE_CHARS = 100

    fun mimeFor(type: MediaType): String =
        if (type == MediaType.HLS) "application/vnd.apple.mpegurl" else "video/mp4"

    fun build(url: String, title: String?, type: MediaType): String {
        val name = XmlEscape.escape(title?.trim()?.take(MAX_TITLE_CHARS)?.ifBlank { null } ?: "Video")
        return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
            "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
            "<dc:title>$name</dc:title>" +
            "<upnp:class>object.item.videoItem</upnp:class>" +
            "<res protocolInfo=\"http-get:*:${mimeFor(type)}:DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01700000000000000000000000000000\">" +
            "${XmlEscape.escape(url)}</res></item></DIDL-Lite>"
    }
}

object UpnpTime {
    /** `H:MM:SS`, the format UPnP uses for positions. */
    fun format(ms: Long): String {
        val total = ms.coerceAtLeast(0L) / 1000
        return "%d:%02d:%02d".format(Locale.ROOT, total / 3600, (total % 3600) / 60, total % 60)
    }

    /** Reads `H:MM:SS` or `H:MM:SS.fff`. Null for "NOT_IMPLEMENTED", blanks and nonsense. */
    fun parse(text: String?): Long? {
        val t = text?.trim().orEmpty()
        if (t.isEmpty() || t.startsWith("-") || t.startsWith("+")) return null
        val parts = t.split(':')
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val s = parts[2].substringBefore('.').toLongOrNull() ?: return null
        if (h < 0 || m < 0 || s < 0) return null
        return ((h * 60 + m) * 60 + s) * 1000
    }
}

object UpnpErrors {
    /** A sentence for the user from a UPnP error code, the TV's own text, or the HTTP status. */
    fun describe(code: Int?, description: String?, httpCode: Int): String = when (code) {
        714, 715 -> "The TV does not support this kind of video."
        716 -> "The TV could not open the video link."
        701, 702, 711 -> "The TV cannot do that right now."
        402 -> "The TV did not accept the request."
        501 -> "The TV reported that the action failed."
        else -> {
            val text = description?.filterNot { it.isISOControl() }?.trim()?.take(80)
            if (!text.isNullOrEmpty()) "The TV said: $text" else "The TV returned an error (HTTP $httpCode)."
        }
    }
}
