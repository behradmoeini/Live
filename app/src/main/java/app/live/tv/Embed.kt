package app.live.tv

import android.webkit.JavascriptInterface

/**
 * Everything about the LiveXTV embed pages (`streamer.st/embed/...`): which addresses are streams,
 * the order to try a channel's sources in, which requests are adverts, where the page may navigate,
 * and the small script that runs inside the page to start and keep the video playing.
 *
 * The embed's own player keeps its controls and adverts; the script hides them and lets the app's
 * player be the only interface: it starts the video when paused, restores sound, and reports the
 * video's state back to [EmbedBridge].
 */
object Embed {
    /** A normal Android Chrome user agent; a desktop one can trip the embed's checks. */
    const val UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    const val BRIDGE = "LiveBridge"

    /** Direct streams are played by the native player; everything else is an embed page. */
    fun isEmbed(url: String) = !url.contains(".m3u8", ignoreCase = true)

    private val SD = Regex(
        "(?i)(_540p|_480p|_360p|_270p|_240p|_144p|_sd(?:[^a-z]|$)|-sd(?:[^a-z]|$)|/sd(?:/|$))"
    )

    fun isSd(url: String) = SD.containsMatchIn(url)

    /** HD sources first, keeping the original order inside each group, so SD copies are the last resort. */
    fun order(urls: List<String>): List<String> {
        if (urls.size < 2) return urls
        return urls.filterNot { isSd(it) } + urls.filter { isSd(it) }
    }

    /** Advertising and tracking hosts the embed pages load; refused so they cost no time. */
    private val BLOCKED = listOf(
        "doubleclick.net", "googlesyndication.com", "google-analytics.com", "googletagmanager.com",
        "adsterra", "popads.net", "propellerads", "exoclick.com", "juicyads.com", "clickadu.com",
        "popcash.net", "hilltopads", "trafficjunky.com", "monetag.com", "adkeeper", "onclickads",
        "histats.com", "disqus.com", "facebook.net", "cloudflareinsights.com", "aclib", "crn77.com",
        "effectivecpmnetwork", "majorashoful.com", "sompneaztecs.com", "aqle3.com",
        "adexchangeclear.com", "usrpubtrk.com", "wpnxiswpuyrfn.icu", "vbcojhroxkoaf.online",
        "yjdzqszsqttiy.store"
    )

    fun blocked(url: String): Boolean {
        val u = url.lowercase()
        if (!u.startsWith("http")) return false
        return BLOCKED.any { u.contains(it) }
    }

    /** The embed may only stay on its own pages; pop-outs and ad redirects are refused. */
    fun allowNav(url: String): Boolean {
        val u = url.trim().lowercase()
        if (u.isEmpty() || u == "about:blank" || u.startsWith("data:") || u.startsWith("blob:")) return true
        val host = runCatching { java.net.URI(u).host }.getOrNull()?.lowercase() ?: return false
        return host == "streamer.st" || host.endsWith(".streamer.st") ||
            host == "livextv.pro" || host.endsWith(".livextv.pro")
    }

