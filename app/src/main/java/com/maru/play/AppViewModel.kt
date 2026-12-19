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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AppViewModel(app: Application) : AndroidViewModel(app) {
    // navigation: 0 = home, 1 = search, 2 = library
    var tab by mutableIntStateOf(0)

    // home = most watched (ranked by the Rust core), library = recent history
    var top by mutableStateOf<List<VideoItem>>(emptyList())
    var history by mutableStateOf<List<VideoItem>>(emptyList())

    // search
    var query by mutableStateOf("")
    var results by mutableStateOf<List<VideoItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    // player
    var now by mutableStateOf<Resolved?>(null)
    var showPlayer by mutableStateOf(false)
    var resolving by mutableStateOf(false)
    var height by mutableIntStateOf(0)
    var sponsorBlock by mutableStateOf(true)
    var playError by mutableStateOf<String?>(null)

    private var nowUrl: String? = null
    private var triedMuxed = false
    private val controller: ListenableFuture<MediaController>

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val r = now ?: return
            if (!triedMuxed && r.muxed.isNotEmpty()) {
                triedMuxed = true
                val pos = PlayerHolder.get(getApplication()).currentPosition
                PlayerHolder.load(getApplication(), r, 360, pos, preferMuxed = true)
                return
            }
            playError = "เล่นไม่ได้ (${error.errorCodeName})" +
                (error.cause?.message?.let { ": $it" } ?: "")
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) playError = null
        }
    }

    init {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
        PlayerHolder.get(app).addListener(playerListener)
        refreshTop()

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

    fun refreshTop() {
        viewModelScope.launch {
            val (t, h) = withContext(Dispatchers.IO) { Core.top(50) to Core.recent(100) }
            top = t
            history = h
        }
    }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        if (q.startsWith("http")) { open(q); return }
        loading = true; error = null
        viewModelScope.launch {
            try {
                results = withContext(Dispatchers.IO) { Core.search(q) }
            } catch (e: Exception) {
                error = "ค้นหาไม่สำเร็จ: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                loading = false
            }
        }
    }

    fun open(url: String, item: VideoItem? = null) {
        showPlayer = true
        resolving = true; error = null; playError = null
        triedMuxed = false
        viewModelScope.launch {
            try {
                val r = withContext(Dispatchers.IO) { Core.resolve(url) }
                now = r
                val hs = r.heights
                height = hs.filter { it <= 720 }.maxOrNull() ?: hs.maxOrNull() ?: 0
                PlayerHolder.load(getApplication(), r, height)

                val canon = "https://www.youtube.com/watch?v=${r.id}"
                nowUrl = canon
                val entry = item?.copy(
                    url = canon,
                    duration = if (item.duration > 0) item.duration else r.duration
                ) ?: VideoItem(canon, r.title, r.uploader, r.duration, -1, r.thumb)
                withContext(Dispatchers.IO) { Core.recordPlay(entry) }
                refreshTop()
                launch(Dispatchers.IO) { Core.loadSegments(r.id) }
            } catch (e: Exception) {
                error = "เปิดวิดีโอไม่สำเร็จ: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                resolving = false
            }
        }
    }

    fun setQuality(h: Int) {
        val r = now ?: return
        height = h
        triedMuxed = false
        val pos = PlayerHolder.get(getApplication()).currentPosition
        PlayerHolder.load(getApplication(), r, h, pos)
    }

    fun closeNow() {
        val p = PlayerHolder.get(getApplication())
        p.stop()
        p.clearMediaItems()
        Core.clearSegments()
        nowUrl = null
        now = null
        showPlayer = false
        refreshTop()
    }

    fun clearHistory() {
        Core.clearHistory()
        refreshTop()
    }

    fun toggleSponsorBlock(on: Boolean) {
        sponsorBlock = on
        Core.setSponsorBlock(on)
    }

    override fun onCleared() {
        PlayerHolder.get(getApplication()).removeListener(playerListener)
        MediaController.releaseFuture(controller)
        super.onCleared()
    }
}
