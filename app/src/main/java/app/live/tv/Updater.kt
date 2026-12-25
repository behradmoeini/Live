package app.live.tv

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Self-update from the newest release of the private Live repository. Reading it takes a token that
 * can only read that repository; the build on GitHub puts it in (secret LIVE_UPDATE_TOKEN).
 */
object Updater {
    private const val TAG = "Live"
    private const val STATUS = "app.live.tv.INSTALL_STATUS"
    private const val EVERY_MS = 3 * 60_000L
    private const val SNOOZE_MS = 60 * 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var lastCheck = 0L
    private var snoozedUntil = 0L
    private var busy = false

    private class Release(val name: String, val notes: String, val apkUrl: String)
    private class TokenRefused : IOException("the update key no longer works")

    /** Called each time the app comes to the front. */
    fun check(a: Activity) {
        if (BuildConfig.BUILD == 0 || BuildConfig.UPDATE_TOKEN.isEmpty()) return
        val now = System.currentTimeMillis()
        if (busy || now - lastCheck < EVERY_MS || now < snoozedUntil) return
        lastCheck = now
        busy = true
        thread {
            val result = runCatching { newerRelease() }
            main.post {
                busy = false
                val error = result.exceptionOrNull()
                if (error != null) Log.i(TAG, "update check failed: $error")
                if (gone(a)) return@post
                if (error is TokenRefused) {
                    snoozedUntil = System.currentTimeMillis() + SNOOZE_MS
                    toast(a, "Can't look for updates: ${error.message}")
                }
                result.getOrNull()?.let { ask(a, it) }
            }
        }
    }

    /** Asked for in Settings: always looks, and [say]s how it goes. */
    fun checkNow(a: Activity, say: (String) -> Unit) {
        val version = "version ${BuildConfig.VERSION_NAME}"
        if (BuildConfig.BUILD == 0 || BuildConfig.UPDATE_TOKEN.isEmpty()) {
            say("This copy ($version) can't update itself")
            return
        }
        if (busy) return
        busy = true
        lastCheck = System.currentTimeMillis()
        say("Looking for a new version…")
        thread {
            val result = runCatching { newerRelease() }
            main.post {
                busy = false
                if (gone(a)) return@post
                val error = result.exceptionOrNull()
                val release = result.getOrNull()
                when {
                    error is TokenRefused -> say("Can't look for updates: ${error.message}")
                    error != null -> {
                        Log.i(TAG, "update check failed: $error")
                        say("Couldn't look for updates. Check the internet and try again.")
                    }
                    release == null -> say("You have the newest version (${BuildConfig.VERSION_NAME})")
                    else -> {
                        say("Version ${release.name} is ready")
                        ask(a, release)
                    }
                }
            }
        }
    }

    private fun newerRelease(): Release? {
        val c = open("${BuildConfig.UPDATE_API}/releases/latest", "application/vnd.github+json")
        val json = try {
            // GitHub answers 404, not 403, to a token that may not see a private repository
            if (c.responseCode in intArrayOf(401, 403, 404)) throw TokenRefused()
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
        val name = json.getString("tag_name").removePrefix("v")
        val build = name.substringAfterLast('.').toIntOrNull() ?: return null
        Log.i(TAG, "update check: installed ${BuildConfig.BUILD}, published $build")
        if (build <= BuildConfig.BUILD) return null
        val assets = json.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val asset = assets.getJSONObject(i)
            if (asset.getString("name").endsWith(".apk")) {
                return Release(name, json.optString("body").trim(), asset.getString("url"))
            }
        }
        return null
    }

    private fun ask(a: Activity, r: Release) {
        snoozedUntil = System.currentTimeMillis() + SNOOZE_MS
        val lines = r.notes.lines().map { it.trim().removePrefix("- ") }.filter { it.isNotEmpty() }
        Ui.choose(a, "A new version is ready", Ui.bullets(a, lines), listOf("Update", "Later")) {
            if (it == 0) update(a, r)
        }
    }

