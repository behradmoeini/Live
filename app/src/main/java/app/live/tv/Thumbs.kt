package app.live.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.FrameLayout
import android.widget.ImageView
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * A recent picture of each channel, taken from its own live stream: one short piece in a small size,
 * and one frame of it. Kept on disk and taken again after [FRESH_MS], or [RETRY_MS] when it failed. One channel at a time, and only
 * while the main screen is open, so it never competes with a channel that is playing. A channel that
 * gives no picture keeps its coloured tile.
 */
object Thumbs {
    private const val TAG = "Live"
    private const val FRESH_MS = 15 * 60_000L
    private const val RETRY_MS = 2 * 60_000L
    private const val WIDTH = 480
    private const val MAX_BYTES = 6_000_000

    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newSingleThreadExecutor()
    private val memory = HashMap<String, Bitmap>()
    private val tiles = HashMap<String, MutableList<WeakReference<FrameLayout>>>()
    private val tried = HashMap<String, Long>()
    private var jobs: List<Future<*>> = emptyList()

    private fun file(c: Context, id: String) = File(File(c.cacheDir, "thumbs").apply { mkdirs() }, "$id.jpg")

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun isOn(c: Context) = prefs(c).getBoolean("pictures", true)

    /** Off: no picture is fetched or shown, the channels keep their coloured tiles. */
    fun setOn(c: Context, on: Boolean) = prefs(c).edit().putBoolean("pictures", on).apply()

    /** Shows the picture there is on [tile], and each newer one as it comes. */
    fun show(tile: FrameLayout, ch: Channel) {
        val of = tiles.getOrPut(ch.id) { mutableListOf() }
        of.removeAll { it.get() == null }
        of.add(WeakReference(tile))
        if (!isOn(tile.context)) return
        val bmp = memory[ch.id] ?: file(tile.context, ch.id).takeIf { it.exists() }
            ?.let { BitmapFactory.decodeFile(it.path) }?.also { memory[ch.id] = it }
        if (bmp != null) put(tile, bmp, false)
    }

    private fun put(tile: FrameLayout, bmp: Bitmap, fade: Boolean) {
        val view = tile.getChildAt(1) as ImageView
        val first = view.drawable == null
        view.setImageBitmap(bmp)
        if (fade && first) {
            view.alpha = 0f
            view.animate().alpha(1f).setDuration(250).start()
        }
    }

    fun renew(c: Context) {
        val app = c.applicationContext
        pause()
        if (!isOn(c)) return
        val now = System.currentTimeMillis()
        jobs = Channels.all(c).filter {
            now - file(app, it.id).lastModified() > FRESH_MS && now - (tried[it.id] ?: 0) > RETRY_MS
        }.map { ch ->
            pool.submit {
                val bmp = try {
                    take(app, ch)
                } catch (e: Exception) {
                    if (Thread.currentThread().isInterrupted || e is InterruptedException) return@submit
                    Log.i(TAG, "no picture of ${ch.id}: $e")
                    null
                }
                main.post {
                    tried[ch.id] = System.currentTimeMillis()
                    if (bmp != null) {
                        memory[ch.id] = bmp
                        tiles[ch.id]?.forEach { ref -> ref.get()?.let { put(it, bmp, true) } }
                    }
                }
            }
        }
    }

    fun pause() {
        jobs.forEach { it.cancel(true) }
        jobs = emptyList()
    }

    private fun take(c: Context, ch: Channel): Bitmap? {
        // For LiveXTV API streams we have a poster image URL; prefer it.
        if (ch.poster.startsWith("http")) {
            val data = bytes(URL(ch.poster))
            val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: throw IOException("no image")
            val small = if (bmp.width > WIDTH) Bitmap.createScaledBitmap(bmp, WIDTH, WIDTH * bmp.height / bmp.width, true) else bmp
            val out = file(c, ch.id)
            val tmp = File(out.path + ".tmp")
            tmp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            tmp.renameTo(out)
            return small
        }
        // Fallback for direct HLS URLs: grab a frame from the stream.
        val (base, text) = text(ch.urls.first())
        val piece = File(c.cacheDir, "piece")
        try {
            val variant = smallVariant(text)
            val (mediaBase, media) = if (variant == null) base to text else text(URL(base, variant).toString())
            if (media.contains("METHOD=AES") || media.contains("METHOD=SAMPLE")) throw IOException("encrypted")
            val init = Regex("#EXT-X-MAP:.*?URI=\"([^\"]+)\"").find(media)?.groupValues?.get(1)
            val segment = media.lines().lastOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
                ?: throw IOException("empty playlist")
            piece.outputStream().use { out ->
                if (init != null) out.write(bytes(URL(mediaBase, init)))
                out.write(bytes(URL(mediaBase, segment)))
            }
            val frame = frame(piece) ?: throw IOException("no frame")
            if (dark(frame)) return null
            val small = Bitmap.createScaledBitmap(frame, WIDTH, WIDTH * frame.height / frame.width, true)
            val out = file(c, ch.id)
            val tmp = File(out.path + ".tmp")
            tmp.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 82, it) }
            tmp.renameTo(out)
            return small
        } finally {
            piece.delete()
        }
    }

    /** The smallest rendition that still looks right on a card; null when [text] is itself the media playlist. */
    fun smallVariant(text: String): String? {
        val lines = text.lines().map { it.trim() }
        val all = lines.mapIndexedNotNull { i, l ->
            if (!l.startsWith("#EXT-X-STREAM-INF")) return@mapIndexedNotNull null
            val height = Regex("RESOLUTION=\\d+x(\\d+)").find(l)?.groupValues?.get(1)?.toInt() ?: 0
            val url = lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
            if (url == null) null else height to url
        }
        return (all.filter { it.first >= 270 }.minByOrNull { it.first } ?: all.maxByOrNull { it.first })?.second
    }

    private fun frame(f: File): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(f.path)
            r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            r.release()
        }
    }

    /** A black picture (between programmes) says less than the coloured tile. */
    private fun dark(b: Bitmap): Boolean {
        var sum = 0
        for (x in 1..8) for (y in 1..6) {
            val p = b.getPixel(b.width * x / 9, b.height * y / 7)
            sum += maxOf(Color.red(p), Color.green(p), Color.blue(p))
        }
        return sum / 48 < 18
    }

    private fun text(url: String): Pair<URL, String> {
        val c = connect(URL(url))
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val body = c.inputStream.bufferedReader().readText()
            return c.url to body // where a redirect led: the addresses inside are relative to it
        } finally {
            c.disconnect()
        }
    }

    private fun bytes(url: URL): ByteArray {
        val c = connect(url)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            c.inputStream.use { input ->
                while (out.size() < MAX_BYTES) {
                    if (Thread.interrupted()) throw InterruptedException()
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }

    private fun connect(url: URL) = (url.openConnection() as HttpURLConnection).apply {
        connectTimeout = 8_000
        readTimeout = 10_000
    }
}
