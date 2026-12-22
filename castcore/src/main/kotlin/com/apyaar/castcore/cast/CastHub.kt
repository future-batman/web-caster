package com.apyaar.castcore.cast

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.apyaar.castcore.detection.DetectedVideo
import com.apyaar.castcore.detection.DetectionSource
import com.apyaar.castcore.detection.MediaType
import com.apyaar.castcore.local.LocalVideoServer
import com.apyaar.castcore.dlna.CastController
import com.apyaar.castcore.dlna.DlnaDevice

/**
 * Brings the two ways of casting together: Google Cast and DLNA. The phone is
 * connected to at most one TV at a time; [active] is that TV, if any.
 */
class CastHub(context: Context) {
    private val appContext = context.applicationContext
    private val localServer = LocalVideoServer(context)

    /** A problem with sending a phone video, shown in the Cast sheet. */
    var localMessage by mutableStateOf<String?>(null)
        private set

    val dlna = CastController(context)
    val google = GoogleCastController(context)

    /** The TV we are connected to right now. Reads Compose state, so screens update by themselves. */
    val active: PlaybackTarget?
        get() = when {
            google.isConnected -> google
            dlna.selected != null -> dlna
            else -> null
        }

    fun connect(route: CastRoute) {
        dlna.disconnect()
        google.connect(route)
    }

    fun connect(device: DlnaDevice) {
        google.disconnect()
        dlna.select(device)
    }

    /** Tells the user to choose a TV before choosing a video. */
    fun requireTv() {
        localMessage = "Choose your TV first (in the list below), then choose a video."
    }

    /** Sends a video file that the user picked on the phone to the connected TV. */
    fun castLocal(uri: Uri, mimeType: String?) {
        localMessage = null
        val target = active ?: run {
            localMessage = "Choose a TV first."
            return
        }
        val video = localServer.describe(uri, mimeType) ?: run {
            localMessage = "Could not read that video file."
            return
        }
        val address = LocalVideoServer.wifiAddress(appContext) ?: run {
            localMessage = "The phone must be on Wi-Fi, the same network as the TV."
            return
        }
        val url = localServer.share(video, address) ?: run {
            localMessage = "Could not start sharing the video from the phone."
            return
        }
        target.cast(
            DetectedVideo(url = url, type = MediaType.MP4, title = video.name, source = DetectionSource.NETWORK),
            null,
        )
    }

    /** Stops sharing the phone video: its address stops working. Called when casting ends. */
    fun stopLocalSharing() {
        localServer.stop()
    }

    fun destroy() {
        localServer.stop()
        google.destroy()
        dlna.destroy()
    }
}
