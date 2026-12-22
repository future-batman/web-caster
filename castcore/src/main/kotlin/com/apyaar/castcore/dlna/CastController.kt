package com.apyaar.castcore.dlna

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.apyaar.castcore.util.UrlUtils
import com.apyaar.castcore.cast.PlaybackTarget
import com.apyaar.castcore.detection.DetectedVideo
import com.apyaar.castcore.detection.MediaUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Everything the phone knows about casting to a TV over DLNA: the TVs found, the
 * selected TV, and what it is playing. The screens read the state fields; they
 * call the commands. Create and use it on the main thread.
 */
class CastController(context: Context) : PlaybackTarget {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val devices = mutableStateListOf<DlnaDevice>()

    override val deviceName: String? get() = selected?.name

    var isSearching by mutableStateOf(false)
        private set
    var selected by mutableStateOf<DlnaDevice?>(null)
        private set
    override var status by mutableStateOf(CastStatus.DISCONNECTED)
        private set
    override var title by mutableStateOf<String?>(null)
        private set
    override var positionMs by mutableLongStateOf(0L)
        private set

    /** 0 when the TV does not report a length (for example live streams). */
    override var durationMs by mutableLongStateOf(0L)
        private set

    /** TV volume 0-100, or -1 when unknown. */
    override var volume by mutableIntStateOf(-1)
        private set

    /** The text of the last "Check network" report, or null. */
    var report by mutableStateOf<String?>(null)
        private set
    var isDiagnosing by mutableStateOf(false)
        private set

    /** A sentence for the user: the last problem or hint. */
    override var message by mutableStateOf<String?>(null)
        private set

    private var client: UpnpClient? = null
    private var searchJob: Job? = null
    private var pollJob: Job? = null

    // ---- finding and choosing a TV -------------------------------------------

    fun search() {
        if (isSearching) return
        searchJob = scope.launch {
            isSearching = true
            message = null
            try {
                val wifi = SsdpDiscovery.findWifiNetwork(appContext)
                // Search over Wi-Fi first. If nothing answers (some phones handle multicast
                // badly on a bound network), try the phone's default connection as well.
                val searched = withContext(Dispatchers.IO) {
                    val first = try {
                        collectHits(wifi, SsdpDiscovery.DEFAULT_TARGETS)
                    } catch (e: java.io.IOException) {
                        emptyList()
                    }
                    if (first.isNotEmpty() || wifi == null) wifi to first else null to collectHits(null, SsdpDiscovery.DEFAULT_TARGETS)
                }
                val network = searched.first
                val hits = searched.second
                val transport = HttpUrlTransport(network)
                val found = hits
                    .distinctBy { it.response.location }
                    .filter { UpnpUrl.sameHost(it.response.location, "http://${it.senderIp}") }
                    .map { hit -> async(Dispatchers.IO) { describe(hit, transport) } }
                    .awaitAll()
                    .filterNotNull()
                for (device in found) {
                    if (devices.none { it.id == device.id }) devices.add(device)
                }
                if (devices.isEmpty()) {
                    message = "No TV found. Make sure the TV is on and on the same Wi-Fi as this phone."
                }
            } catch (e: Exception) {
                message = "Searching failed. Check that Wi-Fi is on."
            } finally {
                isSearching = false
            }
        }
    }

    private fun collectHits(network: android.net.Network?, targets: List<String>): List<SsdpHit> {
        val hits = ArrayList<SsdpHit>()
        SsdpDiscovery(appContext, network).search(
            durationMs = SEARCH_MS,
            keepGoing = { scope.isActive },
            targets = targets,
            onHit = { hits.add(it) },
        )
        return hits
    }

    /**
     * "Check network": lists everything that answers on the network (both over Wi-Fi and over the
     * default connection) and what each device offers, so we can see why a TV is or is not found.
     */
    fun diagnose() {
        if (isDiagnosing) return
        scope.launch {
            isDiagnosing = true
            report = null
            try {
                report = withContext(Dispatchers.IO) { buildReport() }
            } finally {
                isDiagnosing = false
            }
        }
    }

