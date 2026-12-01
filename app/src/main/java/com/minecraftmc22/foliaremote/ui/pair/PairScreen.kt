package com.minecraftmc22.foliaremote.ui.pair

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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch

/** 配对页：扫码 / 手动输入两个 tab。 */
@Composable
fun PairScreen(vm: RemoteViewModel, onPaired: () -> Unit) {
    var tab by remember { mutableIntStateOf(0) }
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("连接电脑", style = MaterialTheme.typography.headlineMedium)
        Text(
            "在电脑端 Folia 的「SMTC 设置 · 手机遥控」整页打开服务，然后用这里扫码或手动输入配对。",
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.fillMaxWidth()) {
            Button(
                onClick = { tab = 0 },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (tab == 0) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (tab == 0) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) { Text("扫码") }
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { tab = 1 },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (tab == 1) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (tab == 1) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) { Text("手动输入") }
        }
        if (tab == 0) ScanTab(vm, onPaired) else ManualTab(vm, onPaired)
    }
}

/** 解析 fmp://host:port/code；也接受直接扫到 host:port/code 或带其他 scheme 的文本。 */
private fun parsePairUri(raw: String): Triple<String, Int, String>? = try {
    var text = raw.trim()
    when {
        text.startsWith("fmp://", ignoreCase = true) -> text = text.substring(6)
        text.contains("://") -> text = text.substringAfter("://")
    }
    val slash = text.indexOf('/')
    if (slash <= 0) return null
    val hostPort = text.substring(0, slash)
    val tail = text.substring(slash + 1)
    val colon = hostPort.lastIndexOf(':')
    if (colon <= 0) return null
    val host = hostPort.substring(0, colon).trim()
    val port = hostPort.substring(colon + 1).trim().toIntOrNull() ?: return null
    val code = tail.takeWhile { it.isDigit() }.take(6)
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
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("需要相机权限才能扫码，或切换到「手动输入」。")
            Spacer(Modifier.height(12.dp))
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

    Box(Modifier.fillMaxWidth().height(300.dp)) {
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

        if (busy) {
            Box(
                Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color(0x88000000)),
                contentAlignment = Alignment.Center,
            ) {
                Text("配对中…", color = androidx.compose.ui.graphics.Color.White)
            }
        }
    }
    Text("把电脑端显示的二维码放进取景框", style = MaterialTheme.typography.bodySmall)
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
            ) { Text(if (busy) "连接中…" else "配对并连接") }
        }
    }
}
