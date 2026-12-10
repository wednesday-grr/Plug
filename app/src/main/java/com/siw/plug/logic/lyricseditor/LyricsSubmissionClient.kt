/*
 *     Copyright (C) 2026 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */

package com.siw.plug.logic.lyricseditor

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

sealed class SubmissionResult {
    object Success : SubmissionResult()
    data class Failure(val message: String) : SubmissionResult()
}

/** Posts a finished TTML to the Plug Community server, which queues it for Discord moderator review. */
class LyricsSubmissionClient(private val url: String = SUBMIT_URL) {
    companion object {
        const val SUBMIT_URL = "https://siw-hp-notebook.tail65dc05.ts.net/api/submit"
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
    }

    /** Blocking; call from Dispatchers.IO. */
    fun submit(artist: String, title: String, isrc: String?, maker: String?, ttml: String): SubmissionResult {
        val payload = JSONObject().apply {
            put("artist", artist)
            put("title", title)
            isrc?.takeIf { it.isNotBlank() }?.let { put("isrc", it) }
            maker?.takeIf { it.isNotBlank() }?.let { put("maker", it.trim()) }
            put("ttml", ttml)
        }.toString().toByteArray(StandardCharsets.UTF_8)
        return try {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = READ_TIMEOUT_MS
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(payload.size)
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "Gramophone/1.0")
                connection.outputStream.use { it.write(payload) }
                val status = connection.responseCode
                if (status in 200..299) SubmissionResult.Success
                else {
                    val body = connection.errorStream?.use {
                        String(it.readNBytes(2048), StandardCharsets.UTF_8)
                    }.orEmpty().trim()
                    SubmissionResult.Failure("Server returned HTTP $status" + if (body.isNotEmpty()) ": $body" else "")
                }
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            SubmissionResult.Failure(e.message ?: "Could not reach the Plug Community server")
        }
    }
}
