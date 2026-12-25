# Keep the JavaScript bridge that the embed player calls from inside the WebView.
-keep class app.live.tv.EmbedBridge { *; }
-keepclassmembers class app.live.tv.EmbedBridge {
    @android.webkit.JavascriptInterface <methods>;
}
