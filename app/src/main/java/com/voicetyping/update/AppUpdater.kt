package com.voicetyping.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * In-app updates from the project's GitHub releases.
 *
 * Publishing (see scripts/release.sh and the README): each release is tagged "vX.Y.Z" and
 * carries the signed APK plus its SHA-256. The repository is public, so no key or login is
 * needed to check or download.
 *
 * Safety, in layers:
 *  1. The download must match the SHA-256 published with the release (GitHub's own asset
 *     digest, or the .sha256 file uploaded next to the APK).
 *  2. It must be this app (same package name), a newer version, and signed with the same
 *     key as the installed copy. Android enforces the key too, but checking first gives a
 *     clear message instead of a failed install.
 *  3. Android's own installer does the install; the person confirms it (after the first
 *     update Android may skip the prompt, since this app becomes its own installer).
 *
 * Blocking network calls ([check], [download]) must run off the main thread.
 */
class AppUpdater(private val context: Context) {

    data class Release(
        /** The tag, e.g. "v1.2.0". */
        val tag: String,
        /** Plain-text "what's new", trimmed for display. */
        val notes: String,
        val apkUrl: String,
        val apkSize: Long,
        /** Lowercase hex SHA-256 of the APK, when the release publishes one. */
        val sha256: String?,
        /** Where to fetch the hash if it isn't in the asset listing. */
        val sha256Url: String?,
    ) {
        val displayVersion: String get() = Versions.display(tag)
    }

    sealed interface CheckResult {
        data object UpToDate : CheckResult
        data class Available(val release: Release) : CheckResult
        data object Failed : CheckResult
    }

    sealed interface DownloadResult {
        data class Ready(val apk: File) : DownloadResult
        /** Couldn't get the file (connection). Worth retrying. */
        data object Failed : DownloadResult
        /** The file isn't a trustworthy update; never install it. */
        data object NotTrusted : DownloadResult
    }

    val installedVersion: String
        get() = installedInfo()?.versionName ?: "?"

    /** Asks GitHub for the latest release and whether it's newer than this copy. */
    fun check(): CheckResult = try {
        val json = get(LATEST_RELEASE_URL, accept = "application/vnd.github+json")
        val release = parseRelease(json)
        when {
            release == null -> CheckResult.Failed
            Versions.isNewer(release.tag, installedVersion) -> CheckResult.Available(release)
            else -> CheckResult.UpToDate
        }
    } catch (e: Exception) {
        Log.w(TAG, "Update check failed", e)
        CheckResult.Failed
    }

    /**
     * Downloads [release]'s APK into the app's cache and checks it (see the class notes).
     * [onProgress] gets 0..1 on the calling thread.
     */
    fun download(release: Release, onProgress: (Float) -> Unit): DownloadResult {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val apk = File(dir, "VoiceTyping-${release.displayVersion}.apk")
        val expected = release.sha256 ?: release.sha256Url?.let {
            try {
                get(it, accept = "text/plain").trim().split(Regex("\\s+")).first().lowercase()
            } catch (e: Exception) {
                // A dropped connection isn't a reason to distrust the release: just try later.
                Log.w(TAG, "Couldn't fetch the checksum", e)
                return DownloadResult.Failed
            }
        }
        if (expected == null || !expected.matches(Regex("[0-9a-f]{64}"))) {
            Log.w(TAG, "Release has no usable checksum")
            return DownloadResult.NotTrusted
        }

        val digest = MessageDigest.getInstance("SHA-256")
        try {
            val conn = open(release.apkUrl, accept = "application/octet-stream")
            try {
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
                conn.inputStream.use { input ->
                    apk.outputStream().use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Download failed", e)
            apk.delete()
            return DownloadResult.Failed
        }

        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != expected) {
            Log.w(TAG, "Checksum mismatch")
            apk.delete()
            return DownloadResult.NotTrusted
        }
        if (!isTrustedUpdate(apk)) {
            apk.delete()
            return DownloadResult.NotTrusted
        }
        return DownloadResult.Ready(apk)
    }

    /** Whether Android currently lets this app install updates ("Install unknown apps"). */
    fun canInstall(): Boolean = context.packageManager.canRequestPackageInstalls()

    /**
     * Hands [apk] to Android's installer. The outcome (including the confirmation screen)
     * arrives in [UpdateResultReceiver]. Copies the whole file: call off the main thread.
     * Throws if the hand-off fails; the half-made install session is cleaned up first.
     */
    fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            // Updating ourselves: Android may skip the confirmation once we're the installer of record.
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val callback = PendingIntent.getBroadcast(
                    context, sessionId,
                    Intent(context, UpdateResultReceiver::class.java),
                    // Mutable: the installer fills in the result. The intent is explicit, so that's safe.
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            // Don't leave a half-written session behind (they hold storage until abandoned).
            try { installer.abandonSession(sessionId) } catch (_: Exception) {}
            throw e
        }
    }