    private fun buildReport(): String {
        val out = StringBuilder()
        val wifi = SsdpDiscovery.findWifiNetwork(appContext)
        out.appendLine("APYAAR network check")
        out.appendLine("Wi-Fi network found: ${wifi != null}")
        val routes = if (wifi != null) listOf("over Wi-Fi" to wifi, "default route" to null) else listOf("default route" to null)
        for ((label, network) in routes) {
            val hits = try {
                collectHits(network, SsdpDiscovery.ALL_TARGETS + SsdpDiscovery.DEFAULT_TARGETS.take(2))
            } catch (e: Exception) {
                out.appendLine("[$label] search failed: ${e.javaClass.simpleName}")
                continue
            }
            val byLocation = hits.distinctBy { it.response.location }
            out.appendLine("[$label] ${hits.size} replies from ${hits.map { it.senderIp }.distinct().size} devices")
            val transport = HttpUrlTransport(network)
            for (hit in byLocation.take(MAX_REPORT_DEVICES)) {
                out.appendLine("- ${hit.senderIp} st=${hit.response.st ?: "?"} server=${hit.response.server ?: "?"}")
                val summary = try {
                    val reply = transport.get(hit.response.location, HttpUrlTransport.MAX_DESCRIPTION_BYTES)
                    if (reply.code in 200..299) DeviceSummary.of(reply.body) else "description HTTP ${reply.code}"
                } catch (e: Exception) {
                    "description not readable"
                }
                out.appendLine("    $summary")
            }
        }
        return out.toString().trim()
    }

    private fun describe(hit: SsdpHit, transport: HttpTransport): DlnaDevice? = try {
        val reply = transport.get(hit.response.location, HttpUrlTransport.MAX_DESCRIPTION_BYTES)
        if (reply.code in 200..299) DeviceDescriptionParser.parse(reply.body, hit.response.location) else null
    } catch (e: Exception) {
        null
    }

    fun select(device: DlnaDevice) {
        if (selected?.id != device.id) {
            pollJob?.cancel()
            resetPlayback()
        }
        selected = device
        val c = UpnpClient(device, HttpUrlTransport(SsdpDiscovery.findWifiNetwork(appContext)))
        client = c
        if (status == CastStatus.DISCONNECTED || status == CastStatus.ERROR) status = CastStatus.CONNECTED
        message = null
        scope.launch {
            val v = withContext(Dispatchers.IO) { c.volume() }
            if (client === c) volume = v ?: -1
        }
    }

    /** Stops what the TV is playing (best effort) and forgets the TV. */
    override fun disconnect() {
        val c = client
        pollJob?.cancel()
        if (c != null && (status == CastStatus.PLAYING || status == CastStatus.PAUSED || status == CastStatus.LOADING)) {
            scope.launch(Dispatchers.IO) { c.stop() }
        }
        client = null
        selected = null
        volume = -1
        resetPlayback()
        status = CastStatus.DISCONNECTED
        message = null
    }

    // ---- playing ------------------------------------------------------------------

    override fun cast(video: DetectedVideo, pageTitle: String?) {
        val c = client ?: run {
            message = "Choose a TV first."
            return
        }
        if (!UrlUtils.isWebUrl(video.url) || video.url.length > MediaUrl.MAX_URL_LENGTH) {
            message = "This video address cannot be sent to a TV."
            return
        }
        val name = video.displayName(pageTitle)
        pollJob?.cancel()
        title = name
        positionMs = 0L
        durationMs = 0L
        message = null
        status = CastStatus.LOADING
        val startedAt = SystemClock.elapsedRealtime()
        pollJob = scope.launch {
            val problem = withContext(Dispatchers.IO) { startPlayback(c, video, name) }
            if (problem != null) {
                status = CastStatus.ERROR
                message = problem
                return@launch
            }
            pollLoop(c, startedAt)
        }
    }

