package com.webcaster.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.apyaar.castcore.cast.CastHub
import com.apyaar.castcore.dlna.CastStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Keeps casting alive when you leave the app or turn the screen off.
 *
 * While a video is loading, playing or paused on a TV, this service shows a notification
 * (with Pause/Play, Stop and Disconnect buttons), keeps the phone's Wi-Fi and processor
 * awake so a video shared from the phone keeps flowing, and stops itself shortly after
 * casting ends.
 */
class CastService : Service() {

    private lateinit var hub: CastHub
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var inForeground = false
    private var idleSince = 0L
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private data class Snapshot(val device: String?, val status: CastStatus?, val title: String?)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        hub = (application as App).castHub
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (action != null && !inForeground) {
            // A button was tapped on an old notification. Nothing is being cast any more.
            stopSelf()
            return START_NOT_STICKY
        }
        when (action) {
            ACTION_TOGGLE -> hub.active?.togglePlayPause()
            ACTION_STOP -> {
                hub.active?.stopPlayback()
                hub.stopLocalSharing()
            }
            ACTION_DISCONNECT -> {
                hub.active?.disconnect()
                shutDown()
                return START_NOT_STICKY
            }
        }
        if (!inForeground) {
            acquireLocks()
            showNotification(currentSnapshot())
            inForeground = true
            watch()
        }
        return START_NOT_STICKY
    }

    private fun currentSnapshot(): Snapshot {
        val active = hub.active
        return Snapshot(active?.deviceName, active?.status, active?.title)
    }

    private fun watch() {
        scope.launch {
            snapshotFlow { currentSnapshot() }.collect { snapshot ->
                showNotification(snapshot)
                val busy = snapshot.status == CastStatus.LOADING ||
                    snapshot.status == CastStatus.PLAYING ||
                    snapshot.status == CastStatus.PAUSED
                if (busy) {
                    idleSince = 0L
                } else if (idleSince == 0L) {
                    idleSince = System.currentTimeMillis()
                }
            }
        }
        scope.launch {
            while (isActive) {
                delay(CHECK_EVERY_MS)
                if (idleSince != 0L && System.currentTimeMillis() - idleSince > IDLE_GRACE_MS) {
                    shutDown()
                    return@launch
                }
            }
        }
    }

    private fun shutDown() {
        hub.stopLocalSharing()
        if (inForeground) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
        }
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    // ---- notification --------------------------------------------------------------------

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(CHANNEL_ID, "Casting to TV", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Shown while Web Caster is casting to a TV"
            nm.createNotificationChannel(channel)
        }
    }

    private fun actionIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this, requestCode,
        Intent(this, CastService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun showNotification(s: Snapshot) {
        val device = s.device ?: "your TV"
        val name = s.title ?: "video"
        val text = when (s.status) {
            CastStatus.PLAYING -> "Playing: $name"
            CastStatus.PAUSED -> "Paused: $name"
            CastStatus.LOADING -> "Starting: $name"
            CastStatus.ERROR -> "Something went wrong. Open Web Caster."
            else -> "Connected. Choose a video in Web Caster."
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Casting to $device")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(open)
        if (s.status == CastStatus.PLAYING) {
            builder.addAction(android.R.drawable.ic_media_pause, "Pause", actionIntent(ACTION_TOGGLE, 1))
        } else if (s.status == CastStatus.PAUSED) {
            builder.addAction(android.R.drawable.ic_media_play, "Play", actionIntent(ACTION_TOGGLE, 1))
        }
        if (s.status == CastStatus.PLAYING || s.status == CastStatus.PAUSED || s.status == CastStatus.LOADING) {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", actionIntent(ACTION_STOP, 2))
        }
        builder.addAction(android.R.drawable.ic_menu_revert, "Disconnect", actionIntent(ACTION_DISCONNECT, 3))

        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, builder.build(), type)
    }

    // ---- keeping the phone awake while casting ---------------------------------------------

    private fun acquireLocks() {
        try {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "webcaster:cast").apply {
                setReferenceCounted(false)
                acquire(MAX_LOCK_MS) // safety net: released by itself after a few hours
            }
            val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "webcaster:cast")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            // Locks are a bonus. Casting still works without them.
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (e: Exception) {
            // already released
        }
        wakeLock = null
        wifiLock = null
    }

    companion object {
        private const val CHANNEL_ID = "casting"
        private const val NOTIFICATION_ID = 4107
        private const val ACTION_TOGGLE = "com.webcaster.app.cast.TOGGLE"
        private const val ACTION_STOP = "com.webcaster.app.cast.STOP"
        private const val ACTION_DISCONNECT = "com.webcaster.app.cast.DISCONNECT"
        private const val IDLE_GRACE_MS = 45_000L
        private const val CHECK_EVERY_MS = 5_000L
        private const val MAX_LOCK_MS = 6L * 60 * 60 * 1000

        /** Starts background casting. Safe to call more than once. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, CastService::class.java))
            } catch (e: Exception) {
                // Android refused (the app is not in front). Casting still works while the app is open.
            }
        }
    }
}
