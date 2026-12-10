package com.minecraftmc22.foliaremote.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media.app.NotificationCompat.MediaStyle
import com.minecraftmc22.foliaremote.MainActivity
import com.minecraftmc22.foliaremote.R

/**
 * 前台服务 + MediaSessionCompat：把电脑端的播放状态映射成系统媒体会话，
 * 让下拉通知栏 / 锁屏 / 蓝牙耳机按键都能控制播放（命令经 commandHandler 转给 ViewModel）。
 *
 * 这是遥控不是本地播放器：没有真正的音频流，playing 时 playbackSpeed=1 让系统进度条自己走，
 * position 由电脑端状态回推时校正。
 */
class RemoteMediaSessionService : Service() {

    override fun onCreate() {
        super.onCreate()
        ConnectionLog.init(this)
        ConnectionLog.log("服务启动", "")
        // 进程被系统杀掉后 START_STICKY 可能只拉起服务：这时候也要把单例和配对读回来，
        // 否则通知还在、连接却永远回不来，只有打开 App 才恢复。
        PlaybackEngine.ensure(applicationContext)
        PlaybackEngine.restoreFromStorage()
        KeepAliveScheduler.schedule(applicationContext)
        createChannel()
        // 部分唤醒锁：遥控在后台（锁屏、灭屏）也要持续收电脑端的状态帧来刷新通知/锁屏卡片。
        // 没有它，Doze / 厂商省电会冻结网络收帧，通知就永远停在后台前那一刻的状态。
        // 这是前台服务+媒体样式的常规用法，功耗按低频心跳计可忽略；拿到电池优化白名单时系统层面同样豁免。
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$TAG:wake")
            .apply {
                setReferenceCounted(false)
                acquire(WAKE_LOCK_TIMEOUT_MS)
            }
        // Wi-Fi 锁：锁屏后系统会放 Wi-Fi 进省电模式，长连接常在 1-2 分钟后被掐断。
        // 与上面的 CPU 唤醒锁配套：一个保 CPU 不睡，一个保 Wi-Fi 不降速。
        @Suppress("DEPRECATION")
        val wifiMode = if (Build.VERSION.SDK_INT >= 34) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = getSystemService(WifiManager::class.java)
            ?.createWifiLock(wifiMode, "$TAG:wifi")
            ?.apply {
                setReferenceCounted(false)
                acquire()
            }
        // 亮屏 / 解锁 / 网络变化时立刻做一次自愈检查：用户不用打开 App，连接就能自己回来。
        // 动态注册（不受 Android 8+ 隐式广播限制），随服务生命周期注销。
        wakeReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                ConnectionLog.log("系统唤醒", intent.action.orEmpty())
                PlaybackEngine.onWake()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction("android.net.conn.CONNECTIVITY_CHANGE")
        }
        ContextCompat.registerReceiver(this, wakeReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        if (session == null) {
            session = MediaSessionCompat(this, TAG).apply {
                setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS)
                setCallback(object : MediaSessionCompat.Callback() {
                    override fun onPlay() = dispatch("play")
                    override fun onPause() = dispatch("pause")
                    override fun onStop() = dispatch("pause")
                    override fun onSkipToNext() = dispatch("next")
                    override fun onSkipToPrevious() = dispatch("previous")
                    override fun onSeekTo(pos: Long) = dispatch("seek", pos / 1000.0)
                    // 系统媒体面板 / 车机 / 部分厂商流体云会展示这里声明的自定义动作。
                    override fun onCustomAction(action: String?, extras: Bundle?) {
                        if (action == ACTION_LIKE) dispatch("like")
                    }
                })
                setSessionActivity(sessionActivity())
                isActive = true
            }
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.w("RemoteMediaService", "startForeground failed (notification permission?)", e)
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID, getString(R.string.channel_remote_name), NotificationManager.IMPORTANCE_LOW,
            ).apply { description = getString(R.string.channel_remote_desc) }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun sessionActivity(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(this, 0, intent, immutableFlag())
    }

    private fun immutableFlag(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    } else PendingIntent.FLAG_UPDATE_CURRENT

