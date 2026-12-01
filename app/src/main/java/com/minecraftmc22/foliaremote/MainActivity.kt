package com.minecraftmc22.foliaremote

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.minecraftmc22.foliaremote.data.remote.ConnectionState
import com.minecraftmc22.foliaremote.ui.lyrics.LyricsScreen
import com.minecraftmc22.foliaremote.ui.pair.PairScreen
import com.minecraftmc22.foliaremote.ui.player.PlayerScreen
import com.minecraftmc22.foliaremote.ui.settings.AboutScreen
import com.minecraftmc22.foliaremote.ui.settings.SettingsScreen
import com.minecraftmc22.foliaremote.ui.settings.SmtcScreen
import com.minecraftmc22.foliaremote.ui.theme.rememberPageBackdrop
import com.minecraftmc22.foliaremote.vm.RemoteViewModel

class MainActivity : ComponentActivity() {

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 用户拒绝也不影响核心功能 */ }

    /** 深链配对参数用状态存：App 已经在前台时从外部扫码进来，onNewIntent 也要能触发配对。 */
    private val deepLinkState = mutableStateOf<Triple<String, Int, String>?>(null)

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
            MaterialTheme {
                val vm: RemoteViewModel = viewModel()
                val ui by vm.ui.collectAsStateWithLifecycle()
                val app by vm.app.collectAsStateWithLifecycle()
                val notice by vm.notice.collectAsStateWithLifecycle()
                val navController = rememberNavController()
                val backdrop = rememberPageBackdrop()
                val deepLink by deepLinkState
                val isPaired = app.servers.isNotEmpty()

                // 深链进来时自动配对。注意不能直接解构 deepLink：它是 {@code by} 委托出来的
                // 可空值，Kotlin 不会为它做智能转换，`val (a,b,c) = deepLink` 过不了编译。
                LaunchedEffect(deepLink) {
                    val pending = deepLink ?: return@LaunchedEffect
                    val (host, port, code) = pending
                    val result = vm.pair(host, port, code, "Folia 遥控")
                    deepLinkState.value = null
                    if (result.isSuccess) {
                        navController.navigate("player") { popUpTo("pair") { inclusive = true } }
                    } else {
                        Toast.makeText(this@MainActivity, "配对失败：${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                    }
                }

                // 已配对（含 App 重启后从 DataStore 恢复）时自动进播放页。
                // isPaired 是异步读出来的，首帧可能还是 false，所以这里补一次跳转。
                LaunchedEffect(isPaired) {
                    val route = navController.currentDestination?.route
                    if (isPaired && deepLink == null && route != "player") {
                        navController.navigate("player") { popUpTo("pair") { inclusive = true } }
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
                    NavHost(navController = navController, startDestination = "pair") {
                        composable("pair") {
                            PairScreen(
                                vm,
                                onPaired = { navController.navigate("player") { popUpTo("pair") { inclusive = true } } },
                            )
                        }
                        composable("player") {
                            PlayerScreen(
                                vm = vm,
                                backdrop = backdrop,
                                state = ui,
                                onOpenLyrics = { navController.navigate("lyrics") },
                                onOpenSettings = { navController.navigate("settings") },
                            )
                        }
                        composable("lyrics") {
                            LyricsScreen(ui, backdrop, onBack = { navController.popBackStack() })
                        }
                        composable("settings") {
                            SettingsScreen(
                                vm = vm,
                                onBack = { navController.popBackStack() },
                                onAddPair = {
                                    navController.navigate("pair") {
                                        popUpTo("settings") { inclusive = true }
                                        launchSingleTop = true
                                    }
                                },
                                onOpenSmtc = { navController.navigate("smtc") },
                                onOpenAbout = { navController.navigate("about") },
                            )
                        }
                        composable("smtc") {
                            SmtcScreen(vm, onBack = { navController.popBackStack() })
                        }
                        composable("about") {
                            AboutScreen(onBack = { navController.popBackStack() })
                        }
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
                } // Box
            }
        }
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
