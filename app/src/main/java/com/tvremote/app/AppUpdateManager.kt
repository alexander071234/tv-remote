package com.tvremote.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class RemoteApkInfo(
    val versionName: String,
    val apkUrl: String,
    val notes: String
)

sealed class ApkCheckResult {
    data class Available(val info: RemoteApkInfo, val currentVersionName: String) : ApkCheckResult()
    data class UpToDate(val currentVersionName: String) : ApkCheckResult()
    data class Error(val message: String) : ApkCheckResult()
}

object AppUpdateManager {
    private const val PREFS_NAME = "tv_remote_update_prefs"
    private const val KEY_UPDATE_URL = "update_url"
    const val DEFAULT_UPDATE_URL = "https://api.github.com/repos/alexander071234/tv-remote/releases/latest"
    private const val LEGACY_UPDATE_URL = "http://192.168.0.179:8080/update.json"

    fun getUpdateUrl(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(KEY_UPDATE_URL, DEFAULT_UPDATE_URL)?.trim().orEmpty()
        return if (saved.isBlank() || saved == LEGACY_UPDATE_URL) {
            DEFAULT_UPDATE_URL
        } else {
            saved
        }
    }

    fun setUpdateUrl(context: Context, url: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UPDATE_URL, url.trim())
            .apply()
    }

    fun getCurrentVersionName(context: Context): String {
        return runCatching {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pkgInfo.versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    suspend fun checkForUpdate(context: Context): ApkCheckResult = withContext(Dispatchers.IO) {
        runCatching {
            val currentName = getCurrentVersionName(context)
            val sourceUrl = getUpdateUrl(context)
            if (sourceUrl.isBlank()) error("업데이트 URL이 비어 있습니다.")

            // Direct .apk URL mode
            if (sourceUrl.substringBefore("?").endsWith(".apk", ignoreCase = true)) {
                return@runCatching ApkCheckResult.Available(
                    RemoteApkInfo(
                        versionName = "직접 설치",
                        apkUrl = sourceUrl,
                        notes = "지정된 APK URL에서 바로 다운로드합니다."
                    ),
                    currentName
                )
            }

            val conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Accept", "application/vnd.github+json, application/json")
                setRequestProperty("User-Agent", "TVRemote-Android")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                error("HTTP $code 응답")
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val remote = parseUpdateJson(json, sourceUrl)
                ?: error("업데이트 정보(APK URL)를 찾을 수 없습니다.")

            if (compareVersions(remote.versionName, currentName) > 0) {
                ApkCheckResult.Available(remote, currentName)
            } else {
                ApkCheckResult.UpToDate(currentName)
            }
        }.getOrElse { e ->
            ApkCheckResult.Error(e.message ?: "네트워크 오류")
        }
    }

    private fun parseUpdateJson(json: JSONObject, sourceUrl: String): RemoteApkInfo? {
        // 1. Custom manifest format: { "versionName": "1.0.1", "apkUrl": "...", "notes": "..." }
        if (json.has("apkUrl")) {
            val ver = json.optString("versionName", "").trim().removePrefix("v").removePrefix("V")
            val rawApkUrl = json.optString("apkUrl", "").trim()
            if (ver.isNotEmpty() && rawApkUrl.isNotEmpty()) {
                val resolvedUrl = URL(URL(sourceUrl), rawApkUrl).toString()
                return RemoteApkInfo(
                    versionName = ver,
                    apkUrl = resolvedUrl,
                    notes = json.optString("notes", "")
                )
            }
        }

        // 2. GitHub Releases API format
        val tag = json.optString("tag_name", "").trim()
        val assets = json.optJSONArray("assets") ?: return null
        var apkUrl = ""
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val url = asset.optString("browser_download_url", "")
            if (url.endsWith(".apk", ignoreCase = true)) {
                apkUrl = url
                break
            }
        }
        if (apkUrl.isBlank()) return null
        return RemoteApkInfo(
            versionName = tag.removePrefix("v").removePrefix("V"),
            apkUrl = apkUrl,
            notes = json.optString("body", "")
        )
    }

    private fun compareVersions(a: String, b: String): Int {
        val pa = a.removePrefix("v").removePrefix("V").split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.removePrefix("v").removePrefix("V").split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val len = maxOf(pa.size, pb.size)
        for (i in 0 until len) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    suspend fun downloadApk(
        context: Context,
        apkUrl: String,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val outFile = File(dir, "TVRemote-update.apk")
            if (outFile.exists()) outFile.delete()

            val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10000
                readTimeout = 30000
                setRequestProperty("User-Agent", "TVRemote-Android")
            }
            val status = conn.responseCode
            if (status !in 200..299) {
                error("다운로드 실패 (HTTP $status)")
            }
            val total = conn.contentLengthLong
            var downloaded = 0L
            var lastPct = -1

            conn.inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                withContext(Dispatchers.Main) { onProgress(pct) }
                            }
                        }
                    }
                    output.flush()
                }
            }
            conn.disconnect()
            outFile
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return false
        }

        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        return true
    }
}
