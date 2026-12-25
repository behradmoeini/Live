package app.live.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.Toast

/**
 * The main screen: rows of channels, the viewer's favourites and last watched ones first. Holding a
 * channel (or OK on the remote) adds it to the favourites or takes it out.
 */
class BrowseActivity : Activity() {
    private lateinit var page: Ui.Page
    private lateinit var rows: LinearLayout
    private var pad = 0
    private var cardW = 0
    private var pictures = true
    private var shown: List<Group> = emptyList()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val screenW = resources.displayMetrics.widthPixels
        val wide = screenW > resources.displayMetrics.heightPixels
        pad = Ui.dp(this, if (wide) 40 else 16)
        cardW = if (wide) (screenW - 2 * pad) / 5 - Ui.dp(this, 6) else (screenW - 2 * pad) * 10 / 23

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.BG)
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(Ui.label(context, "Live", 28, Ui.TEXT, true))
                addView(Ui.label(context, "LIVE", 10, Color.WHITE, true).apply {
                    setSingleLine()
                    background = Ui.round(Ui.LIVE, Ui.dp(context, 5))
                    setPadding(Ui.dp(context, 7), Ui.dp(context, 3), Ui.dp(context, 7), Ui.dp(context, 3))
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = Ui.dp(context, 10) })
            })
            addView(Ui.label(context, "Free live channels", 12, Ui.DIM),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(context, 5) })
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, Ui.dp(context, 18), pad, Ui.dp(context, 10))
            addView(brand)
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (wide) {
                addView(Ui.label(context, "v${BuildConfig.VERSION_NAME}", 12, Ui.DIM),
                    LinearLayout.LayoutParams(-2, -2).apply { rightMargin = Ui.dp(context, 16) })
                addView(TextClock(context).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    setTextColor(Ui.TEXT)
                    typeface = Ui.font(context, true)
                    includeFontPadding = false
                }, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = Ui.dp(context, 18) })
            }
            addView(Ui.pill(context, "Settings").apply { setOnClickListener { openSettings() } })
        }
        root.addView(bar)
        rows = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        page = Ui.Page(this).apply {
            setPadding(0, 0, 0, Ui.dp(context, 28))
            addView(rows)
        }
        root.addView(page, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        Updater.showNewsOnce(this)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        Thumbs.renew(this)
        Updater.check(this)
        // Pull the latest streams from LiveXTV in the background (same source as livextv.pro).
        Thread {
            val changed = Channels.refresh(this)
            if (changed) runOnUiThread {
                Channels.invalidate()
                refresh()
                Thumbs.renew(this)
            }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        Thumbs.pause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Updater.onInstallStatus(this, intent)
    }

    private fun refresh() {
        val now = listOf(
            Group("Favourites", Channels.favourites(this)),
            Group("Recently watched", Channels.recent(this))
        ).filter { it.channels.isNotEmpty() } + Channels.groups(this)
        val same = now.map { g -> g.name to g.channels } == shown.map { g -> g.name to g.channels }
        if (same && pictures == Thumbs.isOn(this)) return
        pictures = Thumbs.isOn(this)
        val first = shown.isEmpty()
        shown = now
        // Rebuilt rows lose the focus: put it back on the channel that had it, in the same row if it can be
        val had = currentFocus?.tag as? Pair<*, *>
        rows.removeAllViews()
        now.forEach { rows.addView(row(it)) }
        rows.post {
            val target = had?.let { rows.findViewWithTag<View>(it) ?: cardOf(it.second as String) } ?: cardOf(null)
            // A rebuilt row gives the focus back to its card; on the first load the first card takes it.
            // Coming back from Settings, the focus is on its button and stays there.
            if (had != null || first) target?.requestFocus()
        }
    }

    /** The first card of channel [id], or the first card of all. */
    private fun cardOf(id: String?): View? {
        for (i in 0 until rows.childCount) {
            val line = ((rows.getChildAt(i) as ViewGroup).getChildAt(1) as ViewGroup).getChildAt(0) as ViewGroup
            for (k in 0 until line.childCount) {
                val card = line.getChildAt(k)
                if (id == null || (card.tag as Pair<*, *>).second == id) return card
            }
        }
        return null
    }

    private fun row(g: Group): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, Ui.dp(context, 16), pad, Ui.dp(context, 8))
            addView(View(context).apply { background = Ui.round(Ui.ACCENT, Ui.dp(context, 2)) },
                LinearLayout.LayoutParams(Ui.dp(context, 4), Ui.dp(context, 18)))
            addView(Ui.label(context, g.name, 18, Ui.TEXT, true),
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = Ui.dp(context, 10) })
            addView(Ui.label(context, g.channels.size.toString(), 12, Ui.DIM),
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = Ui.dp(context, 8) })
        }
        box.addView(head)
        val strip = Ui.Strip(this).apply { setPadding(pad - Ui.dp(context, 8), 0, pad, 0) }
        val line = LinearLayout(this).apply { clipChildren = false }
        g.channels.forEachIndexed { i, ch ->
            line.addView(card(g, ch, strip, box), LinearLayout.LayoutParams(cardW, -2).apply {
                if (i > 0) leftMargin = Ui.dp(this@BrowseActivity, 2)
            })
        }
        strip.addView(line)
        box.addView(strip, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.dp(this@BrowseActivity, 6) })
        return box
    }

    /** Picture, live badge, name and a line about it. In focus a soft plate lies under the whole card. */
    private fun card(g: Group, ch: Channel, strip: Ui.Strip, box: View): View {
        val about = Ui.label(this, ch.about, 12, Ui.DIM).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        val name = Ui.label(this, ch.name, 15, Ui.TEXT, true).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        val inset = Ui.dp(this, 8)
        val picture = Ui.tile(this, ch, 18)
        if (ch.isLiveNow()) {
            val badge = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.round(0xCC05080E.toInt(), Ui.dp(context, 7))
                setPadding(Ui.dp(context, 7), Ui.dp(context, 4), Ui.dp(context, 7), Ui.dp(context, 4))
                addView(View(context).apply { background = Ui.round(Ui.LIVE, Ui.dp(context, 3)) },
                    LinearLayout.LayoutParams(Ui.dp(context, 6), Ui.dp(context, 6)))
                addView(Ui.label(context, "LIVE", 9, Color.WHITE, true).apply { setSingleLine() },
                    LinearLayout.LayoutParams(-2, -2).apply { leftMargin = Ui.dp(context, 5) })
            }
            picture.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT).apply {
                setMargins(Ui.dp(this@BrowseActivity, 8), Ui.dp(this@BrowseActivity, 8), 0, 0)
            })
        }
        Thumbs.show(picture, ch)
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = g.name to ch.id
            isFocusable = true
            isFocusableInTouchMode = true
            contentDescription = "${ch.name}, ${ch.about}"
            Ui.noWash(this)
            setPadding(inset, inset, inset, Ui.dp(context, 10))
            addView(picture, LinearLayout.LayoutParams(-1, (cardW - 2 * inset) * 9 / 16))
            addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 10) })
            addView(about, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 4) })
            val plate = Ui.round(Ui.PLATE, Ui.dp(context, 18), Ui.dp(context, 1), 0x1FFFFFFF)
            setOnFocusChangeListener { v, on ->
                background = if (on) plate else null
                name.setTextColor(if (on) Color.WHITE else Ui.TEXT)
                about.setTextColor(if (on) 0xFFCBD5E1.toInt() else Ui.DIM)
                val s = if (on) 1.05f else 1f
                v.animate().cancel()
                v.animate().scaleX(s).scaleY(s).setDuration(140).start()
                if (on) {
                    strip.reveal(v, Ui.dp(context, 28))
                    page.reveal(box.top, box.bottom)
                }
            }
            setOnClickListener { play(g, ch) }
            setOnLongClickListener { toggle(ch); true }
        }
    }

    private fun play(g: Group, ch: Channel) = startActivity(
        Intent(this, PlayerActivity::class.java)
            .putExtra(PlayerActivity.CHANNEL, ch.id)
            // "Recently watched" reorders itself with every change of channel, so it is not a list to zap in
            .putExtra(PlayerActivity.FAVOURITES, g.name == "Favourites")
    )

    private fun toggle(ch: Channel) {
        val on = Channels.toggleFavourite(this, ch)
        Toast.makeText(this, "${ch.name} ${if (on) "added to" else "taken out of"} your favourites", Toast.LENGTH_SHORT).show()
        refresh()
    }

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    /** Left and Right stay in their row: at its ends they do nothing. */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_MENU) {
            if (e.action == KeyEvent.ACTION_UP) openSettings()
            return true
        }
        val dir = when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            else -> 0
        }
        val f = currentFocus
        if (dir != 0 && e.action == KeyEvent.ACTION_DOWN && f?.tag is Pair<*, *>) {
            if (FocusFinder.getInstance().findNextFocus(f.parent as ViewGroup, f, dir) == null) return true
        }
        return super.dispatchKeyEvent(e)
    }
}
