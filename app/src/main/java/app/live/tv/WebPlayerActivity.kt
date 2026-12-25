package app.live.tv

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * WebView player for LiveXTV embed streams (the same embeds used by livextv.pro).
 * PlayerActivity routes non-m3u8 URLs here.
 */
class WebPlayerActivity : Activity() {

    companion object {
        const val EXTRA_NAME = "name"
        const val EXTRA_ABOUT = "about"
    }

    private var webView: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url")
        if (url.isNullOrEmpty()) { finish(); return }

        // name/about passed for potential future UI; currently full-screen player.

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val wv = WebView(this)
        webView = wv
        wv.setBackgroundColor(Color.BLACK)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = false
            displayZoomControls = false
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            @Suppress("DEPRECATION")
            allowFileAccess = true
            // Use a normal Android Chrome UA. Spoofing desktop can trigger embed anti-bot checks.
            userAgentString =
                "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                // Keep navigation inside the embed/player; block pop-out ad navigations.
                return u.startsWith("http") && !u.contains("streamer.st/embed") && !u.contains("streamer.st/js")
            }

            override fun onPageFinished(view: WebView, loadedUrl: String) {
                super.onPageFinished(view, loadedUrl)
                nudgePlaybackDelayed(view)
            }
        }
        wv.webChromeClient = object : WebChromeClient() {
            // Some embeds request fullscreen; grant it so video can render.
            private var customView: View? = null
            private var customCallback: CustomViewCallback? = null
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) { callback.onCustomViewHidden(); return }
                customView = view
                customCallback = callback
                root.addView(view, FrameLayout.LayoutParams(-1, -1))
                wv.visibility = View.GONE
            }
            override fun onHideCustomView() {
                val v = customView ?: return
                root.removeView(v)
                customView = null
                customCallback?.onCustomViewHidden()
                customCallback = null
                wv.visibility = View.VISIBLE
            }
        }
        wv.isFocusable = true
        wv.isFocusableInTouchMode = true
        root.addView(wv, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        // Match how the website loads the embed (helps streams that check referer/origin).
        val headers = mapOf(
            "Referer" to "https://livextv.pro/",
            "Origin" to "https://livextv.pro"
        )
        wv.loadUrl(url, headers)
        wv.requestFocus()
    }

    private fun nudgePlaybackDelayed(view: WebView) {
        // The embed shows a play button; on TV there's no pointer, so nudge playback.
        // Try unmuted play, then muted autoplay fallback (some WebViews require muted start).
        val js = "(function(){function clickEl(el){if(!el)return;try{el.click();}catch(e){}" +
            "try{var r=el.getBoundingClientRect();var x=r.left+r.width/2,y=r.top+r.height/2;" +
            "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){" +
            "el.dispatchEvent(new MouseEvent(t,{bubbles:true,cancelable:true,view:window,clientX:x,clientY:y}));});}catch(e){}}" +
            "function poke(){var v=document.querySelector('video');" +
            "if(v){try{var p=v.play();if(p&&p.catch)p.catch(function(){try{v.muted=true;var p2=v.play();if(p2&&p2.catch)p2.catch(function(){});}catch(e){}});}catch(e){try{v.muted=true;v.play();}catch(e2){}}}" +
            "var sels=['.jw-icon-display','.jw-display-icon-container','.jw-icon-playback'," +
            "'.jwplayer','.vjs-big-play-button','[aria-label=\"Play\"]','button[aria-label=\"Play\"]'," +
            "'#player','.video-js','video'];" +
            "for(var i=0;i<sels.length;i++){var b=document.querySelector(sels[i]);if(b)clickEl(b);}" +
            "}" +
            "poke();setTimeout(poke,800);setTimeout(poke,2000);setTimeout(poke,4000);setTimeout(poke,7000);})();"
        view.evaluateJavascript(js, null)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_ENTER ||
                event.keyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                event.keyCode == android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
        ) {
            nudgePlayback()
        }
        return super.dispatchKeyEvent(event)
    }

    private fun nudgePlayback() {
        val js = "(function(){function clickEl(el){if(!el)return;try{el.click();}catch(e){}" +
            "try{var r=el.getBoundingClientRect();var x=r.left+r.width/2,y=r.top+r.height/2;" +
            "['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){" +
            "el.dispatchEvent(new MouseEvent(t,{bubbles:true,cancelable:true,view:window,clientX:x,clientY:y}));});}catch(e){}}" +
            "var v=document.querySelector('video');" +
            "if(v){try{var p=v.play();if(p&&p.catch)p.catch(function(){try{v.muted=true;v.play().catch(function(){});}catch(e){}});}catch(e){try{v.muted=true;v.play();}catch(e2){}}}" +
            "['.jw-icon-display','.jw-display-icon-container','.jw-icon-playback','.jwplayer'," +
            "'.vjs-big-play-button','[aria-label=\"Play\"]','button[aria-label=\"Play\"]','#player','.video-js','video']" +
            ".forEach(function(s){var b=document.querySelector(s);if(b)clickEl(b);});})();"
        webView?.evaluateJavascript(js, null)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        @Suppress("DEPRECATION")
        if (hasFocus) window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    override fun onPause() {
        super.onPause()
        webView?.onPause()
        webView?.pauseTimers()
    }

    override fun onResume() {
        super.onResume()
        webView?.onResume()
        webView?.resumeTimers()
    }

    override fun onDestroy() {
        webView?.let {
            (it.parent as? FrameLayout)?.removeView(it)
            it.stopLoading()
            it.loadUrl("about:blank")
            it.destroy()
        }
        webView = null
        super.onDestroy()
    }
}
