package com.perso.samatv.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** A published version of the app: [version] like "0.2.0", [apkUrl] its download. */
data class AppRelease(val version: String, val apkUrl: String, val notes: String)

/**
 * Updates the app from the GitHub releases of the project (built by .github/workflows/release.yml),
 * so a TV or phone can update without a computer: check, download, then the system installer.
 */
class AppUpdater(private val context: Context, private val client: OkHttpClient) {

    sealed interface State {
        data object UpToDate : State
        data class Available(val release: AppRelease) : State
        data class Downloading(val release: AppRelease, val percent: Int) : State
        /** Android asks once to allow SamaTV to install apps. */
        data class NeedsPermission(val release: AppRelease) : State
        data class Failed(val release: AppRelease, val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.UpToDate)
    val state: StateFlow<State> = _state.asStateFlow()

    @Suppress("DEPRECATION")
    val installedVersion: String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "0"

    /** Looks for a newer release; quietly does nothing when offline or when GitHub doesn't answer. */
    suspend fun check() = withContext(Dispatchers.IO) {
        val release = runCatching { latestRelease() }.getOrNull() ?: return@withContext
        if (isNewer(release.version, installedVersion) && _state.value is State.UpToDate) {
            _state.value = State.Available(release)
        }
    }

    /** Downloads [release] and opens the system installer (after the one-time permission). */
    suspend fun install(release: AppRelease) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            _state.value = State.NeedsPermission(release)
            return
        }
        val apk = try {
            download(release)
        } catch (e: Exception) {
            _state.value = State.Failed(release, e.message ?: "Téléchargement impossible")
            return
        }
        _state.value = State.Available(release)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /** The system screen where the user allows SamaTV to install apps. */
    fun openInstallPermission() {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun latestRelease(): AppRelease? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$REPOSITORY/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        val json = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            Json.parseToJsonElement(response.body?.string().orEmpty()).jsonObject
        }
        val apk = json["assets"]?.jsonArray?.map { it.jsonObject }
            ?.firstOrNull { it["name"]?.jsonPrimitive?.contentOrNull?.endsWith(".apk") == true }
            ?.get("browser_download_url")?.jsonPrimitive?.contentOrNull ?: return null
        val tag = json["tag_name"]?.jsonPrimitive?.contentOrNull ?: return null
        return AppRelease(tag.removePrefix("v"), apk, json["body"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }

    private suspend fun download(release: AppRelease): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, "SamaTV-${release.version}.apk")
        client.newCall(Request.Builder().url(release.apkUrl).build()).execute().use { response ->
            if (!response.isSuccessful) error("HTTP ${response.code}")
            val body = response.body ?: error("Réponse vide")
            val total = body.contentLength()
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastPercent = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        val percent = if (total > 0) (copied * 100 / total).toInt() else 0
                        if (percent != lastPercent) {
                            lastPercent = percent
                            _state.value = State.Downloading(release, percent)
                        }
                    }
                }
            }
        }
        file
    }

    companion object {
        const val REPOSITORY = "fvhde/sama-tv"

        /** "0.10.0" > "0.9.3": compares numbers, not text. */
        fun isNewer(candidate: String, current: String): Boolean {
            fun parts(version: String) = version.removePrefix("v").split('.', '-').map { it.toIntOrNull() ?: 0 }
            val a = parts(candidate)
            val b = parts(current)
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
