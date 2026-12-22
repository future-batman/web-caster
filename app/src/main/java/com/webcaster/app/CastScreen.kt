package com.webcaster.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import com.apyaar.castcore.cast.CastHub
import com.apyaar.castcore.cast.PlaybackTarget
import com.apyaar.castcore.dlna.CastController
import com.apyaar.castcore.dlna.CastStatus
import com.apyaar.castcore.dlna.UpnpTime

/** The one screen of the app: choose a TV, choose a video on the phone, control playback. */
@Composable
fun CastScreen(hub: CastHub) {
    val dlna = hub.dlna
    val google = hub.google
    DisposableEffect(Unit) {
        google.startDiscovery()
        onDispose { google.stopDiscovery() }
    }
    LaunchedEffect(Unit) {
        if (hub.active == null && dlna.devices.isEmpty() && !dlna.isSearching) dlna.search()
    }
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // Keep permission to read the video even after the screen is closed (background casting).
            try {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // Some pickers do not allow it. Casting still works while the app is alive.
            }
            hub.castLocal(uri, null)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text("Cast to TV", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Play a video from this phone on your TV. Keep the phone on the same Wi-Fi as the TV.",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
        )

        Button(
            onClick = { if (hub.active != null) picker.launch(arrayOf("video/*")) else hub.requireTv() },
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Choose a video from this phone") }

        Spacer(Modifier.height(16.dp))

        val active = hub.active
        if (active == null) {
            TvPicker(hub)
        } else {
            Connected(active)
        }

        val message = hub.localMessage ?: active?.message ?: google.message
            ?: if (google.devices.isEmpty()) dlna.message else null
        if (message != null) {
            Text(
                message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun TvPicker(hub: CastHub) {
    val dlna = hub.dlna
    val google = hub.google
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text("Choose your TV", style = MaterialTheme.typography.titleMedium)
        if (dlna.isSearching || google.isConnecting) {
            CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            OutlinedButton(onClick = { dlna.search() }) { Text("Search again") }
        }
    }
    val nothing = google.devices.isEmpty() && dlna.devices.isEmpty()
    if (nothing && (dlna.isSearching || google.isAvailable)) {
        Text("Searching\u2026", modifier = Modifier.padding(vertical = 12.dp))
    }
    for (route in google.devices) {
        TvRow(route.name, "Google Cast") { hub.connect(route) }
        HorizontalDivider()
    }
    for (device in dlna.devices) {
        val details = listOfNotNull("DLNA", device.manufacturer, device.model).joinToString(" \u2022 ")
        TvRow(device.name, details) { hub.connect(device) }
        HorizontalDivider()
    }
    if (nothing && !dlna.isSearching) {
        if (!google.isAvailable) {
            Text(
                "Google Cast is not available on this phone (needs Google Play services).",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Diagnostics(dlna)
    }
}

@Composable
private fun Diagnostics(cast: CastController) {
    val context = LocalContext.current
    Text(
        "Still no TV? This check lists what answers on your Wi-Fi so we can see why.",
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 12.dp),
    )
    if (cast.isDiagnosing) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Text("  Checking\u2026 about 15 seconds", style = MaterialTheme.typography.bodySmall)
        }
    } else {
        OutlinedButton(onClick = { cast.diagnose() }, modifier = Modifier.padding(top = 8.dp)) {
            Text("Check network")
        }
    }
    val report = cast.report
    if (report != null) {
        Text(
            report,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
            modifier = Modifier.padding(top = 8.dp),
        )
        TextButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Web Caster report", report))
            Toast.makeText(context, "Report copied", Toast.LENGTH_SHORT).show()
        }) { Text("Copy report") }
    }
}

@Composable
private fun TvRow(name: String, details: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
    ) {
        // Device names come from the network: plain text, one line.
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (details.isNotEmpty()) {
            Text(details, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Connected(cast: PlaybackTarget) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            "Connected: ${cast.deviceName ?: "TV"}",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        OutlinedButton(onClick = { cast.disconnect() }) { Text("Disconnect") }
    }

    val status = cast.status
    val playing = status == CastStatus.PLAYING || status == CastStatus.PAUSED || status == CastStatus.LOADING
    if (!playing) {
        Text(
            "Nothing is playing. Tap \"Choose a video from this phone\".",
            modifier = Modifier.padding(vertical = 16.dp),
        )
        return
    }

    Text(
        cast.title ?: "Video",
        style = MaterialTheme.typography.bodyLarge,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 16.dp),
    )
    if (status == CastStatus.LOADING) {
        Text("Starting on the TV\u2026", style = MaterialTheme.typography.bodySmall)
    }

    // Position slider. While the finger is down we show its position, then send one seek.
    var dragging by remember { mutableStateOf<Float?>(null) }
    val duration = cast.durationMs
    val shown = dragging ?: cast.positionMs.toFloat().coerceIn(0f, maxOf(duration, 1L).toFloat())
    Slider(
        value = shown,
        onValueChange = { dragging = it },
        onValueChangeFinished = {
            dragging?.let { cast.seekTo(it.toLong()) }
            dragging = null
        },
        valueRange = 0f..maxOf(duration, 1L).toFloat(),
        enabled = duration > 0 && status != CastStatus.LOADING,
        modifier = Modifier.semantics { contentDescription = "Playback position" },
    )
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(UpnpTime.format(shown.toLong()), style = MaterialTheme.typography.bodySmall)
        Text(
            if (duration > 0) UpnpTime.format(duration) else "--:--",
            style = MaterialTheme.typography.bodySmall,
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { cast.seekBy(-10_000) }, enabled = duration > 0) { Text("\u221210 s") }
        Button(onClick = { cast.togglePlayPause() }, enabled = status != CastStatus.LOADING) {
            Text(if (status == CastStatus.PAUSED) "Play" else "Pause")
        }
        TextButton(onClick = { cast.seekBy(10_000) }, enabled = duration > 0) { Text("+10 s") }
        OutlinedButton(onClick = { cast.stopPlayback() }) { Text("Stop") }
    }

    if (cast.volume >= 0) {
        var draggingVolume by remember { mutableStateOf<Float?>(null) }
        Text("TV volume", style = MaterialTheme.typography.bodySmall)
        Slider(
            value = draggingVolume ?: cast.volume.toFloat(),
            onValueChange = { draggingVolume = it },
            onValueChangeFinished = {
                draggingVolume?.let { cast.changeVolume(it.toInt()) }
                draggingVolume = null
            },
            valueRange = 0f..100f,
            modifier = Modifier.semantics { contentDescription = "TV volume" },
        )
    }
}
