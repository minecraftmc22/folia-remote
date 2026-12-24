package com.minecraftmc22.foliaremote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.ui.lyrics.LyricsScreen
import com.minecraftmc22.foliaremote.ui.pair.PairScreen
import com.minecraftmc22.foliaremote.ui.queue.QueueScreen
import com.minecraftmc22.foliaremote.ui.player.PlayerScreen
import com.minecraftmc22.foliaremote.ui.settings.AboutScreen
import com.minecraftmc22.foliaremote.ui.settings.PhoneSmtcScreen
import com.minecraftmc22.foliaremote.ui.settings.SettingsScreen
import com.minecraftmc22.foliaremote.ui.settings.SmtcScreen
import com.minecraftmc22.foliaremote.ui.together.TogetherScreen
import com.minecraftmc22.foliaremote.ui.theme.FoliaRemoteTheme
import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import com.minecraftmc22.foliaremote.ui.update.UpdateDialog
import com.minecraftmc22.foliaremote.ui.theme.rememberPageBackdrop
import com.minecraftmc22.foliaremote.vm.RemoteViewModel

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 用户拒绝也不影响核心功能 */ }

    /** 深链配对参数用状态存：App 已经在前台时从外部扫码进来，onNewIntent 也要能触发配对。 */
    private val deepLinkState = mutableStateOf<Triple<String, Int, String>?>(null)

    /** setContent 里拿到的 ViewModel：onResume 时让连接状态对齐电脑端现状（见 onAppForeground）。 */
    private var viewModel: RemoteViewModel? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 通知权限（Android 13+）：用于媒体控制通知。
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        // 解析 fmp:// 扫码深链。
        deepLinkState.value = intent?.data?.let(::parseDeepLink)

        setContent {
            FoliaRemoteTheme {
                val vm: RemoteViewModel = viewModel()
                viewModel = vm
                val ui by vm.ui.collectAsStateWithLifecycle()
                val app by vm.app.collectAsStateWithLifecycle()
                val notice by vm.notice.collectAsStateWithLifecycle()
                val update by vm.update.collectAsStateWithLifecycle()
                val navController = rememberNavController()
                val backdrop = rememberPageBackdrop()
                val deepLink by deepLinkState
                val isPaired = app.servers.isNotEmpty()

                // 横屏默认全屏：隐藏状态栏与导航栏，只留手势。Folia 的遥控页在横屏时可用高度本来就紧，
                // 再来一条导航栏会把控制条挤到屏幕外。系统栏仍可从边缘划出（BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE）。
                val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                DisposableEffect(landscape) {
                    val window = this@MainActivity.window
                    val bars = WindowCompat.getInsetsController(window, window.decorView)
                    if (landscape) {
                        bars.systemBarsBehavior =
                            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        bars.hide(WindowInsetsCompat.Type.systemBars())
                    } else {
                        bars.show(WindowInsetsCompat.Type.systemBars())
                    }
                    onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
                }

                // 配对成功后回到播放页：栈里已经有 player 就退回去（顺手清掉中间的设置页），
                // 没有就正常导航并去掉配对页。
                val goPlayer: () -> Unit = {
                    if (!navController.popBackStack("player", inclusive = false)) {
                        navController.navigate("player") { popUpTo("pair") { inclusive = true } }
                    }
                }

                // 深链进来时自动配对。注意不能直接解构 deepLink：它是 {@code by} 委托出来的
                // 可空值，Kotlin 不会为它做智能转换，`val (a,b,c) = deepLink` 过不了编译。
                LaunchedEffect(deepLink) {
                    val pending = deepLink ?: return@LaunchedEffect
                    val (host, port, code) = pending
                    val result = vm.pair(host, port, code, "Folia 遥控")
                    deepLinkState.value = null
                    if (result.isSuccess) {
                        goPlayer()
                    } else {
                        Toast.makeText(this@MainActivity, "配对失败：${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    }
                }

                // 已配对（含 App 重启后从 DataStore 恢复）时自动进播放页。
                // isPaired 是异步读出来的，首帧可能还是 false，所以这里补一次跳转。
                LaunchedEffect(isPaired) {
                    val route = navController.currentDestination?.route
                    if (isPaired && deepLink == null && route != "player") {
                        goPlayer()
                    }
                }

                // 被电脑端撤销配对、或配对失效：冒个 Toast 再说，界面已经自己回到配对页了。
                LaunchedEffect(notice) {
                    val message = notice?.text ?: return@LaunchedEffect
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                    vm.clearNotice()
                }

                // 深色底：玻璃效果在深底上更明显，白色文字也才可读。
                Box(Modifier.fillMaxSize().background(Color(0xFF0B1220))) {
                    CompositionLocalProvider(LocalAccent provides Color(ui.accentColor)) {
                    NavHost(navController = navController, startDestination = "pair") {
                        composable("pair") {
                            PairScreen(
                                vm = vm,
                                // 只有从设置页点「添加另一台电脑」进来时才有上一层可回；
                                // 首启（栈底就是配对页）时不给返回箭头，免得点了没反应。
                                onBack = if (navController.previousBackStackEntry != null) {
                                    { navController.popBackStack() }
                                } else {
                                    null
                                },
                                onPaired = { goPlayer() },
                            )
                        }
                        composable("player") {
                            PlayerScreen(
                                vm = vm,
                                backdrop = backdrop,
                                state = ui,
                                showTranslation = app.showTranslation,
                                onOpenLyrics = { navController.navigate("lyrics") },
                                onOpenQueue = { navController.navigate("queue") },
                                onOpenSettings = { navController.navigate("settings") },
                            )
                        }
                        composable("lyrics") {
                            LyricsScreen(
                                state = ui,
                                backdrop = backdrop,
                                showTranslation = app.showTranslation,
                                onBack = { navController.popBackStack() },
                                onSeek = { vm.seekTo(it) },
                            )
                        }
                        composable("queue") {
                            QueueScreen(vm = vm, onBack = { navController.popBackStack() })
                        }
                        composable("settings") {
                            SettingsScreen(
                                vm = vm,
                                onBack = { navController.popBackStack() },
                                // 不再 popUpTo(settings)：配对页要能「返回」回设置页。
                                onAddPair = { navController.navigate("pair") },
                                onOpenSmtc = { navController.navigate("smtc") },
                                onOpenPhoneSmtc = { navController.navigate("phoneSmtc") },
                                onOpenTogether = { navController.navigate("together") },
                                onOpenAbout = { navController.navigate("about") },
                            )
                        }
                        composable("together") {
                            TogetherScreen(vm = vm, onBack = { navController.popBackStack() })
                        }
                        composable("smtc") {
                            SmtcScreen(vm, onBack = { navController.popBackStack() })
                        }
                        composable("phoneSmtc") {
                            PhoneSmtcScreen(vm, onBack = { navController.popBackStack() })
                        }
                        composable("about") {
                            AboutScreen(onBack = { navController.popBackStack() })
                        }
                    }

                    // 应用内更新：自动检查与设置页手动检查共用这一个对话框，盖在任何页面之上。
                    if (update.showDialog) {
                        UpdateDialog(
                            state = update,
                            onInstall = { vm.downloadAndInstallUpdate() },
                            onIgnore = { vm.dismissUpdateDialog(ignore = true) },
                            onLater = { vm.dismissUpdateDialog(ignore = false) },
                        )
                    }

                    // 连接错误提示（轻量，只在状态变化时）。
                    when (val conn = ui.connection) {
                        is ConnectionState.Error -> {
                            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.TopCenter) {
                                Column(Modifier.background(Color(0x99B3261E)).padding(10.dp)) {
                                    Text("连接失败：${conn.message}", color = Color.White)
                                }
                            }
                        }
                        else -> Unit
                    }
                    } // CompositionLocalProvider
                } // Box
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回前台把歌曲/进度对齐到电脑端现状：后台期间错过的换歌在这里补上（修「回前台还是旧歌」）。
        viewModel?.onAppForeground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // App 已经在前台时又扫了一张码：更新状态，让上面的 LaunchedEffect 重新配对。
        deepLinkState.value = intent.data?.let(::parseDeepLink)
    }

    private fun parseDeepLink(uri: Uri): Triple<String, Int, String>? = try {
        val host = uri.host ?: return null
        val port = uri.port.takeIf { it > 0 } ?: return null
        val code = uri.pathSegments.firstOrNull()?.removePrefix("/") ?: return null
        Triple(host, port, code)
    } catch (_: Exception) {
        null
    }
}
