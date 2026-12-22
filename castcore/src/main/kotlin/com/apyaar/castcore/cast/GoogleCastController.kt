package com.apyaar.castcore.cast

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.apyaar.castcore.util.UrlUtils
import com.apyaar.castcore.detection.DetectedVideo
import com.apyaar.castcore.detection.MediaUrl
import com.apyaar.castcore.dlna.CastStatus

/**
 * Sends videos to Google Cast TVs using Google's official Cast kit and the
 * Default Media Receiver. Create and use it on the main thread.
 *
 * Finding TVs: [startDiscovery] while the Cast sheet is open. Connecting: [connect].
 * Everything after that goes through the [PlaybackTarget] methods.
 */
class GoogleCastController(context: Context) : PlaybackTarget {

    private val appContext = context.applicationContext

    // The Cast kit needs Google Play services. Without them this stays null and
    // the app simply offers no Google Cast TVs.
    private val castContext: CastContext? = try {
        CastContext.getSharedInstance(appContext)
    } catch (e: Exception) {
        null
    }
    private val router: MediaRouter? = if (castContext != null) MediaRouter.getInstance(appContext) else null
    private val selector: MediaRouteSelector = MediaRouteSelector.Builder()
        .addControlCategory(
            CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID),
        )
        .build()

    val isAvailable: Boolean get() = castContext != null

    val devices = mutableStateListOf<CastRoute>()
    private val routeInfos = HashMap<String, MediaRouter.RouteInfo>()

    var isConnecting by mutableStateOf(false)
        private set

    val isConnected: Boolean get() = deviceName != null

    override var deviceName by mutableStateOf<String?>(null)
        private set
    override var status by mutableStateOf(CastStatus.DISCONNECTED)
        private set
    override var title by mutableStateOf<String?>(null)
        private set
    override var positionMs by mutableLongStateOf(0L)
        private set
    override var durationMs by mutableLongStateOf(0L)
        private set
    override var volume by mutableIntStateOf(-1)
        private set
    override var message by mutableStateOf<String?>(null)
        private set

    private var session: CastSession? = null

    // ---- finding TVs ---------------------------------------------------------------

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = refreshRoutes()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = refreshRoutes()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = refreshRoutes()
    }

    /** Starts actively looking for Cast TVs. Call [stopDiscovery] when the list is no longer shown. */
    fun startDiscovery() {
        val r = router ?: return
        r.addCallback(selector, routeCallback, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
        refreshRoutes()
    }

    fun stopDiscovery() {
        router?.removeCallback(routeCallback)
    }

    private fun refreshRoutes() {
        val r = router ?: return
        routeInfos.clear()
        val found = r.routes
            .filter { it.matchesSelector(selector) && !it.isDefault }
            .map { route ->
                routeInfos[route.id] = route
                CastRoute(route.id, route.name)
            }
        devices.clear()
        devices.addAll(found)
    }

    /** Connects to a TV. The result arrives through the session listener below. */
    fun connect(route: CastRoute) {
        val info = routeInfos[route.id] ?: return
        message = null
        isConnecting = true
        router?.selectRoute(info)
    }

    // ---- session handling -----------------------------------------------------------

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) = Unit

        override fun onSessionStarted(s: CastSession, sessionId: String) = attach(s)

        override fun onSessionStartFailed(s: CastSession, error: Int) {
            message = "Could not connect to the TV (code $error)."
            detach()
        }

        override fun onSessionEnding(s: CastSession) = Unit

        override fun onSessionEnded(s: CastSession, error: Int) = detach()

        override fun onSessionResuming(s: CastSession, sessionId: String) = Unit

        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = attach(s)

        override fun onSessionResumeFailed(s: CastSession, error: Int) = detach()

        override fun onSessionSuspended(s: CastSession, reason: Int) = Unit
    }

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = onMediaStatus()
    }

    private val progressListener = RemoteMediaClient.ProgressListener { progress, duration ->
        positionMs = progress.coerceAtLeast(0L)
        if (duration > 0) durationMs = duration
    }

    init {
        castContext?.sessionManager?.let { manager ->
            manager.addSessionManagerListener(sessionListener, CastSession::class.java)
            manager.currentCastSession?.let { attach(it) } // a session that survived an app restart
        }
    }

    private fun attach(s: CastSession) {
        session = s
        isConnecting = false
        deviceName = s.castDevice?.friendlyName ?: "TV"
        status = CastStatus.CONNECTED
        message = null
        volume = (s.volume * 100).toInt().coerceIn(0, 100)
        s.remoteMediaClient?.let { client ->
            client.registerCallback(mediaCallback)
            client.addProgressListener(progressListener, PROGRESS_MS)
        }
    }

    private fun detach() {
        releaseClient()
        session = null
        isConnecting = false
        deviceName = null
        status = CastStatus.DISCONNECTED
        title = null
        positionMs = 0L
        durationMs = 0L
        volume = -1
    }

    private fun releaseClient() {
        session?.remoteMediaClient?.let { client ->
            client.unregisterCallback(mediaCallback)
            client.removeProgressListener(progressListener)
        }
    }

    private fun onMediaStatus() {
        val client = session?.remoteMediaClient ?: return
        val mediaStatus = client.mediaStatus ?: return
        val mapped = CastStateMapper.map(mediaStatus.playerState, mediaStatus.idleReason)
        mapped.status?.let { status = it }
        mapped.message?.let { message = it }
        val duration = client.streamDuration
        if (duration > 0) durationMs = duration
        volume = (mediaStatus.streamVolume * 100).toInt().coerceIn(0, 100)
    }

    // ---- PlaybackTarget -----------------------------------------------------------------

    override fun cast(video: DetectedVideo, pageTitle: String?) {
        val s = session ?: run {
            message = "Choose a TV first."
            return
        }
        val client = s.remoteMediaClient ?: run {
            message = "The TV is not ready yet. Try again in a moment."
            return
        }
        if (!UrlUtils.isWebUrl(video.url) || video.url.length > MediaUrl.MAX_URL_LENGTH) {
            message = "This video address cannot be sent to a TV."
            return
        }
        val name = video.displayName(pageTitle)
        title = name
        positionMs = 0L
        durationMs = 0L
        message = null
        status = CastStatus.LOADING

        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE)
        metadata.putString(MediaMetadata.KEY_TITLE, name.take(MAX_TITLE_CHARS))
        val info = MediaInfo.Builder(video.url)
            .setContentUrl(video.url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(CastMime.of(video.type))
            .setMetadata(metadata)
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(info)
            .setAutoplay(true)
            .setCurrentTime(0L)
            .build()
        client.load(request).setResultCallback { result ->
            if (!result.status.isSuccess) {
                status = CastStatus.ERROR
                message = "The TV could not start the video (code ${result.status.statusCode})."
            }
        }
    }

    override fun togglePlayPause() {
        val client = session?.remoteMediaClient ?: return
        when (status) {
            CastStatus.PLAYING -> {
                status = CastStatus.PAUSED
                client.pause()
            }
            CastStatus.PAUSED -> {
                status = CastStatus.PLAYING
                client.play()
            }
            else -> Unit
        }
    }

    override fun seekTo(targetMs: Long) {
        val client = session?.remoteMediaClient ?: return
        if (status != CastStatus.PLAYING && status != CastStatus.PAUSED) return
        val limit = if (durationMs > 0) durationMs else Long.MAX_VALUE
        val target = targetMs.coerceIn(0L, limit)
        positionMs = target
        client.seek(MediaSeekOptions.Builder().setPosition(target).build())
    }

    override fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    override fun changeVolume(percent: Int) {
        val s = session ?: return
        val level = percent.coerceIn(0, 100)
        volume = level
        try {
            s.volume = level / 100.0
        } catch (e: Exception) {
            message = "Could not change the volume."
        }
    }

    override fun stopPlayback() {
        val client = session?.remoteMediaClient ?: return
        status = CastStatus.CONNECTED
        title = null
        positionMs = 0L
        durationMs = 0L
        client.stop()
    }

    override fun disconnect() {
        castContext?.sessionManager?.endCurrentSession(true)
        detach()
    }

    /** Called when the app closes. Leaves any playing video running on the TV. */
    fun destroy() {
        stopDiscovery()
        releaseClient()
        castContext?.sessionManager?.removeSessionManagerListener(sessionListener, CastSession::class.java)
    }

    private companion object {
        const val PROGRESS_MS = 1_000L
        const val MAX_TITLE_CHARS = 100
    }
}
