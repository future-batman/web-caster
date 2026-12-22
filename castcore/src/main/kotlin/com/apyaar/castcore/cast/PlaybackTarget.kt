package com.apyaar.castcore.cast

import com.apyaar.castcore.detection.DetectedVideo

/**
 * A TV that the phone is connected to and can send videos to. There are two kinds
 * today: Google Cast TVs and DLNA TVs. The screens use this one interface so they
 * do not care which kind they are talking to.
 */
interface PlaybackTarget {
    /** The TV's name, shown to the user. */
    val deviceName: String?

    val status: com.apyaar.castcore.dlna.CastStatus
    val title: String?
    val positionMs: Long

    /** 0 when unknown (for example live streams). */
    val durationMs: Long

    /** TV volume 0-100, or -1 when unknown. */
    val volume: Int

    /** A sentence for the user: the last problem or hint. */
    val message: String?

    fun cast(video: DetectedVideo, pageTitle: String?)
    fun togglePlayPause()
    fun seekTo(targetMs: Long)
    fun seekBy(deltaMs: Long)
    fun changeVolume(percent: Int)

    /** Stops the video but stays connected to the TV. */
    fun stopPlayback()

    /** Stops the video and forgets the TV. */
    fun disconnect()
}
