package com.minecraftmc22.foliaremote.session

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 后台连接诊断日志：写在私有 filesDir，设置页可查看 / 复制。
 *
 * 为什么要落盘而不是内存：这个日志最重要的用途恰恰是「进程被系统杀掉之后」——
 * 进程一死内存里的记录全没了。落盘后每次进程启动追加一行，看时间戳就知道
 * 锁屏那几分钟里进程被杀过几次；配合 WS 断开原因、探活结果、保活闹钟触发记录，
 * 能直接区分「进程被冻结 / 闹钟没触发 / 网络真的不通」三种情况。
 */
object ConnectionLog {

    /** 只保留最近 200 行，避免长期挂着把磁盘写满。 */
    private const val MAX_LINES = 200
    private const val FILE_NAME = "connection-log.txt"

    @Volatile
    private var appContext: Context? = null

    private val formatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /** 追加一条记录。任何组件（Application / Service / Receiver / Repository）都能直接调。 */
    @Synchronized
    fun log(tag: String, detail: String = "") {
        val context = appContext ?: return
        try {
            val file = File(context.filesDir, FILE_NAME)
            val line = "${formatter.format(Date())} | $tag | ${detail.replace('\n', ' ')}"
            val old = if (file.exists()) file.readLines() else emptyList()
            val kept = (old + line).takeLast(MAX_LINES)
            file.writeText(kept.joinToString("\n") + "\n")
        } catch (_: Exception) {
            // 诊断日志本身不能把主流程弄崩。
        }
    }

    /** 供设置页读取；返回时间正序的全部记录。 */
    @Synchronized
    fun read(): String {
        val context = appContext ?: return ""
        return try {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) file.readText().trimEnd() else ""
        } catch (_: Exception) {
            ""
        }
    }

    /** 供设置 → 存储统计占用；返回日志文件字节数（不存在算 0）。 */
    @Synchronized
    fun size(): Long {
        val context = appContext ?: return 0
        return try {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) file.length() else 0
        } catch (_: Exception) {
            0
        }
    }

    @Synchronized
    fun clear() {
        val context = appContext ?: return
        try {
            File(context.filesDir, FILE_NAME).delete()
        } catch (_: Exception) {
            // 删不掉就算了。
        }
    }
}
