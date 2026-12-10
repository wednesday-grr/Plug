/*
 *     Copyright (C) 2026 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */

package com.siw.plug.logic.utils

import java.io.IOException

enum class LyricsProvider { PLUG_COMMUNITY, SPICY_COMMUNITY, SPICY_COMMERCIAL, LRCLIB }

val SpicyLyricsResult.isCommunity: Boolean
    get() = attribution.source.equals("spicy_lyrics", true) ||
        attribution.source.equals("spicylyrics", true) ||
        attribution.uploaderName != null || attribution.makerName != null

/** Provider order is fixed: Plug Community, Spicy Community, Spicy Commercial, then LRCLIB. */
object LyricsWaterfall {
    val ORDER = listOf(
        LyricsProvider.PLUG_COMMUNITY, LyricsProvider.SPICY_COMMUNITY,
        LyricsProvider.SPICY_COMMERCIAL, LyricsProvider.LRCLIB
    )

    fun <T : Any> resolve(
        plug: () -> T?,
        community: () -> T?,
        commercial: () -> T?,
        lrclib: () -> T?
    ): Pair<LyricsProvider, T>? {
        plug()?.let { return LyricsProvider.PLUG_COMMUNITY to it }
        community()?.let { return LyricsProvider.SPICY_COMMUNITY to it }
        commercial()?.let { return LyricsProvider.SPICY_COMMERCIAL to it }
        lrclib()?.let { return LyricsProvider.LRCLIB to it }
        return null
    }
}

/**
 * Finds the best Spicy Lyrics sync. The API returns the community sync when one exists for the release it resolves,
 * so an ISRC lookup can return a commercial sync while a search (Spotify id) lookup finds the community one.
 */
class SpicyLyricsResolver(
    private val byIsrc: (String) -> String?,
    private val bySearch: () -> String?
) {
    constructor(client: SpicyLyricsClient, title: String?, artist: String?, durationMs: Long?) : this(
        client::lookupByIsrc, { client.lookupBySearch(title, artist, durationMs) }
    )

    /** Returns the community result if any step finds one, otherwise the commercial result. */
    fun resolve(isrc: String?, parser: (String) -> SpicyLyricsResult?): Pair<SpicyLyricsResult, String>? {
        var fallback: Pair<SpicyLyricsResult, String>? = null
        var error: IOException? = null
        val steps = buildList<() -> String?> {
            isrc?.takeIf { it.isNotBlank() }?.let { add { byIsrc(it) } }
            add(bySearch)
        }
        for (step in steps) {
            val json = try {
                step()
            } catch (e: IOException) {
                error = e
                null
            } ?: continue
            val result = parser(json) ?: continue
            if (result.isCommunity) return result to json
            if (fallback == null) fallback = result to json
        }
        if (fallback == null && error != null) throw error
        return fallback
    }
}

private const val COMMERCIAL_RECHECK_MS = 24L * 60 * 60 * 1000

/**
 * Cache-aware Spicy lookup. The `v4` key ignores entries written by older versions, and a cached
 * commercial sync is only trusted for a day so a community sync added later is picked up.
 */
internal fun loadSpicyLyrics(
    client: SpicyLyricsClient,
    cache: LyricsResponseCache,
    mediaId: String,
    isrc: String?,
    title: String?,
    artist: String?,
    durationMs: Long?
): SpicyLyricsResult? {
    val key = "spicy:v4:media:$mediaId"
    cache.get(key)?.let { json ->
        val cached = client.parse(json)
        if (cached == null) cache.remove(key)
        else if (cached.isCommunity || cache.get(key, maxAgeMs = COMMERCIAL_RECHECK_MS) != null) return cached
    }
    val found = SpicyLyricsResolver(client, title, artist, durationMs).resolve(isrc, client::parse)
        ?: return null
    cache.put(key, found.second)
    return found.first
}
