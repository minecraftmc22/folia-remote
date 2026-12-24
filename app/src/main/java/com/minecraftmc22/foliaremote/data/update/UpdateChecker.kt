package com.minecraftmc22.foliaremote.data.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.minecraftmc22.foliaremote.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** 一个可用的新版本。 */
data class UpdateInfo(
    /** 去掉 `v` 前缀的版本号，例如 `1.3.0`。 */
    val version: String,
    /** Release 的原始 tag，例如 `v1.3.0`。 */
    val tag: String,
    /** 更新日志（Release 说明原文，Markdown）。 */
    val notes: String,
    /** APK 资产的直链。 */
    val apkUrl: String,
    val apkSize: Long,
    val publishedAt: String,
) {
    val apkSizeMb: Double get() = apkSize / 1048576.0
}

/**
 * 应用内更新：查 GitHub 最新 **Android** Release → 下 APK → 交给系统安装器。
 *
 * 这个仓库同时发 Android（`v1.5.2`）和 iOS（`ios-v1.6.1`）两端，不能再用
 * `/releases/latest` —— 那个端点按整个仓库的最近发布时间取，iOS 一发版就会被当成
 * 最新，而 iOS 的 `ios-v1.6.1` 既去不掉 `ios-` 前缀、又没有 APK 资产。
 * 现在改成拉 Release 列表，只认 Android 的 tag 格式且带 APK 的那条。
 *
 * 这里刻意不引第三方更新库：用 OkHttp 加上几百行判断就够了，
 * 也免得为了自动更新再多背一个依赖。
 */
object UpdateChecker {

    private const val API = "https://api.github.com/repos/minecraftmc22/folia-remote/releases?per_page=50"

    /** Android 的 tag 形如 `v1.5.2`；iOS 是 `ios-v1.6.1`，必须排除。 */
    private val ANDROID_TAG = Regex("^v\\d+\\.\\d+\\.\\d+$")

    /** 下载目录：放 cache 里，装完由系统/清理策略回收，不占用户可见空间。internal：AppStorage 统计/清理也用它。 */
    internal const val DOWNLOAD_DIR = "updates"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /** 当前安装的版本号，例如 `1.2.1`。 */
    val currentVersion: String get() = BuildConfig.VERSION_NAME

    // ---------------------------------------------------------------- 查

