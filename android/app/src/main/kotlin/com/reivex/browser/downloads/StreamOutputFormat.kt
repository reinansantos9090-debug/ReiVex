package com.reivex.browser.downloads

/** Container for an adaptive download, independent of the source codecs. */
internal enum class StreamOutputFormat(val extension: String, val mime: String, val muxer: String) {
    MP4("mp4", "video/mp4", "mp4"),
    MKV("mkv", "video/x-matroska", "matroska"),
}
