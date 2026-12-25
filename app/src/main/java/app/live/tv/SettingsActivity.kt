package app.live.tv

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min

/** Settings: one line per option, each with what it does or how it stands under its name. */
class SettingsActivity : Activity() {
    private lateinit var list: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val screen = resources.displayMetrics
        val pad = Ui.dp(this, if (screen.widthPixels > screen.heightPixels) 40 else 16)
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, Ui.dp(context, 24), pad, Ui.dp(context, 24))
            addView(Ui.label(context, "Settings", 28, Ui.TEXT, true),
                LinearLayout.LayoutParams(-2, -2))
            addView(Ui.label(context, "Live ${BuildConfig.VERSION_NAME}", 12, Ui.DIM),
                LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(context, 6) })
        }

        val version = "This is version ${BuildConfig.VERSION_NAME}"
        val update = option("Check for updates", version) { state ->
            Updater.checkNow(this) { state.text = it }
        }
        option("What's new", "What the last update brought") { Updater.showNews(this) }
        option("Channel pictures", pictures()) { state ->
            Thumbs.setOn(this, !Thumbs.isOn(this))
            state.text = pictures()
        }
        option("Clear recently watched", recent()) { state ->
            Channels.clearRecent(this)
            state.text = recent()
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.BG)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            Ui.noWash(this)
            addView(list)
        })
        update.requestFocus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Updater.onInstallStatus(this, intent)
    }

    private fun pictures() =
        if (Thumbs.isOn(this)) "On: a recent picture of each channel" else "Off: names only, uses less data"

    private fun recent() = when (val n = Channels.recent(this).size) {
        0 -> "Nothing to clear"
        1 -> "1 channel"
        else -> "$n channels"
    }

    private fun option(name: String, about: String, click: (TextView) -> Unit): View {
        val title = Ui.label(this, name, 17, Ui.TEXT, true)
        val state = Ui.label(this, about, 13.5f, Ui.DIM)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            Ui.noWash(this)
            setPadding(Ui.dp(context, 20), Ui.dp(context, 15), Ui.dp(context, 20), Ui.dp(context, 15))
            addView(title)
            addView(state, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.dp(context, 6) })
            fun style(on: Boolean) {
                background = if (on) Ui.round(Color.WHITE, Ui.dp(context, 18))
                else Ui.round(Ui.PANEL, Ui.dp(context, 18), Ui.dp(context, 1), 0x14FFFFFF)
                title.setTextColor(if (on) Ui.BG else Ui.TEXT)
                state.setTextColor(if (on) 0xFF475569.toInt() else Ui.DIM)
            }
            setOnFocusChangeListener { _, on -> style(on) }
            setOnClickListener { click(state) }
            style(false)
        }
        val width = min(Ui.dp(this, 560), resources.displayMetrics.widthPixels - list.paddingLeft - list.paddingRight)
        list.addView(row, LinearLayout.LayoutParams(width, -2).apply {
            topMargin = Ui.dp(this@SettingsActivity, if (name == "Check for updates") 22 else 10)
        })
        return row
    }
}
