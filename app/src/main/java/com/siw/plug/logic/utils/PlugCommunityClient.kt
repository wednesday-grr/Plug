/*
 *     Copyright (C) 2026 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */

package com.siw.plug.logic.utils

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Client for the official Plug Community Lyrics Server, the first source in [LyricsWaterfall]. */
class PlugCommunityClient(
    private val baseUrl: String = BASE_URL,
    private val timeoutMs: Int = TIMEOUT_MS
) {
    companion object {
        const val BASE_URL = "https://siw-hp-notebook.tail65dc05.ts.net/api/lyrics"
        const val TIMEOUT_MS = 3_500
        const val SOURCE = "plug_community_server"
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
    }

    data class Payload(val format: String, val lyrics: String, val maker: String?, val uploader: String?)

    /** Returns the raw payload, or null when the server has nothing for the track. */
    fun lookup(artist: String, title: String, isrc: String?): Payload? {
        val query = buildString {
            append("artist=").append(encode(artist))
            append("&title=").append(encode(title))
            isrc?.takeIf { it.isNotBlank() }?.let { append("&isrc=").append(encode(it)) }
        }
        val connection = URL("$baseUrl?$query").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("User-Agent", "Gramophone/1.0")
            connection.setRequestProperty("Accept", "application/json")
            when (val status = connection.responseCode) {
                HttpURLConnection.HTTP_NOT_FOUND -> return null
                in 200..299 -> Unit
                else -> throw IOException("Plug Community server returned HTTP $status")
            }
            val body = connection.inputStream.use { stream ->
                val bytes = stream.readNBytes(MAX_RESPONSE_BYTES + 1)
                if (bytes.size > MAX_RESPONSE_BYTES) throw IOException("Plug Community response exceeded the size limit")
                String(bytes, StandardCharsets.UTF_8)
            }
            val json = JSONObject(body)
            val lyrics = json.optString("lyrics").takeIf { it.isNotBlank() } ?: return null
            return Payload(
                json.optString("format", "lrc").lowercase(), lyrics,
                json.optString("maker").takeIf { it.isNotBlank() },
                json.optString("uploader").takeIf { it.isNotBlank() }
            )
        } finally {
            connection.disconnect()
        }
    }

    /** Looks up and parses lyrics; any network or parse failure yields null so the waterfall continues. */
    fun fetch(
        artist: String, title: String, isrc: String?,
        mimeType: String?, options: LrcUtils.LrcParserOptions
    ): SpicyLyricsResult? {
        val payload = try {
            lookup(artist, title, isrc)
        } catch (e: IOException) {
            null
        } catch (e: org.json.JSONException) {
            null
        } ?: return null
        val parsed = LrcUtils.parseLyrics(
            payload.lyrics, mimeType, options,
            if (payload.format == "ttml") LrcUtils.LyricFormat.TTML else LrcUtils.LyricFormat.LRC
        ) ?: return null
        return SpicyLyricsResult(
            parsed, SpicyLyricsAttribution(SOURCE, emptyList(), payload.uploader, null, payload.maker, null)
        )
    }

    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8.name())
}
