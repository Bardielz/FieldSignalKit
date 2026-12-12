package io.github.bardielz.fieldsignalkit.android.playback

import android.content.Context
import android.media.MediaPlayer
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

/** The session player owns navigation, source verification and lifecycle for both decoders. */
abstract class PlaybackEngine {
    var onPrepared: () -> Unit = {}
    var onCompletion: () -> Unit = {}
    var onSeekComplete: () -> Unit = {}
    var onError: () -> Unit = {}
    abstract val currentPosition: Int
    abstract val duration: Int
    abstract val isPlaying: Boolean
    abstract fun prepare(file: File)
    abstract fun start()
    abstract fun pause()
    abstract fun seekTo(ms: Int)
    abstract fun release()

    companion object {
        fun forFile(context: Context, file: File): PlaybackEngine =
            if (file.extension.equals("ogg", true) || file.extension.equals("opus", true))
                OggPlayback(context) else PlatformPlayback()
    }
}

private class PlatformPlayback : PlaybackEngine() {
    private val player = MediaPlayer()
    override val currentPosition get() = player.currentPosition
    override val duration get() = player.duration
    override val isPlaying get() = player.isPlaying
    override fun prepare(file: File) {
        player.setOnPreparedListener { onPrepared() }
        player.setOnCompletionListener { onCompletion() }
        player.setOnSeekCompleteListener { onSeekComplete() }
        player.setOnErrorListener { _, _, _ -> onError(); true }
        player.setDataSource(file.path)
        player.prepareAsync()
    }
    override fun start() = player.start()
    override fun pause() = player.pause()
    override fun seekTo(ms: Int) = player.seekTo(ms.toLong(), MediaPlayer.SEEK_CLOSEST)
    override fun release() = player.release()
}

/** Media3's Ogg extractor seeks using granule positions and Opus packet sample counts. */
private class OggPlayback(context: Context) : PlaybackEngine(), Player.Listener {
    private val player = ExoPlayer.Builder(context).build()
    private var prepared = false
    override val currentPosition get() = player.currentPosition.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    override val duration get() = player.duration.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    override val isPlaying get() = player.playWhenReady && player.playbackState != Player.STATE_ENDED
    override fun prepare(file: File) {
        player.addListener(this)
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
    }
    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_READY && !prepared) {
            prepared = true
            onPrepared()
        } else if (playbackState == Player.STATE_ENDED) onCompletion()
    }
    override fun onPlayerError(error: PlaybackException) = onError()
    override fun start() = player.play()
    override fun pause() = player.pause()
    override fun seekTo(ms: Int) {
        player.seekTo(ms.toLong())
        // Media3 publishes the new logical position synchronously, including a seek to the same position.
        onSeekComplete()
    }
    override fun release() {
        player.removeListener(this)
        player.release()
    }
}

fun playbackDurationMs(file: File): Long? = runCatching {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(file.path)
        reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    } finally { reader.release() }
}.getOrNull()?.takeIf { it > 0 }
