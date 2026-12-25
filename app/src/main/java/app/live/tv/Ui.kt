package app.live.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
    const val LINE = 0xFF1E293B.toInt()
    /** The near-black, slightly see-through boxes the player's controls float in. */
    const val BOX = 0xD914161A.toInt()
    const val PLATE = 0x1FFFFFFF

    private var regular: Typeface? = null
    private var bold: Typeface? = null

    fun isTv(c: Context): Boolean {
        if (BuildConfig.DEBUG) {
            val forced = runCatching { Settings.Global.getString(c.contentResolver, "live_layout") }.getOrNull()
            if (forced == "tv") return true
            if (forced == "phone") return false
        }
        return c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }

    fun isPhone(c: Context) = !isTv(c)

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

    fun round(fill: Int, radiusPx: Int, strokePx: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = radiusPx.toFloat()
        if (strokePx > 0) setStroke(strokePx, strokeColor)
    }

    /** The app shows focus itself, so off with the platform's grey wash. */
    fun noWash(v: View) {
        if (Build.VERSION.SDK_INT >= 26) v.defaultFocusHighlightEnabled = false
    }

    /** What a finger's press looks like, for a view with corners of [radiusPx]: set as its foreground. */
    fun press(radiusPx: Int): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), null, round(Color.WHITE, radiusPx))

    /** A D-pad button: white when focused, accent-tinted when selected, soft white otherwise. */
    fun pill(c: Context, s: String): TextView = label(c, s, 15, TEXT, true).apply {
        noWash(this)
        gravity = Gravity.CENTER
        minHeight = dp(c, 44)
        setPadding(dp(c, 18), dp(c, 8), dp(c, 18), dp(c, 8))
        isFocusable = true
        isClickable = true
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        if (isPhone(c)) foreground = press(dp(c, 22))
        setOnFocusChangeListener { _, _ -> restyle(this) }
        restyle(this)
    }

    fun restyle(t: TextView) {
        val c = t.context
        val r = dp(c, 22)
        when {
            t.isFocused -> {
                t.background = round(Color.WHITE, r)
                t.setTextColor(BG)
            }
            t.isSelected -> {
                t.background = round(0x3338BDF8, r, dp(c, 1), ACCENT)
                t.setTextColor(ACCENT)
            }
            else -> {
                t.background = round(0x14FFFFFF, r)
                t.setTextColor(TEXT)
            }
        }
    }

    /** A choice in the app's own look. */
    fun choose(a: Activity, title: String, note: CharSequence?, options: List<String>, pick: (Int) -> Unit): Dialog {
        val d = Dialog(a)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 28), dp(a, 24), dp(a, 28), dp(a, 24))
            background = round(PANEL, dp(a, 24), dp(a, 1), 0x1FFFFFFF)
        }
        box.addView(label(a, title, 21, TEXT, true))
        if (!note.isNullOrEmpty()) {
            val scroll = ScrollView(a).apply {
                isFocusable = false
                addView(label(a, note, 15, DIM).apply { setLineSpacing(0f, 1.25f) })
            }
            box.addView(scroll, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = dp(a, 14) })
        }
        val buttons = options.mapIndexed { i, s ->
            pill(a, s).also { b ->
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                b.setPadding(dp(a, 20), dp(a, 12), dp(a, 20), dp(a, 12))
                b.setOnClickListener { d.dismiss(); pick(i) }
                box.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(a, if (i == 0) 20 else 10) })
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
        val gap = dp(c, 10)
        for (s in lines) {
            if (isNotEmpty()) append('\n')
            val from = length
            append(s)
            val span = if (Build.VERSION.SDK_INT >= 28) BulletSpan(gap, ACCENT) else @Suppress("DEPRECATION") BulletSpan(gap)
            setSpan(span, from, length, 0)
        }
    }

    /** A channel's tile: its name on its own colour, with its picture over it when there is one. */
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

    /** Loading indicator: a turning arc over a faint ring, drawn only while visible. */
    class Ring(c: Context) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 5 * c.resources.displayMetrics.density
        }
        private val r = RectF()

        init {
            visibility = GONE
        }

        override fun onDraw(canvas: Canvas) {
            val sw = paint.strokeWidth
            r.set(sw, sw, width - sw, height - sw)
            paint.color = 0x33FFFFFF
            canvas.drawOval(r, paint)
            val t = SystemClock.uptimeMillis()
            val start = (t % 1000) * 0.36f
            val sweep = 60 + 200 * abs(sin(t / 700.0)).toFloat()
            paint.color = Color.WHITE
            canvas.drawArc(r, start, sweep, false, paint)
            if (visibility == VISIBLE) postInvalidateOnAnimation()
        }
    }

    /**
     * A round player button in the modern style (as in Hengam and Watch): a plain icon when idle
     * (play/pause always a white disc), a white disc with its name under it when focused on a TV,
     * and a white disc while pressed on a phone. A text button is a capsule showing its value.
     */
    class RoundButton(c: Context, kind: Int, name: String, sizeDp: Int) : View(c) {
        private val density = c.resources.displayMetrics.density
        private val size = sizeDp * density
        private val phone = isPhone(c)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val value = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private val r = RectF()
        private var kind = kind
        private var name = name
        private var valText = ""

        init {
            setFocusable(true)
            setClickable(true)
            noWash(this)
            text.textSize = 13 * c.resources.displayMetrics.scaledDensity
            text.textAlign = Paint.Align.CENTER
            value.textSize = 15 * c.resources.displayMetrics.scaledDensity
            value.textAlign = Paint.Align.CENTER
            value.typeface = font(c, true)
            contentDescription = name
        }

        fun set(k: Int, n: String) {
            if (k == kind && n == name) return
            kind = k
            name = n
            contentDescription = n
            invalidate()
        }

        fun setValue(v: String) {
            if (v == valText) return
            valText = v
            contentDescription = "$name $v"
            requestLayout()
            invalidate()
        }

        private fun capsuleText() = if (valText.isEmpty()) name else "$name $valText"

        private fun capsule() = max(size, value.measureText(capsuleText()) + 30 * density)

        private fun shapeArea() = MAX_DP * density * GROW + 10 * density

        override fun onMeasure(ws: Int, hs: Int) {
            val w = if (kind == TEXT) {
                Math.round(capsule() * GROW + 16 * density)
            } else {
                val given = MeasureSpec.getSize(ws)
                if (MeasureSpec.getMode(ws) == MeasureSpec.UNSPECIFIED) Math.round(size * 1.6f) else given
            }
            setMeasuredDimension(w, Math.round(shapeArea() + if (phone) 0f else 22 * density))
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onFocusChanged(f: Boolean, dir: Int, prev: Rect?) {
            super.onFocusChanged(f, dir, prev)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val focus = isFocused() || (phone && isPressed())
            val w = width.toFloat()
            val top = shapeArea()
            val g = if (focus) GROW else 1f
            val rad = size / 2 * g
            val cx = w / 2
            val cy = top / 2
            val main = kind == PLAY || kind == PAUSE
            val selected = isSelected
            val ink = when {
                focus || main -> BG
                selected -> ACCENT
                else -> Color.WHITE
            }
            paint.style = Paint.Style.FILL
            paint.color = when {
                focus -> Color.WHITE
                main -> 0xF2FFFFFF.toInt()
                selected -> 0x4038BDF8
                else -> Color.TRANSPARENT
            }
            if (kind == TEXT) {
                val hw = capsule() * g / 2
                r.set(cx - hw, cy - rad, cx + hw, cy + rad)
                canvas.drawRoundRect(r, rad, rad, paint)
                if (!focus && !selected) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = density
                    paint.color = 0x59FFFFFF
                    canvas.drawRoundRect(r, rad, rad, paint)
                    paint.style = Paint.Style.FILL
                }
                value.color = ink
                val fm = value.fontMetrics
                canvas.drawText(capsuleText(), cx, cy - (fm.ascent + fm.descent) / 2, value)
            } else {
                if (paint.color != Color.TRANSPARENT) canvas.drawCircle(cx, cy, rad, paint)
                if (focus && main) {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 3 * density
                    paint.color = ACCENT
                    canvas.drawCircle(cx, cy, rad + 4 * density, paint)
                    paint.style = Paint.Style.FILL
                }
                drawIcon(canvas, cx, cy, rad * (if (main) 0.95f else 1.1f), ink)
            }
            if (!focus || phone) return
            text.color = Color.WHITE
            text.typeface = font(context, true)
            canvas.drawText(name, cx, top + 16 * density, text)
        }

        /** Icons on a 24-unit grid centred on (cx, cy); [s] is the button radius. */
        private fun drawIcon(c: Canvas, cx: Float, cy: Float, s: Float, ink: Int) {
            val u = s / 12f * 0.9f
            val ox = cx - 12 * u
            val oy = cy - 12 * u
            paint.color = ink
            paint.style = Paint.Style.FILL
            path.reset()
            when (kind) {
                PLAY -> {
                    path.moveTo(ox + 8.5f * u, oy + 5 * u)
                    path.lineTo(ox + 19 * u, oy + 12 * u)
                    path.lineTo(ox + 8.5f * u, oy + 19 * u)
                    path.close()
                    c.drawPath(path, paint)
                }
                PAUSE -> {
                    r.set(ox + 6.5f * u, oy + 5 * u, ox + 10 * u, oy + 19 * u)
                    c.drawRoundRect(r, u, u, paint)
                    r.set(ox + 14 * u, oy + 5 * u, ox + 17.5f * u, oy + 19 * u)
                    c.drawRoundRect(r, u, u, paint)
                }
                LIST -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2.2f * u
                    paint.strokeCap = Paint.Cap.ROUND
                    c.drawLine(ox + 9 * u, oy + 7 * u, ox + 19 * u, oy + 7 * u, paint)
                    c.drawLine(ox + 9 * u, oy + 12 * u, ox + 19 * u, oy + 12 * u, paint)
                    c.drawLine(ox + 9 * u, oy + 17 * u, ox + 19 * u, oy + 17 * u, paint)
                    paint.style = Paint.Style.FILL
                    c.drawCircle(ox + 5.5f * u, oy + 7 * u, 1.4f * u, paint)
                    c.drawCircle(ox + 5.5f * u, oy + 12 * u, 1.4f * u, paint)
                    c.drawCircle(ox + 5.5f * u, oy + 17 * u, 1.4f * u, paint)
                }
                HEART -> {
                    path.moveTo(ox + 12 * u, oy + 20.5f * u)
                    path.cubicTo(ox + 12 * u, oy + 20.5f * u, ox + 4 * u, oy + 15.5f * u, ox + 4 * u, oy + 9.5f * u)
                    path.cubicTo(ox + 4 * u, oy + 6.5f * u, ox + 6.3f * u, oy + 4.5f * u, ox + 9 * u, oy + 4.5f * u)
                    path.cubicTo(ox + 10.6f * u, oy + 4.5f * u, ox + 11.5f * u, oy + 5.4f * u, ox + 12 * u, oy + 6.3f * u)
                    path.cubicTo(ox + 12.5f * u, oy + 5.4f * u, ox + 13.4f * u, oy + 4.5f * u, ox + 15 * u, oy + 4.5f * u)
                    path.cubicTo(ox + 17.7f * u, oy + 4.5f * u, ox + 20 * u, oy + 6.5f * u, ox + 20 * u, oy + 9.5f * u)
                    path.cubicTo(ox + 20 * u, oy + 15.5f * u, ox + 12 * u, oy + 20.5f * u, ox + 12 * u, oy + 20.5f * u)
                    path.close()
                    if (isSelected) {
                        c.drawPath(path, paint)
                    } else {
                        paint.style = Paint.Style.STROKE
                        paint.strokeWidth = 2f * u
                        paint.strokeJoin = Paint.Join.ROUND
                        c.drawPath(path, paint)
                        paint.style = Paint.Style.FILL
                    }
                }
                SETTINGS -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2f * u
                    paint.strokeCap = Paint.Cap.ROUND
                    c.drawCircle(cx, cy, 3.2f * u, paint)
                    paint.strokeWidth = 2.4f * u
                    for (i in 0 until 8) {
                        val a = Math.toRadians(i * 45.0)
                        val ca = Math.cos(a).toFloat()
                        val sa = Math.sin(a).toFloat()
                        c.drawLine(cx + ca * 5.6f * u, cy + sa * 5.6f * u,
                            cx + ca * 8f * u, cy + sa * 8f * u, paint)
                    }
                    paint.style = Paint.Style.FILL
                }
                CLOSE -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 2.2f * u
                    paint.strokeCap = Paint.Cap.ROUND
                    c.drawLine(ox + 6 * u, oy + 6 * u, ox + 18 * u, oy + 18 * u, paint)
                    c.drawLine(ox + 18 * u, oy + 6 * u, ox + 6 * u, oy + 18 * u, paint)
                    paint.style = Paint.Style.FILL
                }
            }
            paint.style = Paint.Style.FILL
        }

        companion object {
            const val PLAY = 0
            const val PAUSE = 1
            const val LIST = 2
            const val HEART = 3
            const val SETTINGS = 4
            const val CLOSE = 5
            const val TEXT = 6
            private const val MAX_DP = 60f
            private const val GROW = 1.08f
        }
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
