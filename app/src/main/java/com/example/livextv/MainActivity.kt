package com.example.livextv

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class MainActivity : Activity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()

        setContentView(webView)

        // base URL = streamed.pk so fetch() stays same-origin (no CORS issue)
        webView.loadDataWithBaseURL(
            "https://streamed.pk/",
            HTML,
            "text/html",
            "utf-8",
            null
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }

    companion object {
        private const val HTML = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1, maximum-scale=1">
<title>LiveXTV</title>
<style>
  * { box-sizing: border-box; }
  body { font-family: -apple-system, Roboto, sans-serif; margin: 0;
         background: #0f0f14; color: #e8e8f0; }
  header { display: flex; align-items: center; justify-content: space-between;
           padding: 12px 16px; background: #16161f; position: sticky; top: 0;
           border-bottom: 1px solid #242433; z-index: 10; }
  header h1 { margin: 0; font-size: 17px; }
  #refresh { background: #26263a; color: #e8e8f0; border: none;
             border-radius: 6px; padding: 6px 10px; font-size: 14px; }
  #status { padding: 24px; text-align: center; color: #888; }
  .cat-title { padding: 8px 16px; font-size: 12px; text-transform: uppercase;
               letter-spacing: .5px; color: #9aa; background: #12121a; }
  .match { padding: 12px 16px; border-bottom: 1px solid #1c1c26; cursor: pointer; }
  .match:active { background: #1a1a26; }
  .title { font-size: 15px; font-weight: 500; }
  .teams { font-size: 12px; color: #99a; margin-top: 3px; }
  .src   { font-size: 11px; color: #5c5; margin-top: 4px; }
  .thumb { width: 100%; border-radius: 6px; margin-top: 8px; display: none; }
</style>
</head>
<body>
<header>
  <h1>Live Streams</h1>
  <button id="refresh" onclick="location.reload()">Refresh</button>
</header>
<div id="status">Loading…</div>
<div id="list"></div>
<script>
const API = 'https://streamed.pk/api';
const listEl = document.getElementById('list');
const statusEl = document.getElementById('status');

function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
    return {'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c];
  });
}

function asArray(x, key) {
  if (Array.isArray(x)) return x;
  if (x && Array.isArray(x[key])) return x[key];
  return [];
}

async function main() {
  try {
    const rs = await fetch(API + '/sports');
    const rm = await fetch(API + '/matches/live');
    const sports  = asArray(await rs.json(), 'sports');
    const matches = asArray(await rm.json(), 'matches');

    if (!matches.length) {
      statusEl.textContent = 'No live streams right now.';
      return;
    }

    const sportName = {};
    sports.forEach(function (s) { sportName[s.id] = s.name; });

    const grouped = {};
    matches.forEach(function (m) {
      const c = m.category || 'other';
      (grouped[c] = grouped[c] || []).push(m);
    });

    statusEl.style.display = 'none';

    let html = '';
    Object.keys(grouped).sort().forEach(function (catId) {
      const name = sportName[catId] || catId;
      const arr  = grouped[catId];
      html += '<div class="cat-title">' + esc(name) + ' (' + arr.length + ')</div>';
      arr.forEach(function (m) {
        const teams   = m.teams || {};
        const home    = (teams.home && teams.home.name) || '';
        const away    = (teams.away && teams.away.name) || '';
        const sources = (m.sources || []).map(function (s) {
          return s.source + ':' + s.id;
        }).join(', ');
        const poster  = m.poster || m.thumbnail || '';
        html += '<div class="match" data-sources="'
             + esc(JSON.stringify(m.sources || [])) + '">';
        html += '<div class="title">' + esc(m.title || 'Match') + '</div>';
        if (home || away) {
          html += '<div class="teams">' + esc(home)
               + (home && away ? ' vs ' : '') + esc(away) + '</div>';
        }
        if (sources) html += '<div class="src">' + esc(sources) + '</div>';
        if (poster) {
          html += '<img class="thumb" src="' + esc(poster)
               + '" onerror="this.style.display=\'none\'"'
               + ' onload="this.style.display=\'block\'">';
        }
        html += '</div>';
      });
    });
    listEl.innerHTML = html;

    listEl.querySelectorAll('.match').forEach(function (el) {
      el.addEventListener('click', function () { playMatch(el); });
    });
  } catch (e) {
    statusEl.style.display = 'block';
    statusEl.textContent = 'Error: ' + e.message;
  }
}

async function playMatch(el) {
  const sources = JSON.parse(el.getAttribute('data-sources') || '[]');
  if (!sources.length) { alert('No sources'); return; }
  const s = sources[0];

  statusEl.style.display = 'block';
  statusEl.textContent = 'Fetching stream…';

  try {
    const url = API + '/stream/'
              + encodeURIComponent(s.source) + '/'
              + encodeURIComponent(s.id);
    const data = await (await fetch(url)).json();
    let play = data.url
            || (data.players && data.players[0] && data.players[0].url)
            || data.embedUrl
            || data.embed
            || '';
    if (!play) { alert('No stream URL'); statusEl.style.display = 'none'; return; }
    if (play.startsWith('//')) play = 'https:' + play;
    if (play.startsWith('http://')) play = 'https://' + play.slice(7);
    window.location.href = play;
  } catch (e) {
    alert('Failed: ' + e.message);
    statusEl.style.display = 'none';
  }
}

main();
</script>
</body>
</html>"""
    }
}
