package com.maru.play

import android.app.Application
import android.content.ComponentName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.launch

class AppViewModel(app: Application) : AndroidViewModel(app) {
    var query by mutableStateOf("")
    var results by mutableStateOf<List<VideoItem>>(emptyList())
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)

    var now by mutableStateOf<Resolved?>(null)
    var showPlayer by mutableStateOf(false)
    var resolving by mutableStateOf(false)
    var height by mutableIntStateOf(0)
    var sponsorBlock by mutableStateOf(true)

    private var sbSegments: List<Seg> = emptyList()
    private val controller: ListenableFuture<MediaController>

    init {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        controller = MediaController.Builder(app, token).buildAsync()
    }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        if (q.startsWith("http")) { open(q); return }
        loading = true; error = null
        viewModelScope.launch {
            try {
                results = Repo.search(q)
            } catch (e: Exception) {
                error = "ค้นหาไม่สำเร็จ: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                loading = false
            }
        }
    }

    fun open(url: String) {
        showPlayer = true
        resolving = true; error = null
        viewModelScope.launch {
            try {
                val r = Repo.resolve(url)
                now = r
                val hs = r.heights
                height = hs.filter { it <= 720 }.maxOrNull() ?: hs.maxOrNull() ?: 0
                PlayerHolder.load(getApplication(), r, height)
                sbSegments = SponsorBlock.fetch(r.id)
                applySponsorBlock()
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
        val pos = PlayerHolder.get(getApplication()).currentPosition
        PlayerHolder.load(getApplication(), r, h, pos)
    }

    fun closeNow() {
        val p = PlayerHolder.get(getApplication())
        p.stop()
        p.clearMediaItems()
        PlayerHolder.segments = emptyList()
        now = null
        showPlayer = false
    }

    fun toggleSponsorBlock(on: Boolean) {
        sponsorBlock = on
        applySponsorBlock()
    }

    private fun applySponsorBlock() {
        PlayerHolder.segments = if (sponsorBlock) sbSegments else emptyList()
    }

    override fun onCleared() {
        MediaController.releaseFuture(controller)
        super.onCleared()
    }
}
