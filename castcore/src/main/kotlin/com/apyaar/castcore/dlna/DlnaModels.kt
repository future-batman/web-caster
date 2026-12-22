package com.apyaar.castcore.dlna

/** One UPnP service on a TV: its type (used in the SOAPACTION header) and the address to send commands to. */
data class UpnpService(val serviceType: String, val controlUrl: String)

/** A TV (UPnP "MediaRenderer") found on the network. */
data class DlnaDevice(
    val id: String,
    val name: String,
    val manufacturer: String?,
    val model: String?,
    val location: String,
    val avTransport: UpnpService,
    val renderingControl: UpnpService?,
)

/** What a TV answers to our SSDP search. */
data class SsdpResponse(
    val location: String,
    val usn: String?,
    val st: String?,
    val server: String? = null,
)

data class HttpResult(val code: Int, val body: String)

/** The outcome of one command sent to the TV. [error] is a sentence meant for the user. */
data class SoapResult(
    val ok: Boolean,
    val body: String = "",
    val error: String? = null,
    val errorCode: Int? = null,
)

data class PositionInfo(val positionMs: Long, val durationMs: Long)

enum class TransportState {
    PLAYING, PAUSED, STOPPED, TRANSITIONING, NO_MEDIA, UNKNOWN;

    companion object {
        fun parse(text: String?): TransportState = when (text?.trim()?.uppercase()) {
            "PLAYING" -> PLAYING
            "PAUSED_PLAYBACK", "PAUSED_RECORDING" -> PAUSED
            "STOPPED" -> STOPPED
            "TRANSITIONING" -> TRANSITIONING
            "NO_MEDIA_PRESENT" -> NO_MEDIA
            else -> UNKNOWN
        }
    }
}

/** What the phone shows about the TV connection. */
enum class CastStatus { DISCONNECTED, CONNECTED, LOADING, PLAYING, PAUSED, ERROR }
