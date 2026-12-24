package com.maru.play

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource

/** One ExoPlayer shared by the UI and the background PlaybackService. */
object PlayerHolder {
    private var player: ExoPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    /** Runs only while playing: asks the Rust core whether to skip a SponsorBlock segment. */
    private val skipTick = object : Runnable {
        override fun run() {
            val p = player ?: return
            val target = Core.nativeSkipTarget(p.currentPosition)
            if (target >= 0) p.seekTo(target)
            handler.postDelayed(this, 500)
        }
    }

    fun get(ctx: Context): ExoPlayer {
        player?.let { return it }
        return ExoPlayer.Builder(ctx.applicationContext)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(), true
            )
            // Start after 1 s of buffered media instead of the default 2.5 s.
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 1_000, 2_000)
                    .build()
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
            .also { p ->
                p.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        handler.removeCallbacks(skipTick)
                        if (isPlaying) handler.post(skipTick)
                    }
                })
                player = p
            }
    }

    val isPlaying: Boolean get() = player?.isPlaying == true

    /** Blank state: playback stops and the media item (with its notification) is dropped. */
    fun reset() {
        player?.run {
            stop()
            clearMediaItems()
        }
    }

    /**
     * The picture is only decoded while the app is visible; in the background (or with the
     * screen off) the audio keeps playing and no video is downloaded or decoded.
     */
    fun setVideoEnabled(enabled: Boolean) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
            .build()
    }

    fun load(ctx: Context, r: Resolved, height: Int, startMs: Long = 0) {
        val meta = MediaMetadata.Builder()
            .setTitle(r.title)
            .setArtist(r.uploader)
            .setArtworkUri(r.thumb?.let(Uri::parse))
            .build()
        fun item(url: String) = MediaItem.Builder()
            .setUri(url).setMediaId(r.id).setMediaMetadata(meta).build()

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(r.userAgent)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(15_000)
        // googlevideo answers open-ended requests of some clients with 403 unless they carry a
        // Range header, so the first request of every stream asks for "bytes=0-" explicitly.
        val ranged = ResolvingDataSource.Factory(http) { spec ->
            if (spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong()) {
                spec.withAdditionalHeaders(mapOf("Range" to "bytes=0-"))
            } else spec
        }
        val progressive = ProgressiveMediaSource.Factory(ranged)

        val source: MediaSource = when {
            r.videoOnly.isNotEmpty() && r.audio != null ->
                MergingMediaSource(
                    progressive.createMediaSource(item(r.closest(r.videoOnly, height))),
                    progressive.createMediaSource(MediaItem.fromUri(r.audio))
                )
            r.muxed.isNotEmpty() ->
                progressive.createMediaSource(item(r.closest(r.muxed, height)))
            r.hls != null ->
                HlsMediaSource.Factory(http).createMediaSource(item(r.hls))
            else -> error("ไม่พบสตรีมที่เล่นได้")
        }
        get(ctx).apply {
            setMediaSource(source, startMs)
            prepare()
            playWhenReady = true
        }
    }
}
