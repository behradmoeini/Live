package app.live.tv

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

/** One channel. [urls]: the broadcaster's own streams, the first one first and then the spares. */
class Channel(val id: String, val name: String, val about: String, val color: Int, val urls: List<String>)

class Group(val name: String, val channels: List<Channel>)

/** The channels (assets/channels.json), and which ones the viewer likes and watched last. */
object Channels {
    private const val RECENT_MAX = 8
    private var loaded: List<Group>? = null

    fun groups(c: Context): List<Group> = loaded ?: parse(
        c.assets.open("channels.json").bufferedReader().use { it.readText() }
    ).also { loaded = it }

    fun all(c: Context): List<Channel> = groups(c).flatMap { it.channels }

    fun parse(json: String): List<Group> = JSONObject(json).getJSONArray("groups").objects().map { g ->
        Group(g.getString("name"), g.getJSONArray("channels").objects().map { ch ->
            val urls = ch.getJSONArray("urls")
            Channel(
                ch.getString("id"), ch.getString("name"), ch.getString("about"),
                Color.parseColor(ch.getString("color")), List(urls.length()) { urls.getString(it) })
        })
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
