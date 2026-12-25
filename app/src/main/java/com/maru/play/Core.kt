package com.maru.play

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class CoreException(message: String) : Exception(message)

/**
 * Bridge to the Rust core (rust/ -> libmaruplay_core.so).
 * All calls block: invoke them from Dispatchers.IO.
 */
object Core {
    /** Number of YouTube clients the core tries in turn (keep in sync with CLIENT_ORDER in Rust). */
    const val CLIENT_COUNT = 4

    init {
        System.loadLibrary("maruplay_core")
    }

    private external fun nativeInit(dir: String)
    private external fun nativeRecordPlay(entryJson: String, nowMs: Long)
    private external fun nativeAddWatch(url: String, deltaMs: Long, nowMs: Long)
    private external fun nativeTop(limit: Int, nowMs: Long): String
    private external fun nativeRecordSearch(query: String, nowMs: Long)
    private external fun nativeSearches(limit: Int): String
    private external fun nativeRemoveSearch(query: String)
    private external fun nativeSearch(query: String): String
    private external fun nativeResolve(input: String, skip: Int, fresh: Boolean): String
    private external fun nativeRecommend(limit: Int, nowMs: Long): String
    private external fun nativeCachedRecommendations(): String
    private external fun nativeWarmUp(nowMs: Long)
    private external fun nativeRemove(url: String)
    private external fun nativeLoadSegments(videoId: String)
    private external fun nativeClearSegments()
    external fun nativeSkipTarget(posMs: Long): Long

    fun init(ctx: Context) = nativeInit(ctx.filesDir.absolutePath)

    // ---- YouTube
    fun search(query: String): List<VideoItem> =
        items(unwrap(nativeSearch(query)).getJSONArray("ok")).distinctBy { it.url }

    /**
     * `skip` leaves out that many of the Rust core's YouTube clients (see CLIENT_COUNT);
     * `fresh` ignores streams resolved a moment ago.
     */
    fun resolve(input: String, skip: Int = 0, fresh: Boolean = false): Resolved {
        val o = unwrap(nativeResolve(input, skip, fresh)).getJSONObject("ok")
        return Resolved(
            id = o.getString("id"),
            title = o.optString("title"),
            uploader = o.optString("uploader"),
            thumb = o.optString("thumb").ifEmpty { null },
            duration = o.optLong("duration"),
            userAgent = o.getString("userAgent"),
            videoOnly = pairs(o.getJSONArray("videoOnly")),
            muxed = pairs(o.getJSONArray("muxed")),
            audio = o.optString("audio").ifEmpty { null },
            hls = o.optString("hls").ifEmpty { null }
        )
    }

    /** Prepares the user's favourite video in the background so it opens without waiting. */
    fun warmUp() = nativeWarmUp(System.currentTimeMillis())

    // ---- recommendations: new videos related to the most-watched ones
    fun recommend(limit: Int): List<VideoItem> =
        items(unwrap(nativeRecommend(limit, System.currentTimeMillis())).getJSONArray("ok"))

    fun cachedRecommendations(): List<VideoItem> = items(JSONArray(nativeCachedRecommendations()))

    // ---- SponsorBlock
    fun loadSegments(videoId: String) = nativeLoadSegments(videoId)
    fun clearSegments() = nativeClearSegments()

    // ---- history / ranking
    fun recordPlay(v: VideoItem) {
        val o = JSONObject()
            .put("url", v.url).put("title", v.title).put("uploader", v.uploader)
            .put("duration", v.duration).put("views", v.views)
            .put("thumb", v.thumb ?: "").put("avatar", v.avatar ?: "").put("date", v.date)
        nativeRecordPlay(o.toString(), System.currentTimeMillis())
    }

    fun addWatch(url: String, deltaMs: Long) =
        nativeAddWatch(url, deltaMs, System.currentTimeMillis())

    fun top(limit: Int): List<VideoItem> =
        items(JSONArray(nativeTop(limit, System.currentTimeMillis())))

    fun remove(url: String) = nativeRemove(url)

    // ---- search history
    fun recordSearch(query: String) = nativeRecordSearch(query, System.currentTimeMillis())

    /** Most recent first. */
    fun recentSearches(limit: Int): List<String> {
        val a = JSONArray(nativeSearches(limit))
        return List(a.length()) { a.getString(it) }
    }

    fun removeSearch(query: String) = nativeRemoveSearch(query)

    // ---- parsing
    private fun unwrap(json: String): JSONObject {
        val o = JSONObject(json)
        if (o.has("error")) throw CoreException(o.getString("error"))
        return o
    }

    private fun items(a: JSONArray): List<VideoItem> = List(a.length()) {
        val o = a.getJSONObject(it)
        VideoItem(
            url = o.getString("url"),
            title = o.optString("title"),
            uploader = o.optString("uploader"),
            duration = o.optLong("duration"),
            views = o.optLong("views", -1),
            thumb = o.optString("thumb").ifEmpty { null },
            avatar = o.optString("avatar").ifEmpty { null },
            date = o.optString("date"),
            plays = o.optInt("plays")
        )
    }

    private fun pairs(a: JSONArray): List<Pair<Int, String>> = List(a.length()) {
        val p = a.getJSONArray(it)
        p.getInt(0) to p.getString(1)
    }
}
