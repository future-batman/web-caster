package com.apyaar.castcore.detection

import com.apyaar.castcore.util.UrlUtils

/** The result of looking at a `<video>` element's address. */
data class ClassifiedMedia(val type: MediaType, val guessed: Boolean)

/**
 * Decides whether an address is a video we can cast, and builds the key used to
 * avoid listing the same video twice. Pure Kotlin so it is easy to unit-test.
 *
 * Only http and https addresses are ever accepted. `blob:`, `data:`, `file:`
 * and friends cannot be played by another device and are rejected.
 * No DRM or access control is touched: we only look at addresses.
 */
object MediaUrl {
    /** Same limit as docs/PROTOCOL.md section 5. */
    const val MAX_URL_LENGTH = 4096

    /** File endings that are video but not supported by this app (yet). */
    private val UNSUPPORTED_EXTENSIONS = setOf(
        "webm", "mkv", "ogv", "mov", "avi", "flv", "wmv", "ts", "mpd", "m4s", "f4v", "3gp",
    )

    private data class Parts(val scheme: String, val host: String, val rest: String)

    /** Splits `scheme://host/path?query#fragment` into scheme, host and path+query. */
    private fun split(url: String): Parts? {
        val t = url.trim()
        val idx = t.indexOf("://")
        if (idx <= 0) return null
        val scheme = t.substring(0, idx).lowercase()
        val afterScheme = t.substring(idx + 3).substringBefore('#')
        val authEnd = afterScheme.indexOfFirst { it == '/' || it == '?' }
        val authority = if (authEnd < 0) afterScheme else afterScheme.substring(0, authEnd)
        val rest = if (authEnd < 0) "" else afterScheme.substring(authEnd)
        val host = authority.substringAfterLast('@').lowercase()
        if (host.isEmpty()) return null
        return Parts(scheme, host, rest)
    }

    private fun extensionOf(path: String): String {
        val name = path.substringAfterLast('/')
        return if (name.contains('.')) name.substringAfterLast('.').lowercase() else ""
    }

    /** MP4 or HLS (.m3u8) judged by the file ending, or null if it is neither. */
    fun classify(url: String): MediaType? {
        if (url.length > MAX_URL_LENGTH || !UrlUtils.isWebUrl(url)) return null
        val parts = split(url) ?: return null
        return when (extensionOf(parts.rest.substringBefore('?'))) {
            "mp4" -> MediaType.MP4
            "m3u8" -> MediaType.HLS
            else -> null
        }
    }

    /**
     * Classifies the address of a `<video>` or `<source>` element. These often have
     * no file ending, so the `type` attribute ([mime]) is used, and as a last resort
     * the video is assumed to be MP4 and marked as a guess.
     */
    fun classifyElement(url: String, mime: String): ClassifiedMedia? {
        if (url.length > MAX_URL_LENGTH || !UrlUtils.isWebUrl(url)) return null
        val parts = split(url) ?: return null
        classify(url)?.let { return ClassifiedMedia(it, guessed = false) }
        if (extensionOf(parts.rest.substringBefore('?')) in UNSUPPORTED_EXTENSIONS) return null
        val m = mime.trim().lowercase()
        return when {
            m.contains("mpegurl") -> ClassifiedMedia(MediaType.HLS, guessed = false)
            m == "video/mp4" -> ClassifiedMedia(MediaType.MP4, guessed = false)
            m.startsWith("video/") || m.startsWith("audio/") -> null // webm, ogg, ... not supported
            else -> ClassifiedMedia(MediaType.MP4, guessed = true)
        }
    }

    /**
     * Two addresses with the same key are the same video. The fragment (#...) is
     * ignored and the host is compared without upper/lower case; the path and the
     * query are kept exactly, because the query often selects the video.
     */
    fun dedupeKey(url: String): String? {
        val parts = split(url) ?: return null
        return "${parts.scheme}://${parts.host}${parts.rest}"
    }

    /** The host (and port) of an address, for display. */
    fun host(url: String): String? = split(url)?.host

    /** The last path segment, such as `movie.mp4`, or null if there is none. */
    fun fileName(url: String): String? {
        val parts = split(url) ?: return null
        val name = parts.rest.substringBefore('?').substringAfterLast('/')
        return name.takeIf { it.isNotBlank() }
    }
}
