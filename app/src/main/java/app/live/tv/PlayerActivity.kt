package app.live.tv

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.min

/**
 * One channel, full screen, like a satellite receiver. Up/Down (or the channel keys, or a swipe)
 * change the channel; OK or a tap brings up the name and the buttons; Left opens the channel list.
 *
 * The player minds itself: an error or a stall moves to the channel's spare stream, and when none
 * plays it says so and keeps trying.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private lateinit var channels: List<Channel>
    private lateinit var ch: Channel
    private var player: ExoPlayer? = null
    private var urlIdx = 0
    private var failures = 0
    private var waitingSince = 0L
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var cover: View
    private lateinit var spinner: ProgressBar
    private lateinit var message: TextView
    private lateinit var overlay: FrameLayout
    private lateinit var title: TextView
    private lateinit var about: TextView
    private lateinit var playBtn: TextView
    private lateinit var favBtn: TextView
    private lateinit var sleepBtn: TextView
    private lateinit var listBox: Ui.Page
    private lateinit var list: LinearLayout

    private val hideOverlay = Runnable { showOverlay(false) }
    private val hideList = Runnable { showList(false) }
    private val retry = Runnable { open(urlIdx) }
    private val tuneSoon = Runnable { failures = 0; open(0) }
    /** Minutes until the app stops by itself, 0 for never. */
    private var sleep = 0
    private var sleepAt = 0L
    private val pulse = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && p.playWhenReady && p.playbackState == Player.STATE_BUFFERING) {
                val now = System.currentTimeMillis()
                if (waitingSince == 0L) waitingSince = now
                else if (now - waitingSince > STALL_MS) failed("stalled")
            } else waitingSince = 0
            if (sleepAt > 0 && System.currentTimeMillis() > sleepAt) {
                finishAffinity() // the screen may go off by itself from here
                return
            }
            main.postDelayed(this, 1000)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        current?.get()?.finish() // one still playing in the small window gives way to this one
        current = WeakReference(this)
        val fav = intent.getBooleanExtra(FAVOURITES, false)
        channels = Channels.favourites(this).takeIf { fav && it.isNotEmpty() } ?: Channels.all(this)
        val id = b?.getString(CHANNEL) ?: intent.getStringExtra(CHANNEL)
        ch = channels.find { it.id == id } ?: channels.first()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        build()
        showChannel()
        playBtn.requestFocus()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString(CHANNEL, ch.id)
    }

    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        @Suppress("DEPRECATION")
        if (has) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    override fun onStart() {
        super.onStart()
        failures = 0
        open(0)
        main.post(pulse)
        showOverlay(true)
    }

    override fun onStop() {
        super.onStop()
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
    }

    // ------------------------------------------------------------ playing

    private fun newPlayer() = ExoPlayer.Builder(this)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 1_000, 3_000).build())
        .build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            setHandleAudioBecomingNoisy(true)
            setVideoSurfaceView(surface)
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    failures = 0
                    say(null)
                    cover.visibility = View.GONE
                    Channels.watched(this@PlayerActivity, ch)
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_BUFFERING && message.visibility != View.VISIBLE) spinner.visibility = View.VISIBLE
                    if (state == Player.STATE_READY) spinner.visibility = View.GONE
                    if (state == Player.STATE_ENDED) failed("ended") // a live stream does not end by itself
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) = showPlayState()

                override fun onPlayerError(e: PlaybackException) {
                    if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                        seekToDefaultPosition() // paused too long: go on from now
                        prepare()
                    } else failed(e.errorCodeName)
                }

                override fun onVideoSizeChanged(v: VideoSize) = fit(v)
            })
        }

    private fun open(idx: Int) {
        main.removeCallbacks(retry)
        urlIdx = idx % ch.urls.size
        waitingSince = 0
        val url = ch.urls[urlIdx]
        Log.i(TAG, "open ${ch.id} ${urlIdx + 1}/${ch.urls.size}")
        if (!url.contains(".m3u8")) {
            startActivity(android.content.Intent(this, WebPlayerActivity::class.java).apply {
                putExtra("url", url)
                putExtra(WebPlayerActivity.EXTRA_NAME, ch.name)
                putExtra(WebPlayerActivity.EXTRA_ABOUT, ch.about)
            })
            finish()
            return
        }
        val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(false)
            .setConnectTimeoutMs(12_000).setReadTimeoutMs(15_000)
        val item = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
        (player ?: newPlayer().also { player = it }).apply {
            setMediaSource(HlsMediaSource.Factory(http).createMediaSource(item))
            playWhenReady = true
            prepare()
        }
        if (failures == 0) spinner.visibility = View.VISIBLE
    }

    /** The stream does not play: the spare at once, and after a full round a message and a pause. */
    private fun failed(why: String) {
        Log.i(TAG, "${ch.id} ${urlIdx + 1}: $why")
        waitingSince = 0
        failures++
        urlIdx = (urlIdx + 1) % ch.urls.size
        main.removeCallbacks(retry)
        if (failures < ch.urls.size) {
            main.post(retry)
            return
        }
        player?.stop()
        cover.visibility = View.VISIBLE
        say(if (online()) "${ch.name} isn't playing right now.\nTrying again…" else "No internet connection.\nTrying again…")
        main.postDelayed(retry, min(20_000L, 3_000L * failures))
    }

    private fun online() = (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).let {
        @Suppress("DEPRECATION")
        it.activeNetworkInfo?.isConnected == true
    }

    private fun say(s: String?) {
        message.text = s
        message.visibility = if (s == null) View.GONE else View.VISIBLE
        spinner.visibility = View.GONE
    }

    private fun fit(v: VideoSize) {
        val w = v.width * v.pixelWidthHeightRatio
        val h = v.height.toFloat()
        if (w <= 0 || h <= 0 || root.width == 0) return
        val k = min(root.width / w, root.height / h)
        surface.layoutParams = FrameLayout.LayoutParams(Math.round(w * k), Math.round(h * k), Gravity.CENTER)
    }

    private fun tune(to: Channel) {
        if (to === ch) return
        ch = to
        failures = 0
        player?.stop()
        main.removeCallbacks(retry)
        cover.visibility = View.VISIBLE
        say(null)
        spinner.visibility = View.VISIBLE
        showChannel()
        // Going past several channels quickly opens only the one it ends on
        main.removeCallbacks(tuneSoon)
        main.postDelayed(tuneSoon, 350)
    }

    private fun zap(by: Int) {
        tune(channels[Math.floorMod(channels.indexOf(ch) + by, channels.size)])
        showOverlay(true)
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playWhenReady) p.pause() else {
            p.seekToDefaultPosition() // live: go on from now, not from where it was paused
            p.play()
        }
        showPlayState()
        showOverlay(true)
    }

    private fun toggleFavourite() {
        Channels.toggleFavourite(this, ch)
        showChannel()
        showOverlay(true)
    }

    private fun nextSleep() {
        sleep = SLEEP[(SLEEP.indexOf(sleep) + 1) % SLEEP.size]
        sleepAt = if (sleep == 0) 0 else System.currentTimeMillis() + sleep * 60_000L
        sleepBtn.text = if (sleep == 0) "Sleep: off" else "Sleep: $sleep min"
        showOverlay(true)
    }

    /** On a phone the channel goes on in a small window when the viewer leaves for another app. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 26 || Ui.isTv(this) || player?.isPlaying != true) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        showList(false)
        showOverlay(false)
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    // ------------------------------------------------------------ screen

    private fun build() {
        fun dp(v: Number) = Ui.dp(this, v)
        root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        // The picture follows the window: it shrinks with it into picture-in-picture
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) root.post { player?.videoSize?.let { fit(it) } }
        }
        cover = View(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        spinner = ProgressBar(this)
        root.addView(spinner, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.CENTER))
        message = Ui.label(this, "", 18, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.3f)
            visibility = View.GONE
        }
        root.addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        overlay = FrameLayout(this)
        title = Ui.label(this, "", 22, Color.WHITE, true)
        about = Ui.label(this, "", 14, 0xCCFFFFFF.toInt())
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(0xD914161A.toInt(), dp(16))
            setPadding(dp(20), dp(14), dp(20), dp(14))
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title)
                addView(Ui.label(context, "LIVE", 11, Color.WHITE, true).apply {
                    setSingleLine()
                    background = Ui.round(Ui.LIVE, dp(5))
                    setPadding(dp(7), dp(4), dp(7), dp(4))
                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
            }, LinearLayout.LayoutParams(-2, -2))
            addView(about, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        }
        overlay.addView(head, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT).apply {
            setMargins(dp(40), dp(28), dp(40), 0)
        })
        val bar = LinearLayout(this).apply {
            background = Ui.round(0xD914161A.toInt(), dp(34))
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        fun button(s: String, click: () -> Unit) = Ui.pill(this, s).also {
            it.setOnClickListener { click() }
            bar.addView(it, LinearLayout.LayoutParams(-2, -2).apply { if (bar.childCount > 0) leftMargin = dp(8) })
        }
        button("Channels") { showList(true) }
        playBtn = button("Pause") { togglePlay() }
        favBtn = button("") { toggleFavourite() }
        sleepBtn = button("Sleep: off") { nextSleep() }
        overlay.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(28)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(20), dp(16), dp(20))
        }
        channels.forEach { list.addView(listRow(it), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }) }
        listBox = Ui.Page(this).apply {
            setBackgroundColor(0xE60A0E16.toInt())
            addView(list)
            visibility = View.GONE
        }
        root.addView(listBox, FrameLayout.LayoutParams(dp(320), -1, Gravity.LEFT))

        // Touch: a tap shows or hides the buttons, a swipe up or down changes the channel
        val touch = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (listOpen()) showList(false) else showOverlay(overlay.visibility != View.VISIBLE)
                return true
            }
            override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
                if (a == null || abs(b.y - a.y) < dp(60) || abs(vy) < abs(vx) || listOpen()) return false
                zap(if (b.y < a.y) 1 else -1)
                return true
            }
        })
        root.setOnTouchListener { _, e -> touch.onTouchEvent(e) }
        setContentView(root)
    }

    private fun listRow(c: Channel) = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        contentDescription = c.name
        tag = c.id
        Ui.noWash(this)
        setPadding(Ui.dp(context, 14), Ui.dp(context, 10), Ui.dp(context, 14), Ui.dp(context, 10))
        val dot = View(context).apply { background = Ui.round(c.color, Ui.dp(context, 6)) }
        addView(dot, LinearLayout.LayoutParams(Ui.dp(context, 12), Ui.dp(context, 32)).apply { rightMargin = Ui.dp(context, 12) })
        val name = Ui.label(context, c.name, 16, Ui.TEXT, true)
        val info = Ui.label(context, c.about, 12, Ui.DIM).apply { setSingleLine() }
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(info, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.dp(context, 4) })
        })
        fun style(on: Boolean) {
            background = Ui.round(if (on) Color.WHITE else if (c === ch) 0x3338BDF8 else 0, Ui.dp(context, 12))
            name.setTextColor(if (on) Ui.BG else if (c === ch) Ui.ACCENT else Ui.TEXT)
            info.setTextColor(if (on) 0xFF475569.toInt() else Ui.DIM)
        }
        setOnFocusChangeListener { v, on ->
            style(on)
            if (on) {
                val room = Ui.dp(context, 90) // the next ones stay in sight
                listBox.reveal(v.top - room, v.bottom + room)
                main.removeCallbacks(hideList)
                main.postDelayed(hideList, LIST_MS)
            }
        }
        setOnClickListener {
            tune(c)
            showList(false)
            showOverlay(true)
        }
        style(false)
    }

    private fun showChannel() {
        title.text = ch.name
        about.text = ch.about
        favBtn.text = if (Channels.isFavourite(this, ch)) "Remove favourite" else "Add favourite"
    }

    private fun showPlayState() {
        playBtn.text = if (player?.playWhenReady != false) "Pause" else "Play"
    }

    private fun showOverlay(on: Boolean) {
        main.removeCallbacks(hideOverlay)
        // Paused, the buttons stay: there is nothing behind them to watch
        if (!on && player?.playWhenReady == false) return
        overlay.visibility = if (on) View.VISIBLE else View.GONE
        if (on) {
            if (!listOpen() && currentFocus == null) playBtn.requestFocus()
            main.postDelayed(hideOverlay, OVERLAY_MS)
        }
    }

    private fun listOpen() = listBox.visibility == View.VISIBLE

    private fun showList(on: Boolean) {
        main.removeCallbacks(hideList)
        listBox.visibility = if (on) View.VISIBLE else View.GONE
        if (!on) return
        overlay.visibility = View.GONE
        for (i in 0 until list.childCount) list.getChildAt(i).onFocusChangeListener.onFocusChange(list.getChildAt(i), false)
        main.removeCallbacks(hideList)
        main.postDelayed(hideList, LIST_MS)
        listBox.post {
            val row = list.findViewWithTag<View>(ch.id) ?: return@post
            listBox.scrollTo(0, row.top - (listBox.height - row.height) / 2)
            row.requestFocus()
        }
    }

    // ------------------------------------------------------------ remote

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (down) zap(if (e.keyCode == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
                return true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                if (down && e.repeatCount == 0) togglePlay()
                return true
            }
        }
        if (listOpen()) {
            if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) showList(false)
                return true
            }
            return super.dispatchKeyEvent(e)
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) zap(if (e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (overlay.visibility != View.VISIBLE) {
                    if (down && e.repeatCount == 0) {
                        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) showList(true) else {
                            showOverlay(true)
                            playBtn.requestFocus()
                            swallowUp = true
                        }
                    }
                    return true
                }
                // The press that brought the buttons up must not also press one of them
                if (!down && swallowUp) {
                    swallowUp = false
                    return true
                }
                if (down) showOverlay(true)
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private var swallowUp = false

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (listOpen()) showList(false)
        else if (overlay.visibility == View.VISIBLE && Ui.isTv(this) && player?.playWhenReady == true) showOverlay(false)
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    companion object {
        private var current: WeakReference<PlayerActivity>? = null
        private val SLEEP = listOf(0, 30, 60, 90)
        const val CHANNEL = "channel"
        const val FAVOURITES = "favourites"
        private const val TAG = "Live"
        private const val STALL_MS = 15_000L
        private const val OVERLAY_MS = 4_500L
        private const val LIST_MS = 8_000L
    }
}
