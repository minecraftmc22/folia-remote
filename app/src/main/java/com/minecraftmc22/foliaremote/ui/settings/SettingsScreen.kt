package com.minecraftmc22.foliaremote.ui.settings

import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.minecraftmc22.foliaremote.BuildConfig
import com.minecraftmc22.foliaremote.data.local.ServerEntry
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.session.ConnectionLog
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import kotlinx.coroutines.launch

/** 设置页统一的深色底 + 标题栏；设置类页面不需要玻璃效果，字读得清更重要。 */
@Composable
fun SettingsScaffold(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF0B1220), Color(0xFF0E1526))),
        ),
    ) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                }
                Column(Modifier.weight(1f)) {
                    Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge)
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            color = Color.White.copy(alpha = 0.55f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                trailing?.invoke()
            }
            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { content() }
        }
    }
}

/** 设置页里那种一栏一栏的卡片。 */
@Composable
fun SettingsCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text,
        color = Color.White.copy(alpha = 0.5f),
        style = MaterialTheme.typography.labelMedium,
        modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
    )
}

/**
 * 设置主页：配对的电脑列表（切换 / 取消配对 / 添加）+ SMTC 设置与关于的入口。
 *
 * 多台电脑是这台手机自己的列表，切哪台就连哪台——电脑之间互不影响，也不需要它们互相同意。
 */
