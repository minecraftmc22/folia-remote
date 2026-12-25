package com.minecraftmc22.foliaremote.data.local

import android.content.Context
import coil.imageLoader
import com.minecraftmc22.foliaremote.data.update.UpdateChecker
import com.minecraftmc22.foliaremote.session.ConnectionLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 三类可清理的本机占用（字节）：封面图片缓存 / 更新安装包 / 连接诊断日志。 */
data class StorageUsage(
    val imageCache: Long = 0,
    val updates: Long = 0,
    val diagnosticsLog: Long = 0,
) {
    val total: Long get() = imageCache + updates + diagnosticsLog
}

/**
 * 设置 → 存储的「清理存储」：统计与清掉缓存类占用。
 *
 * 只碰缓存类文件；配对与设置在 DataStore 里（filesDir/datastore），这里一律不动。
 */
object AppStorage {

    /** 递归统计一个文件或目录占用的字节数；不存在或读不了算 0。 */
    private fun sizeOf(file: File?): Long {
        if (file == null || !file.exists()) return 0
        return try {
            if (file.isDirectory) {
                file.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            } else {
                file.length()
            }
        } catch (_: Exception) {
            0
        }
    }

    /** 统计三类占用；Coil 还没建过磁盘缓存或目录读不了时对应项是 0。 */
    suspend fun usage(context: Context): StorageUsage = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        // 目录问 Coil 要（不猜 API 细节）；Coil 的 diskCache.directory 是 okio Path，转成 File 统一处理。
        // 万一拿不到就退回它的默认路径 cacheDir/image_cache。
        val imageDir = runCatching { appContext.imageLoader.diskCache?.directory }
            .getOrNull()?.let { File(it.toString()) } ?: File(appContext.cacheDir, "image_cache")
        StorageUsage(
            imageCache = sizeOf(imageDir),
            updates = sizeOf(File(appContext.cacheDir, UpdateChecker.DOWNLOAD_DIR)),
            diagnosticsLog = ConnectionLog.size(),
        )
    }

    /**
     * 清掉全部缓存类占用，返回清理前的用量（调用方用来报「释放了多少」）。
     *
     * `skipUpdates` 给「正在下载更新包」时用：跳过 updates 目录，避免删掉正在写的 .part；
     * 封面缓存走 Coil 自己的 API 清，目录下次要用时它会重建。
     */
    suspend fun clearAllCaches(context: Context, skipUpdates: Boolean = false): StorageUsage =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val before = usage(appContext)
            runCatching {
                appContext.imageLoader.diskCache?.clear()
                appContext.imageLoader.memoryCache?.clear()
            }
            if (!skipUpdates) {
                runCatching {
                    File(appContext.cacheDir, UpdateChecker.DOWNLOAD_DIR)
                        .listFiles()
                        ?.forEach { it.deleteRecursively() }
                }
            }
            ConnectionLog.clear()
            before
        }
}
