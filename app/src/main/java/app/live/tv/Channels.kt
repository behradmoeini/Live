package app.live.tv

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * One stream from LiveXTV (sourced from ppv.st API). [urls] are the embed URLs to try in order
 * (HD first, then any SD/substream alternates).
 */
class Channel(
    val id: String,
    val name: String,
    val about: String,
    val color: Int,
    val urls: List<String>,
    val poster: String = "",
    val alwaysLive: Boolean = false,
    val startsAt: Long = 0L,
    val endsAt: Long = 0L,
    val viewers: String = ""
)

class Group(val name: String, val channels: List<Channel>)

/** True when the channel is on the air now (a 24/7 channel or a programme in its time window). */
fun Channel.isLiveNow(): Boolean = alwaysLive || about.contains("Live now") || about.contains("Live 24/7")

/** LiveXTV streams, fetched from the same API the livextv.pro website uses. */
object Channels {
    private const val RECENT_MAX = 12
    private const val API = "https://api.ppv.st/api/streams"
    private const val CACHE = "livextv_api_cache.json"
    private const val CACHE_MAX_MS = 5 * 60_000L
    @Volatile private var loaded: List<Group>? = null

    fun groups(c: Context): List<Group> = loaded ?: loadCached(c).also { loaded = it }

    fun all(c: Context): List<Channel> = groups(c).flatMap { it.channels }

    /** Fetches fresh streams from the website's API. Returns true when new data was loaded. */
    fun refresh(c: Context): Boolean {
        val json = runCatching { fetch(API) }.getOrNull() ?: return false
        val groups = runCatching { parseApi(json) }.getOrNull() ?: return false
        if (groups.isEmpty()) return false
        c.getSharedPreferences("channels", Context.MODE_PRIVATE).edit()
            .putString(CACHE, json).putLong("cache_at", System.currentTimeMillis()).apply()
        loaded = groups
        return true
    }

    /** Force reload from cache (used after refresh). */
    fun invalidate() { loaded = null }

    private fun loadCached(c: Context): List<Group> {
        val prefs = c.getSharedPreferences("channels", Context.MODE_PRIVATE)
        val cached = prefs.getString(CACHE, null)
        if (!cached.isNullOrBlank()) {
            runCatching { parseApi(cached) }.getOrNull()?.let { if (it.isNotEmpty()) return it }
        }
        // First launch / no cache: use the bundled snapshot immediately so the UI is instant,
        // then BrowseActivity refreshes from the API in the background.
        return runCatching { parseAsset(c) }.getOrElse { emptyList() }
    }

    private fun parseAsset(c: Context): List<Group> = parseApiLikeAsset(
        c.assets.open("channels.json").bufferedReader().use { it.readText() }
    )

    /** Parses the ppv.st API response (same source livextv.pro uses). */
    fun parseApi(json: String): List<Group> {
        val root = JSONObject(json)
        val arr = root.optJSONArray("streams") ?: return parseApiLikeAsset(json)
        val groups = mutableListOf<Group>()
        for (i in 0 until arr.length()) {
            val cat = arr.getJSONObject(i)
            val name = cat.optString("category", "Live")
            val items = cat.optJSONArray("streams") ?: continue
            val channels = mutableListOf<Channel>()
            for (j in 0 until items.length()) {
                val s = items.getJSONObject(j)
                val iframe = s.optString("iframe", "")
                if (iframe.isBlank()) continue
                val urls = mutableListOf(iframe)
                val subs = s.optJSONArray("substreams")
                if (subs != null) {
                    for (k in 0 until subs.length()) {
                        val u = subs.getJSONObject(k).optString("iframe", "")
                        if (u.isNotBlank() && u !in urls) urls.add(u)
                    }
                }
                val color = parseColor(s.optJSONArray("colors"))
                val id = "ppv-" + s.optInt("id", iframe.hashCode())
                val tag = s.optString("tag", "").trim()
                val always = s.optInt("always_live", 0) == 1
                val starts = s.optLong("starts_at", 0L)
                val ends = s.optLong("ends_at", 0L)
                val about = buildAbout(tag, always, starts, ends, s.optString("viewers", ""))
                channels.add(Channel(
                    id = id,
                    name = s.optString("name", "Live"),
                    about = about,
                    color = color,
                    urls = urls,
                    poster = s.optString("poster", ""),
                    alwaysLive = always,
                    startsAt = starts,
                    endsAt = ends,
                    viewers = s.optString("viewers", "")
                ))
            }
            if (channels.isNotEmpty()) groups.add(Group(name, channels))
        }
        return groups
    }