@Composable
fun SettingsScreen(
    vm: RemoteViewModel,
    onBack: () -> Unit,
    onAddPair: () -> Unit,
    onOpenSmtc: () -> Unit,
    onOpenPhoneSmtc: () -> Unit,
    onOpenTogether: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val app by vm.app.collectAsStateWithLifecycle()
    val ui by vm.ui.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var pendingDelete by remember { mutableStateOf<ServerEntry?>(null) }
    var showDiag by remember { mutableStateOf(false) }
    var diagText by remember { mutableStateOf("") }
    var showKeepAliveHelp by remember { mutableStateOf(false) }
    var noteTarget by remember { mutableStateOf<ServerEntry?>(null) }
    var noteText by remember { mutableStateOf("") }

    SettingsScaffold(
        title = "设置",
        subtitle = "配对过的电脑、SMTC 编排与关于",
        onBack = onBack,
        trailing = {
            IconButton(onClick = onAddPair) {
                Icon(Icons.Filled.Add, "添加电脑", tint = Color.White)
            }
        },
    ) {
        SectionLabel("我的电脑（${app.servers.size}）")
        if (app.servers.isEmpty()) {
            SettingsCard {
                Text("还没有配对过电脑", color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "在电脑端 Folia 的「JES」整页打开手机遥控服务，然后回来扫它的二维码。",
                    color = Color.White.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = onAddPair) { Text("去配对") }
            }
        } else {
            app.servers.forEach { server ->
                val active = server.id == app.activeId
                SettingsCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (active) {
                                    Icon(
                                        Icons.Filled.Check,
                                        null,
                                        tint = LocalAccent.current,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.size(6.dp))
                                }
                                Text(
                                    server.displayName,
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                            Text(
                                server.address,
                                color = Color.White.copy(alpha = 0.5f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (active) {
                                Text(
                                    connectionLabel(ui.connection),
                                    color = Color.White.copy(alpha = 0.65f),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                        // 当前这台按连接状态换按钮：连着给「断开」，正在连给个不可点的提示，
                        // 其余（含自己断开过的）都是「连接」。
                        when {
                            active && ui.connection is ConnectionState.Connected -> {
                                TextButton(onClick = { vm.disconnectActive() }) {
                                    Text("断开", color = Color.White.copy(alpha = 0.72f))
                                }
                            }
                            active && ui.connection is ConnectionState.Connecting -> {
                                TextButton(onClick = {}, enabled = false) { Text("连接中…") }
                            }
                            else -> {
                                TextButton(onClick = { vm.useServer(server.id) }) { Text("连接") }
                            }
                        }
                        IconButton(onClick = {
                            noteTarget = server
                            noteText = server.name
                        }) {
                            Icon(
                                Icons.Filled.Edit,
                                "备注",
                                tint = Color.White.copy(alpha = 0.6f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        IconButton(onClick = { pendingDelete = server }) {
                            Icon(
                                Icons.Filled.Delete,
                                "取消配对",
                                tint = Color(0xFFFF8A80).copy(alpha = 0.85f),
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = onAddPair, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("添加另一台电脑")
            }
        }

        SectionLabel("SMTC")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenSmtc),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("电脑端 SMTC", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "改电脑上系统媒体浮窗的三行文字、标签页标题与歌词延迟",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("›", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.titleLarge)
            }
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenPhoneSmtc),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("手机端 SMTC", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "改这台手机通知栏与锁屏上显示的三行，以及要不要封面",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("›", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.titleLarge)
            }
        }

        SectionLabel("一起听")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenTogether),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("一起听", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "通过配对的电脑加入或创建一起听房间：控制播放、点歌、聊天与收藏（需要 JES 1.9.0+）",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("›", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.titleLarge)
            }
        }

        SectionLabel("外观")
        SettingsCard {
            Text("横屏播放页布局", color = Color.White, style = MaterialTheme.typography.bodyLarge)
            Text(
                "选控制栏和歌词各自在左边还是右边，竖屏不受影响。",
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !app.isLandscapeLyricsLeft,
                    onClick = { vm.setLandscapeLyricsLeft(false) },
                    label = { Text("从左到右（左控制栏·右歌词）") },
                )
                FilterChip(
                    selected = app.isLandscapeLyricsLeft,
                    onClick = { vm.setLandscapeLyricsLeft(true) },
                    label = { Text("从右到左（左歌词·右控制栏）") },
                )
            }
        }

        SectionLabel("播放")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable { vm.setKeepScreenOn(!app.keepScreenOn) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("屏幕常亮", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "停在播放页时不让屏幕熄灭（只对播放页生效，离开播放页恢复正常息屏）",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = app.keepScreenOn,
                    onCheckedChange = { vm.setKeepScreenOn(it) },
                )
            }
        }

        // 「忽略电池优化」：遥控靠后台长连接保持实时，Doze 会把连接掐断，
        // 表现就是锁屏一会儿后手机上的歌不更新。这里引导用户把本 App 加进白名单。
        val context = androidx.compose.ui.platform.LocalContext.current
        val powerManager = remember {
            context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        }
        val ignoringBattery = powerManager.isIgnoringBatteryOptimizations(context.packageName)
        SectionLabel("后台")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable(enabled = !ignoringBattery) {
                    val intent = android.content.Intent(
                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    ).setData(android.net.Uri.parse("package:${context.packageName}"))
                    runCatching { context.startActivity(intent) }
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("忽略电池优化", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (ignoringBattery) "已忽略：锁屏 / 后台时遥控连接更稳定" else
                            "系统省电策略会掐断后台连接，锁屏一会儿歌曲就不更新了。点这里申请加入白名单",
                        color = if (ignoringBattery) LocalAccent.current else Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    if (ignoringBattery) "已忽略" else "去设置",
                    color = if (ignoringBattery) LocalAccent.current else Color(0xFF9CC4FF),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // 后台常驻教程：国产 ROM（ColorOS / HyperOS / OriginOS…）除了电池白名单，
        // 还有自启动、关联启动、睡眠待机优化、后台任务锁定几道坎，逐条引导用户关掉。
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable { showKeepAliveHelp = true },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("后台常驻保护教程", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "锁屏后仍被系统杀进程 / 断连接？照这五步把后台权限放开（以一加 ColorOS 17 为例）",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("查看", color = Color(0xFF9CC4FF), style = MaterialTheme.typography.bodyMedium)
            }
        }

        // 连接诊断：后台又掉线时，用户直接把这份记录复制出来，能看清是进程被杀、
        // 保活闹钟没响，还是 HTTP 探活根本不通，不用再猜。
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable {
                    diagText = ConnectionLog.read()
                    showDiag = true
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("连接诊断", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "后台掉线时打开这里并复制记录：能看到进程是否被杀、保活闹钟有没有响、探活是否成功",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("查看", color = Color(0xFF9CC4FF), style = MaterialTheme.typography.bodyMedium)
            }
        }

        SectionLabel("存储")
        SettingsCard {
            val storage by vm.storage.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { vm.refreshStorageUsage() }
            StorageRow("封面图片缓存", storage?.imageCache)
            StorageRow("更新安装包", storage?.updates)
            StorageRow("连接诊断日志", storage?.diagnosticsLog)
            OutlinedButton(
                onClick = {
                    vm.clearStorageCaches { freed, skipped ->
                        val text = if (skipped) {
                            "已清理 ${formatBytes(freed)}（正在下载更新，安装包保留）"
                        } else {
                            "已清理 ${formatBytes(freed)}"
                        }
                        Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("清理存储") }
        }

        SectionLabel("歌词")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable { vm.setShowTranslation(!app.showTranslation) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("显示翻译", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "歌词行下面再加一行译文（电脑端那首歌有译文时才显示，译文随歌词一起下发）",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = app.showTranslation,
                    onCheckedChange = { vm.setShowTranslation(it) },
                )
            }
        }

        SectionLabel("更新")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable { vm.setAutoCheckUpdate(!app.autoCheckUpdate) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("自动检测更新", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "每次打开 App 时去 GitHub 查一次，有新版本就问你要不要装",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Switch(
                    checked = app.autoCheckUpdate,
                    onCheckedChange = { vm.setAutoCheckUpdate(it) },
                )
            }

            val checking = update.checking
            val available = update.info
            Row(
                // 正在检查时点不动：避免连点发出一串请求。
                Modifier.fillMaxWidth().clickable(enabled = !checking) { vm.checkForUpdate(manual = true) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (checking) "正在检查…" else "检查更新",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        when {
                            available != null -> "发现新版本 ${available.version}，点这里查看更新日志"
                            update.message != null -> update.message!!
                            else -> "当前版本 ${BuildConfig.VERSION_NAME}"
                        },
                        color = if (available != null) LocalAccent.current else Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    if (available != null) "查看" else "检查",
                    color = Color(0xFF9CC4FF),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        SectionLabel("其他")
        SettingsCard {
            Row(
                Modifier.fillMaxWidth().clickable(onClick = onOpenAbout),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("关于", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "版本、作者与项目地址",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("›", color = Color.White.copy(alpha = 0.5f), style = MaterialTheme.typography.titleLarge)
            }
        }
        Spacer(Modifier.height(24.dp))
    }

    // 备注：只改本机的显示名，电脑端设备表里的名字不受影响。
    noteTarget?.let { server ->
        AlertDialog(
            onDismissRequest = { noteTarget = null },
            title = { Text("备注") },
            text = {
                Column {
                    Text(
                        "只改这台手机上的显示名（${server.address}）；电脑端设备列表里仍是它自己的名字。",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = noteText,
                        onValueChange = { noteText = it.take(40) },
                        singleLine = true,
                        label = { Text("比如「客厅平板」") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = noteTarget
                    if (target != null) vm.renameServer(target.id, noteText)
                    noteTarget = null
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { noteTarget = null }) { Text("取消") }
            },
        )
    }

    pendingDelete?.let { server ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("取消配对") },
            text = {
                Text(
                    "确定要和「${server.displayName}」解除配对吗？\n" +
                        "这台电脑的设备列表里也会删掉本机；要再连需要重新扫码。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch { vm.removeServer(server.id) }
                }) { Text("取消配对") }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("留着") } },
        )
    }

    if (showDiag) {
        val diagContext = androidx.compose.ui.platform.LocalContext.current
        AlertDialog(
            onDismissRequest = { showDiag = false },
            title = { Text("连接诊断") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        diagText.ifBlank { "暂无记录" },
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val clipboard = diagContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Folia 连接诊断", diagText))
                    Toast.makeText(diagContext, "已复制", Toast.LENGTH_SHORT).show()
                }) { Text("复制") }
            },
            dismissButton = {
                TextButton(onClick = {
                    ConnectionLog.clear()
                    diagText = ""
                }) { Text("清空") }
            },
        )
    }

    if (showKeepAliveHelp) {
        val helpContext = androidx.compose.ui.platform.LocalContext.current
        AlertDialog(
            onDismissRequest = { showKeepAliveHelp = false },
            title = { Text("后台常驻保护") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        "本教程以「一加 ColorOS 17」为例，其他手机系统可借鉴——" +
                            "去「设置 → 电池 / 应用管理 / 自启动」里找同类开关即可。",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(10.dp))
                    KEEP_ALIVE_STEPS.forEachIndexed { index, step ->
                        Row(Modifier.padding(vertical = 6.dp)) {
                            Text(
                                "${index + 1}.",
                                color = LocalAccent.current,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(end = 8.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    step.first,
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    step.second,
                                    color = Color.White.copy(alpha = 0.68f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "做完这五步，锁屏、划掉后台卡片后连接仍能保持。" +
                            "其中「自启动 / 关联启动」和「睡眠待机优化」最容易漏。",
                        color = Color.White.copy(alpha = 0.6f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showKeepAliveHelp = false }) { Text("知道了") }
            },
            dismissButton = {
                TextButton(onClick = {
                    val text = buildString {
                        appendLine("Folia 遥控 · 后台常驻保护（以一加 ColorOS 17 为例）")
                        KEEP_ALIVE_STEPS.forEachIndexed { i, step ->
                            appendLine()
                            appendLine("第${i + 1}步 ${step.first}")
                            appendLine(step.second)
                        }
                    }
                    val clipboard = helpContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Folia 后台常驻保护", text))
                    Toast.makeText(helpContext, "已复制", Toast.LENGTH_SHORT).show()
                }) { Text("复制步骤") }
            },
        )
    }
}

/** 后台常驻教程的五个步骤：标题 + 具体路径。以 ColorOS 17 的菜单名为准。 */
private val KEEP_ALIVE_STEPS = listOf(
    "忽略电池优化" to "点上一行「忽略电池优化」，在系统弹窗里选「允许」，把 Folia 遥控加入白名单。",
    "允许后台行为" to "设置 → 应用 → 应用管理 → Folia 遥控 → 耗电管理 → 选「完全允许后台行为」。",
    "启动管理" to "设置 → 应用 → 自启动 → Folia 远控 → 启用；返回 → 关联启动 → Folia 远控 → 启用。",
    "睡眠待机优化" to "设置 → 电池 → 省电设置 → 睡眠待机优化 → 关闭（开着时长时间不亮屏会冻结后台）。",
    "后台任务加锁" to "打开多任务（最近任务）→ 应用卡片顶部中间菜单键 → 锁定，防止一键清理把后台划掉。",
)

/** 存储页的一行占用：名称 + 当前大小（还没统计出来时先显示「…」）。 */
@Composable
private fun StorageRow(label: String, bytes: Long?) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        Text(
            bytes?.let { formatBytes(it) } ?: "…",
            color = Color.White.copy(alpha = 0.6f),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** 字节数转人话：0 显示「0 B」，之后 KB / MB / GB，一位小数（GB 两位）。 */
private fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "0 B"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "%.2f GB".format(bytes / 1073741824.0)
}

private fun connectionLabel(connection: ConnectionState): String = when (connection) {
    is ConnectionState.Connected -> "已连接"
    is ConnectionState.Connecting -> "正在连接…"
    is ConnectionState.Error -> "连接失败：${connection.message}"
    ConnectionState.Disconnected -> "未连接"
}
