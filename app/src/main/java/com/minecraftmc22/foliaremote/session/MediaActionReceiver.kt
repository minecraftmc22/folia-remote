package com.minecraftmc22.foliaremote.session

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 接收通知栏上的播放控制按钮点击，转给 MediaSessionService 的命令桥。 */
class MediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == RemoteMediaSessionService.ACTION_MEDIA) {
            val command = intent.getStringExtra(RemoteMediaSessionService.EXTRA_COMMAND) ?: return
            RemoteMediaSessionService.handleBroadcast(command)
        }
    }
}
