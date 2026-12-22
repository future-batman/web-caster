package com.apyaar.castcore.cast

import com.google.android.gms.cast.MediaStatus
import com.apyaar.castcore.detection.MediaType
import com.apyaar.castcore.dlna.CastStatus

/** A Google Cast TV found on the network. */
data class CastRoute(val id: String, val name: String)

/** The content types the Google Cast receiver expects. */
object CastMime {
    fun of(type: MediaType): String = when (type) {
        MediaType.MP4 -> "video/mp4"
        MediaType.HLS -> "application/x-mpegURL"
    }
}

/** Turns the receiver's player state into what the phone shows. Pure, so it is unit-tested. */
object CastStateMapper {
    /** [status] is null when the update should be ignored. */
    data class Mapped(val status: CastStatus?, val message: String? = null)

    const val ERROR_TEXT =
        "The TV could not play this video. If it is an HLS (.m3u8) video, the Google Cast player needs the " +
            "website to allow it; an MP4 video usually works."

    fun map(playerState: Int, idleReason: Int): Mapped = when (playerState) {
        MediaStatus.PLAYER_STATE_PLAYING -> Mapped(CastStatus.PLAYING)
        MediaStatus.PLAYER_STATE_PAUSED -> Mapped(CastStatus.PAUSED)
        MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> Mapped(CastStatus.LOADING)
        MediaStatus.PLAYER_STATE_IDLE -> when (idleReason) {
            MediaStatus.IDLE_REASON_FINISHED -> Mapped(CastStatus.CONNECTED, "Playback finished.")
            MediaStatus.IDLE_REASON_ERROR -> Mapped(CastStatus.ERROR, ERROR_TEXT)
            else -> Mapped(null)
        }
        else -> Mapped(null)
    }
}
