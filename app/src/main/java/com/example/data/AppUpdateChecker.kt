package com.example.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class AppUpdateInfo(
    val latestVersion: String,
    val versionCode: Int,
    val releaseDate: String,
    val apkSizeMb: Double,
    val updateMessage: String,
    val changelog: List<String>,
    val downloadUrl: String,
    val isUpdateAvailable: Boolean
)

data class DownloadProgress(
    val percent: Int,
    val downloadedBytes: Long,
    val totalBytes: Long
)

sealed class ApkInstallOutcome {
    data object LaunchedInstaller : ApkInstallOutcome()
    data object NeedsUnknownSourcesPermission : ApkInstallOutcome()
    data class Failed(val reason: String) : ApkInstallOutcome()
}

object AppUpdateChecker {
    private const val VERSION_URL = "https://k9rde.github.io/GlassWave/version.json"
    private const val FALLBACK_VERSION_URL = "https://raw.githubusercontent.com/k9rde/GlassWave/main/docs/version.json"
    private const val GITHUB_RELEASES_API_URL = "https://api.github.com/repos/k9rde/GlassWave/releases/latest"
    private const val LEGACY_STATUS_URL = "https://k9rde.github.io/GlassWave/status.json"
    private const val DEFAULT_APK_URL = "https://k9rde.github.io/GlassWave/glasswave.apk"
    private const val FALLBACK_APK_URL = "https://github.com/k9rde/GlassWave/raw/main/docs/glasswave.apk"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private val downloadClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private fun noCacheRequest(url: String, acceptHeader: String? = null): Request {
        val sep = if (url.contains("?")) "&" else "?"
        val builder = Request.Builder()
            .url("$url${sep}t=${System.currentTimeMillis()}")
            .header("Cache-Control", "no-cache, no-store, must-revalidate")
            .header("Pragma", "no-cache")
        if (!acceptHeader.isNullOrBlank()) {
            builder.header("Accept", acceptHeader)
        }
        return builder.build()
    }

