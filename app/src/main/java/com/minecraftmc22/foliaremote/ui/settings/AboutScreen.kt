package com.minecraftmc22.foliaremote.ui.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.minecraftmc22.foliaremote.BuildConfig

private const val AUTHOR_GITHUB = "https://github.com/minecraftmc22"
private const val APP_REPO = "https://github.com/minecraftmc22/folia-remote"
private const val MOD_REPO = "https://github.com/minecraftmc22/Just-Enough-Setting"

/** 关于页：版本、作者 GitHub、两个仓库地址。整行可点，用系统浏览器打开。 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val open: (String) -> Unit = { url ->
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
    }

    SettingsScaffold(title = "关于", subtitle = "Folia 遥控", onBack = onBack) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("Folia 遥控", color = Color.White, style = MaterialTheme.typography.headlineSmall)
            Text(
                "版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Folia 播放器的局域网遥控客户端：扫码配对后控制播放、看封面与歌词。",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        SectionLabel("作者")
        SettingsCard {
            LinkRow(
                title = "minecraftmc22",
                subtitle = AUTHOR_GITHUB,
                onClick = { open(AUTHOR_GITHUB) },
            )
        }

        SectionLabel("项目")
        SettingsCard {
            LinkRow(
                title = "手机端（本 App）",
                subtitle = APP_REPO,
                onClick = { open(APP_REPO) },
            )
        }
        SettingsCard {
            LinkRow(
                title = "电脑端模组 Just Enough Setting",
                subtitle = MOD_REPO,
                onClick = { open(MOD_REPO) },
            )
        }

        SectionLabel("协议")
        SettingsCard {
            Text(
                "手机与电脑在同一局域网内直连，数据不出网。配对用一次性 6 位码换 token，" +
                    "电脑端随时可以在「手机遥控」整页里撤销某台设备。",
                color = Color.White.copy(alpha = 0.7f),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        SettingsCard {
            Text(
                "本 App 与该模组均为 AGPL-3.0。",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun LinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, color = Color(0xFF9CC4FF), style = MaterialTheme.typography.bodySmall)
        }
        Text("↗", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.titleMedium)
    }
}