    /** Back-compat: parse the old bundled asset format if it looks like {groups:[...]}. */
    private fun parseApiLikeAsset(json: String): List<Group> {
        val root = JSONObject(json)
        val arr = root.optJSONArray("groups") ?: return emptyList()
        return arr.objects().map { g ->
            Group(g.getString("name"), g.getJSONArray("channels").objects().map { ch ->
                val urls = ch.getJSONArray("urls")
                Channel(
                    ch.getString("id"), ch.getString("name"), ch.optString("about", ""),
                    Color.parseColor(ch.optString("color", "#1E4D8C")),
                    List(urls.length()) { urls.getString(it) },
                    ch.optString("poster", ""))
            })
        }
    }

    private fun buildAbout(tag: String, always: Boolean, starts: Long, ends: Long, viewers: String): String {
        val now = System.currentTimeMillis() / 1000L
        val status = when {
            always -> "Live 24/7"
            starts > 0 && now in starts..ends -> "Live now"
            starts > now -> "Upcoming"
            ends in 1 until now -> "Ended"
            else -> ""
        }
        val parts = mutableListOf<String>()
        if (tag.isNotBlank()) parts.add(tag)
        if (status.isNotBlank()) parts.add(status)
        val v = viewers.trim()
        if (v.isNotEmpty() && v != "0" && status.startsWith("Live")) parts.add("$v watching")
        return parts.joinToString(" · ").ifBlank { "LiveXTV" }
    }

    private fun parseColor(colors: JSONArray?): Int {
        val hex = colors?.optString(0, null) ?: return 0xFF1E4D8C.toInt()
        return runCatching { Color.parseColor(hex) }.getOrElse { 0xFF1E4D8C.toInt() }
    }

    private fun fetch(url: String): String {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", "LiveXTV-Android/1.0")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw java.io.IOException("HTTP $code")
            return body
        } finally {
            c.disconnect()
        }
    }

    fun favourites(c: Context) = saved(c, "favourites")
    fun recent(c: Context) = saved(c, "recent")
    fun isFavourite(c: Context, ch: Channel) = ids(c, "favourites").contains(ch.id)

    /** Adds or removes it; true when it is now a favourite. */
    fun toggleFavourite(c: Context, ch: Channel): Boolean {
        val ids = ids(c, "favourites")
        val on = !ids.contains(ch.id)
        save(c, "favourites", if (on) ids + ch.id else ids - ch.id)
        return on
    }

    fun watched(c: Context, ch: Channel) =
        save(c, "recent", (listOf(ch.id) + (ids(c, "recent") - ch.id)).take(RECENT_MAX))

    fun clearRecent(c: Context) = save(c, "recent", emptyList())

    private fun saved(c: Context, key: String): List<Channel> {
        val byId = all(c).associateBy { it.id }
        return ids(c, key).mapNotNull { byId[it] }
    }

    private fun prefs(c: Context) = c.getSharedPreferences("channels", Context.MODE_PRIVATE)
    private fun ids(c: Context, key: String) =
        prefs(c).getString(key, "").orEmpty().split(',').filter { it.isNotEmpty() }
    private fun save(c: Context, key: String, ids: List<String>) =
        prefs(c).edit().putString(key, ids.joinToString(",")).apply()

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }
}
