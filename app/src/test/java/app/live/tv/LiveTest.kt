package app.live.tv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LiveTest {
    @Test
    fun `channels are complete and have different ids`() {
        val groups = JSONObject(File("src/main/assets/channels.json").readText()).getJSONArray("groups")
        val ids = mutableListOf<String>()
        for (g in 0 until groups.length()) {
            val list = groups.getJSONObject(g).getJSONArray("channels")
            for (i in 0 until list.length()) {
                val ch = list.getJSONObject(i)
                ids += ch.getString("id")
                assertTrue(ch.getString("name").isNotBlank() && ch.getString("about").isNotBlank())
                assertTrue(ch.getString("color").matches(Regex("#[0-9A-F]{6}")))
                val urls = ch.getJSONArray("urls")
                assertTrue(urls.length() > 0)
                for (u in 0 until urls.length()) assertTrue(urls.getString(u).startsWith("https://"))
            }
        }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.none { it.contains(',') }) // saved in a list with commas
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
}
