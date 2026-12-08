package com.minecraftmc22.foliaremote.session

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock

/**
 * 后台保活闹钟：唯一不依赖「进程还活着、协程还在跑」的时钟。
 *
 * Doze / 厂商省电会把进程的 CPU 和网络一起冻住，ticker 的 `delay(200)`、指数退避重连
 * 协程、甚至动态注册的广播都会跟着停摆——这就是「锁屏 1-2 分钟后掉线，打开 App 才恢复」。
 * `setAndAllowWhileIdle` 由系统托管，白名单 App 在 Doze 期间也能被唤醒；每次响铃重新排下一次，
 * 于是形成一条不依赖 App 自身调度的心跳。
 */
object KeepAliveScheduler {

    const val ACTION_KEEPALIVE = "com.minecraftmc22.foliaremote.KEEPALIVE"

    /** 一分钟一次：短到掉线后不会让面板离线太久，长到不至于明显耗电。 */
    private const val INTERVAL_MS = 60_000L
    private const val REQUEST_CODE = 7

    fun schedule(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = SystemClock.elapsedRealtime() + INTERVAL_MS
        val pi = pendingIntent(context)
        try {
            // 能用精确闹钟就用精确的：宽松闹钟在厂商 ROM 上会被合并延后（实测 60 秒拖成 118 秒），
            // 精确闹钟能把这个自愈窗口压回一分钟左右。Android 12 起精确闹钟要 SCHEDULE_EXACT_ALARM
            // 授权，没给就退回宽松闹钟——保活可以慢一点，但不能因为没权限就干脆不排。
            if (canScheduleExact(manager)) {
                manager.setExactAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi,
                )
            } else {
                manager.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi,
                )
            }
        } catch (e: Exception) {
            ConnectionLog.log("保活闹钟", "调度失败：${e.message}")
        }
    }

    /** Android 12 起精确闹钟需要授权；更低版本默认允许。 */
    private fun canScheduleExact(manager: AlarmManager): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) manager.canScheduleExactAlarms() else true

    fun cancel(context: Context) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        try {
            manager.cancel(pendingIntent(context))
        } catch (_: Exception) {
            // 已经没有了。
        }
    }

    private fun pendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, KeepAliveReceiver::class.java).setAction(ACTION_KEEPALIVE)
        return PendingIntent.getBroadcast(
            context, REQUEST_CODE, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}

class KeepAliveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        ConnectionLog.init(app)
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> {
                ConnectionLog.log("系统广播", intent.action.orEmpty())
                // 开机 / 升级后闹钟会被清掉，这里重新排上；配对恢复由 Application 自己读 DataStore。
                KeepAliveScheduler.schedule(app)
            }
            KeepAliveScheduler.ACTION_KEEPALIVE -> {
                // 先排下一次，哪怕后面引擎没初始化也不会断掉这条链。
                KeepAliveScheduler.schedule(app)
                PlaybackEngine.ensure(app)
                // onReceive 只有很短的生命周期，用 goAsync 把窗口撑到探活请求回来。
                val pending = goAsync()
                PlaybackEngine.onKeepAlive { pending.finish() }
            }
            else -> Unit
        }
    }
}