    /** Blocking. Returns a sentence describing the problem, or null if the TV accepted the video. */
    private fun startPlayback(c: UpnpClient, video: DetectedVideo, name: String): String? {
        c.stop() // Some TVs only accept a new video after a stop. Errors here do not matter.
        Thread.sleep(300)
        val set = c.setUri(video.url, name, video.type)
        if (!set.ok) return set.error
        var play = c.play()
        if (!play.ok) {
            Thread.sleep(1_000) // The TV may still be switching to the new video.
            play = c.play()
        }
        return if (play.ok) null else play.error
    }

    private suspend fun CoroutineScope.pollLoop(c: UpnpClient, startedAt: Long) {
        var failures = 0
        var hasPlayed = false
        while (isActive) {
            delay(POLL_MS)
            val state = withContext(Dispatchers.IO) { c.transportState() }
            val position = withContext(Dispatchers.IO) { c.positionInfo() }
            if (state == null && position == null) {
                failures++
                if (failures >= MAX_POLL_FAILURES) {
                    status = CastStatus.ERROR
                    message = "Lost contact with the TV."
                    return
                }
                continue
            }
            failures = 0
            if (position != null) {
                positionMs = position.positionMs
                durationMs = position.durationMs
            }
            when (state) {
                TransportState.PLAYING -> {
                    hasPlayed = true
                    status = CastStatus.PLAYING
                }
                TransportState.PAUSED -> status = CastStatus.PAUSED
                TransportState.TRANSITIONING ->
                    if (status != CastStatus.PLAYING && status != CastStatus.PAUSED) status = CastStatus.LOADING
                TransportState.STOPPED, TransportState.NO_MEDIA -> {
                    if (hasPlayed) {
                        status = CastStatus.CONNECTED
                        message = "Playback finished."
                        return
                    }
                    if (SystemClock.elapsedRealtime() - startedAt > START_TIMEOUT_MS) {
                        status = CastStatus.ERROR
                        message = "The TV did not start the video. It may not support this link. " +
                            "Links starting with https often fail on TVs; an http link or another video may work."
                        return
                    }
                }
                else -> Unit
            }
        }
    }

    override fun togglePlayPause() {
        val c = client ?: return
        when (status) {
            CastStatus.PLAYING -> {
                status = CastStatus.PAUSED
                command { c.pause() }
            }
            CastStatus.PAUSED -> {
                status = CastStatus.PLAYING
                command { c.play() }
            }
            else -> Unit
        }
    }

    override fun seekTo(targetMs: Long) {
        val c = client ?: return
        if (status != CastStatus.PLAYING && status != CastStatus.PAUSED) return
        val limit = if (durationMs > 0) durationMs else Long.MAX_VALUE
        val target = targetMs.coerceIn(0L, limit)
        positionMs = target
        command { c.seek(target) }
    }

    override fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    /** TV volume, 0-100. */
    override fun changeVolume(percent: Int) {
        val c = client ?: return
        volume = percent.coerceIn(0, 100)
        command { c.setVolume(volume) }
    }

    /** Stops the video on the TV but stays connected to it. */
    override fun stopPlayback() {
        val c = client ?: return
        pollJob?.cancel()
        resetPlayback()
        status = CastStatus.CONNECTED
        command { c.stop() }
    }

    fun destroy() {
        scope.cancel()
    }

    // ---- internals ------------------------------------------------------------------

    private fun resetPlayback() {
        title = null
        positionMs = 0L
        durationMs = 0L
    }

    /** Runs one command in the background and shows its error, if any. */
    private fun command(block: () -> SoapResult) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { block() }
            if (!result.ok) message = result.error
        }
    }

    private companion object {
        const val SEARCH_MS = 4_000L
        const val POLL_MS = 1_000L
        const val MAX_POLL_FAILURES = 5
        const val MAX_REPORT_DEVICES = 12
        const val START_TIMEOUT_MS = 15_000L
    }
}
