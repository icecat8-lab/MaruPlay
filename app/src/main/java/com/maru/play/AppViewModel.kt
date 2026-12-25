package com.maru.play

import android.app.Application
import android.content.ComponentName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(app: Application) : AndroidViewModel(app) {
    // home = most watched (ranked by the Rust core) and recommendations
    var top by mutableStateOf<List<VideoItem>>(emptyList())
    var recs by mutableStateOf<List<VideoItem>>(emptyList())

    // search
    /** true while the results of a search replace the home feed. */
    var searchActive by mutableStateOf(false)
    var searches by mutableStateOf<List<String>>(emptyList())
    var query by mutableStateOf("")
    var results by mutableStateOf<List<VideoItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    // player
    var now by mutableStateOf<Resolved?>(null)
    var showPlayer by mutableStateOf(false)

    var resolving by mutableStateOf(false)
    var height by mutableIntStateOf(0)
    var playError by mutableStateOf<String?>(null)

    private var nowUrl: String? = null
    private var openJob: Job? = null
    private var recsAt = 0L
    private var lastUrl: String? = null
    private var lastItem: VideoItem? = null
    private var clientSkip = 0
    private var hasPlayed = false // playback of the current video has started at least once
    private var refreshed = false // the stream link was already refreshed for this video
    private var networkRetries = 0
    private val controller: ListenableFuture<MediaController>

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val player = PlayerHolder.get(getApplication())
            val url = lastUrl
            val badStatus = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            when {
                // The connection dropped (typically while the screen was off): carry on from
                // the same position.
                error.errorCode in NETWORK_ERRORS && networkRetries < 3 -> {
                    networkRetries++
                    player.prepare()
                }
                // After a long pause the stream link has simply expired: ask the same client
                // for a fresh one first.
                badStatus && url != null && hasPlayed && !refreshed -> {
                    refreshed = true
                    open(url, lastItem, clientSkip, player.currentPosition, retrying = true)
                }
                // YouTube rejected this client's stream URLs: resolve again with the next one.
                badStatus && url != null && clientSkip + 1 < Core.CLIENT_COUNT ->
                    open(url, lastItem, clientSkip + 1, player.currentPosition, retrying = true)
                else -> playError = "เล่นไม่ได้ (${error.errorCodeName})" +
                    (error.cause?.message?.let { ": $it" } ?: "")
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) {
                playError = null
                networkRetries = 0
                hasPlayed = true
            }
        }
    }

    init {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
        PlayerHolder.get(app).addListener(playerListener)
        restoreFromPlayer()
        refreshTop()
        viewModelScope.launch {
            searches = withContext(Dispatchers.IO) { Core.recentSearches(SEARCHES_SHOWN) }
        }
        viewModelScope.launch {
            // The last recommendations show at once; fresh ones replace them when they arrive.
            recs = withContext(Dispatchers.IO) { Core.cachedRecommendations() }
            refreshRecs()
        }

        // Count real watch time: every 5 s of actual playback is added to the Rust core.
        viewModelScope.launch {
            var n = 0
            while (true) {
                delay(5000)
                val u = nowUrl
                if (u != null && PlayerHolder.isPlaying) {
                    withContext(Dispatchers.IO) { Core.addWatch(u, 5000) }
                    if (++n % 6 == 0) refreshTop()
                }
            }
        }
    }

    /** The player outlives the screen (background playback): show what it is still playing. */
    private fun restoreFromPlayer() {
        val p = PlayerHolder.get(getApplication())
        val item = p.currentMediaItem ?: return
        val active = p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
        if (!active || item.mediaId.isEmpty()) return
        val meta = item.mediaMetadata
        now = Resolved(
            id = item.mediaId,
            title = meta.title?.toString().orEmpty(),
            uploader = meta.artist?.toString().orEmpty(),
            thumb = meta.artworkUri?.toString(),
            duration = 0,
            userAgent = "",
            videoOnly = emptyList(),
            muxed = emptyList(),
            audio = null,
            hls = null
        )
        nowUrl = "https://www.youtube.com/watch?v=${item.mediaId}"
        lastUrl = nowUrl
    }

    fun refreshTop() {
        viewModelScope.launch { top = withContext(Dispatchers.IO) { Core.top(50) } }
    }

    /** New videos related to what is watched most; asked for at most every few minutes. */
    private fun refreshRecs() {
        val now = System.currentTimeMillis()
        if (now - recsAt < RECS_EVERY_MS) return
        recsAt = now
        viewModelScope.launch {
            val fresh = withContext(Dispatchers.IO) { runCatching { Core.recommend(30) }.getOrNull() }
            if (!fresh.isNullOrEmpty()) recs = fresh
        }
    }

    fun removeFromHistory(url: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { Core.remove(url) }
            refreshTop()
        }
    }

    fun onQueryChange(text: String) {
        query = text
        if (text.isEmpty()) clearSearch()
    }

    fun clearSearch() {
        query = ""
        searchActive = false
        results = emptyList()
        error = null
    }

    fun removeSearch(text: String) {
        viewModelScope.launch {
            searches = withContext(Dispatchers.IO) {
                Core.removeSearch(text)
                Core.recentSearches(SEARCHES_SHOWN)
            }
        }
    }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        if (q.startsWith("http")) { open(q); return }
        searchActive = true
        loading = true; error = null; results = emptyList()
        viewModelScope.launch {
            searches = withContext(Dispatchers.IO) {
                Core.recordSearch(q)
                Core.recentSearches(SEARCHES_SHOWN)
            }
        }
        viewModelScope.launch {
            try {
                results = withContext(Dispatchers.IO) { Core.search(q) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = "ค้นหาไม่สำเร็จ: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                loading = false
            }
        }
        refreshRecs()
    }

    fun open(
        url: String, item: VideoItem? = null, skip: Int = 0, startMs: Long = 0,
        retrying: Boolean = false
    ) {
        openJob?.cancel()
        lastUrl = url; lastItem = item; clientSkip = skip
        if (!retrying) {
            hasPlayed = false; refreshed = false; networkRetries = 0
            showPlayer = true // an automatic retry must not pop the player screen up by itself
        }
        resolving = true; playError = null
        openJob = viewModelScope.launch {
            try {
                val resolved = withContext(Dispatchers.IO) { Core.resolve(url, skip, fresh = retrying) }
                val r = if (resolved.title.isEmpty() && item != null) {
                    resolved.copy(title = item.title, uploader = resolved.uploader.ifEmpty { item.uploader })
                } else resolved
                now = r
                val hs = r.heights
                height = hs.filter { it <= 720 }.maxOrNull() ?: hs.maxOrNull() ?: 0
                PlayerHolder.load(getApplication(), r, height, startMs)

                val canon = "https://www.youtube.com/watch?v=${r.id}"
                nowUrl = canon
                val entry = item?.copy(
                    url = canon,
                    duration = if (item.duration > 0) item.duration else r.duration
                ) ?: VideoItem(canon, r.title, r.uploader, r.duration, -1, r.thumb)
                // A retry with the next client is the same play, not a new one.
                if (skip == 0) withContext(Dispatchers.IO) { Core.recordPlay(entry) }
                refreshTop()
                launch(Dispatchers.IO) { Core.loadSegments(r.id) }
                refreshRecs()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                playError = e.message ?: e.javaClass.simpleName
            } finally {
                if (isActive) resolving = false
            }
        }
    }

    fun retry() {
        lastUrl?.let { open(it, lastItem) }
    }

    /** Hides the player; a video that is still being resolved is abandoned. */
    fun minimize() {
        showPlayer = false
        if (resolving) {
            openJob?.cancel()
            resolving = false
        }
    }

    fun setQuality(h: Int) {
        val r = now ?: return
        height = h
        val pos = PlayerHolder.get(getApplication()).currentPosition
        PlayerHolder.load(getApplication(), r, h, pos)
    }

    fun closeNow() {
        PlayerHolder.reset()
        Core.clearSegments()
        nowUrl = null
        now = null
        showPlayer = false
        refreshTop()
    }

    override fun onCleared() {
        PlayerHolder.get(getApplication()).removeListener(playerListener)
        MediaController.releaseFuture(controller)
        super.onCleared()
    }

    private companion object {
        const val RECS_EVERY_MS = 5 * 60_000L
        const val SEARCHES_SHOWN = 30

        /** Playback errors caused by a dropped connection, not by the stream itself. */
        val NETWORK_ERRORS = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        )
    }
}