    private fun buildNotification(): Notification {
        val style = MediaStyle()
            .setMediaSession(session?.sessionToken)
            .setShowActionsInCompactView(0, 1, 2) // prev / toggle / next
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_remote)
            .setContentTitle(metaTitle ?: getString(R.string.notification_title))
            // 还没有任何元数据时才显示「连接中」；有歌但第二行按编排是空的，就老实显示空。
            .setContentText(
                if (metaTitle == null) getString(R.string.notification_connecting) else (metaSubtitle ?: ""),
            )
            .setLargeIcon(metaCover)
            .setContentIntent(sessionActivity())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setStyle(style)
            .addAction(R.drawable.ic_skip_previous, "上一首", actionIntent("previous"))
            .addAction(if (metaPlaying) R.drawable.ic_pause else R.drawable.ic_play, "播放/暂停", actionIntent("toggle"))
            .addAction(R.drawable.ic_skip_next, "下一首", actionIntent("next"))
        // 第 4 个按钮：喜欢 / 取消喜欢。紧凑视图仍只放 0/1/2 三个，展开后可见。
        likeAction(this)?.let { builder.addAction(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        }
        return builder.build()
    }

    private fun actionIntent(type: String): PendingIntent {
        val intent = Intent(this, MediaActionReceiver::class.java).apply {
            action = ACTION_MEDIA
            putExtra(EXTRA_COMMAND, type)
        }
        return PendingIntent.getBroadcast(this, type.hashCode(), intent, immutableFlag())
    }

    override fun onDestroy() {
        ConnectionLog.log("服务销毁", "")
        try {
            wakeReceiver?.let { unregisterReceiver(it) }
        } catch (_: Exception) { /* 没注册过或已注销 */ }
        wakeReceiver = null
        try {
            wifiLock?.release()
        } catch (_: Exception) { /* 已经释放过 */ }
        wifiLock = null
        try {
            wakeLock?.release()
        } catch (_: Exception) { /* 已经释放过 */ }
        wakeLock = null
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeReceiver: BroadcastReceiver? = null

    companion object {
        private const val TAG = "FoliaRemoteMedia"
        const val CHANNEL_ID = "folia_remote_control"
        const val NOTIFICATION_ID = 1001
        const val ACTION_MEDIA = "com.minecraftmc22.foliaremote.MEDIA"
        const val EXTRA_COMMAND = "command"
        /** MediaSession 自定义动作：通知 / 锁屏 / 车机上的「喜欢」按钮。 */
        const val ACTION_LIKE = "com.minecraftmc22.foliaremote.ACTION_LIKE"

        /** 唤醒锁上限 12 小时：超时自动释放兜底，防意外泄漏；正常一次遥控用不到这么久。 */
        private const val WAKE_LOCK_TIMEOUT_MS = 12 * 60 * 60 * 1000L

        @Volatile private var session: MediaSessionCompat? = null
        @Volatile private var metaTitle: String? = null
        @Volatile private var metaSubtitle: String? = null
        @Volatile private var metaCover: Bitmap? = null
        @Volatile private var metaPlaying: Boolean = false
        /** 喜欢状态与能力：旧模组不下发 liked，能力未知时通知上不显示这个按钮。 */
        @Volatile private var metaLiked: Boolean = false
        @Volatile private var metaLikeSupported: Boolean = false

        /** ViewModel 注入的命令回调（进程内桥）：type -> (seconds)。 */
        @Volatile var commandHandler: ((type: String, value: Double?) -> Unit)? = null

        private fun dispatch(type: String, value: Double? = null) {
            commandHandler?.invoke(type, value)
        }

        fun start(context: Context) {
            val intent = Intent(context, RemoteMediaSessionService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startForegroundService(intent)
                else context.startService(intent)
            } catch (e: Exception) {
                // Android 12+ 从后台启动前台服务可能被拒（进程被闹钟拉起时）。
                // 连接照常建立，通知等用户下次开 App 再补；绝不能让这个异常打断进程自恢复。
                ConnectionLog.log("服务启动受限", "${e.javaClass.simpleName}: ${e.message}")
            }
        }

        /**
         * 取消配对后要把常驻通知与前置服务一起收掉——否则通知栏会留一条点不出结果的卡片，
         * 系统媒体面板也还挂着上一台电脑的歌曲信息。
         */
        fun stop(context: Context) {
            metaTitle = null
            metaSubtitle = null
            metaCover = null
            metaPlaying = false
            metaLiked = false
            metaLikeSupported = false
            try {
                session?.isActive = false
                session?.release()
            } catch (_: Exception) { /* 已经释放过 */ }
            session = null
            try {
                context.stopService(Intent(context, RemoteMediaSessionService::class.java))
            } catch (_: Exception) { /* 服务没起过 */ }
        }

        /** 更新媒体元数据与播放状态；同时刷新常驻通知。 */
        fun update(
            context: Context,
            title: String,
            artist: String,
            album: String,
            cover: Bitmap?,
            playing: Boolean,
            positionSec: Double,
            durationSec: Double,
            liked: Boolean = false,
            likeSupported: Boolean = false,
        ) {
            metaTitle = title.ifBlank { null }
            metaSubtitle = listOf(artist, album).filter { it.isNotBlank() }.joinToString(" — ").ifBlank { null }
            metaCover = cover
            val changedPlayState = metaPlaying != playing
            metaPlaying = playing
            val changedLike = metaLiked != liked || metaLikeSupported != likeSupported
            metaLiked = liked
            metaLikeSupported = likeSupported

            val mediaSession = session
            if (mediaSession != null) {
                val metadata = MediaMetadataCompat.Builder()
                    .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                    .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                    .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, (durationSec * 1000).toLong())
                    .apply { if (cover != null) putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, cover) }
                    .build()
                mediaSession.setMetadata(metadata)

                val stateBuilder = PlaybackStateCompat.Builder()
                    .setActions(
                        PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                            PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                            PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or PlaybackStateCompat.ACTION_SEEK_TO
                    )
                    .setState(
                        if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                        (positionSec * 1000).toLong(),
                        if (playing) 1f else 0f,
                    )
                if (metaLikeSupported) {
                    stateBuilder.addCustomAction(
                        PlaybackStateCompat.CustomAction.Builder(
                            ACTION_LIKE,
                            context.getString(if (metaLiked) R.string.notification_unlike else R.string.notification_like),
                            if (metaLiked) R.drawable.ic_favorite else R.drawable.ic_favorite_border,
                        ).build()
                    )
                }
                mediaSession.setPlaybackState(stateBuilder.build())
            }

            // 通知里的播放/暂停图标、喜欢图标变化时才重建，避免每次 tick 都刷新通知。
            if (changedPlayState || changedLike) {
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.notify(NOTIFICATION_ID, buildNotificationStatic(context))
            }
        }

