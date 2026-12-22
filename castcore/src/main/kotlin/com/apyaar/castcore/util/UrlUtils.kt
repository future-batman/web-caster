package com.apyaar.castcore.util

import java.net.URLEncoder

/**
 * Turns what the user types in the address bar into a safe URL.
 *
 * Pure Kotlin on purpose (no Android classes) so it can be unit-tested quickly.
 * Only http and https pages are ever loaded. Anything else, such as
 * `javascript:` or `file:`, is treated as plain search text.
 */
object UrlUtils {
    const val HOME_URL = "https://duckduckgo.com/"
    private const val SEARCH_URL = "https://duckduckgo.com/?q="

    /** True for http:// and https:// addresses only. */
    fun isWebUrl(url: String): Boolean {
        val s = url.trim().lowercase()
        return s.startsWith("http://") || s.startsWith("https://")
    }

    /** Converts address-bar input into a URL to load. */
    fun toUrl(input: String): String {
        val text = input.trim()
        if (text.isEmpty()) return HOME_URL
        val hasSpace = text.any { it.isWhitespace() }
        return when {
            isWebUrl(text) && !hasSpace -> text
            !hasSpace && looksLikeHost(text) -> "https://$text"
            else -> SEARCH_URL + URLEncoder.encode(text, "UTF-8")
        }
    }

    /** True for things like `example.com`, `example.com/path`, `localhost:8080`, `192.168.1.5`. */
    private fun looksLikeHost(text: String): Boolean {
        if (text.contains("://")) return false // some other scheme, e.g. ftp://
        val hostPort = text.substringBefore('/').substringBefore('?').substringBefore('#')
        val host: String
        if (hostPort.contains(':')) {
            val port = hostPort.substringAfter(':')
            if (port.isEmpty() || port.length > 5 || !port.all { it.isDigit() }) return false
            host = hostPort.substringBefore(':')
        } else {
            host = hostPort
        }
        if (host.isEmpty()) return false
        if (host.equals("localhost", ignoreCase = true)) return true
        if (host.startsWith('.') || host.endsWith('.')) return false
        if (!host.all { it.isLetterOrDigit() || it == '-' || it == '.' }) return false
        val labels = host.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() }) return false
        val last = labels.last()
        val isIpv4 = labels.size == 4 && labels.all { l -> l.isNotEmpty() && l.all { it.isDigit() } }
        return isIpv4 || (last.length >= 2 && last.all { it.isLetter() })
    }
}
