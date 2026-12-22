package com.apyaar.castcore.detection

/** The kinds of video the apps can cast (see docs/PROTOCOL.md). */
enum class MediaType { MP4, HLS }

/** How a video was found. */
enum class DetectionSource {
    /** Found in a `<video>` element by the injected page script. */
    HTML5_ELEMENT,

    /** Found by looking at the requests the WebView made. */
    NETWORK,
}

/**
 * A video that can probably be cast.
 *
 * @property title page-provided title, if any. Not trusted; shown as plain text only.
 * @property pageUrl the web page the video was found on.
 * @property typeGuessed true when the type was assumed because the address has no
 *   recognisable file ending (for example a `<video src="https://cdn/abc?id=7">`).
 */
data class DetectedVideo(
    val url: String,
    val type: MediaType,
    val title: String? = null,
    val pageUrl: String? = null,
    val source: DetectionSource,
    val typeGuessed: Boolean = false,
    val detectedAt: Long = 0L,
) {
    /** A readable name: the video title, else the page title, else the file name, else the host. */
    fun displayName(pageTitle: String?): String =
        title?.takeIf { it.isNotBlank() }
            ?: pageTitle?.takeIf { it.isNotBlank() }
            ?: MediaUrl.fileName(url)
            ?: MediaUrl.host(url)
            ?: url

    /** Short label for lists, such as "MP4", "MP4 (guess)" or "HLS". */
    val typeLabel: String
        get() = when (type) {
            MediaType.MP4 -> if (typeGuessed) "MP4 (guess)" else "MP4"
            MediaType.HLS -> "HLS"
        }
}