    /**
     * 拉取最新的 **Android** Release：Release 列表按发布时间倒序，逐条跳过 iOS 的
     * `ios-v*` tag 和没挂 APK 的条目，取第一条 Android 的。失败抛异常，调用方展示 message。
     */
    suspend fun latest(): UpdateInfo = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(API)
            // GitHub API 一定要带 UA，否则直接 403。
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "FoliaRemote/${BuildConfig.VERSION_NAME}")
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    when (response.code) {
                        404 -> "仓库还没有发布过版本"
                        403 -> "查询太频繁，稍后再试"
                        else -> "服务器返回 ${response.code}"
                    },
                )
            }
            val releases = runCatching { JSONArray(body) }
                .getOrElse { throw IllegalStateException("返回内容不是合法 JSON") }

            for (i in 0 until releases.length()) {
                val json = releases.optJSONObject(i) ?: continue
                val tag = json.optString("tag_name").trim()
                // 关键：只认 vX.Y.Z，iOS 的 ios-v* 在这里被挡掉。
                if (!ANDROID_TAG.matches(tag)) continue

                val assets = json.optJSONArray("assets")
                var apk: JSONObject? = null
                if (assets != null) {
                    for (j in 0 until assets.length()) {
                        val asset = assets.optJSONObject(j) ?: continue
                        val name = asset.optString("name")
                        if (!name.endsWith(".apk", ignoreCase = true)) continue
                        // 万一以后一个 release 挂了多个包，优先挑名字里带 folia-remote 的那个。
                        if (apk == null || name.contains("folia-remote", ignoreCase = true)) apk = asset
                    }
                }
                val asset = apk ?: continue  // 这条 Android release 没挂 APK，继续往下找

                return@use UpdateInfo(
                    version = normalizeVersion(tag),
                    tag = tag,
                    notes = json.optString("body").take(8000),
                    apkUrl = asset.optString("browser_download_url"),
                    apkSize = asset.optLong("size"),
                    publishedAt = json.optString("published_at"),
                )
            }
            throw IllegalStateException("仓库还没有发布过 Android 版本")
        }
    }

    // ---------------------------------------------------------------- 比

    /** `v1.3.0` → `1.3.0`。 */
    fun normalizeVersion(raw: String): String = raw.trim().removePrefix("v").removePrefix("V").trim()

    /**
     * 逐段比数字：`1.10.0` > `1.9.9`（字符串比较会得出反的结论）。
     * 返回 >0 表示 a 更新。
     */
    fun compareVersions(a: String, b: String): Int {
        val pa = segments(a)
        val pb = segments(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }
            val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    private fun segments(version: String): List<Int> =
        normalizeVersion(version)
            .split('.', '-', '+', '_', ' ')
            .mapNotNull { part -> part.takeWhile { it.isDigit() }.toIntOrNull() }

    /** 远端版本是否比本机新。 */
    fun isNewer(remote: String): Boolean = compareVersions(remote, currentVersion) > 0

    // ---------------------------------------------------------------- 下

    /**
     * 下载 APK，边下边报进度（0..1）。
     *
     * 文件名带上版本号：同一个目录里保留上一次的包，重下时不会互相覆盖到一半。
     */
    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Float) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, DOWNLOAD_DIR).apply { mkdirs() }
        val target = File(dir, "folia-remote-${info.version}.apk")
        val partial = File(dir, "folia-remote-${info.version}.apk.part")
        partial.delete()

        val request = Request.Builder()
            .url(info.apkUrl)
            .header("User-Agent", "FoliaRemote/${BuildConfig.VERSION_NAME}")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("下载失败（HTTP ${response.code}）")
            val body = response.body ?: throw IllegalStateException("下载失败（没有响应体）")
            // GitHub 的资产直链会 302 到 objects.githubusercontent.com，长度以最终响应为准。
            val total = body.contentLength().takeIf { it > 0 } ?: info.apkSize
            var written = 0L
            body.byteStream().use { input ->
                partial.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var lastReport = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            // 每 1% 报一次就够，1Hz 的 UI 更新不用把回调打满。
                            val percent = written * 100 / total
                            if (percent != lastReport) {
                                lastReport = percent
                                onProgress((written.toFloat() / total).coerceIn(0f, 1f))
                            }
                        }
                    }
                }
            }
            if (written <= 0) throw IllegalStateException("下载到的文件是空的")
            if (info.apkSize > 0 && written < info.apkSize / 2) {
                throw IllegalStateException("下载不完整（${written / 1024} KB）")
            }
        }
        // 下完再改名：中途失败时留下的 .part 不会被人当成品包去装。
        if (target.exists()) target.delete()
        if (!partial.renameTo(target)) throw IllegalStateException("无法保存安装包")
        target
    }

    // ---------------------------------------------------------------- 装

    /**
     * 把下载好的 APK 交给系统安装器。
     *
     * 两道前置检查，都是为了把「点了没反应」换成一句能看懂的话：
     * 1. 有没有「安装未知应用」的权限（Android 8 起按应用授权）；
     * 2. 包签名和当前安装的是否一致——签名不同系统必然拒装，提前说清楚，
     *    免得用户看到「应用未安装」却不知道为什么。
     */
    fun install(context: Context, apk: File): Result<Unit> {
        if (!apk.exists() || apk.length() == 0L) {
            return Result.failure(IllegalStateException("安装包不存在，请重新下载"))
        }
        val pm = context.packageManager

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pm.canRequestPackageInstalls()) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            return Result.failure(
                IllegalStateException("需要先允许「安装未知应用」：已打开系统设置，打开开关后再点一次「下载并安装」"),
            )
        }

        verifySameSigner(context, apk)?.let { problem -> return Result.failure(IllegalStateException(problem)) }

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            Unit
        }.recoverCatching { error ->
            throw IllegalStateException("打不开系统安装器：${error.message}")
        }
    }

    /**
     * 比对签名。返回非空字符串表示有问题；检查过程本身出错时返回 null（不拦安装）。
     *
     * 中文说明里必须写清楚：这通常不是「包坏了」，而是构建用的签名换了。
     */
    private fun verifySameSigner(context: Context, apk: File): String? = runCatching {
        val archive = archiveDigests(context.packageManager, apk.absolutePath)
        val installed = installedDigests(context.packageManager, context.packageName)
        // 读不到签名（系统限制/解析失败）就别拦：让安装器自己给结论，总比误拦强。
        if (archive.isEmpty() || installed.isEmpty()) return@runCatching null
        if (archive.any { it in installed }) return@runCatching null
        "新包的签名和当前安装的版本不一致，系统会拒绝安装。请用同一个签名密钥构建（CI 配 KEYSTORE_BASE64），或先卸载再装"
    }.getOrNull()

    /** 读 APK 文件里的签名指纹。 */
    @Suppress("DEPRECATION")
    private fun archiveDigests(pm: PackageManager, path: String): Set<String> = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(path, PackageManager.GET_SIGNATURES)
        } ?: return@runCatching emptySet()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty().map(::sha256).toSet()
        } else {
            info.signatures.orEmpty().map(::sha256).toSet()
        }
    }.getOrDefault(emptySet())

    /** 读已安装应用的签名指纹。 */
    @Suppress("DEPRECATION")
    private fun installedDigests(pm: PackageManager, packageName: String): Set<String> = runCatching {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners.orEmpty().map(::sha256).toSet()
        } else {
            info.signatures.orEmpty().map(::sha256).toSet()
        }
    }.getOrDefault(emptySet())

    private fun sha256(signature: android.content.pm.Signature): String =
        MessageDigest.getInstance("SHA-256")
            .digest(signature.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
