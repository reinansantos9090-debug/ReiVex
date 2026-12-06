package com.reivex.browser.feeds

import java.util.UUID

data class FeedSource(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val url: String,
    val enabled: Boolean = true,
    val addedAt: Long = System.currentTimeMillis(),
)

data class FeedEntry(
    val id: String,
    val sourceId: String,
    val sourceTitle: String,
    val title: String,
    val summary: String,
    val link: String?,
    val enclosureUrl: String?,
    val enclosureMime: String?,
    val publishedAt: String?,
    val discoveredAt: Long = System.currentTimeMillis(),
    val reviewed: Boolean = false,
)

data class ParsedFeed(val title: String?, val entries: List<ParsedFeedEntry>)

data class ParsedFeedEntry(
    val title: String,
    val summary: String = "",
    val link: String? = null,
    val enclosureUrl: String? = null,
    val enclosureMime: String? = null,
    val publishedAt: String? = null,
)

internal const val MAX_FEED_SOURCES = 20
internal const val MAX_FEED_ITEMS = 500
internal const val MAX_FEED_RESPONSE_BYTES = 1_048_576
