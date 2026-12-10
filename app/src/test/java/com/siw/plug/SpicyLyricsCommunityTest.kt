package com.siw.plug

import android.app.Application
import com.siw.plug.logic.utils.LyricsProvider
import com.siw.plug.logic.utils.LyricsWaterfall
import com.siw.plug.logic.utils.LrcUtils
import com.siw.plug.logic.utils.PlugCommunityClient
import com.siw.plug.logic.utils.SemanticLyrics
import com.siw.plug.logic.utils.SpicyLyricsClient
import com.siw.plug.logic.utils.SpicyLyricsResolver
import com.siw.plug.logic.utils.isCommunity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class SpicyLyricsCommunityTest {
    private val client = SpicyLyricsClient("sl_pk_test")

    private fun community(type: String, content: String) = """
        {"Body":{"source":"spicy_lyrics","Type":"$type",
         "UploadAttribution":{
           "Uploader":{"id":"790942393255329803","username":"spikerko"},
           "Maker":{"id":"42","username":"gc","url":"https://example.com/gc"}},
         $content},"Status":200,"Type":"object"}
    """.trimIndent()

    @Test
    fun parsesCommunitySyllableSyncWithInstrumentalAndDirectSyllables() {
        val result = client.parse(community("Syllable", """
            "Content":[
              {"Type":"Instrumental","Lead":{"StartTime":0,"EndTime":5}},
              {"Type":"Vocal","OppositeAligned":false,"Lead":{"StartTime":5,"EndTime":6,"Syllables":[
                {"Text":"hel","StartTime":5,"EndTime":5.4,"IsPartOfWord":true},
                {"Text":"lo","StartTime":5.4,"EndTime":6,"IsPartOfWord":false}]}},
              {"Type":"Vocal","Syllables":[{"Text":"again","StartTime":7,"EndTime":8}]}
            ]
        """))!!
        assertTrue(result.isCommunity)
        val lines = (result.lyrics as SemanticLyrics.SyncedLyrics).text.filterNot { it.text.contains('•') }
        assertEquals(listOf("hello", "again"), lines.map { it.text })
        assertEquals("spikerko", result.attribution.uploaderName)
        assertEquals("gc", result.attribution.makerName)
        assertEquals("https://example.com/gc", result.attribution.makerUrl)
    }

    @Test
    fun parsesCommunityLineSync() {
        val result = client.parse(community("Line", """
            "Content":[{"Type":"Vocal","Text":"A line","StartTime":1,"EndTime":2,"OppositeAligned":false}]
        """))!!
        assertEquals("A line", (result.lyrics as SemanticLyrics.SyncedLyrics).text.first { !it.text.contains('•') }.text)
        assertEquals("spikerko", result.attribution.uploaderName)
    }

    @Test
    fun parsesCommunityStaticLinesKeyAndMissingType() {
        val static = client.parse(community("Static", """"Lines":[{"Text":"One"},{"Text":"Two"}]"""))!!
        assertTrue(static.lyrics is SemanticLyrics.UnsyncedLyrics)
        val inferred = client.parse(
            """{"Body":{"source":"spicy_lyrics","Content":[{"Text":"Hi","StartTime":1,"EndTime":2}]}}"""
        )
        assertNotNull(inferred)
        assertTrue(inferred!!.lyrics is SemanticLyrics.SyncedLyrics)
    }

    @Test
    fun resolverPrefersCommunityFoundBySearchOverCommercialFoundByIsrc() {
        val commercial = """{"source":"apple_music","Body":{"Type":"Line","Content":[{"Text":"c","StartTime":1,"EndTime":2}]}}"""
        val comm = community("Line", """"Content":[{"Text":"c","StartTime":1,"EndTime":2}]""")
        val resolver = SpicyLyricsResolver({ commercial }, { comm })
        val found = resolver.resolve("ISRC", client::parse)!!
        assertTrue(found.first.isCommunity)
        assertEquals(comm, found.second)
    }

    @Test
    fun resolverFallsBackToCommercialWhenNoCommunity() {
        val commercial = """{"source":"apple_music","Body":{"Type":"Line","Content":[{"Text":"c","StartTime":1,"EndTime":2}]}}"""
        val found = SpicyLyricsResolver({ commercial }, { null }).resolve("ISRC", client::parse)!!
        assertFalse(found.first.isCommunity)
        assertNull(SpicyLyricsResolver({ null }, { null }).resolve("ISRC", client::parse))
    }

    @Test
    fun notoriousIvycombCommunityPayloadBeatsAppleMusicResult() {
        val apple = """{"Body":{"Type":"Line","SongWriters":["Jessie Bee"],"Content":[
            {"Type":"Vocal","Text":"Don't want no money","StartTime":13.87,"EndTime":14.78}],
            "id":"3898l3TwIGj6ETnyupaoJm","source":"apple_music",
            "ids":{"spotify":"3898l3TwIGj6ETnyupaoJm","isrc":"QZTB52341758"}},"Status":200,"Type":"object"}"""
        val comm = """{"Body":{"Type":"Syllable","SongWriters":["YonKaGor"],"Content":[
            {"Type":"Vocal","Lead":{"StartTime":13.8,"EndTime":14.8,"Syllables":[
              {"Text":"Don't","StartTime":13.8,"EndTime":14.2,"IsPartOfWord":false}]}}],
            "id":"3898l3TwIGj6ETnyupaoJm","source":"spicy_lyrics",
            "UploadAttribution":{"Uploader":{"id":"1","username":"ivy_fan"},"Maker":{"id":"2","username":"maker"}}},
            "Status":200,"Type":"object"}"""
        val parsedApple = client.parse(apple)!!
        assertFalse(parsedApple.isCommunity)
        val found = SpicyLyricsResolver({ apple }, { comm }).resolve("QZTB52341758", client::parse)!!
        assertTrue(found.first.isCommunity)
        assertEquals("ivy_fan", found.first.attribution.uploaderName)
        // Attribution alone also marks a payload as community even without a source field.
        assertTrue(client.parse(comm.replace("\"source\":\"spicy_lyrics\",", ""))!!.isCommunity)
    }

    @Test
    fun searchNormalizationStripsNoise() {
        assertEquals("NOTORIOUS", SpicyLyricsClient.normalizeSearchTitle("NOTORIOUS (feat. Stephanafro)"))
        assertEquals("Song", SpicyLyricsClient.normalizeSearchTitle("Song [Remastered] (Live)"))
        assertEquals("Song", SpicyLyricsClient.normalizeSearchTitle("Song - 2011 Remaster"))
        assertEquals("Song", SpicyLyricsClient.normalizeSearchTitle("Song feat. Someone"))
        assertEquals("ivycomb", SpicyLyricsClient.normalizeSearchArtist("ivycomb, Stephanafro"))
        assertEquals("A", SpicyLyricsClient.normalizeSearchArtist("A feat. B"))
    }

    @Test
    fun waterfallOrderIsPlugCommunityCommercialLrclib() {
        assertEquals(
            listOf(
                LyricsProvider.PLUG_COMMUNITY, LyricsProvider.SPICY_COMMUNITY,
                LyricsProvider.SPICY_COMMERCIAL, LyricsProvider.LRCLIB
            ),
            LyricsWaterfall.ORDER
        )
        val calls = mutableListOf<String>()
        val last = LyricsWaterfall.resolve(
            { calls += "plug"; null }, { calls += "community"; null },
            { calls += "commercial"; null }, { calls += "lrclib"; "x" }
        )
        assertEquals(listOf("plug", "community", "commercial", "lrclib"), calls)
        assertEquals(LyricsProvider.LRCLIB to "x", last)

        calls.clear()
        val first = LyricsWaterfall.resolve(
            { calls += "plug"; "p" }, { calls += "community"; "a" },
            { calls += "commercial"; "b" }, { calls += "lrclib"; "c" }
        )
        assertEquals(listOf("plug"), calls)
        assertEquals(LyricsProvider.PLUG_COMMUNITY to "p", first)
    }

    @Test
    fun plugCommunityEndpointIsTailscaleFunnel() {
        assertEquals("https://siw-hp-notebook.tail65dc05.ts.net/api/lyrics", PlugCommunityClient.BASE_URL)
    }

    @Test
    fun plugCommunityTimeoutFallsThrough() {
        java.net.ServerSocket(0).use { server ->
            val plug = PlugCommunityClient("http://127.0.0.1:${server.localPort}", 300)
            val options = LrcUtils.LrcParserOptions(trim = true, multiLine = true, errorText = null)
            val start = System.currentTimeMillis()
            val calls = mutableListOf<String>()
            val result = LyricsWaterfall.resolve(
                { calls += "plug"; plug.fetch("Artist", "Title", null, null, options) },
                { calls += "community"; null }, { calls += "commercial"; null },
                { calls += "lrclib"; "lrc" }
            )
            assertTrue(System.currentTimeMillis() - start < 3_000)
            assertEquals(listOf("plug", "community", "commercial", "lrclib"), calls)
            assertEquals(LyricsProvider.LRCLIB to "lrc", result)
        }
    }

    @Test
    fun plugCommunityParsesLrcPayload() {
        val body = """{"source":"plug_community_server","format":"lrc","maker":"Mk","uploader":"Up","lyrics":"[00:01.00]Hello\n[00:03.00]World"}"""
        java.net.ServerSocket(0).use { server ->
            val thread = Thread {
                server.accept().use { s ->
                    s.getInputStream().read(ByteArray(4096))
                    val bytes = body.toByteArray()
                    s.getOutputStream().write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\n\r\n").toByteArray() + bytes
                    )
                }
            }.also { it.start() }
            val options = LrcUtils.LrcParserOptions(trim = true, multiLine = true, errorText = null)
            val result = PlugCommunityClient("http://127.0.0.1:${server.localPort}", 3_500)
                .fetch("A", "T", "ISRC1", null, options)
            thread.join()
            assertNotNull(result)
            assertEquals("plug_community_server", result!!.attribution.source)
            assertTrue(result.lyrics is SemanticLyrics.SyncedLyrics)
        }
    }
}
