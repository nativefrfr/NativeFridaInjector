package com.nativepy.fridainjector

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub Releases for a newer build and installs it in-app.
 * Repo is public so the checks and APK download need no token.
 */
object Updater {
    const val REPO = "nativefrfr/NativeFridaInjector"

    data class Release(val tag: String, val notes: String, val apkUrl: String?)

    /** Set when a newer installable release is found; the UI shows a modal while non-null. */
    var pending by mutableStateOf<Release?>(null)

    /**
     * Look for an update; updates [pending] and logs the result. Safe to call from a coroutine.
     * Returns true if an update was found, false if up to date, null if GitHub couldn't be reached.
     */
    suspend fun check(ctx: Context): Boolean? {
        val r = latest() ?: return null.also { NFI.print("[!] Couldn't check for updates. Are you online?") }
        if (r.apkUrl != null && isNewer(r.tag, currentVersion(ctx))) {
            pending = r
            NFI.print("[+] Update available: ${r.tag}")
            return true
        }
        NFI.print("[*] You're on the latest version (${currentVersion(ctx)}).")
        return false
    }

    fun currentVersion(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    /** Latest published release, or null on any error (offline, no repo, no release). */
    suspend fun latest(): Release? = withContext(Dispatchers.IO) {
        val conn = (URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000; readTimeout = 10000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "NativeFridaInjector")
        }
        try {
            if (conn.responseCode != 200) return@withContext null
            val o = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val assets = o.optJSONArray("assets")
            var apk: String? = null
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.getString("name").endsWith(".apk", true)) { apk = a.getString("browser_download_url"); break }
            }
            Release(o.getString("tag_name"), o.optString("body", ""), apk)
        } catch (_: Exception) { null } finally { conn.disconnect() }
    }

    /** Compare dotted version tags, ignoring a leading v. e.g. isNewer("v1.2", "1.1") == true */
    fun isNewer(tag: String, current: String): Boolean {
        fun parts(s: String) = s.trimStart('v', 'V').split('.', '-', '_').mapNotNull { it.toIntOrNull() }
        val a = parts(tag); val b = parts(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /**
     * Download the release APK and hand it to the system installer (which asks the user to confirm).
     * If this app isn't allowed to install packages yet, sends the user to that settings screen first.
     */
    suspend fun downloadAndInstall(ctx: Context, apkUrl: String) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            NFI.print("[!] Allow \"Install unknown apps\" for NativeFridaInjector, then tap Update again.")
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        NFI.print("[*] Downloading update…")
        val file = File(ctx.cacheDir, "update.apk")
        withContext(Dispatchers.IO) {
            val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000; instanceFollowRedirects = true
                setRequestProperty("User-Agent", "NativeFridaInjector")
            }
            try {
                check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode}" }
                conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
            } finally { conn.disconnect() }
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", file)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        NFI.print("[+] Update downloaded — confirm the install prompt.")
    }
}