    private fun update(a: Activity, r: Release) {
        busy = true
        val box = AlertDialog.Builder(a)
            .setTitle("Updating to ${r.name}")
            .setMessage("Downloading…")
            .setCancelable(false)
            .show()
        thread {
            val result = runCatching {
                val apk = download(a, r.apkUrl) { pct ->
                    main.post { if (!gone(a)) box.setMessage("Downloading… $pct%") }
                }
                main.post { if (!gone(a)) box.setMessage("Installing… The app will close. Open it again afterwards.") }
                install(a, apk)
            }
            main.post {
                busy = false
                if (gone(a)) return@post
                val error = result.exceptionOrNull()
                if (error == null) {
                    // Still here after a while: the system is asking instead
                    main.postDelayed({ if (!gone(a)) box.dismiss() }, 15_000)
                } else {
                    box.dismiss()
                    Log.i(TAG, "update failed", error)
                    toast(a, "Update failed: ${error.message}")
                }
            }
        }
    }

    private fun open(url: String, accept: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        instanceFollowRedirects = false
        setRequestProperty("Accept", accept)
        setRequestProperty("Authorization", "Bearer ${BuildConfig.UPDATE_TOKEN}")
    }

    private fun download(a: Activity, url: String, progress: (Int) -> Unit): File {
        var c = open(url, "application/octet-stream")
        // GitHub sends the file from another host, which must not get the token
        if (c.responseCode in 300..399) {
            val target = c.getHeaderField("Location")
            c.disconnect()
            c = (URL(target).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
            }
        }
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val out = File(a.cacheDir, "update.apk")
            val total = c.contentLength
            var done = 0L
            var last = -1
            c.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else 0
                        if (pct != last) { last = pct; progress(pct) }
                    }
                }
            }
            return out
        } finally {
            c.disconnect()
        }
    }

    private fun install(a: Activity, apk: File) {
        val installer = a.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(a.packageName)
        if (Build.VERSION.SDK_INT >= 31) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val back = Intent(a, a.javaClass).setAction(STATUS)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            s.commit(PendingIntent.getActivity(a, id, back, flags).intentSender)
        }
    }

    /** The installer's answer: it wants the person to confirm, or it failed. */
    fun onInstallStatus(a: Activity, i: Intent) {
        if (i.action != STATUS) return
        val status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        Log.i(TAG, "installer status $status ${i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // The main screen is open to other apps, so only pass on the system's own confirmation
            @Suppress("DEPRECATION")
            val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            val target = confirm.resolveActivityInfo(a.packageManager, 0)?.applicationInfo ?: return
            if (target.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM == 0) return
            confirm.flags = 0
            runCatching { a.startActivity(confirm) }
                .onFailure { toast(a, "Could not open the installer: ${it.message}") }
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            toast(a, "The update was not installed")
        }
    }

    /** Once after an update: what it brought. A fresh install shows nothing. */
    fun showNewsOnce(a: Activity) {
        val prefs = a.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val info = a.packageManager.getPackageInfo(a.packageName, 0)
        val seen = prefs.getInt("seen", -1)
        prefs.edit().putInt("seen", BuildConfig.VERSION_CODE).apply()
        val updated = if (seen >= 0) seen < BuildConfig.VERSION_CODE else info.lastUpdateTime > info.firstInstallTime
        if (updated) showNews(a)
    }

    fun showNews(a: Activity) {
        val lines = a.assets.open("whats-new.txt").bufferedReader().readLines()
            .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        Ui.choose(a, "What's new", Ui.bullets(a, lines), listOf("OK")) {}
    }

    private fun gone(a: Activity) = a.isFinishing || a.isDestroyed
    private fun toast(a: Activity, text: String) = Toast.makeText(a, text, Toast.LENGTH_LONG).show()
}