        /** 供 BroadcastReceiver 触发命令。 */
        fun handleBroadcast(type: String) = dispatch(type)

        private fun buildNotificationStatic(context: Context): Notification {
            // 复用 service 的私有构建逻辑：通过反射不优雅，这里直接重建一个等价通知。
            val style = MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0, 1, 2)
            val pi = PendingIntent.getActivity(
                context, 0,
                Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                } else PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_remote)
                .setContentTitle(metaTitle ?: context.getString(R.string.notification_title))
                .setContentText(
                    if (metaTitle == null) {
                        context.getString(R.string.notification_connecting)
                    } else {
                        metaSubtitle ?: ""
                    },
                )
                .setLargeIcon(metaCover)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setStyle(style)
                .addAction(R.drawable.ic_skip_previous, "上一首", broadcastPI(context, "previous"))
                .addAction(if (metaPlaying) R.drawable.ic_pause else R.drawable.ic_play, "播放/暂停", broadcastPI(context, "toggle"))
                .addAction(R.drawable.ic_skip_next, "下一首", broadcastPI(context, "next"))
            likeAction(context)?.let { builder.addAction(it) }
            return builder.build()
        }

        /** 喜欢按钮：只有电脑端声明支持（模组 1.7.0+）时才加，旧模组保持三个按钮。 */
        private fun likeAction(context: Context): NotificationCompat.Action? =
            if (!metaLikeSupported) null else NotificationCompat.Action.Builder(
                if (metaLiked) R.drawable.ic_favorite else R.drawable.ic_favorite_border,
                context.getString(if (metaLiked) R.string.notification_unlike else R.string.notification_like),
                broadcastPI(context, "like"),
            ).build()

        private fun broadcastPI(context: Context, type: String): PendingIntent {
            val intent = Intent(context, MediaActionReceiver::class.java).apply {
                action = ACTION_MEDIA
                putExtra(EXTRA_COMMAND, type)
            }
            return PendingIntent.getBroadcast(
                context, type.hashCode(), intent,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                } else PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }
}
