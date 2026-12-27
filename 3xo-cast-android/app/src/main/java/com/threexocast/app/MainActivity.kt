package com.threexocast.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
        val audioPermission = if (android.os.Build.VERSION.SDK_INT >= 33) {
            android.Manifest.permission.READ_MEDIA_AUDIO
        } else {
            android.Manifest.permission.READ_EXTERNAL_STORAGE
        }
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, audioPermission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(audioPermission), 301)
        }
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
    var usbTreeUri by remember { mutableStateOf<Uri?>(null) }
    var exportStatus by remember { mutableStateOf("Connect a USB flash drive to your phone with a USB-C OTG adapter.") }
    var isExporting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val usbFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            usbTreeUri = uri
            exportStatus = "USB folder selected. Tap Export to copy the video."
        }
    }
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

    MaterialTheme(colorScheme = darkColorScheme(
        primary = androidx.compose.ui.graphics.Color(0xFF8B9CFF),
        secondary = androidx.compose.ui.graphics.Color(0xFF56D6C2),
        background = androidx.compose.ui.graphics.Color(0xFF090D18),
        surface = androidx.compose.ui.graphics.Color(0xFF151C2B),
        surfaceVariant = androidx.compose.ui.graphics.Color(0xFF202A3D)
    )) {
        val ink = androidx.compose.ui.graphics.Color(0xFFF4F6FF)
        val muted = androidx.compose.ui.graphics.Color(0xFFAAB4C8)
        val accent = androidx.compose.ui.graphics.Color(0xFF8B9CFF)
        val mint = androidx.compose.ui.graphics.Color(0xFF56D6C2)
        Scaffold(
            containerColor = androidx.compose.ui.graphics.Color(0xFF090D18),
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = androidx.compose.ui.graphics.Color(0xFF090D18)),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Surface(shape = MaterialTheme.shapes.medium, color = accent.copy(alpha = 0.18f)) {
                                Text("3X", modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    color = accent, style = MaterialTheme.typography.titleMedium)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                Text("3XO CAST", color = ink, style = MaterialTheme.typography.titleMedium)
                                Text("XUV 3XO companion", color = muted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    },
                    actions = {
                        Surface(shape = MaterialTheme.shapes.extraLarge, color = mint.copy(alpha = 0.12f),
                            modifier = Modifier.padding(end = 16.dp)) {
                            Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Box(Modifier.size(7.dp).background(if (server != null) mint else muted, androidx.compose.foundation.shape.CircleShape))
                                Text(if (server != null) "ACTIVE" else "READY", color = if (server != null) mint else muted,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                )
            }
        ) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().padding(padding)
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(
                        listOf(androidx.compose.ui.graphics.Color(0xFF111A2B), androidx.compose.ui.graphics.Color(0xFF090D18))
                    ))
                    .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("YOUR DRIVE. YOUR MEDIA.", color = mint, style = MaterialTheme.typography.labelMedium)
                    Text("Make every\\nseat the best seat.", color = ink, style = MaterialTheme.typography.headlineLarge)
                    Text("A simple casting companion for your Mahindra XUV 3XO.",
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF26345B))
                ) {
                    Box(Modifier.fillMaxWidth().background(
                        androidx.compose.ui.graphics.Brush.linearGradient(
                            listOf(androidx.compose.ui.graphics.Color(0xFF344A83), androidx.compose.ui.graphics.Color(0xFF1A2848))
                        )
                    )) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("CAST CONTROL", color = androidx.compose.ui.graphics.Color(0xFFDCE4FF),
                                    style = MaterialTheme.typography.labelLarge)
                                Spacer(Modifier.weight(1f))
                                Surface(color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.12f),
                                    shape = MaterialTheme.shapes.extraLarge) {
                                    Text("PARKED USE", Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            Text(if (server != null) "Your receiver is running." else "Ready when you are.",
                                color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.headlineSmall)
                            Text(serverMessage, color = androidx.compose.ui.graphics.Color(0xFFD2DAF0),
                                style = MaterialTheme.typography.bodySmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Surface(color = if (server != null) mint.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.10f),
                                    shape = MaterialTheme.shapes.large) {
                                    Text(if (server != null) "●  CASTING ON" else "●  STANDING BY",
                                        Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        color = if (server != null) mint else androidx.compose.ui.graphics.Color.White,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                                if (server != null) {
                                    TextButton(onClick = {
                                        context.startService(Intent(context, ScreenCaptureService::class.java).setAction(ScreenCaptureService.ACTION_STOP))
                                        runCatching { server?.stop() }
                                        server = null; receiverUrl = null
                                        serverMessage = "Receiver is stopped"
                                    }) { Text("Stop", color = androidx.compose.ui.graphics.Color.White) }
                                }
                            }
                        }
                    }
                }

                Text("CHOOSE YOUR CAST", color = muted, style = MaterialTheme.typography.labelLarge)

                Card(modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF151F31))) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(color = accent.copy(alpha = 0.16f), shape = MaterialTheme.shapes.large) {
                                Text("▣", Modifier.padding(12.dp), color = accent, style = MaterialTheme.typography.headlineSmall)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Phone screen", color = ink, style = MaterialTheme.typography.titleLarge)
                                Text("Mirror your display to the receiver", color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Button(
                            onClick = {
                                val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                                screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
                            },
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = MaterialTheme.shapes.large
                        ) { Text("Start screen mirroring", style = MaterialTheme.typography.labelLarge) }
                        Text("Android will ask you to approve screen sharing. Protected apps may block capture.",
                            color = muted, style = MaterialTheme.typography.labelSmall)
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF151F31))) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(color = mint.copy(alpha = 0.14f), shape = MaterialTheme.shapes.large) {
                                Text("▶", Modifier.padding(horizontal = 13.dp, vertical = 12.dp),
                                    color = mint, style = MaterialTheme.typography.headlineSmall)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Video casting", color = ink, style = MaterialTheme.typography.titleLarge)
                                Text("Play a video saved on your phone", color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        OutlinedButton(onClick = { picker.launch(arrayOf("video/*")) },
                            modifier = Modifier.fillMaxWidth().height(50.dp), shape = MaterialTheme.shapes.large) {
                            Text("＋   Choose a video")
                        }
                        OutlinedButton(onClick = { usbFolderPicker.launch(null) },
                            modifier = Modifier.fillMaxWidth().height(48.dp), shape = MaterialTheme.shapes.large) {
                            Text(if (usbTreeUri == null) "Choose car USB folder" else "Change car USB folder")
                        }
                        Button(
                            onClick = {
                                val video = selectedUri
                                val folder = usbTreeUri
                                if (video == null) {
                                    exportStatus = "Choose a video first."
                                } else if (folder == null) {
                                    exportStatus = "Connect your USB drive and choose its folder first."
                                } else {
                                    isExporting = true
                                    exportStatus = "Copying video to USB drive…"
                                    scope.launch {
                                        val result = withContext(Dispatchers.IO) {
                                            runCatching { copyVideoToUsb(context, video, folder, selectedName) }
                                        }
                                        isExporting = false
                                        exportStatus = result.fold(
                                            { "Copied to USB: $it. Safely eject the drive, then connect it to the car's media USB port." },
                                            { "USB copy failed: ${it.message ?: "Check the USB drive and permissions."}" }
                                        )
                                    }
                                }
                            },
                            enabled = selectedUri != null && usbTreeUri != null && !isExporting,
                            modifier = Modifier.fillMaxWidth().height(50.dp),
                            shape = MaterialTheme.shapes.large
                        ) { Text(if (isExporting) "Copying…" else "Export video to car USB") }
                        Text(exportStatus, color = muted, style = MaterialTheme.typography.labelSmall)
                        Text("Use a video format supported by the car. MP4 with H.264 video and AAC audio is a good first try. Video playback is for parked use.",
                            color = muted, style = MaterialTheme.typography.labelSmall)
                        Surface(color = androidx.compose.ui.graphics.Color(0xFF202A3D),
                            shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
                            Text(selectedName, Modifier.padding(12.dp), color = if (selectedUri != null) ink else muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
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
                            modifier = Modifier.fillMaxWidth().height(52.dp),
                            enabled = selectedUri != null || youtubeId != null,
                            shape = MaterialTheme.shapes.large
                        ) { Text(if (receiverUrl == null) "Start video receiver" else "Restart receiver") }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color(0xFF111A29))) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("CONNECTION", color = muted, style = MaterialTheme.typography.labelLarge)
                        Text(serverMessage, color = ink, style = MaterialTheme.typography.bodyMedium)
                        receiverUrl?.let { url ->
                            Text("Receiver address  •  ${if (youtubeId != null) "$url/youtube" else url}",
                                color = accent, style = MaterialTheme.typography.bodySmall)
                            Text("Phone and car need the same local network for this receiver method.",
                                color = muted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                Text("For safety, use screen mirroring and video playback only while parked. 3XO Cast does not bypass vehicle or Android Auto restrictions.",
                    color = muted, style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}


private fun copyVideoToUsb(context: Context, source: Uri, tree: Uri, displayName: String): String {
    val mime = context.contentResolver.getType(source) ?: "video/mp4"
    val safeName = displayName.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
        .let { if (it.contains('.')) it else "3XO_video.mp4" }
    val documentId = DocumentsContract.getTreeDocumentId(tree)
    val parent = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
    val target = DocumentsContract.createDocument(context.contentResolver, parent, mime, safeName)
        ?: error("The USB drive did not create the destination file")
    context.contentResolver.openInputStream(source).use { input ->
        requireNotNull(input) { "Cannot read the selected video" }
        context.contentResolver.openOutputStream(target, "w").use { output ->
            requireNotNull(output) { "Cannot write to the USB drive" }
            input.copyTo(output, bufferSize = 1024 * 1024)
            output.flush()
        }
    }
    return safeName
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