    private fun parseVersionJson(url: String): AppUpdateInfo? {
        val request = noCacheRequest(url)
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return@use null
            val json = JSONObject(body)
            val rawVer = json.optString("versionName", json.optString("latestVersion", BuildConfig.VERSION_NAME))
            val latestVersion = normalizeVersion(rawVer).ifBlank { BuildConfig.VERSION_NAME }
            val remoteCode = json.optInt("versionCode", 0)
            val releaseDate = json.optString("releaseDate", "").trim()
            val apkSizeMb = json.optDouble("apkSizeMb", 0.0).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
            val updateMessage = json.optString(
                "updateMessage",
                "تتوفر نسخة جديدة من التطبيق مع تحسينات في الأداء والاستقرار."
            ).trim()
            val changelog = parseChangelog(json.optJSONArray("changelog"), updateMessage)
            val downloadUrl = json.optString("downloadUrl", DEFAULT_APK_URL).ifBlank { DEFAULT_APK_URL }

            val isNewer = isRemoteNewer(latestVersion, remoteCode)
            AppUpdateInfo(
                latestVersion = latestVersion,
                versionCode = remoteCode,
                releaseDate = releaseDate,
                apkSizeMb = apkSizeMb,
                updateMessage = updateMessage,
                changelog = changelog,
                downloadUrl = downloadUrl,
                isUpdateAvailable = isNewer
            )
        }
    }

    private fun fetchFromGitHubReleasesApi(): AppUpdateInfo? {
        val request = noCacheRequest(GITHUB_RELEASES_API_URL, acceptHeader = "application/vnd.github+json")
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return@use null
            val json = JSONObject(body)
            val tag = normalizeVersion(json.optString("tag_name", ""))
            if (tag.isBlank()) return@use null

            val publishedAt = json.optString("published_at", "").take(10)
            val releaseNotes = json.optString("body", "").trim()
            var apkUrl = FALLBACK_APK_URL
            var apkSizeMb = 0.0

            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        val url = asset.optString("browser_download_url", "")
                        if (url.isNotBlank()) {
                            apkUrl = url
                        }
                        val sizeBytes = asset.optLong("size", 0L)
                        if (sizeBytes > 0L) {
                            apkSizeMb = Math.round((sizeBytes / (1024.0 * 1024.0)) * 10.0) / 10.0
                        }
                        break
                    }
                }
            }

            val changelogLines = releaseNotes
                .lines()
                .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
                .filter { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("**Full Changelog") }
                .take(8)
                .ifEmpty { listOf("إصدار جديد يتضمن تحسينات في الأداء والاستقرار والأمان.") }

            AppUpdateInfo(
                latestVersion = tag,
                versionCode = 0,
                releaseDate = publishedAt,
                apkSizeMb = apkSizeMb,
                updateMessage = releaseNotes.ifBlank { changelogLines.joinToString("\n• ", prefix = "• ") },
                changelog = changelogLines,
                downloadUrl = apkUrl,
                isUpdateAvailable = isRemoteNewer(tag, 0)
            )
        }
    }

    private fun parseChangelog(arr: JSONArray?, fallbackMessage: String): List<String> {
        if (arr != null && arr.length() > 0) {
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.optString(i, "").trim()
                    if (item.isNotBlank()) add(item)
                }
            }
            if (list.isNotEmpty()) return list
        }
        return fallbackMessage
            .lines()
            .map { it.trim().removePrefix("•").removePrefix("-").removePrefix("*").trim() }
            .filter { it.isNotBlank() }
    }

    suspend fun checkForUpdate(): Result<AppUpdateInfo> = withContext(Dispatchers.IO) {
        try {
            val pagesVersion = runCatching { parseVersionJson(VERSION_URL) }.getOrNull()
            val rawVersion = if (pagesVersion == null || !pagesVersion.isUpdateAvailable) {
                runCatching { parseVersionJson(FALLBACK_VERSION_URL) }.getOrNull()
            } else null
            val releaseApi = if ((pagesVersion == null || !pagesVersion.isUpdateAvailable) &&
                (rawVersion == null || !rawVersion.isUpdateAvailable)
            ) {
                runCatching { fetchFromGitHubReleasesApi() }.getOrNull()
            } else null
            val legacyStatus = if (pagesVersion == null && rawVersion == null && releaseApi == null) {
                runCatching { parseVersionJson(LEGACY_STATUS_URL) }.getOrNull()
            } else null

            val candidates = listOfNotNull(
                pagesVersion,
                rawVersion?.copy(
                    downloadUrl = if (rawVersion.downloadUrl == DEFAULT_APK_URL) FALLBACK_APK_URL else rawVersion.downloadUrl
                ),
                releaseApi,
                legacyStatus
            )
            if (candidates.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("تعذر الاتصال بخادم التحديثات"))
            }

            val best = candidates.maxWith { a, b ->
                val verCmp = compareVersions(a.latestVersion, b.latestVersion)
                if (verCmp != 0) verCmp else a.versionCode.compareTo(b.versionCode)
            }
            Result.success(best)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun downloadUpdateApk(
        context: Context,
        url: String,
        onProgress: (DownloadProgress) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val tempFile = File(updatesDir, "glasswave-update.apk.part")
        val finalFile = File(updatesDir, "glasswave-update.apk")
        try {
            if (tempFile.exists()) tempFile.delete()

            val candidateUrls = buildList {
                add(url)
                if (url != DEFAULT_APK_URL) add(DEFAULT_APK_URL)
                if (url != FALLBACK_APK_URL) add(FALLBACK_APK_URL)
            }.distinct()

            var lastErrorMessage = "تعذر تنزيل التحديث"

            for (targetUrl in candidateUrls) {
                coroutineContext.ensureActive()
                if (tempFile.exists()) tempFile.delete()

                val request = noCacheRequest(targetUrl)
                    .newBuilder()
                    .header("Accept-Encoding", "identity")
                    .build()

                val call = downloadClient.newCall(request)
                val downloadedResult = runCatching {
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            lastErrorMessage = "فشل تنزيل التحديث (${response.code})"
                            return@use null
                        }
                        val contentType = response.header("Content-Type").orEmpty()
                        if (contentType.startsWith("text/html", ignoreCase = true)) {
                            lastErrorMessage = "الرابط أعاد صفحة ويب وليس ملف APK صالحاً"
                            return@use null
                        }
                        val body = response.body ?: run {
                            lastErrorMessage = "ملف التحديث غير متوفر"
                            return@use null
                        }
                        val totalBytes = body.contentLength()
                        var downloaded = 0L
                        var lastReportedPct = -1
                        var lastReportTime = 0L

                        body.byteStream().use { input ->
                            FileOutputStream(tempFile).use { output ->
                                val buffer = ByteArray(16 * 1024)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    downloaded += read

                                    val now = System.currentTimeMillis()
                                    val pct = if (totalBytes > 0) {
                                        ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    } else {
                                        ((downloaded * 100L) / (30L * 1024L * 1024L)).toInt().coerceIn(1, 95)
                                    }
                                    if (pct != lastReportedPct || (now - lastReportTime) >= 180L) {
                                        lastReportedPct = pct
                                        lastReportTime = now
                                        onProgress(DownloadProgress(pct, downloaded, totalBytes))
                                    }
                                }
                                output.flush()
                            }
                        }

                        if (downloaded <= 1024L || !hasValidApkMagicHeader(tempFile)) {
                            tempFile.delete()
                            lastErrorMessage = "الملف المنزّل تالف أو ليس حزمة APK صالحة (PK)"
                            return@use null
                        }

                        onProgress(DownloadProgress(100, downloaded, if (totalBytes > 0) totalBytes else downloaded))
                        if (finalFile.exists()) finalFile.delete()
                        if (!tempFile.renameTo(finalFile)) {
                            tempFile.copyTo(finalFile, overwrite = true)
                            tempFile.delete()
                        }
                        finalFile
                    }
                }

                val file = downloadedResult.getOrNull()
                if (file != null && file.exists()) {
                    return@withContext Result.success(file)
                }
                downloadedResult.exceptionOrNull()?.let { err ->
                    if (err is kotlinx.coroutines.CancellationException) {
                        tempFile.delete()
                        throw err
                    }
                    err.message?.takeIf { it.isNotBlank() }?.let { lastErrorMessage = it }
                }
            }
            Result.failure(IllegalStateException(lastErrorMessage))
        } catch (e: kotlinx.coroutines.CancellationException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            Result.failure(e)
        }
    }

    fun installApk(context: Context, apkFile: File): ApkInstallOutcome {
        if (!apkFile.exists() || !hasValidApkMagicHeader(apkFile)) {
            return ApkInstallOutcome.Failed("ملف التحديث غير صالح أو تالف")
        }

        val archiveInfo = readPackageArchiveInfo(context, apkFile)
            ?: return ApkInstallOutcome.Failed("تعذر قراءة حزمة التحديث (APK غير مكتمل)")

        if (archiveInfo.packageName != context.packageName) {
            return ApkInstallOutcome.Failed("حزمة التحديث لا تطابق معرّف التطبيق (${archiveInfo.packageName})")
        }

        val installedVersionCode = getInstalledVersionCode(context)
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        if (archiveVersionCode <= installedVersionCode) {
            return ApkInstallOutcome.Failed("رقم إصدار الحزمة ($archiveVersionCode) ليس أحدث من المثبّت حالياً ($installedVersionCode)")
        }

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !context.packageManager.canRequestPackageInstalls()
            ) {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(permIntent)
                return ApkInstallOutcome.NeedsUnknownSourcesPermission
            }

            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.provider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            ApkInstallOutcome.LaunchedInstaller
        } catch (_: Exception) {
            ApkInstallOutcome.Failed("تعذر فتح مثبّت الحزم في النظام")
        }
    }

    private fun hasValidApkMagicHeader(file: File): Boolean {
        return try {
            FileInputStream(file).use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x50 && b1 == 0x4B // 'P' 'K'
            }
        } catch (_: Exception) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun readPackageArchiveInfo(context: Context, apkFile: File): android.content.pm.PackageInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                context.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledVersionCode(context: Context): Long {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else {
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Exception) {
            BuildConfig.VERSION_CODE.toLong()
        }
    }

    private fun normalizeVersion(raw: String): String {
        return raw.trim().removePrefix("v").removePrefix("V")
    }

    private fun isRemoteNewer(remoteVersion: String, remoteVersionCode: Int): Boolean {
        val semVerCmp = compareVersions(remoteVersion, BuildConfig.VERSION_NAME)
        if (semVerCmp > 0) return true
        if (semVerCmp == 0 && remoteVersionCode > BuildConfig.VERSION_CODE) return true
        return false
    }

    fun compareVersions(v1: String, v2: String): Int {
        val parts1 = normalizeVersion(v1).split(".").map { it.toIntOrNull() ?: 0 }
        val parts2 = normalizeVersion(v2).split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(parts1.size, parts2.size)
        for (i in 0 until maxLen) {
            val p1 = parts1.getOrElse(i) { 0 }
            val p2 = parts2.getOrElse(i) { 0 }
            if (p1 != p2) return p1.compareTo(p2)
        }
        return 0
    }
}
