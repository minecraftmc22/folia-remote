package com.minecraftmc22.foliaremote.ui.pair

import com.minecraftmc22.foliaremote.ui.theme.LocalAccent
import android.Manifest
import android.content.pm.PackageManager
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.minecraftmc22.foliaremote.data.discovery.DiscoveredComputer
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

/**
 * 配对页：扫码 / 手动输入。
 *
 * 排版按设置页的走法：深色渐变底、左对齐、一栏一栏的卡片，控件不再用 M3 默认的亮色（那会在深底上
 * 变成深灰字 + 紫色按钮）。从设置页「添加另一台电脑」进来时左上角有返回箭头——首启时栈底就是这一页，
 * 没有上一层可回，就不画那个箭头。
 */
@Composable
fun PairScreen(vm: RemoteViewModel, onBack: (() -> Unit)?, onPaired: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF0B1220), Color(0xFF0E1526))),
        ),
    ) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Color.White)
                    }
                }
            }

            Text(
                "连接电脑",
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                "在电脑端 Folia 的「JES」整页打开手机遥控服务，再用这里扫码或手动输入配对。",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
            )

            Spacer(Modifier.height(6.dp))
            Tabs(listOf("扫码", "局域网", "手动输入"), tab) { tab = it }
            Spacer(Modifier.height(2.dp))

            when (tab) {
                0 -> ScanTab(vm, onPaired)
                1 -> LanTab(vm, onPaired)
                else -> ManualTab(vm, onPaired)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** 分段切换：一块浅底 + 选中项更亮，比一排 Material 按钮干净。 */
@Composable
private fun Tabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val active = selected == index
            Box(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) Color.White.copy(alpha = 0.14f) else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    color = if (active) Color.White else Color.White.copy(alpha = 0.55f),
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/**
 * 解析配对二维码，三种形态都认：
 *   - `http://<ip>:<port>/pair#<6 位码>`：模组 1.8.2 起的二维码，系统相机 / 微信扫也能打开落地页；
 *   - `fmp://<ip>:<port>/<6 位码>`：旧版二维码，也是 App 的深链；
 *   - 直接扫到 `<ip>:<port>/<6 位码>` 这样的纯文本。
 */
private fun parsePairUri(raw: String): Triple<String, Int, String>? = try {
    var text = raw.trim()
    if (text.contains("://")) text = text.substringAfter("://")
    val slash = text.indexOf('/')
    if (slash <= 0) return null
    val hostPort = text.substring(0, slash)
    val tail = text.substring(slash + 1)
    val colon = hostPort.lastIndexOf(':')
    if (colon <= 0) return null
    val host = hostPort.substring(0, colon).trim()
    val port = hostPort.substring(colon + 1).trim().toIntOrNull() ?: return null
    // 码可能在路径第一段（fmp / 纯文本），也可能在落地页的 #片段或 ?c= 里。
    val fromHash = tail.substringAfter('#', "").filter { it.isDigit() }.take(6)
    val fromQuery = tail.substringAfter("c=", "").takeWhile { it.isDigit() }.take(6)
    val code = when {
        fromHash.length == 6 -> fromHash
        fromQuery.length == 6 -> fromQuery
        else -> tail.takeWhile { it.isDigit() }.take(6)
    }
    if (host.isEmpty() || port !in 1..65535 || code.length != 6) return null
    Triple(host, port, code)
} catch (_: Exception) {
    null
}

@Composable
private fun ScanTab(vm: RemoteViewModel, onPaired: () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
    }
    LaunchedEffect(Unit) {
        if (!hasCamera) launcher.launch(Manifest.permission.CAMERA)
    }

    if (!hasCamera) {
        Card {
            Text("需要相机权限才能扫码", color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Text(
                "只用来识别电脑端显示的二维码，不拍照、不保存。不想给权限就切到「手动输入」。",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(6.dp))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("授予相机权限") }
        }
        return
    }

    var busy by remember { mutableStateOf(false) }
    // 成像线程与 ML Kit 的生命周期跟随这个页面：离开时必须解绑相机、关掉扫描器，否则相机会一直被占用。
    val handled = remember { AtomicBoolean(false) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val scanner = remember {
        BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
        )
    }
    val providerFuture = remember { ProcessCameraProvider.getInstance(context) }

    DisposableEffect(Unit) {
        onDispose {
            handled.set(true)
            try { providerFuture.get().unbindAll() } catch (_: Exception) { /* 尚未就绪 */ }
            try { scanner.close() } catch (_: Exception) { /* noop */ }
            executor.shutdown()
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // 取景框：正方形、圆角、有细边。加它之前是一块没有边界的黑方块，看起来像页面坏了。
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(22.dp))
                .background(Color.Black.copy(alpha = 0.45f)),
        ) {
            AndroidView({ ctx ->
                PreviewView(ctx).also { previewView ->
                    previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
                    providerFuture.addListener({
                        try {
                            val provider = providerFuture.get()
                            if (!provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                                Toast.makeText(ctx, "没有可用的后置摄像头，请改用手动输入", Toast.LENGTH_LONG).show()
                                return@addListener
                            }
                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }
                            val analysis = ImageAnalysis.Builder()
                                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                .build()
                            analysis.setAnalyzer(executor) { imageProxy ->
                                @Suppress("UnsafeOptInUsageError")
                                val mediaImage = imageProxy.image
                                if (mediaImage == null) {
                                    imageProxy.close()
                                    return@setAnalyzer
                                }
                                val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                                scanner.process(input)
                                    .addOnSuccessListener { barcodes ->
                                        if (busy || handled.get()) return@addOnSuccessListener
                                        val parsed = barcodes.firstNotNullOfOrNull { barcode ->
                                            barcode.rawValue?.let { parsePairUri(it) }
                                        }
                                        if (parsed == null) return@addOnSuccessListener
                                        // 同一帧里可能识别出多个码：只让第一个真正发起配对。
                                        if (!handled.compareAndSet(false, true)) return@addOnSuccessListener
                                        val (host, port, code) = parsed
                                        scope.launch {
                                            busy = true
                                            val result = vm.pair(host, port, code, "Folia 遥控")
                                            busy = false
                                            if (result.isSuccess) {
                                                onPaired()
                                            } else {
                                                // 配对失败（码过期/不同局域网）时允许继续扫，不用退出页面。
                                                handled.set(false)
                                                Toast.makeText(
                                                    context,
                                                    "配对失败：${result.exceptionOrNull()?.message}",
                                                    Toast.LENGTH_LONG,
                                                ).show()
                                            }
                                        }
                                    }
                                    .addOnCompleteListener { imageProxy.close() }
                            }
                            provider.unbindAll()
                            provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview, analysis,
                            )
                        } catch (e: Exception) {
                            Log.w("PairScreen", "camera bind failed", e)
                            Toast.makeText(ctx, "相机启动失败，请改用手动输入", Toast.LENGTH_LONG).show()
                        }
                    }, ContextCompat.getMainExecutor(ctx))
                }
            }, modifier = Modifier.fillMaxSize())

            // 提示压在取景框底部，不额外占版面。
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC0B1220))),
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                Text(
                    "把电脑端显示的二维码放进取景框",
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (busy) {
                Box(Modifier.fillMaxSize().background(Color(0x99000000)), contentAlignment = Alignment.Center) {
                    Text("配对中…", color = Color.White, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        Text(
            "二维码 90 秒过期；扫不上就点电脑端「换一张」。",
            color = Color.White.copy(alpha = 0.45f),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun LanTab(vm: RemoteViewModel, onPaired: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(true) }
    var scanned by remember { mutableStateOf(false) }
    var hosts by remember { mutableStateOf<List<DiscoveredComputer>>(emptyList()) }
    var selected by remember { mutableStateOf<DiscoveredComputer?>(null) }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    // 搜索一轮。选中项要跟着刷新：电脑可能关了服务或者换了端口，
    // 对着一个已经不存在的地址输配对码只会得到「连接失败」。
    suspend fun search() {
        scanning = true
        val found = vm.discoverLan()
        hosts = found
        selected = selected?.let { current -> found.firstOrNull { it.host == current.host } }
        scanning = false
        scanned = true
    }

    LaunchedEffect(Unit) { search() }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            Text("同一局域网自动查找", color = Color.White, style = MaterialTheme.typography.bodyMedium)
            Text(
                "电脑端「JES」整页里打开手机遥控，手机与电脑连同一个 Wi-Fi 就会出现在下面。",
                color = Color.White.copy(alpha = 0.55f),
                style = MaterialTheme.typography.bodySmall,
            )

            when {
                scanning && !scanned -> Text(
                    "正在搜索…",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                )
                hosts.isEmpty() -> Text(
                    "没搜到。先确认电脑端的开关是开的；搜不到也可以切到「手动输入」，或者在电脑上换个端口再试。" +
                        "（搜索走 UDP 广播，被防火墙拦住时手输更靠得住。）",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                )
                else -> hosts.forEach { host ->
                    val active = selected?.host == host.host
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color.White.copy(alpha = if (active) 0.14f else 0.05f))
                            .clickable {
                                selected = host
                                code = ""
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                host.name,
                                color = Color.White,
                                fontWeight = FontWeight.Medium,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                buildString {
                                    append("${host.host}:${host.port}")
                                    if (host.version.isNotBlank()) append(" · v${host.version}")
                                },
                                color = Color.White.copy(alpha = 0.5f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Text(
                            if (active) "已选择" else "选择",
                            color = if (active) LocalAccent.current else Color.White.copy(alpha = 0.55f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }

            Button(
                onClick = { scope.launch { search() } },
                enabled = !scanning,
                modifier = Modifier.fillMaxWidth().height(44.dp),
            ) { Text(if (scanning) "搜索中…" else "重新搜索") }
        }

        val target = selected
        if (target != null) {
            Card {
                Text(
                    "配对 ${target.name}",
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "${target.host}:${target.port} · 输入电脑上显示的 6 位配对码",
                    color = Color.White.copy(alpha = 0.55f),
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { text -> code = text.filter { it.isDigit() }.take(6) },
                    label = { Text("配对码") },
                    placeholder = { Text("6 位数字") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        if (code.length != 6) {
                            Toast.makeText(context, "配对码是 6 位数字", Toast.LENGTH_SHORT).show()
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            val result = vm.pair(target.host, target.port, code, "Folia 遥控")
                            busy = false
                            if (result.isSuccess) {
                                onPaired()
                            } else {
                                Toast.makeText(
                                    context,
                                    "配对失败：${result.exceptionOrNull()?.message}",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text(if (busy) "连接中…" else "配对并连接") }
            }
        }
    }
}

@Composable
private fun ManualTab(vm: RemoteViewModel, onPaired: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var host by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card {
            OutlinedTextField(
                value = host, onValueChange = { host = it },
                label = { Text("IP 地址") }, placeholder = { Text("192.168.1.10") },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = port, onValueChange = { port = it },
                label = { Text("端口") }, placeholder = { Text("49468") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = code, onValueChange = { code = it },
                label = { Text("配对码") }, placeholder = { Text("6 位数字") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "这三个值都在电脑端「JES」整页里：地址和端口在上面，配对码是那六个数字。",
                color = Color.White.copy(alpha = 0.45f),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Button(
            onClick = {
                val p = port.toIntOrNull()
                if (host.isBlank() || p == null || code.length != 6) {
                    Toast.makeText(context, "请填完整的 IP、端口与 6 位配对码", Toast.LENGTH_SHORT).show()
                    return@Button
                }
                busy = true
                scope.launch {
                    val result = vm.pair(host.trim(), p, code.trim(), "Folia 遥控")
                    busy = false
                    if (result.isSuccess) onPaired()
                    else Toast.makeText(context, "配对失败：${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                }
            },
            enabled = !busy,
            modifier = Modifier.fillMaxWidth().height(48.dp),
        ) { Text(if (busy) "连接中…" else "配对并连接") }
    }
}

/** 设置页那种一栏一栏的卡片（配对页与设置页同色系，切换过去不会觉得换了 App）。 */
@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(Color.White.copy(alpha = 0.05f), RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}
