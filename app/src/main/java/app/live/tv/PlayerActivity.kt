package app.live.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.Rational
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.min

/**
 * One channel, full screen, like a modern satellite receiver: Up/Down (or the channel keys, or a
 * swipe) change the channel and flash the see-through channel list; OK or a tap brings up the
 * channel banner and floating controls; Left opens the channel list to browse.
 *
 * Every channel plays here, whichever engine it needs: a direct HLS stream on Media3 (ExoPlayer),
 * or a LiveXTV embed page in a WebView with its own controls and adverts hidden. Both share the
 * same shell, failure handling and recovery: an error or a stall moves to the channel's spare
 * stream, the fallback list tries HD before SD, and when nothing plays the app says so, keeps
 * trying, and retries at once when the connection comes back.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayerActivity : Activity() {
    private enum class Phase { LOADING, PLAYING, WAITING }

    private lateinit var channels: List<Channel>
    private lateinit var ch: Channel
    private var urls: List<String> = emptyList()
    private var urlIdx = 0
    private var failures = 0
    private var phase = Phase.WAITING
    private var openedAt = 0L
    private var waitingSince = 0L
    private var lastCtAt = 0L
    private var started = false
    private var pausedByUser = false
    private val main = Handler(Looper.getMainLooper())

    // Native engine (direct HLS streams)
    private var player: ExoPlayer? = null

    // Embed engine (WebView)
    private var web: WebView? = null
    private var embedEngine = false
    private var embedArmed = false
    private var loadedUrl = ""
    private var embedHas = false
    private var embedPaused = true
    private var embedEnded = false
    private var embedRs = 0
    private var embedCt = 0.0
    private var embedErr = ""
    private var embedW = 0
    private var lastCt = 0.0
    private var customView: View? = null
    private var customCallback: WebChromeClient.CustomViewCallback? = null

    // Network
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    // Screen
    private lateinit var root: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var webBox: FrameLayout
    private lateinit var cover: View
    private lateinit var spinner: Ui.Ring
    private lateinit var message: TextView
    private lateinit var overlay: FrameLayout
    private lateinit var headLogo: FrameLayout
    private lateinit var title: TextView
    private lateinit var about: TextView
    private lateinit var bar: LinearLayout
    private lateinit var listBtn: Ui.RoundButton
    private lateinit var playBtn: Ui.RoundButton
    private lateinit var favBtn: Ui.RoundButton
    private lateinit var sleepBtn: Ui.RoundButton
    private lateinit var closeBtn: Ui.RoundButton
    private lateinit var listBox: FrameLayout
    private lateinit var listPage: Ui.Page
    private lateinit var list: LinearLayout
    private lateinit var listCount: TextView
    private lateinit var listHint: TextView
    private var overlayShown = false
    private var listShown = false
    private var listBrowse = false

    private val hideOverlay = Runnable { showOverlay(false) }
    private val hideList = Runnable { if (listShown) showList(false) }
    private val retry = Runnable { open(urlIdx) }
    private val tuneSoon = Runnable { failures = 0; open(0) }
    /** Minutes until the app stops by itself, 0 for never. */
    private var sleep = 0
    private var sleepAt = 0L

    private val pulse = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (phase != Phase.WAITING) {
                if (embedEngine) {
                    if (!started && now - openedAt > START_MS) failed("timeout")
                    else if (started && !pausedByUser && now - lastCtAt > STALL_MS) failed("stalled")
                } else {
                    val p = player
                    if (p != null && p.playWhenReady && p.playbackState == Player.STATE_BUFFERING) {
                        if (waitingSince == 0L) waitingSince = now
                        else if (now - waitingSince > STALL_MS) failed("stalled")
                    } else waitingSince = 0
                }
            }
            if (sleepAt > 0 && now > sleepAt) {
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
        urls = Embed.order(ch.urls)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        build()
        showChannel()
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
        startNetworkWatch()
        main.post(pulse)
        showOverlay(true)
    }

    override fun onStop() {
        super.onStop()
        stopNetworkWatch()
        main.removeCallbacksAndMessages(null)
        phase = Phase.WAITING
        embedArmed = false
        releasePlayer()
        closeWeb()
    }

    override fun onPictureInPictureModeChanged(isIn: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isIn, newConfig)
        if (isIn) {
            hideOverlayNow()
            if (listShown) {
                listShown = false
                listBrowse = false
                listBox.animate().cancel()
                listBox.visibility = View.GONE
            }
        } else if (started) {
            showOverlay(true)
        }
    }

    // ------------------------------------------------------------ playing

    private fun newPlayer() = ExoPlayer.Builder(this)
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 50_000, 1_000, 2_500).build())
        .build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            setHandleAudioBecomingNoisy(true)
            setVideoSurfaceView(surface)
            addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!embedEngine) markStarted()
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (embedEngine) return
                    if (state == Player.STATE_BUFFERING && message.visibility != View.VISIBLE && cover.visibility == View.GONE) {
                        spinner.visibility = View.VISIBLE
                    }
                    if (state == Player.STATE_READY) spinner.visibility = View.GONE
                    if (state == Player.STATE_ENDED) failed("ended") // a live stream does not end by itself
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) = updatePlayButton()

                override fun onPlayerError(e: PlaybackException) {
                    if (embedEngine) return
                    if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                        seekToDefaultPosition() // paused too long: go on from now
                        prepare()
                    } else failed(e.errorCodeName)
                }

                override fun onVideoSizeChanged(v: VideoSize) = fit(v)
            })
        }

    private fun releasePlayer() {
        player?.release()
        player = null
    }

    private fun open(idx: Int) {
        main.removeCallbacks(retry)
        if (urls.isEmpty()) {
            finish()
            return
        }
        urlIdx = ((idx % urls.size) + urls.size) % urls.size
        val now = System.currentTimeMillis()
        openedAt = now
        lastCtAt = now
        lastCt = 0.0
        waitingSince = 0
        started = false
        pausedByUser = false
        phase = Phase.LOADING
        val url = urls[urlIdx]
        Log.i(TAG, "open ${ch.id} ${urlIdx + 1}/${urls.size} ${if (Embed.isEmbed(url)) "embed" else "direct"}")
        if (Embed.isEmbed(url)) {
            embedEngine = true
            releasePlayer()
            surface.visibility = View.GONE
            webBox.visibility = View.VISIBLE
            resetEmbedState()
            loadedUrl = url
            embedArmed = false
            val w = ensureWeb()
            w.stopLoading()
            w.loadUrl(url, mapOf("Referer" to "https://livextv.pro/", "Origin" to "https://livextv.pro"))
        } else {
            embedEngine = false
            embedArmed = false
            closeWeb()
            webBox.visibility = View.GONE
            surface.visibility = View.VISIBLE
            val http = DefaultHttpDataSource.Factory().setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(12_000).setReadTimeoutMs(15_000)
            val item = MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build()
            val p = player ?: newPlayer().also { player = it }
            p.setMediaSource(HlsMediaSource.Factory(http).createMediaSource(item))
            p.playWhenReady = true
            p.prepare()
        }
        cover.visibility = View.VISIBLE
        message.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        updatePlayButton()
    }

    private fun markStarted() {
        val first = !started
        started = true
        phase = Phase.PLAYING
        failures = 0
        waitingSince = 0
        lastCtAt = System.currentTimeMillis()
        cover.visibility = View.GONE
        message.visibility = View.GONE
        spinner.visibility = View.GONE
        updatePlayButton()
        if (first) Channels.watched(this, ch)
        Log.i(TAG, "${ch.id}: playing (${if (embedEngine) "embed" else "direct"})")
    }

    /** The stream does not play: the spare at once, and after a full round a message and a pause. */
    private fun failed(why: String) {
        if (phase == Phase.WAITING) return
        Log.i(TAG, "${ch.id} ${urlIdx + 1}/${urls.size}: $why")
        phase = Phase.WAITING
        embedArmed = false
        waitingSince = 0
        failures++
        urlIdx = (urlIdx + 1) % urls.size
        main.removeCallbacks(retry)
        if (failures < urls.size) {
            main.postDelayed(retry, if (embedEngine) 350 else 0L)
            return
        }
        stopPlayback()
        cover.visibility = View.VISIBLE
        say(if (online()) "${ch.name} isn't playing right now.\nTrying again…" else "No internet connection.\nTrying again…")
        main.postDelayed(retry, min(20_000L, 3_000L * failures))
    }

    private fun stopPlayback() {
        releasePlayer()
        embedArmed = false
        web?.evaluateJavascript(
            "try{if(window.__liveAgent)window.__liveAgent.setPaused(true);var v=document.querySelector('video');if(v){v.pause();v.muted=true;}}catch(e){}",
            null
        )
        web?.stopLoading()
    }

    private fun online(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        if (Build.VERSION.SDK_INT >= 23) {
            val n = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(n) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        @Suppress("DEPRECATION")
        return cm.activeNetworkInfo?.isConnected == true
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

    // ------------------------------------------------------------ network watch

    private fun startNetworkWatch() {
        stopNetworkWatch()
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                main.post {
                    if (isFinishing || isDestroyed) return@post
                    if (phase == Phase.WAITING && online()) {
                        // The connection is back: don't wait out the backoff
                        main.removeCallbacks(retry)
                        failures = 0
                        open(urlIdx)
                    }
                }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 24) cm.registerDefaultNetworkCallback(cb)
            else cm.registerNetworkCallback(
                NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb
            )
            netCallback = cb
        }.onFailure { Log.i(TAG, "network watch: $it") }
    }

    private fun stopNetworkWatch() {
        val cb = netCallback ?: return
        netCallback = null
        runCatching { (getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) }
    }

    // ------------------------------------------------------------ embed engine

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWeb(): WebView {
        web?.let { return it }
        val w = WebView(this)
        web = w
        w.setBackgroundColor(Color.BLACK)
        w.isFocusable = false
        w.isFocusableInTouchMode = false
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(w, true)
        }
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            @Suppress("DEPRECATION")
            allowFileAccess = true
            userAgentString = Embed.UA
        }
        w.addJavascriptInterface(EmbedBridge { json -> main.post { onEmbedState(json) } }, Embed.BRIDGE)
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val u = request?.url?.toString() ?: return true
                val ok = Embed.allowNav(u)
                if (!ok) Log.i(TAG, "block nav $u")
                return !ok
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val u = url ?: return true
                return !Embed.allowNav(u)
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val u = request?.url?.toString() ?: return null
                if (Embed.blocked(u)) return emptyResponse()
                if (request.isForMainFrame && u.startsWith("http", ignoreCase = true) && !Embed.allowNav(u)) {
                    Log.i(TAG, "block frame $u")
                    return emptyResponse()
                }
                return null
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url == null || url == "about:blank" || !Embed.allowNav(url)) return
                if (!embedEngine) return
                embedArmed = true
                loadedUrl = url
                view?.evaluateJavascript(Embed.AGENT_JS, null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url == null || url == "about:blank" || !Embed.allowNav(url)) return
                if (!embedEngine || !embedArmed) return
                // Idempotent: kicks the agent in case the page loaded over an early injection
                view?.evaluateJavascript(Embed.AGENT_JS, null)
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true && embedEngine && embedArmed &&
                    request.url?.toString() == loadedUrl) {
                    failed("web ${error?.errorCode ?: 0}")
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onReceivedError(view: WebView?, errorCode: Int, description: String?, failingUrl: String?) {
                if (Build.VERSION.SDK_INT < 23 && failingUrl != null && embedEngine && embedArmed && failingUrl == loadedUrl) {
                    failed("web $errorCode")
                }
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                if (request?.isForMainFrame == true && embedEngine && embedArmed &&
                    request.url?.toString() == loadedUrl) {
                    val code = errorResponse?.statusCode ?: 0
                    if (code >= 400) failed("http $code")
                }
            }
        }
        w.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback?) {
                if (customView != null || callback == null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customCallback = callback
                webBox.addView(view, FrameLayout.LayoutParams(-1, -1))
                w.visibility = View.GONE
            }

            override fun onHideCustomView() = hideCustom()
        }
        webBox.addView(w, FrameLayout.LayoutParams(-1, -1))
        return w
    }

    private fun hideCustom() {
        val v = customView ?: return
        (v.parent as? ViewGroup)?.removeView(v)
        customView = null
        customCallback?.onCustomViewHidden()
        customCallback = null
        web?.visibility = View.VISIBLE
    }

    private fun closeWeb() {
        hideCustom()
        val w = web ?: return
        web = null
        embedArmed = false
        try {
            w.stopLoading()
            w.loadUrl("about:blank")
            (w.parent as? ViewGroup)?.removeView(w)
            w.removeJavascriptInterface(Embed.BRIDGE)
            w.destroy()
        } catch (e: Exception) {
            Log.i(TAG, "close web: $e")
        }
    }

    private fun resetEmbedState() {
        embedHas = false
        embedPaused = true
        embedEnded = false
        embedRs = 0
        embedCt = 0.0
        embedErr = ""
        embedW = 0
    }

    private fun onEmbedState(json: String) {
        if (!embedEngine || !embedArmed || phase == Phase.WAITING) return
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val has = o.optBoolean("has", false)
        embedHas = has
        if (!has) return
        embedPaused = o.optBoolean("paused", true)
        embedEnded = o.optBoolean("ended", false)
        embedRs = o.optInt("rs", 0)
        embedCt = o.optDouble("ct", 0.0)
        embedErr = o.optString("err", "")
        embedW = o.optInt("w", 0)
        val now = System.currentTimeMillis()
        if (embedEnded) {
            failed("ended")
            return
        }
        if (embedErr.isNotEmpty()) {
            failed("embed $embedErr")
            return
        }
        if (started) {
            if (abs(embedCt - lastCt) > 0.01) {
                lastCt = embedCt
                lastCtAt = now
            }
        } else if (!embedPaused && o.optBoolean("user", false) == false && embedRs >= 2 && embedW > 0) {
            lastCt = embedCt
            markStarted()
        }
    }

    private fun evalAgent(js: String) {
        runCatching { web?.evaluateJavascript(js, null) }
    }

    private fun emptyResponse(): WebResourceResponse =
        WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    // ------------------------------------------------------------ remote & touch

    private fun tune(to: Channel) {
        if (to === ch) return
        ch = to
        urls = Embed.order(ch.urls)
        failures = 0
        phase = Phase.WAITING
        embedArmed = false
        started = false
        pausedByUser = false
        main.removeCallbacks(retry)
        main.removeCallbacks(tuneSoon)
        releasePlayer()
        evalAgent("try{if(window.__liveAgent)window.__liveAgent.setPaused(true);var v=document.querySelector('video');if(v){v.pause();v.muted=true;}}catch(e){}")
        web?.stopLoading()
        cover.visibility = View.VISIBLE
        message.visibility = View.GONE
        spinner.visibility = View.VISIBLE
        updatePlayButton()
        showChannel()
        // Going past several channels quickly opens only the one it ends on
        main.postDelayed(tuneSoon, 350)
    }

    private fun zap(by: Int) {
        val at = channels.indexOf(ch)
        tune(channels[Math.floorMod(at + by, channels.size)])
        showList(true, false)
    }

    private fun paused(): Boolean = if (embedEngine) pausedByUser else player?.playWhenReady == false

    private fun togglePlay() {
        if (phase == Phase.WAITING) {
            // Nothing is playing: the play button tries again at once instead of waiting out the backoff
            main.removeCallbacks(retry)
            failures = 0
            open(0)
            updatePlayButton()
            showOverlay(true)
            return
        }
        if (embedEngine) {
            if (web == null) return
            if (!started) {
                pausedByUser = false
                evalAgent("if(window.__liveAgent){window.__liveAgent.setPaused(false);window.__liveAgent.kick();}")
            } else {
                pausedByUser = !pausedByUser
                evalAgent(
                    if (pausedByUser) "if(window.__liveAgent)window.__liveAgent.setPaused(true);"
                    else "if(window.__liveAgent){window.__liveAgent.setPaused(false);window.__liveAgent.kick();}"
                )
            }
            if (!pausedByUser) lastCtAt = System.currentTimeMillis()
        } else {
            val p = player ?: return
            if (p.playWhenReady) p.pause() else {
                p.seekToDefaultPosition() // live: go on from now, not from where it was paused
                p.play()
            }
        }
        updatePlayButton()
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
        sleepBtn.setValue(if (sleep == 0) "Off" else "${sleep}m")
        showOverlay(true)
    }

    private fun isPlayingNow(): Boolean = if (embedEngine) {
        started && !pausedByUser && embedHas && !embedPaused && embedRs >= 2 && phase == Phase.PLAYING
    } else player?.isPlaying == true

    /** On a phone the channel goes on in a small window when the viewer leaves for another app. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 26 || Ui.isTv(this) || !isPlayingNow()) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        hideOverlayNow()
        if (listShown) {
            listShown = false
            listBrowse = false
            listBox.animate().cancel()
            listBox.visibility = View.GONE
        }
        runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    // ------------------------------------------------------------ screen

    private fun build() {
        fun dp(v: Number) = Ui.dp(this, v)
        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            Ui.noWash(this)
        }
        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        webBox = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        root.addView(webBox, FrameLayout.LayoutParams(-1, -1))
        // The picture follows the window: it shrinks with it into picture-in-picture
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) root.post { player?.videoSize?.let { fit(it) } }
        }
        cover = View(this).apply { setBackgroundColor(Color.BLACK) }
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        spinner = Ui.Ring(this)
        root.addView(spinner, FrameLayout.LayoutParams(dp(56), dp(56), Gravity.CENTER))
        message = Ui.label(this, "", 17, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
            setPadding(dp(26), dp(16), dp(26), dp(16))
            background = Ui.round(0xC0000000.toInt(), dp(16))
            visibility = View.GONE
        }
        root.addView(message, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        // Touch: a tap shows or hides the controls (or closes the list), a swipe changes channel
        val touch = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (listShown) showList(false)
                else showOverlay(!overlayShown)
                return true
            }
            override fun onFling(a: MotionEvent?, b: MotionEvent, vx: Float, vy: Float): Boolean {
                if (a == null || abs(b.y - a.y) < dp(60) || abs(vy) < abs(vx) || listShown) return false
                zap(if (b.y < a.y) 1 else -1)
                return true
            }
        })
        val touchLayer = View(this).apply {
            isClickable = true
            setOnTouchListener { _, e -> touch.onTouchEvent(e) }
        }
        root.addView(touchLayer, FrameLayout.LayoutParams(-1, -1))
        buildOverlay()
        buildList()
        setContentView(root)
    }

    private fun buildOverlay() {
        fun dp(v: Number) = Ui.dp(this, v)
        overlay = FrameLayout(this).apply { visibility = View.GONE }

        headLogo = FrameLayout(this)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = Ui.round(Ui.BOX, dp(18), dp(1), 0x1FFFFFFF)
            setPadding(dp(12), dp(10), dp(20), dp(10))
            addView(headLogo, LinearLayout.LayoutParams(dp(92), dp(52)))
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
            }
            val titleRow = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            title = Ui.label(context, "", 21, Color.WHITE, true)
            titleRow.addView(title)
            titleRow.addView(Ui.label(context, "LIVE", 10, Color.WHITE, true).apply {
                setSingleLine()
                background = Ui.round(Ui.LIVE, dp(5))
                setPadding(dp(7), dp(3), dp(7), dp(3))
            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
            texts.addView(titleRow)
            about = Ui.label(context, "", 13, Ui.DIM).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                maxWidth = dp(420)
            }
            texts.addView(about, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(5) })
            addView(texts)
        }
        overlay.addView(head, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT).apply {
            setMargins(dp(32), dp(26), 0, 0)
        })

        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            background = Ui.round(Ui.BOX, dp(38), dp(1), 0x1FFFFFFF)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        fun addButton(kind: Int, name: String, sizeDp: Int, click: () -> Unit): Ui.RoundButton {
            val b = Ui.RoundButton(this, kind, name, sizeDp)
            val lp = if (kind == Ui.RoundButton.TEXT) LinearLayout.LayoutParams(-2, -2)
            else LinearLayout.LayoutParams(dp(88), -2)
            if (bar.childCount > 0) lp.leftMargin = dp(4)
            b.setOnClickListener { click() }
            b.setOnFocusChangeListener { _, has -> if (has && overlayShown) showOverlay(true) }
            bar.addView(b, lp)
            return b
        }
        listBtn = addButton(Ui.RoundButton.LIST, "Channels", 56) {
            if (listShown) showList(false) else showList(true, true)
        }
        playBtn = addButton(Ui.RoundButton.PAUSE, "Pause", 60) { togglePlay() }
        favBtn = addButton(Ui.RoundButton.HEART, "Favourite", 56) { toggleFavourite() }
        sleepBtn = addButton(Ui.RoundButton.TEXT, "Sleep", 50) { nextSleep() }
        sleepBtn.setValue("Off")
        closeBtn = addButton(Ui.RoundButton.CLOSE, "Close", 56) { finish() }
        if (Ui.isTv(this)) closeBtn.visibility = View.GONE
        overlay.addView(bar, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(26)
        })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun buildList() {
        fun dp(v: Number) = Ui.dp(this, v)
        val width = min(dp(470), (resources.displayMetrics.widthPixels * 0.72f).toInt())
        listBox = FrameLayout(this).apply {
            visibility = View.GONE
            isClickable = true
            background = GradientDrawable(
                GradientDrawable.Orientation.RIGHT_LEFT,
                intArrayOf(0xF50A0E16.toInt(), 0xE60A0E16.toInt(), 0xA60A0E16.toInt(), 0x000A0E16)
            )
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(26), dp(14))
        }
        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(10), dp(8))
        }
        headRow.addView(Ui.label(this, "Channels", 15, Ui.DIM, true))
        listCount = Ui.label(this, "", 13, Ui.ACCENT, true)
        headRow.addView(listCount, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(10) })
        col.addView(headRow, LinearLayout.LayoutParams(-1, -2))
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        channels.forEachIndexed { i, c ->
            list.addView(listRow(c, i + 1), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
        }
        listPage = Ui.Page(this).apply {
            isFocusable = false
            setPadding(0, 0, 0, dp(14))
            addView(list)
        }
        col.addView(listPage, LinearLayout.LayoutParams(-1, 0, 1f))
        listHint = Ui.label(this, "", 12, Ui.DIM)
        listHint.setPadding(dp(10), dp(10), dp(10), 0)
        col.addView(listHint, LinearLayout.LayoutParams(-1, -2))
        listBox.addView(col, FrameLayout.LayoutParams(-1, -1))
        root.addView(listBox, FrameLayout.LayoutParams(width, -1, Gravity.END))
    }

    private fun listRow(c: Channel, number: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = true
        isClickable = true
        tag = c
        Ui.noWash(this)
        contentDescription = c.name
        minimumHeight = Ui.dp(context, 58)
        setPadding(Ui.dp(context, 10), Ui.dp(context, 5), Ui.dp(context, 10), Ui.dp(context, 5))
        addView(Ui.label(context, number.toString(), 13, Ui.DIM, true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(Ui.dp(context, 32), -2))
        val tile = Ui.tile(context, c, 9)
        Thumbs.show(tile, c)
        addView(tile, LinearLayout.LayoutParams(Ui.dp(context, 64), Ui.dp(context, 36)).apply {
            leftMargin = Ui.dp(context, 4)
        })
        addView(Ui.label(context, c.name, 16, Ui.TEXT, true).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = Ui.dp(context, 12)
            rightMargin = Ui.dp(context, 8)
        })
        addView(Ui.label(context, "LIVE", 9, Color.WHITE, true).apply {
            setSingleLine()
            background = Ui.round(Ui.LIVE, Ui.dp(context, 4))
            setPadding(Ui.dp(context, 6), Ui.dp(context, 3), Ui.dp(context, 6), Ui.dp(context, 3))
        }, LinearLayout.LayoutParams(-2, -2))
        setOnFocusChangeListener { v, on ->
            styleRow(v as ViewGroup, on)
            if (on) {
                listPage.reveal(v.top - Ui.dp(context, 110), v.bottom + Ui.dp(context, 110))
                if (listShown && listBrowse) {
                    main.removeCallbacks(hideList)
                    main.postDelayed(hideList, LIST_MS)
                }
            }
        }
        setOnClickListener {
            tune(c)
            showList(false)
            showOverlay(true)
        }
        styleRow(this, false)
    }

    private fun styleRow(row: ViewGroup, focused: Boolean) {
        val c = row.tag as? Channel ?: return
        val num = row.getChildAt(0) as TextView
        val name = row.getChildAt(2) as TextView
        val live = row.getChildAt(3) as TextView
        live.visibility = if (c === ch && c.isLiveNow()) View.VISIBLE else View.GONE
        val r = Ui.dp(this@PlayerActivity, 12)
        when {
            focused -> {
                row.background = Ui.round(Color.WHITE, r)
                num.setTextColor(Ui.BG)
                name.setTextColor(Ui.BG)
            }
            c === ch -> {
                row.background = Ui.round(0x3338BDF8, r)
                num.setTextColor(Ui.ACCENT)
                name.setTextColor(Ui.ACCENT)
            }
            else -> {
                row.background = null
                num.setTextColor(Ui.DIM)
                name.setTextColor(Ui.TEXT)
            }
        }
    }

    private fun updateListStyles() {
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as ViewGroup
            styleRow(row, row.isFocused)
        }
    }

    private fun showChannel() {
        title.text = ch.name
        about.text = ch.about
        headLogo.removeAllViews()
        val tile = Ui.tile(this, ch, 11)
        Thumbs.show(tile, ch)
        headLogo.addView(tile, FrameLayout.LayoutParams(Ui.dp(this, 92), Ui.dp(this, 52)))
        listCount.text = "${channels.indexOf(ch) + 1} / ${channels.size}"
        val fav = Channels.isFavourite(this, ch)
        favBtn.isSelected = fav
        favBtn.contentDescription = if (fav) "Remove favourite" else "Add favourite"
        favBtn.invalidate()
        updateListStyles()
    }

    private fun updatePlayButton() {
        val isPaused = phase == Phase.WAITING || paused()
        playBtn.set(if (isPaused) Ui.RoundButton.PLAY else Ui.RoundButton.PAUSE, if (isPaused) "Play" else "Pause")
    }

    private fun overlayFocused(): Boolean {
        val f = currentFocus ?: return false
        return f === playBtn || f === listBtn || f === favBtn || f === sleepBtn || f === closeBtn
    }

    private fun showOverlay(on: Boolean) {
        main.removeCallbacks(hideOverlay)
        if (on) {
            if (listShown) return
            if (!overlayShown) {
                overlayShown = true
                overlay.animate().cancel()
                overlay.visibility = View.VISIBLE
                overlay.alpha = 0f
                overlay.animate().alpha(1f).setDuration(160).start()
            } else {
                overlay.animate().cancel()
                overlay.alpha = 1f
                overlay.visibility = View.VISIBLE
            }
            if (!overlayFocused()) playBtn.requestFocus()
            main.postDelayed(hideOverlay, OVERLAY_MS)
        } else {
            if (!overlayShown) return
            // Paused, the buttons stay: there is nothing behind them to watch
            if (paused()) return
            overlayShown = false
            overlay.animate().cancel()
            overlay.animate().alpha(0f).setDuration(240).withEndAction {
                if (!overlayShown) overlay.visibility = View.INVISIBLE
            }.start()
            root.requestFocus()
        }
    }

    private fun hideOverlayNow() {
        main.removeCallbacks(hideOverlay)
        overlayShown = false
        overlay.animate().cancel()
        overlay.visibility = View.GONE
        if (overlayFocused()) root.requestFocus()
    }

    private fun showList(on: Boolean, browse: Boolean = false) {
        main.removeCallbacks(hideList)
        if (!on) {
            listBrowse = false
            if (!listShown) return
            listShown = false
            listBox.animate().cancel()
            listBox.animate().alpha(0f).translationX(Ui.dp(this, 56).toFloat()).setDuration(170)
                .withEndAction { if (!listShown) listBox.visibility = View.GONE }.start()
            if (currentFocus?.tag is Channel) root.requestFocus()
            return
        }
        listBrowse = browse
        if (overlayShown || overlay.visibility == View.VISIBLE) hideOverlayNow()
        if (!listShown) {
            listShown = true
            listBox.animate().cancel()
            listBox.visibility = View.VISIBLE
            listBox.alpha = 0f
            listBox.translationX = Ui.dp(this, 56).toFloat()
            listBox.animate().alpha(1f).translationX(0f).setDuration(200).start()
        }
        updateListStyles()
        listHint.text = if (browse) "▲▼ choose   ·   OK watch   ·   Back close"
        else "▲▼ next channel   ·   OK controls   ·   ◀ channels"
        val center = Runnable {
            val row = list.findViewWithTag<View>(ch) ?: return@Runnable
            val to = (row.top - (listPage.height - row.height) / 2).coerceAtLeast(0)
            listPage.scrollTo(0, to)
            if (browse && listShown) row.requestFocus()
        }
        val after = Runnable {
            center.run()
            if (browse) {
                main.removeCallbacks(hideList)
                main.postDelayed(hideList, LIST_MS)
            } else {
                main.removeCallbacks(hideList)
                main.postDelayed(hideList, ZAP_MS)
            }
        }
        // The list was hidden until now, so its rows have no place on screen until the next layout
        if (listPage.height > 0 && list.height > 0) {
            after.run()
        } else {
            listPage.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (listPage.height <= 0 || list.height <= 0) return
                    listPage.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    after.run()
                }
            })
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
        if (listShown && listBrowse) {
            if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down && e.repeatCount == 0) showList(false)
                return true
            }
            if (down) {
                main.removeCallbacks(hideList)
                main.postDelayed(hideList, LIST_MS)
            }
            return super.dispatchKeyEvent(e)
        }
        if (listShown) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (down && e.repeatCount == 0) showList(true, true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (down && e.repeatCount == 0) showList(false)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (down && e.repeatCount == 0) {
                        showList(false)
                        showOverlay(true)
                        swallowUp = true
                    }
                    return true
                }
            }
        }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) zap(if (e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!down && swallowUp) {
                    swallowUp = false
                    return true
                }
                if (!overlayShown) {
                    if (down && e.repeatCount == 0) {
                        if (e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT) showList(true, true) else {
                            showOverlay(true)
                            playBtn.requestFocus()
                            swallowUp = true
                        }
                    }
                    return true
                }
                // The press that brought the controls up must not also press one of them
                if (down) showOverlay(true)
            }
        }
        return super.dispatchKeyEvent(e)
    }

    private var swallowUp = false

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (listShown) showList(false)
        else if (overlayShown && Ui.isTv(this) && !paused()) showOverlay(false)
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    companion object {
        private var current: WeakReference<PlayerActivity>? = null
        private val SLEEP = listOf(0, 30, 60, 90)
        const val CHANNEL = "channel"
        const val FAVOURITES = "favourites"
        private const val TAG = "Live"
        private const val START_MS = 16_000L
        private const val STALL_MS = 15_000L
        private const val OVERLAY_MS = 4_500L
        private const val LIST_MS = 10_000L
        private const val ZAP_MS = 4_500L
    }
}
