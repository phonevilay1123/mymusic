package la.mymusic.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File

/**
 * Self-update from GitHub Releases.
 *
 * YouTube changes often break playback ("Could not get any stream"). A GitHub workflow
 * rebuilds the app whenever NewPipeExtractor ships a fix and publishes it as release
 * `build-<number>` with the APK attached. This class finds a newer build, downloads it and
 * opens Android's installer. Android always asks the user to tap "Install" once; apps
 * cannot install themselves silently.
 */
object Updater {

    data class Release(val build: Int, val apkUrl: String, val notes: String, val sizeBytes: Long)

    private const val CHECK_EVERY_MS = 6L * 60 * 60 * 1000
    private var checking = false
    private var offeredThisRun = false

    val isConfigured get() = BuildConfig.UPDATE_REPO.isNotBlank()

    /** Blocking. Newest release if it is newer than this app, else null. */
    private fun fetchNewer(): Release? {
        val req = Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        OkHttpDownloader.instance.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val json = JSONObject(r.body!!.string())
            val build = json.optString("tag_name").removePrefix("build-").toIntOrNull() ?: return null
            if (build <= BuildConfig.VERSION_CODE) return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    return Release(build, a.getString("browser_download_url"),
                        json.optString("body"), a.optLong("size"))
                }
            }
            return null
        }
    }

    /**
     * Look for an update and offer it.
     * @param force ignore the 6-hour wait (used when playback breaks or from Settings).
     * @param tellIfNone show a short message when already up to date.
     */
    fun check(activity: Activity, scope: LifecycleCoroutineScope, force: Boolean = false, tellIfNone: Boolean = false) {
        if (!isConfigured) {
            if (tellIfNone) toast(activity, R.string.update_not_configured)
            return
        }
        val now = System.currentTimeMillis()
        if (checking || (!force && now - Prefs.lastUpdateCheck < CHECK_EVERY_MS)) return
        if (!tellIfNone && offeredThisRun) return
        checking = true
        scope.launch {
            val rel = try {
                withContext(Dispatchers.IO) { fetchNewer() }
            } catch (e: Exception) {
                if (tellIfNone) toast(activity, R.string.update_failed)
                null
            } finally {
                checking = false
            }
            Prefs.lastUpdateCheck = now
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (rel == null) {
                if (tellIfNone) toast(activity, R.string.update_none)
                return@launch
            }
            offeredThisRun = true
            offer(activity, scope, rel)
        }
    }

    /** Playback failed in a way that usually means YouTube changed: look for a fix now. */
    fun onPlaybackBroken(activity: Activity, scope: LifecycleCoroutineScope) =
        check(activity, scope, force = true)

    private fun offer(activity: Activity, scope: LifecycleCoroutineScope, rel: Release) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_title)
            .setMessage(activity.getString(R.string.update_message, formatBytes(rel.sizeBytes)))
            .setNegativeButton(R.string.update_later, null)
            .setPositiveButton(R.string.update_now) { _, _ -> download(activity, scope, rel) }
            .show()
    }

    private fun download(activity: Activity, scope: LifecycleCoroutineScope, rel: Release) {
        val bar = LinearProgressIndicator(activity).apply {
            max = 100
            isIndeterminate = rel.sizeBytes <= 0
            setPadding(64, 32, 64, 16)
        }
        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.update_downloading)
            .setView(bar)
            .setCancelable(false)
            .show()
        scope.launch {
            val file = File(activity.cacheDir, "updates/MyMusic-${rel.build}.apk")
            val ok = try {
                withContext(Dispatchers.IO) {
                    file.parentFile?.mkdirs()
                    val req = Request.Builder().url(rel.apkUrl).build()
                    OkHttpDownloader.instance.client.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        val body = r.body!!
                        val total = body.contentLength().takeIf { it > 0 } ?: rel.sizeBytes
                        body.byteStream().use { input ->
                            file.outputStream().use { out ->
                                val buf = ByteArray(64 * 1024)
                                var done = 0L
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    done += n
                                    if (total > 0) {
                                        val pct = (done * 100 / total).toInt()
                                        withContext(Dispatchers.Main) { bar.setProgressCompat(pct, true) }
                                    }
                                }
                            }
                        }
                    }
                }
                true
            } catch (e: Exception) {
                false
            }
            dialog.dismiss()
            if (!ok) { toast(activity, R.string.update_failed); return@launch }
            install(activity, file)
        }
    }

    private var pendingApk: File? = null

    private fun install(activity: Activity, apk: File) {
        // Android asks once to allow this app to install updates.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) {
            pendingApk = apk
            toast(activity, R.string.update_allow_install)
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            )
            return
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", apk)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** Call from onResume: finish an install that was waiting for the permission. */
    fun resumePendingInstall(activity: Activity) {
        val apk = pendingApk ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !activity.packageManager.canRequestPackageInstalls()
        ) return
        pendingApk = null
        if (apk.exists()) install(activity, apk)
    }

    private fun toast(context: Context, msg: Int) =
        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
}