    // ------------------------------------------------------------------ checks

    private fun isTrustedUpdate(apk: File): Boolean {
        val pm = context.packageManager
        val candidate = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
        val installed = installedInfo()
        if (candidate == null || installed == null) return false
        if (candidate.packageName != context.packageName) {
            Log.w(TAG, "Wrong package: ${candidate.packageName}")
            return false
        }
        if (candidate.longVersionCode <= installed.longVersionCode) {
            Log.w(TAG, "Not newer: ${candidate.longVersionCode} <= ${installed.longVersionCode}")
            return false
        }
        // Signature.equals compares the full certificate bytes.
        val mine = installed.signingInfo?.apkContentsSigners?.toSet()
        val theirs = candidate.signingInfo?.apkContentsSigners?.toSet()
        if (mine.isNullOrEmpty() || mine != theirs) {
            Log.w(TAG, "Signed with a different key")
            return false
        }
        return true
    }

    private fun installedInfo(): PackageInfo? = try {
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    // ------------------------------------------------------------------ network

    private fun get(url: String, accept: String): String {
        val conn = open(url, accept)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, accept: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("Accept", accept)
            // GitHub's API requires a User-Agent; this one identifies only the app.
            setRequestProperty("User-Agent", "VoiceTyping-Android")
        }

    companion object {
        private const val TAG = "VoiceTypingUpdate"
        const val REPO = "Cheeks2184/voice-typing"
        private const val LATEST_RELEASE_URL = "https://api.github.com/repos/$REPO/releases/latest"
        /** Notes longer than this are cut for the settings card. */
        private const val MAX_NOTES = 400

        /**
         * Reads GitHub's "latest release" JSON. Returns null when the release has no APK.
         * Public for tests.
         */
        fun parseRelease(json: String): Release? {
            val o = JSONObject(json)
            val tag = o.optString("tag_name").takeIf { it.isNotBlank() } ?: return null
            val assets = o.optJSONArray("assets") ?: return null
            val list = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            val apk = list.firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) } ?: return null
            val digest = apk.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase()
            val hashFile = list.firstOrNull { it.optString("name").endsWith(".sha256", ignoreCase = true) }
            return Release(
                tag = tag,
                notes = plainNotes(o.optString("body")),
                apkUrl = apk.optString("browser_download_url"),
                apkSize = apk.optLong("size", 0L),
                sha256 = digest,
                sha256Url = hashFile?.optString("browser_download_url")?.takeIf { it.isNotBlank() },
            ).takeIf { it.apkUrl.startsWith("https://") }
        }

        /** Release notes as short plain text: markdown marks removed, bullets kept as "•". */
        fun plainNotes(markdown: String): String {
            val text = markdown.replace("\r\n", "\n").lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("🤖") }
                .joinToString("\n") { line ->
                    val bulleted = line.replace(Regex("^[-*]\\s+"), "• ")
                    bulleted.replace(Regex("\\*\\*|__|`"), "")
                }
            return if (text.length <= MAX_NOTES) text else text.take(MAX_NOTES).substringBeforeLast(' ') + "…"
        }
    }
}
