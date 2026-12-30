package com.suzhou.bussentinel.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val title: String,
    val notes: String,
    val htmlUrl: String,
    val apkName: String?,
    val apkDownloadUrl: String?,
    val apkSizeBytes: Long,
    val checksumUrl: String? = null,
)

object AppUpdateChecker {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/viiicee/SuzhouBusSentinel/releases/latest"
    private val json = Json { ignoreUnknownKeys = true }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    /**
     * Compares two semantic version strings (e.g. "1.9.0" vs "v1.13.0-debug").
     * Returns negative if [current] < [latest], 0 if equal, positive if [current] > [latest].
     */
    fun compareVersions(current: String, latest: String): Int {
        fun parse(v: String): List<Int> = v.trim()
            .removePrefix("v").removePrefix("V")
            .substringBefore('-')
            .split('.')
            .map { it.toIntOrNull() ?: 0 }

        val a = parse(current)
        val b = parse(latest)
        val len = maxOf(a.size, b.size)
        for (i in 0 until len) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av.compareTo(bv)
        }
        return 0
    }

    fun currentVersionName(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName.orEmpty().removeSuffix("-debug")
    }.getOrDefault("0.0.0")

    fun parseReleaseJson(raw: String): AppReleaseInfo {
        val root = json.parseToJsonElement(raw).jsonObject
        val tag = root["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val version = tag.trim().removePrefix("v").removePrefix("V")
        val title = root["name"]?.jsonPrimitive?.contentOrNull?.ifBlank { tag } ?: tag
        val notes = root["body"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
        val htmlUrl = root["html_url"]?.jsonPrimitive?.contentOrNull
            ?: "https://github.com/viiicee/SuzhouBusSentinel/releases/latest"

        val assets = root["assets"]?.jsonArray.orEmpty().mapNotNull { runCatching { it.jsonObject }.getOrNull() }
        val releaseApk = assets.firstOrNull {
            val name = it["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            name.endsWith("-release.apk", ignoreCase = true)
        } ?: assets.firstOrNull {
            val name = it["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            name.endsWith(".apk", ignoreCase = true)
        }

        val checksumAsset = assets.firstOrNull {
            val name = it["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            name.startsWith("SHA256SUMS", ignoreCase = true) && name.endsWith(".txt", ignoreCase = true)
        }

        return AppReleaseInfo(
            tagName = tag,
            versionName = version,
            title = title,
            notes = notes,
            htmlUrl = htmlUrl,
            apkName = releaseApk?.get("name")?.jsonPrimitive?.contentOrNull,
            apkDownloadUrl = releaseApk?.get("browser_download_url")?.jsonPrimitive?.contentOrNull,
            apkSizeBytes = releaseApk?.get("size")?.jsonPrimitive?.longOrNull ?: 0L,
            checksumUrl = checksumAsset?.get("browser_download_url")?.jsonPrimitive?.contentOrNull,
        )
    }

    fun parseExpectedSha256(sumsText: String, fileName: String): String? =
        sumsText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .firstNotNullOfOrNull { line ->
                val parts = line.split(Regex("\\s+"), limit = 2)
                if (parts.size == 2 && parts[1].trim().equals(fileName.trim(), ignoreCase = true)) {
                    parts[0].trim().lowercase().takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
                } else null
            }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    suspend fun checkLatest(): AppReleaseInfo = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(LATEST_RELEASE_API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "SuzhouBusSentinel-Android")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("GitHub 接口返回 ${response.code}")
            val body = response.body?.string() ?: throw IOException("更新响应为空")
            parseReleaseJson(body)
        }
    }

    suspend fun downloadApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val url = release.apkDownloadUrl ?: throw IOException("该版本未提供 APK 下载链接")
        val fileName = release.apkName?.takeIf { it.endsWith(".apk", ignoreCase = true) }
            ?: "SuzhouBusSentinel-${release.versionName}-release.apk"
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, fileName)
        val part = File(dir, "$fileName.part")

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "SuzhouBusSentinel-Android")
            .build()

        var lastError: IOException? = null
        var success = false
        for (attempt in 1..2) {
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw IOException("下载失败 (${response.code})")
                    val body = response.body ?: throw IOException("下载内容为空")
                    val total = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                    var downloaded = 0L
                    body.byteStream().use { input ->
                        part.outputStream().use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                downloaded += read
                                if (total > 0L) {
                                    onProgress((downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                                }
                            }
                        }
                    }
                }
                success = true
                break
            } catch (error: IOException) {
                lastError = error
                part.delete()
                if (attempt == 2) throw error
            }
        }
        if (!success) throw (lastError ?: IOException("下载失败"))

        // Verify SHA-256 against release SHA256SUMS when available.
        val sumsUrl = release.checksumUrl
        if (!sumsUrl.isNullOrBlank()) {
            val expected = runCatching {
                val sumReq = Request.Builder().url(sumsUrl).header("User-Agent", "SuzhouBusSentinel-Android").build()
                client.newCall(sumReq).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string()?.let { parseExpectedSha256(it, fileName) } else null
                }
            }.getOrNull()
            if (expected != null) {
                val actual = sha256Hex(part)
                if (!actual.equals(expected, ignoreCase = true)) {
                    part.delete()
                    throw IOException("安装包 SHA-256 校验失败，请重新下载")
                }
            }
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        onProgress(1f)
        target
    }

    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean = runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        true
    }.getOrDefault(false)
}
