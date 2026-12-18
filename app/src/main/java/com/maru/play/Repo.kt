package com.maru.play

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

data class VideoItem(
    val url: String,
    val title: String,
    val uploader: String,
    val duration: Long,
    val views: Long,
    val thumb: String?
)

data class Resolved(
    val id: String,
    val title: String,
    val uploader: String,
    val thumb: String?,
    val videoOnly: List<Pair<Int, String>>,
    val muxed: List<Pair<Int, String>>,
    val audio: String?,
    val hls: String?
) {
    /** Heights the user can choose from. */
    val heights: List<Int>
        get() = if (videoOnly.isNotEmpty() && audio != null) videoOnly.map { it.first }
        else muxed.map { it.first }
}

data class Seg(val startMs: Long, val endMs: Long)

object Repo {

    suspend fun search(query: String): List<VideoItem> = withContext(Dispatchers.IO) {
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(
            query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), ""
        )
        SearchInfo.getInfo(service, handler).relatedItems
            .filterIsInstance<StreamInfoItem>()
            .map {
                VideoItem(
                    url = it.url,
                    title = it.name,
                    uploader = it.uploaderName ?: "",
                    duration = it.duration,
                    views = it.viewCount,
                    thumb = it.thumbnails.maxByOrNull { img -> img.height }?.url
                )
            }
    }

    suspend fun resolve(url: String): Resolved = withContext(Dispatchers.IO) {
        val info = StreamInfo.getInfo(ServiceList.YouTube, url)

        val videoOnly = info.videoOnlyStreams
            .filter { it.isUrl && it.content.isNotEmpty() && it.height > 0 }
            .groupBy { it.height }
            .map { (h, list) ->
                val noAv1 = list.filter { !it.codec.orEmpty().startsWith("av01") }.ifEmpty { list }
                val pick = noAv1.firstOrNull { it.format == MediaFormat.MPEG_4 } ?: noAv1.first()
                h to pick.content
            }
            .sortedBy { it.first }

        val muxed = info.videoStreams
            .filter { it.isUrl && it.content.isNotEmpty() && it.height > 0 }
            .groupBy { it.height }
            .map { (h, list) ->
                val pick = list.firstOrNull { it.format == MediaFormat.MPEG_4 } ?: list.first()
                h to pick.content
            }
            .sortedBy { it.first }

        val audios = info.audioStreams.filter { it.isUrl && it.content.isNotEmpty() }
        val original = audios.filter {
            it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL
        }.ifEmpty { audios }
        val audio = (original.filter { it.format == MediaFormat.M4A }.ifEmpty { original })
            .maxByOrNull { it.averageBitrate }?.content

        Resolved(
            id = info.id,
            title = info.name,
            uploader = info.uploaderName ?: "",
            thumb = info.thumbnails.maxByOrNull { it.height }?.url,
            videoOnly = videoOnly,
            muxed = muxed,
            audio = audio,
            hls = info.hlsUrl?.takeIf { it.isNotEmpty() }
        )
    }
}

object SponsorBlock {
    private val client = OkHttpClient()

    suspend fun fetch(videoId: String): List<Seg> = withContext(Dispatchers.IO) {
        try {
            val url = "https://sponsor.ajay.app/api/skipSegments".toHttpUrl().newBuilder()
                .addQueryParameter("videoID", videoId)
                .addQueryParameter("categories", "[\"sponsor\",\"selfpromo\",\"interaction\"]")
                .build()
            val req = okhttp3.Request.Builder().url(url).build()
            client.newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use emptyList<Seg>()
                val arr = JSONArray(r.body?.string() ?: "[]")
                (0 until arr.length()).map {
                    val s = arr.getJSONObject(it).getJSONArray("segment")
                    Seg((s.getDouble(0) * 1000).toLong(), (s.getDouble(1) * 1000).toLong())
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}
