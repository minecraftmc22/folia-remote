package com.minecraftmc22.foliaremote

import android.app.Application
import android.content.Context
import android.os.PowerManager
import com.minecraftmc22.foliaremote.session.ConnectionLog
import com.minecraftmc22.foliaremote.session.KeepAliveScheduler
import com.minecraftmc22.foliaremote.session.PlaybackEngine

/**
 * 进程级初始化入口。
 *
 * 之前 `PlaybackEngine.ensure()` 只写在 RemoteViewModel 的 init 里，于是有个致命洞：
 * 手机锁屏后系统（尤其国产 ROM）把进程杀掉，`START_STICKY` 只会把前台服务重启，
 * 而单例是全新的空壳——repository 没建、token 没从 DataStore 读回来，连接永远回不来，
 * 只有用户重新打开 App、ViewModel 被创建时才恢复。现在把初始化提到 Application：
 * 不管是闹钟、开机广播还是服务重启拉起进程，连接都能自己接回来。
 */
class FoliaRemoteApp : Application() {

    override fun onCreate() {
        super.onCreate()
        ConnectionLog.init(this)
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoring = power?.isIgnoringBatteryOptimizations(packageName) == true
        ConnectionLog.log("进程启动", "v${BuildConfig.VERSION_NAME} 电池白名单=$ignoring")

        PlaybackEngine.ensure(this)
        // 从本地设置读回上次用的电脑并连上（幂等：Activity 的 ViewModel 也会调，不会重复建连）。
        PlaybackEngine.restoreFromStorage()
        KeepAliveScheduler.schedule(this)
    }
}
