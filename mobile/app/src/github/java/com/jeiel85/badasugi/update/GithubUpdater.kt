package com.jeiel85.badasugi.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.jeiel85.badasugi.AppVersion
import com.jeiel85.badasugi.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** GitHub 릴리스에 올라온 새 휴대폰 앱 */
data class UpdateInfo(
    val version: String,
    val code: Int,
    val apkUrl: String,
    val apkName: String,
    val size: Long,
    val sha256: String,
    val notes: String,
)

/**
 * GitHub 판 전용 업데이트: jeiel85/badasugi 릴리스에서 `badasugi-android-<버전>.apk` 를 찾는다.
 * APK 의 SHA-256 은 GitHub 가 붙인 asset digest, 없으면 같은 이름 + `.sha256` 파일로 확인한다.
 * 둘 다 없으면 설치하지 않는다.
 */
class GithubUpdater(private val http: OkHttpClient) {
    suspend fun check(): UpdateInfo? = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=15")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "badasugi-android")
            .build()
        val body = http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("업데이트를 확인하지 못했어요 (${r.code})")
            r.body?.string().orEmpty()
        }
        val releases = JSONArray(body)
        var best: UpdateInfo? = null
        for (i in 0 until releases.length()) {
            val rel = releases.getJSONObject(i)
            if (rel.optBoolean("draft") || rel.optBoolean("prerelease")) continue
            val info = fromRelease(rel) ?: continue
            if (info.code > (best?.code ?: BuildConfig.VERSION_CODE)) best = info
        }
        best?.let { resolveSha(it) }
    }

    private fun fromRelease(rel: JSONObject): UpdateInfo? {
        val assets = rel.optJSONArray("assets") ?: return null
        for (j in 0 until assets.length()) {
            val a = assets.getJSONObject(j)
            val name = a.optString("name")
            if (!name.startsWith(BuildConfig.UPDATE_ASSET_PREFIX) || !name.endsWith(".apk")) continue
            val version = name.removePrefix(BuildConfig.UPDATE_ASSET_PREFIX).removeSuffix(".apk")
            val code = AppVersion.codeOf(version) ?: continue
            val digest = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:").orEmpty()
            val shaAsset = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == "$name.sha256" }?.optString("browser_download_url").orEmpty()
            return UpdateInfo(
                version = version,
                code = code,
                apkUrl = a.optString("browser_download_url"),
                apkName = name,
                size = a.optLong("size"),
                // digest 가 없으면 잠시 .sha256 파일 주소를 담아 두고 resolveSha 가 바꾼다
                sha256 = digest.ifEmpty { if (shaAsset.isNotEmpty()) "url:$shaAsset" else "" },
                notes = rel.optString("body").take(2000),
            )
        }
        return null
    }

    private fun resolveSha(info: UpdateInfo): UpdateInfo {
        if (!info.sha256.startsWith("url:")) return info
        val req = Request.Builder().url(info.sha256.removePrefix("url:")).header("User-Agent", "badasugi-android").build()
        val text = http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string().orEmpty() else "" }
        val sha = text.trim().split(Regex("\\s+")).firstOrNull()?.lowercase().orEmpty()
        return info.copy(sha256 = if (sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' }) sha else "")
    }

    /** 받아서 SHA-256 을 확인한 APK. 확인할 수 없거나 다르면 지우고 오류 */
    suspend fun download(context: Context, info: UpdateInfo, onProgress: (Long, Long) -> Unit): File = withContext(Dispatchers.IO) {
        if (info.sha256.length != 64) throw IOException("이 업데이트는 확인할 수 있는 정보가 없어 받지 않았어요")
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, info.apkName)
        val md = MessageDigest.getInstance("SHA-256")
        val req = Request.Builder().url(info.apkUrl).header("User-Agent", "badasugi-android").build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("업데이트를 받지 못했어요 (${r.code})")
            val body = r.body ?: throw IOException("업데이트를 받지 못했어요")
            val total = body.contentLength().takeIf { it > 0 } ?: info.size
            var done = 0L
            out.outputStream().use { o ->
                body.byteStream().use { input ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        md.update(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        if (!got.equals(info.sha256, ignoreCase = true)) {
            out.delete()
            throw IOException("받은 파일이 릴리스와 달라요 — 설치하지 않았어요")
        }
        out
    }

    companion object {
        fun canInstall(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

        fun openInstallPermission(context: Context) {
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }

        fun install(context: Context, apk: File) {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
            @Suppress("DEPRECATION")
            val i = Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
        }
    }
}
