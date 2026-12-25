package app.live.tv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LiveTest {
    @Test
    fun `bundled livextv api snapshot parses into channels`() {
        val json = File("src/main/assets/channels.json").readText()
        val groups = Channels.parseApi(json)
        assertTrue("expected LiveXTV stream groups", groups.isNotEmpty())
        val ids = mutableListOf<String>()
        for (g in groups) {
            assertTrue(g.name.isNotBlank())
            assertTrue(g.channels.isNotEmpty())
            for (ch in g.channels) {
                ids += ch.id
                assertTrue(ch.name.isNotBlank())
                assertTrue(ch.about.isNotBlank())
                assertTrue(ch.urls.isNotEmpty())
                assertTrue(ch.urls.all { it.startsWith("https://") })
                assertTrue(ch.id.none { it == ',' }) // saved in a list with commas
            }
        }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `api parser reads iframe and substreams`() {
        val json = """
            {"success":true,"streams":[{"category":"Football","streams":[
              {"id":1,"name":"Match A","tag":"UEFA","always_live":0,"starts_at":0,"ends_at":0,
               "poster":"https://img.test/a.jpg","iframe":"https://streamer.st/embed/a",
               "substreams":[{"iframe":"https://streamer.st/embed/a_540p"}],"colors":["#112233"]}
            ]}]}
        """.trimIndent()
        val groups = Channels.parseApi(json)
        assertEquals(1, groups.size)
        val ch = groups[0].channels[0]
        assertEquals("ppv-1", ch.id)
        assertEquals("Match A", ch.name)
        assertEquals(listOf("https://streamer.st/embed/a", "https://streamer.st/embed/a_540p"), ch.urls)
        assertEquals("https://img.test/a.jpg", ch.poster)
    }

    @Test
    fun `picture comes from the smallest good rendition`() {
        val m = "#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1280x720\na\n#EXT-X-STREAM-INF:RESOLUTION=640x360\nb\n#EXT-X-STREAM-INF:RESOLUTION=320x180\nc"
        assertEquals("b", Thumbs.smallVariant(m))
        assertNull(Thumbs.smallVariant("#EXTM3U\n#EXTINF:6,\nseg.ts"))
    }

    @Test
    fun `scrolls only as far as needed`() {
        assertEquals(100, Ui.target(100, 500, 200, 400, 2000))
        assertEquals(50, Ui.target(100, 500, 50, 250, 2000))
        assertEquals(300, Ui.target(100, 500, 600, 800, 2000))
        assertEquals(1500, Ui.target(1400, 500, 1900, 2100, 2000))
    }

    @Test
    fun `hd sources are tried before sd fallbacks`() {
        val urls = listOf(
            "https://streamer.st/embed/a_540p",
            "https://streamer.st/embed/a",
            "https://streamer.st/embed/a-2"
        )
        assertEquals(
            listOf(
                "https://streamer.st/embed/a",
                "https://streamer.st/embed/a-2",
                "https://streamer.st/embed/a_540p"
            ),
            Embed.order(urls)
        )
        assertEquals(
            listOf("https://streamer.st/embed/a", "https://streamer.st/embed/a_540p"),
            Embed.order(listOf("https://streamer.st/embed/a", "https://streamer.st/embed/a_540p"))
        )
    }

    @Test
    fun `embed pages block adverts and stay on their own site`() {
        assertTrue(Embed.isEmbed("https://streamer.st/embed/nfl-network"))
        assertFalse(Embed.isEmbed("https://cdn.example/stream/index.m3u8?token=1"))
        assertTrue(Embed.blocked("https://adexchangeclear.com/ad.js"))
        assertTrue(Embed.blocked("https://wpnxiswpuyrfn.icu/script.js"))
        assertFalse(Embed.blocked("https://streamer.st/embed/nfl-network"))
        assertFalse(Embed.blocked("https://netanyahu.indianservers.st/secure/token/0/1/NFLN/index.m3u8"))
        assertTrue(Embed.allowNav("https://streamer.st/embed/nfl-network"))
        assertTrue(Embed.allowNav("https://livextv.pro/"))
        assertFalse(Embed.allowNav("https://streamer.st.evil.example/embed/a"))
        assertFalse(Embed.allowNav("https://ads.example.com/pop"))
        assertFalse(Embed.allowNav("intent://evil"))
    }
}
