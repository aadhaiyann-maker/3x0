package com.threexocast.app

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.media.MediaBrowserServiceCompat
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * Android Auto media browser for audio files indexed on this phone.
 * Video and screen mirroring are intentionally not exposed to Android Auto.
 */
class CarMediaBrowserService : MediaBrowserServiceCompat() {
    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var player: ExoPlayer
    private val tracks = mutableListOf<Track>()
    private var currentIndex = -1

    data class Track(
        val id: Long,
        val title: String,
        val artist: String,
        val album: String,
        val duration: Long,
        val uri: Uri
    ) {
        val mediaId: String get() = id.toString()
    }

    override fun onCreate() {
        super.onCreate()

        player = ExoPlayer.Builder(this).build().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true
            )
            setHandleAudioBecomingNoisy(true)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) = publishPlaybackState()
                override fun onPlaybackStateChanged(playbackState: Int) = publishPlaybackState()
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    currentIndex = tracks.indexOfFirst { it.mediaId == mediaItem?.mediaId }
                    publishMetadata()
                    publishPlaybackState()
                }
            })
        }

        mediaSession = MediaSessionCompat(this, "3XO Cast").apply {
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    if (player.mediaItemCount == 0) {
                        refreshTracks()
                        if (tracks.isNotEmpty()) playTrack(0) else publishPlaybackState()
                    } else player.play()
                }

                override fun onPause() { player.pause(); publishPlaybackState() }

                override fun onStop() {
                    player.stop()
                    publishPlaybackState()
                }

                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
                    val index = tracks.indexOfFirst { it.mediaId == mediaId }
                    if (index >= 0) playTrack(index)
                }

                override fun onSkipToNext() {
                    if (tracks.isNotEmpty()) playTrack((currentIndex + 1).coerceAtMost(tracks.lastIndex))
                }

                override fun onSkipToPrevious() {
                    if (tracks.isNotEmpty()) playTrack((currentIndex - 1).coerceAtLeast(0))
                }

                override fun onSeekTo(pos: Long) {
                    player.seekTo(pos)
                    publishPlaybackState()
                }

                override fun onPlayFromSearch(query: String?, extras: Bundle?) {
                    refreshTracks()
                    val q = query.orEmpty().trim()
                    val match = tracks.indexOfFirst {
                        it.title.contains(q, true) || it.artist.contains(q, true) || it.album.contains(q, true)
                    }
                    if (match >= 0) playTrack(match) else if (tracks.isNotEmpty()) playTrack(0)
                }
            })
            isActive = true
        }
        sessionToken = mediaSession.sessionToken
        refreshTracks()
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?
    ): BrowserRoot = BrowserRoot(ROOT_ID, null)

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>
    ) {
        refreshTracks()
        val items = if (parentId == ROOT_ID) {
            tracks.map { track ->
                val description = MediaDescriptionCompat.Builder()
                    .setMediaId(track.mediaId)
                    .setTitle(track.title)
                    .setSubtitle(track.artist)
                    .setDescription(track.album)
                    .build()
                MediaBrowserCompat.MediaItem(description, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)
            }.toMutableList()
        } else {
            mutableListOf()
        }
        result.sendResult(items)
    }

    private fun hasAudioPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= 33) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun refreshTracks() {
        tracks.clear()
        if (!hasAudioPermission()) return

        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC"

        try {
            contentResolver.query(collection, projection, selection, null, sortOrder)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val title = cursor.getString(titleCol)?.takeIf { it.isNotBlank() } ?: "Unknown title"
                    val artist = cursor.getString(artistCol)?.takeIf { it.isNotBlank() } ?: "Unknown artist"
                    val album = cursor.getString(albumCol)?.takeIf { it.isNotBlank() } ?: ""
                    val duration = cursor.getLong(durationCol)
                    tracks.add(
                        Track(
                            id, title, artist, album, duration,
                            ContentUris.withAppendedId(collection, id)
                        )
                    )
                }
            }
        } catch (_: SecurityException) {
            tracks.clear()
        }
        publishQueue()
    }

    private fun publishQueue() {
        val queue = tracks.mapIndexed { index, track ->
            MediaSessionCompat.QueueItem(
                MediaDescriptionCompat.Builder()
                    .setMediaId(track.mediaId)
                    .setTitle(track.title)
                    .setSubtitle(track.artist)
                    .build(),
                index.toLong()
            )
        }
        mediaSession.setQueue(queue)
        mediaSession.setQueueTitle("Phone audio")
    }

    private fun playTrack(index: Int) {
        if (tracks.isEmpty() || index !in tracks.indices) return
        currentIndex = index
        val track = tracks[index]
        player.setMediaItem(
            MediaItem.Builder()
                .setMediaId(track.mediaId)
                .setUri(track.uri)
                .build()
        )
        publishMetadata()
        player.prepare()
        player.play()
        publishPlaybackState()
    }

    private fun publishMetadata() {
        val track = tracks.getOrNull(currentIndex) ?: return
        mediaSession.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, track.mediaId)
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, track.artist)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, track.album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, track.duration)
                .build()
        )
    }

    private fun publishPlaybackState() {
        val actions = PlaybackStateCompat.ACTION_PLAY or
            PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
            PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
            PlaybackStateCompat.ACTION_SEEK_TO or
            PlaybackStateCompat.ACTION_STOP
        val state = when {
            player.isPlaying -> PlaybackStateCompat.STATE_PLAYING
            player.playbackState == Player.STATE_BUFFERING -> PlaybackStateCompat.STATE_BUFFERING
            player.playbackState == Player.STATE_READY && player.playWhenReady.not() -> PlaybackStateCompat.STATE_PAUSED
            player.playbackState == Player.STATE_ENDED -> PlaybackStateCompat.STATE_STOPPED
            else -> PlaybackStateCompat.STATE_NONE
        }
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(actions)
                .setState(state, player.currentPosition, if (player.isPlaying) player.playbackParameters.speed else 0f)
                .build()
        )
    }

    override fun onDestroy() {
        if (::mediaSession.isInitialized) {
            mediaSession.isActive = false
            mediaSession.release()
        }
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    companion object {
        private const val ROOT_ID = "3xo_cast_root"
    }
}
