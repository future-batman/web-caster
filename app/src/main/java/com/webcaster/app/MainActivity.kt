@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.webcaster.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.apyaar.castcore.cast.CastHub
import com.apyaar.castcore.detection.*
import com.apyaar.castcore.dlna.CastStatus
import kotlinx.coroutines.delay
import org.json.JSONArray

class MainActivity : ComponentActivity() {
    private var batteryUnrestricted by mutableStateOf(true)

    // Checked on every return to the app, including from the system's battery dialog.
    override fun onResume() {
        super.onResume()
        batteryUnrestricted = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }

    /** Asks Android to set this app's battery use to "Unrestricted". */
    @SuppressLint("BatteryLife")
    private fun allowBackgroundBattery() {
        val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, android.net.Uri.parse("package:$packageName"))
        // Some phones lack the dialog: open the app's settings page instead.
        runCatching { startActivity(ask) }.onFailure {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        val hub = (application as App).castHub
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
            Column {
                if (!batteryUnrestricted) BatteryBanner(::allowBackgroundBattery)
                Box(Modifier.weight(1f)) { Browser(hub) }
            }
        } } }
    }
}

@Composable
private fun BatteryBanner(onAllow: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "To keep casting with the screen off, allow unrestricted battery use.",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onAllow) { Text("Allow") }
    }
}

/** Lists the addresses of the <video> tags on the page. */
private const val FIND_VIDEOS =
    "(function(){return Array.from(document.querySelectorAll('video,video source'))" +
    ".map(function(v){return [v.currentSrc||v.src||'', v.type||'']})})()"

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun Browser(hub: CastHub) {
    val context = LocalContext.current
    var address by remember { mutableStateOf("") }
    var canGoBack by remember { mutableStateOf(false) }
    var showTv by remember { mutableStateOf(false) }
    var showVideos by remember { mutableStateOf(false) }
    val videos = remember { mutableStateListOf<DetectedVideo>() }

    fun found(url: String, type: MediaType, guessed: Boolean) {
        if (videos.none { it.url == url }) {
            videos.add(DetectedVideo(url, type, source = DetectionSource.NETWORK, typeGuessed = guessed))
        }
    }

    val web = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String, icon: Bitmap?) {
                    videos.clear()
                    address = url
                }
                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    address = url
                    canGoBack = view.canGoBack()
                }
                // Block "open in another app" links.
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                    request.url.scheme !in listOf("http", "https")
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url.toString()
                    MediaUrl.classify(url)?.let { type -> view.post { found(url, type, false) } }
                    return null
                }
            }
            loadUrl("https://www.google.com")
        }
    }

    // Check the page for videos every 2 seconds.
    LaunchedEffect(Unit) {
        while (true) {
            web.evaluateJavascript(FIND_VIDEOS) { json ->
                runCatching {
                    val list = JSONArray(json)
                    for (i in 0 until list.length()) {
                        val item = list.getJSONArray(i)
                        val url = item.getString(0)
                        MediaUrl.classifyElement(url, item.getString(1))?.let { found(url, it.type, it.guessed) }
                    }
                }
            }
            delay(2000)
        }
    }

    // Start background mode when something begins playing on the TV.
    val status = hub.active?.status
    val busy = status == CastStatus.LOADING || status == CastStatus.PLAYING || status == CastStatus.PAUSED
    LaunchedEffect(busy) { if (busy) CastService.start(context) }

    BackHandler(enabled = canGoBack) { web.goBack() }

    fun go() {
        val text = address.trim()
        web.loadUrl(
            when {
                text.startsWith("http://") || text.startsWith("https://") -> text
                "." in text && " " !in text -> "https://$text"
                else -> "https://www.google.com/search?q=" + android.net.Uri.encode(text)
            }
        )
    }

    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = address,
            onValueChange = { address = it },
            placeholder = { Text("Search or type a website") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { go() }),
            modifier = Modifier.fillMaxWidth().padding(8.dp),
        )
        AndroidView(factory = { web }, modifier = Modifier.weight(1f).fillMaxWidth())
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            Button(onClick = { showVideos = true }) { Text("Videos found (${videos.size})") }
            OutlinedButton(onClick = { showTv = true }) { Text(hub.active?.deviceName ?: "Choose TV") }
        }
    }

    if (showVideos) ModalBottomSheet(onDismissRequest = { showVideos = false }) {
        Column(Modifier.padding(16.dp)) {
            if (videos.isEmpty()) Text("No video yet. Press play on the website, then look again.")
            for (video in videos.takeLast(8)) {
                Text(
                    "${video.typeLabel}: ${video.displayName(null)}",
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth().clickable {
                        showVideos = false
                        hub.active?.cast(video, web.title)
                        showTv = true
                    }.padding(vertical = 14.dp),
                )
            }
        }
    }
    if (showTv) ModalBottomSheet(onDismissRequest = { showTv = false }) { CastScreen(hub) }
}
