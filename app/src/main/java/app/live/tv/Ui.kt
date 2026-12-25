package app.live.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.style.BulletSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * The look all screens share: Hengam's and Watch's (deep navy, slate, sky blue, Vazirmatn). Focus
 * is shown by fill, size and white, never by a heavy frame.
 */
object Ui {
    const val BG = 0xFF05080E.toInt()
    const val PANEL = 0xFF111827.toInt()
    const val ACCENT = 0xFF38BDF8.toInt()
    const val TEXT = 0xFFF1F5F9.toInt()
    const val DIM = 0xFF94A3B8.toInt()
    const val LIVE = 0xFFE11D48.toInt()

    private var regular: Typeface? = null
    private var bold: Typeface? = null

    fun isTv(c: Context) = c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    fun dp(c: Context, v: Number) = Math.round(v.toFloat() * c.resources.displayMetrics.density)

    fun font(c: Context, isBold: Boolean): Typeface {
        if (regular == null) {
            regular = Typeface.createFromAsset(c.assets, "fonts/Vazirmatn-Regular.ttf")
            bold = Typeface.createFromAsset(c.assets, "fonts/Vazirmatn-Bold.ttf")
        }
        return (if (isBold) bold else regular)!!
    }

    fun label(c: Context, s: CharSequence, sp: Number, color: Int, isBold: Boolean = false) = TextView(c).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp.toFloat())
        setTextColor(color)
        typeface = font(c, isBold)
        includeFontPadding = false
    }

    fun round(fill: Int, radiusPx: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radiusPx.toFloat()
    }

    /** The app shows focus itself, so off with the platform's grey wash. */
    fun noWash(v: View) {
        if (Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
    }

    fun pill(c: Context, s: String): TextView = label(c, s, 15, TEXT, true).apply {
        noWash(this)
        gravity = Gravity.CENTER
        minHeight = dp(c, 48)
        setPadding(dp(c, 20), dp(c, 8), dp(c, 20), dp(c, 8))
        isFocusable = true
        isClickable = true
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        fun style(on: Boolean) {
            background = round(if (on) Color.WHITE else 0x14FFFFFF, dp(c, 24))
            setTextColor(if (on) BG else TEXT)
        }
        setOnFocusChangeListener { _, f -> style(f) }
        style(false)
    }

    /** A choice in the app's own look. */
    fun choose(a: Activity, title: String, note: CharSequence?, options: List<String>, pick: (Int) -> Unit): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 28), dp(a, 24), dp(a, 28), dp(a, 24))
            background = round(PANEL, dp(a, 24))
        }
        box.addView(label(a, title, 20, TEXT, true))
        if (!note.isNullOrEmpty()) {
            val scroll = ScrollView(a).apply {
                isFocusable = false
                addView(label(a, note, 15, TEXT).apply { setLineSpacing(0f, 1.25f) })
            }
            box.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = dp(a, 14) })
        }
        val buttons = options.mapIndexed { i, s ->
            pill(a, s).also { b ->
                b.setOnClickListener { d.dismiss(); pick(i) }
                box.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(a, if (i == 0) 20 else 8) })
            }
        }
        d.setContentView(box)
        d.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val screen = a.resources.displayMetrics
            setLayout(min(dp(a, 460), screen.widthPixels - dp(a, 32)), ViewGroup.LayoutParams.WRAP_CONTENT)
            setDimAmount(0.75f)
        }
        d.show()
        buttons.firstOrNull()?.let { it.post { it.requestFocus() } }
        return d
    }

    fun bullets(c: Context, lines: List<String>): CharSequence = SpannableStringBuilder().apply {
        for (s in lines) {
            if (isNotEmpty()) append('\n')
            val from = length
            append(s)
            setSpan(BulletSpan(dp(c, 10), ACCENT), from, length, 0)
        }
    }

    /** A channel's tile: its name on its own colour. */
    fun tile(c: Context, ch: Channel, sp: Number): FrameLayout = FrameLayout(c).apply {
        background = GradientDrawable(
            GradientDrawable.Orientation.TL_BR, intArrayOf(ch.color, darker(ch.color))
        ).apply { cornerRadius = dp(c, 12).toFloat() }
        clipToOutline = true
        val name = label(c, ch.name, sp, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(dp(c, 8), 0, dp(c, 8), 0)
        }
        addView(name, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        addView(ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }, FrameLayout.LayoutParams(-1, -1))
    }

    private fun darker(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] *= 0.45f
        return Color.HSVToColor(hsv)
    }

    /** Scrolls down the page only when told to, so a row in full view leaves the page still. */
    class Page(c: Context) : ScrollView(c) {
        private var anim: ValueAnimator? = null

        init {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            noWash(this)
        }

        override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect) = 0

        fun reveal(top: Int, bottom: Int) {
            val to = target(scrollY, height, top, bottom, getChildAt(0).height + paddingTop + paddingBottom)
            anim?.cancel()
            anim = slide(scrollY, to) { scrollTo(0, it) }
        }
    }

    class Strip(c: Context) : HorizontalScrollView(c) {
        private var anim: ValueAnimator? = null

        init {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            clipChildren = false
            noWash(this)
        }

        override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect) = 0

        fun reveal(card: View, margin: Int) {
            val to = target(scrollX, width, card.left - margin + paddingLeft, card.right + margin + paddingLeft,
                getChildAt(0).width + paddingLeft + paddingRight)
            anim?.cancel()
            anim = slide(scrollX, to) { scrollTo(it, 0) }
        }
    }

    /** Where to scroll so that [from]..[to] is in view, by the shortest way. */
    fun target(now: Int, size: Int, from: Int, to: Int, content: Int): Int {
        val goal = if (from < now) from else if (to > now + size) min(from, to - size) else now
        return max(0, min(goal, content - size))
    }

    private fun slide(from: Int, to: Int, step: (Int) -> Unit): ValueAnimator? {
        if (from == to) return null
        return ValueAnimator.ofInt(from, to).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener { step(it.animatedValue as Int) }
            start()
        }
    }
}
