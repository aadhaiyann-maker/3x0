package com.threexocast.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import fi.iki.elonen.NanoHTTPD
import java.io.InputStream
import java.net.NetworkInterface

// 3XO Cast receiver prototype; local playback remains available without a network receiver.
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ThreeXOCastApp(intent?.getStringExtra(Intent.EXTRA_TEXT)) }
    }
}

private class PassengerVideoServer(
    private val appContext: Context,
    private val selectedVideo: () -> Uri?,
    private val youtubeVideoId: () -> String?
) : NanoHTTPD("0.0.0.0", 8765) {

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "GET only")
        }
        if (session.uri == "/youtube") {
            val videoId = youtubeVideoId()
                ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Share a YouTube link to 3XO Cast first")
            val page = """
                <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>3XO Cast YouTube</title><style>
                body{margin:0;background:#101318;color:#fff;font:16px system-ui;text-align:center}
                main{padding:12px}iframe{width:100%;aspect-ratio:16/9;border:0}
                </style></head><body><main><h2>3XO Cast</h2><p>YouTube playback — use only while parked</p>
                <iframe src="https://www.youtube-nocookie.com/embed/$videoId?playsinline=1&rel=0"
                title="YouTube video" allow="autoplay; encrypted-media; picture-in-picture"
                referrerpolicy="strict-origin-when-cross-origin" allowfullscreen></iframe></main></body></html>
            """.trimIndent()
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
        }
        if (session.uri == "/mirror") {
            val page = """
                <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>3XO Cast Screen Mirror</title><style>
                html,body{margin:0;background:#000;width:100%;height:100%;overflow:hidden}
                img{width:100vw;height:100vh;object-fit:contain}
                </style></head><body><img id="screen" src="/screen"><script>
                const img=document.getElementById('screen');
                setInterval(()=>{img.src='/screen?t='+Date.now()},350);
                </script></body></html>
            """.trimIndent()
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
        }
        if (session.uri == "/screen") {
            val frame = ScreenCaptureService.latestJpeg
                ?: return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT, "Screen capture is waiting for permission")
            val response = newFixedLengthResponse(Response.Status.OK, "image/jpeg", frame.inputStream(), frame.size.toLong())
            response.addHeader("Cache-Control", "no-store, no-cache, must-revalidate")
            return response
        }
        if (session.uri == "/") {
            val page = """
                <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
                <title>3XO Cast Receiver</title><style>
                body{margin:0;background:#101318;color:#fff;font:16px system-ui;text-align:center}
                main{padding:18px}video{width:100%;max-height:82vh;background:#000}
                </style></head><body><main><h2>3XO Cast</h2><p>Passenger video receiver</p>
                <video controls autoplay playsinline src="/video"></video></main></body></html>
            """.trimIndent()
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", page)
        }
        if (session.uri != "/video") {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Not found")
        }
        val uri = selectedVideo()
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Choose a video in 3XO Cast first")
        return try {
            val afd = appContext.contentResolver.openAssetFileDescriptor(uri, "r")
                ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Video unavailable")
            val total = afd.length
            val mime = appContext.contentResolver.getType(uri) ?: "video/mp4"
            val range = session.headers["range"]
            if (range != null && total > 0) {
                val requested = range.removePrefix("bytes=").split("-")
                val start = requested.getOrNull(0)?.toLongOrNull() ?: 0L
                val end = requested.getOrNull(1)?.toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
                if (start >= total || end < start) {
                    afd.close()
                    return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "Invalid range")
                }
                val stream = afd.createInputStream()
                stream.skipFully(start)
                val response = newFixedLengthResponse(
                    Response.Status.PARTIAL_CONTENT, mime, stream, end - start + 1
                )
                response.addHeader("Accept-Ranges", "bytes")
                response.addHeader("Content-Range", "bytes $start-$end/$total")
                response.addHeader("Cache-Control", "no-store")
                response
            } else {
                val stream = afd.createInputStream()
                val response = if (total > 0) {
                    newFixedLengthResponse(Response.Status.OK, mime, stream, total)
                } else {
                    newChunkedResponse(Response.Status.OK, mime, stream)
                }
                response.addHeader("Accept-Ranges", "bytes")
                response.addHeader("Cache-Control", "no-store")
                response
            }
        } catch (e: Exception) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Unable to stream this video")
        }
    }

    private fun InputStream.skipFully(count: Long) {
        var remaining = count
        while (remaining > 0) {
            val skipped = skip(remaining)
            if (skipped <= 0) {
                if (read() == -1) break
                remaining--
            } else remaining -= skipped
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThreeXOCastApp(sharedText: String?) {
    val context = LocalContext.current
    var selectedUri by remember { mutableStateOf<Uri?>(null) }
    var selectedName by remember { mutableStateOf("No video selected") }
    var youtubeId by remember { mutableStateOf(extractYouTubeId(sharedText.orEmpty())) }
    var receiverUrl by remember { mutableStateOf<String?>(null) }
    var serverMessage by remember { mutableStateOf("Receiver is stopped") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            selectedUri = uri
            selectedName = uri.lastPathSegment?.substringAfterLast('/') ?: "Selected video"
        }
    }
    val player = remember { ExoPlayer.Builder(context).build() }
    var server by remember { mutableStateOf<PassengerVideoServer?>(null) }
    val screenCaptureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK && result.data != null) {
            val captureIntent = Intent(context, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenCaptureService.EXTRA_DATA, result.data)
            }
            if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(captureIntent) else context.startService(captureIntent)
            runCatching {
                if (server == null) {
                    val newServer = PassengerVideoServer(context.applicationContext, { selectedUri }, { youtubeId })
                    newServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                    server = newServer
                }
                val ip = findLocalIpv4()
                if (ip != null) {
                    receiverUrl = "http://$ip:8765/mirror"
                    serverMessage = "Screen mirror is ready on the local network. Keep the phone awake."
                } else serverMessage = "Screen capture started, but no Wi-Fi/hotspot address was found."
            }.onFailure { serverMessage = "Could not start screen receiver: ${it.message ?: "unknown error"}" }
        } else serverMessage = "Screen sharing permission was not granted."
    }

    LaunchedEffect(selectedUri) {
        selectedUri?.let { uri ->
            player.setMediaItem(MediaItem.fromUri(uri))
            player.prepare()
            player.playWhenReady = false
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            runCatching { server?.stop() }
            player.release()
        }
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("3XO Cast", style = MaterialTheme.typography.titleLarge)
                            Text("Your phone. Your car. Connected.", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                    shape = MaterialTheme.shapes.extraLarge,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("CAST TO YOUR XUV 3XO", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("Entertainment, made simple.", style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                        Text("Choose a video or mirror your phone screen. Connect your phone and car to the same hotspot.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("01", color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.width(10.dp))
                            Text("Phone screen mirroring", style = MaterialTheme.typography.titleMedium)
                        }
                        Text("Share your phone display with the car browser. Android will ask for screen-capture permission.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(
                            onClick = {
                                val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                                screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) { Text("Start screen mirroring") }
                        Text("For parked testing. Some protected apps may show a blank screen.",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("02", color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.width(10.dp))
                            Text("Cast a video", style = MaterialTheme.typography.titleMedium)
                        }
                        Text("Select a video stored on your phone, then start the receiver.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton(
                            onClick = { picker.launch(arrayOf("video/*")) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.large
                        ) { Text("Choose video from phone") }
                        Text(selectedName, style = MaterialTheme.typography.bodyMedium)
                        if (selectedUri != null) {
                            AndroidView(
                                factory = { viewContext -> PlayerView(viewContext).apply { this.player = player; useController = true } },
                                update = { it.player = player },
                                modifier = Modifier.fillMaxWidth().height(190.dp)
                            )
                        }
                        Button(
                            onClick = {
                                if (selectedUri == null && youtubeId == null) {
                                    serverMessage = "Choose a local video first."
                                } else {
                                    runCatching { server?.stop() }
                                    runCatching {
                                        val newServer = PassengerVideoServer(context.applicationContext, { selectedUri }, { youtubeId })
                                        newServer.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                                        server = newServer
                                        val ip = findLocalIpv4()
                                        if (ip == null) {
                                            newServer.stop(); server = null
                                            serverMessage = "Connect your phone hotspot and try again"
                                            receiverUrl = null
                                        } else {
                                            receiverUrl = "http://$ip:8765"
                                            serverMessage = "Receiver is running"
                                        }
                                    }.onFailure { serverMessage = "Could not start receiver: ${it.message ?: "unknown error"}" }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = selectedUri != null || youtubeId != null,
                            shape = MaterialTheme.shapes.large
                        ) { Text(if (receiverUrl == null) "Start video receiver" else "Restart receiver") }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Connection status", style = MaterialTheme.typography.titleMedium)
                        Text(serverMessage, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        receiverUrl?.let { url ->
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                shape = MaterialTheme.shapes.large
                            ) {
                                Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Open this address in the car browser", style = MaterialTheme.typography.labelMedium)
                                    Text(if (youtubeId != null) "$url/youtube" else url,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.primary)
                                    Text("Phone hotspot and car Wi-Fi must be connected to the same local network.",
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                context.startService(Intent(context, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
                                runCatching { server?.stop() }
                                server = null; receiverUrl = null
                                serverMessage = "Receiver is stopped"
                            },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = server != null,
                            shape = MaterialTheme.shapes.large
                        ) { Text("Stop casting") }
                    }
                }

                Text(
                    "Safety note: use screen mirroring and video playback only while parked. This app does not bypass vehicle or Android Auto restrictions.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
                )
            }
        }
    }
}

private fun findLocalIpv4(): String? {
    return try {
        val interfaces = NetworkInterface.getNetworkInterfaces()
        while (interfaces.hasMoreElements()) {
            val networkInterface = interfaces.nextElement()
            if (!networkInterface.isUp || networkInterface.isLoopback) continue
            val addresses = networkInterface.inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (!address.isLoopbackAddress && address is java.net.Inet4Address && address.isSiteLocalAddress) {
                    return address.hostAddress
                }
            }
        }
        null
    } catch (_: Exception) {
        null
    }
}

private fun extractYouTubeId(text: String): String? {
    val value = text.trim()
    val match = Regex("""(?:youtu\.be/|youtube\.com/(?:watch\?v=|shorts/|embed/))([A-Za-z0-9_-]{11})""")
        .find(value) ?: Regex("""^([A-Za-z0-9_-]{11})$""").find(value)
    return match?.groupValues?.getOrNull(1)
}
