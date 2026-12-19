package com.maru.play

import kotlin.math.abs

data class VideoItem(
    val url: String,
    val title: String,
    val uploader: String,
    val duration: Long,
    val views: Long,
    val thumb: String?,
    val avatar: String? = null,
    val date: String = "",
    val plays: Int = 0
)

/** A playable video: stream URLs already chosen by the Rust core. */
data class Resolved(
    val id: String,
    val title: String,
    val uploader: String,
    val thumb: String?,
    val duration: Long,
    val userAgent: String,
    val videoOnly: List<Pair<Int, String>>,
    val muxed: List<Pair<Int, String>>,
    val audio: String?,
    val hls: String?
) {
    private val separate get() = videoOnly.isNotEmpty() && audio != null

    /** Resolutions the user can pick from. */
    val heights: List<Int> get() = (if (separate) videoOnly else muxed).map { it.first }

    fun closest(list: List<Pair<Int, String>>, height: Int): String =
        list.minBy { abs(it.first - height) }.second
}
