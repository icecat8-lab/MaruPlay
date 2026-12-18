package com.maru.play

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlin.math.abs

/** One ExoPlayer shared by the UI and the background PlaybackService. */
object PlayerHolder {
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    @Volatile
    var segments: List<Seg> = emptyList()

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (p.isPlaying && segments.isNotEmpty()) {
                val pos = p.currentPosition
                segments.firstOrNull { pos >= it.startMs && pos < it.endMs - 400 }
                    ?.let { p.seekTo(it.endMs) }
            }
            handler.postDelayed(this, 500)
        }
    }

    private fun dataSourceFactory() = DefaultHttpDataSource.Factory()
        .setUserAgent(DownloaderImpl.USER_AGENT)
        .setAllowCrossProtocolRedirects(true)
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(15_000)

    fun get(ctx: Context): ExoPlayer {
        player?.let { return it }
        val p = ExoPlayer.Builder(ctx.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(), true
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        player = p
        handler.post(tick)
        return p
    }

    val isPlaying: Boolean get() = player?.isPlaying == true

    fun release() {
        handler.removeCallbacks(tick)
        player?.release()
        player = null
    }

    fun load(ctx: Context, r: Resolved, height: Int, startMs: Long = 0) {
        val p = get(ctx)
        val meta = MediaMetadata.Builder()
            .setTitle(r.title)
            .setArtist(r.uploader)
            .setArtworkUri(r.thumb?.let { Uri.parse(it) })
            .build()
        fun item(url: String) = MediaItem.Builder()
            .setUri(url).setMediaId(r.id).setMediaMetadata(meta).build()

        val ds = dataSourceFactory()
        val progressive = ProgressiveMediaSource.Factory(ds)

        val source: MediaSource = when {
            r.videoOnly.isNotEmpty() && r.audio != null -> {
                val v = r.videoOnly.minByOrNull { abs(it.first - height) }!!.second
                MergingMediaSource(
                    progressive.createMediaSource(item(v)),
                    progressive.createMediaSource(MediaItem.fromUri(r.audio))
                )
            }
            r.muxed.isNotEmpty() -> {
                val v = r.muxed.minByOrNull { abs(it.first - height) }!!.second
                progressive.createMediaSource(item(v))
            }
            r.hls != null -> HlsMediaSource.Factory(ds).createMediaSource(item(r.hls))
            else -> throw IllegalStateException("ไม่พบสตรีมที่เล่นได้")
        }
        p.setMediaSource(source, startMs)
        p.prepare()
        p.playWhenReady = true
    }
}
