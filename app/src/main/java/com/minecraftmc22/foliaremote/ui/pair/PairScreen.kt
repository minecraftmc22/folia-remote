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
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.minecraftmc22.foliaremote.vm.RemoteViewModel
import java.util.concurrent.Executors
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

/** 解析 fmp://host:port/code 深链。 */
private fun parsePairUri(uri: String): Triple<String, Int, String>? = try {
    val withoutScheme = uri.removePrefix("fmp://")
    val hostPortCode = withoutScheme.split("/")
    if (hostPortCode.size < 2) return null
    val hostPort = hostPortCode[0].split(":")
    if (hostPort.size < 2) return null
    Triple(hostPort[0], hostPort[1].toInt(), hostPortCode[1])
} catch (_: Exception) {
    null
}

@Composable
private fun ScanTab(vm: RemoteViewModel, onPaired: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasCamera by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
    }
    DisposableEffect(Unit) {
        hasCamera = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) launcher.launch(Manifest.permission.CAMERA)
        onDispose {}
    }

    if (!hasCamera) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("需要相机权限才能扫码，或切换到「手动输入」。")
            Spacer(Modifier.height(12.dp))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("授予相机权限") }
        }
        return
    }

    var scanned by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().height(280.dp)) {
        AndroidView({ ctx ->
            PreviewView(ctx).also { previewView ->
                val executor = Executors.newSingleThreadExecutor()
                val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                cameraProviderFuture.addListener({
                    try {
                        val provider = cameraProviderFuture.get()
                        val preview = Preview.Builder().build().also {
                            it.setSurfaceProvider(previewView.surfaceProvider)
                        }
                        val analyzer = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        val scanner = BarcodeScanning.getClient()
                        analyzer.setAnalyzer(executor) { imageProxy ->
                            @Suppress("UnsafeOptInUsageError")
                            val mediaImage = imageProxy.image
                            if (mediaImage != null) {
                                val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                                scanner.process(input)
                                    .addOnSuccessListener { barcodes ->
                                        for (barcode in barcodes) {
                                            val value = barcode.rawValue ?: continue
                                            val parsed = parsePairUri(value)
                                            if (parsed != null && !scanned) {
                                                scanned = true
                                                val (host, port, code) = parsed
                                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                                    scope.launch {
                                                        val result = vm.pair(host, port, code, "Folia 遥控")
                                                        if (result.isSuccess) onPaired()
                                                        else Toast.makeText(context, "配对失败：${result.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                                                    }
                                                }
                                                break
                                            }
                                        }
                                    }
                                    .addOnCompleteListener { imageProxy.close() }
                            } else {
                                imageProxy.close()
                            }
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            ctx as androidx.lifecycle.LifecycleOwner,
                            CameraSelector.DEFAULT_BACK_CAMERA,
                            preview, analyzer,
                        )
                    } catch (e: Exception) {
                        Log.w("PairScreen", "camera bind failed", e)
                        Toast.makeText(ctx, "相机启动失败，请改用手动输入", Toast.LENGTH_SHORT).show()
                    }
                }, ContextCompat.getMainExecutor(ctx))
            }
        }, modifier = Modifier.fillMaxSize())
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