    /**
     * Runs inside the embed page. It is idempotent (the page can finish loading after an early
     * injection), removes the page's own controls and ad overlays, starts the video when paused,
     * turns sound back on after a muted start, leaves it alone while the viewer paused it, and
     * reports its state to the app as JSON every 400 ms.
     */
    val AGENT_JS: String = """
(function(){
  if (window.__liveAgent) { try { window.__liveAgent.kick(); } catch(e){} return; }
  var BR = '$BRIDGE';
  try { window.open = function(){ return null; }; } catch(e){}
  var style = document.createElement('style');
  style.id = 'live-agent-style';
  style.textContent =
    'html,body{margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important;width:100%!important;height:100%!important}'
    + '#player,.jwplayer,.video-js,.clappr-player{width:100vw!important;height:100vh!important;position:fixed!important;top:0!important;left:0!important;background:#000!important}'
    + 'video{width:100vw!important;height:100vh!important;object-fit:contain!important;background:#000!important;position:fixed!important;top:0!important;left:0!important}'
    + '.jw-controls,.jw-display,.jw-overlays,.jw-controlbar,.jw-title,.jw-nextup-container,.jw-logo,.jw-sharing,.jw-skip,.jw-error,.jw-preview,.jw-cast,.jw-related,.jw-flag-ads,video::-webkit-media-controls,#sbxwo{display:none!important;visibility:hidden!important;opacity:0!important;pointer-events:none!important}'
    + 'body>iframe,body>div[id="sbxwo"]{display:none!important;pointer-events:none!important}';
  function mountStyle(){
    var p = document.head || document.documentElement;
    if (p && !document.getElementById('live-agent-style')) { try { p.appendChild(style); } catch(e){} }
  }
  var userPaused = false, lastPlayTry = 0, lastClick = 0, pausedSince = 0, lastState = '';
  function pickVideo(){
    var vs = document.querySelectorAll('video');
    var best = null, bestScore = -1;
    for (var i = 0; i < vs.length; i++) {
      var v = vs[i];
      var r = v.getBoundingClientRect();
      var score = (r.width || 0) * (r.height || 1);
      if (v.currentSrc || v.src || v.readyState > 0) score += 1e7;
      if (v.closest && v.closest('#player,.jwplayer,.video-js,.clappr-player')) score += 1e8;
      if (score > bestScore) { bestScore = score; best = v; }
    }
    return best;
  }
  function clickDisplay(){
    var els = document.querySelectorAll('.jw-display-icon-container,.jw-icon-display,.jw-display-icon-display,.vjs-big-play-button');
    for (var i = 0; i < els.length; i++) {
      var b = els[i];
      try { b.click(); } catch(e){}
      try {
        var r = b.getBoundingClientRect();
        var x = r.left + r.width / 2, y = r.top + r.height / 2;
        ['pointerdown','mousedown','pointerup','mouseup','click'].forEach(function(t){
          b.dispatchEvent(new MouseEvent(t, {bubbles:true, cancelable:true, view:window, clientX:x, clientY:y}));
        });
      } catch(e){}
    }
  }
  function tryPlay(v, now){
    if (now - lastPlayTry < 900) return;
    lastPlayTry = now;
    try {
      var p = v.play();
      if (p && p.catch) p.catch(function(){
        if (!v.muted) {
          try {
            v.muted = true;
            var p2 = v.play();
            if (p2 && p2.catch) p2.catch(function(){});
          } catch(e){}
        }
      });
    } catch(e) {
      if (!v.muted) { try { v.muted = true; v.play(); } catch(e2){} }
    }
  }
  function report(v, extra){
    var s;
    if (!v) s = {has:false};
    else s = {
      has:true, paused:!!v.paused, ended:!!v.ended, rs:v.readyState | 0,
      ct:+(v.currentTime || 0), dur:+(v.duration || 0),
      w:v.videoWidth | 0, h:v.videoHeight | 0, muted:!!v.muted,
      err:v.error ? (v.error.code + ':' + (v.error.message || '')) : ''
    };
    if (extra) for (var k in extra) s[k] = extra[k];
    try {
      var json = JSON.stringify(s);
      if (json !== lastState) {
        lastState = json;
        var B = window[BR];
        if (B && B.state) B.state(json);
      }
    } catch(e){}
  }
  function tick(){
    try {
      mountStyle();
      var gate = document.getElementById('sbxwo');
      if (gate && gate.parentNode) gate.parentNode.removeChild(gate);
      var v = pickVideo();
      var now = Date.now();
      if (!v) { pausedSince = 0; report(null); return; }
      if (userPaused) { pausedSince = 0; report(v, {user:true}); return; }
      if (v.paused && !v.ended) {
        if (!pausedSince) pausedSince = now;
        tryPlay(v, now);
        if (now - pausedSince > 1800 && now - lastClick > 3500) { lastClick = now; clickDisplay(); }
      } else {
        pausedSince = 0;
      }
      if (!v.paused && v.muted) {
        try { v.muted = false; if (v.volume === 0) v.volume = 1; } catch(e){}
      }
      report(v, {user:false});
    } catch(e) {
      try { report(null); } catch(e2){}
    }
  }
  window.__liveAgent = {
    kick: function(){ lastPlayTry = 0; lastClick = 0; pausedSince = 0; try { tick(); } catch(e){} },
    setPaused: function(p){
      userPaused = !!p;
      var v = pickVideo();
      if (!v) return;
      if (userPaused) {
        try { v.pause(); } catch(e){}
      } else {
        lastPlayTry = 0;
        try {
          var s = v.seekable;
          if (s && s.length) {
            var end = s.end(s.length - 1);
            if (end - v.currentTime > 2) v.currentTime = Math.max(0, end - 0.5);
          }
        } catch(e){}
        try {
          var p = v.play();
          if (p && p.catch) p.catch(function(){ v.muted = true; try { v.play(); } catch(e){} });
        } catch(e){}
      }
      report(v, {user:userPaused});
    }
  };
  mountStyle();
  try { tick(); } catch(e){}
  if (!window.__liveTimer) window.__liveTimer = setInterval(tick, 400);
})();
""".trimIndent()
}

/** Receives the embed script's state reports; called on the WebView's bridge thread. */
class EmbedBridge(private val onState: (String) -> Unit) {
    @JavascriptInterface
    fun state(json: String) = onState(json)
}
