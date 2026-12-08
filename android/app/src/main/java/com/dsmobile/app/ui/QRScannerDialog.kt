package com.dsmobile.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.dsmobile.app.network.PairingOffer
import com.dsmobile.app.store.DiagnosticLog
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

@Composable
fun QRScannerDialog(
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraFailed by remember { mutableStateOf(false) }
    var readingPhoto by remember { mutableStateOf(false) }
    var emitted by remember { mutableStateOf(false) }
    var hint by remember { mutableStateOf<String?>(null) }

    fun accept(codes: List<String>): Boolean {
        if (emitted) return true
        val pairing = codes.firstOrNull { runCatching { PairingOffer.parse(it) }.isSuccess } ?: return false
        emitted = true
        onScanned(pairing.trim())
        return true
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) {
            readingPhoto = false
        } else {
            readingPhoto = true
            scope.launch {
                try {
                    val codes = scanPairingImage(context, uri)
                    if (!accept(codes)) hint = "图片中没有可用的 DS Bot 配对码"
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    DiagnosticLog.get(context).record("pairing.image_scan_failed", failure)
                    hint = "无法识别所选图片，请重试"
                } finally {
                    readingPhoto = false
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) permission.launch(Manifest.permission.CAMERA)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            if (hasPermission && !cameraFailed && !readingPhoto && !emitted) {
                PairingCameraPreview(
                    modifier = Modifier.fillMaxSize(),
                    onCodes = { codes ->
                        if (codes.isNotEmpty() && !accept(codes)) hint = "请扫描电脑端 DS Bot 的配对二维码"
                    },
                    onFailure = { cameraFailed = true },
                    torchButton = { on, toggle ->
                        Row(Modifier.align(Alignment.TopStart).padding(16.dp)) {
                            Button(onClick = toggle) { Text(if (on) "关闭补光" else "开启补光") }
                        }
                    },
                )
                Box(Modifier.align(Alignment.Center).size(250.dp)
                    .border(2.dp, Color.White.copy(alpha = 0.8f), RoundedCornerShape(16.dp)))
            }
            IconButton(onClick = onDismiss, modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "关闭", tint = Color.White)
            }
            if (readingPhoto) CircularProgressIndicator(Modifier.align(Alignment.Center))
            Column(
                modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val text = hint ?: when {
                    readingPhoto -> "正在识别图片…"
                    !hasPermission -> "开启相机权限即可扫描二维码"
                    cameraFailed -> "相机无法启动，可以从相册识别"
                    else -> "将配对二维码对准相机，可轻触画面重新对焦"
                }
                Text(text, color = Color.White, textAlign = TextAlign.Center,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(12.dp)).padding(12.dp))
                if (!hasPermission && !readingPhoto) {
                    Button(onClick = { permission.launch(Manifest.permission.CAMERA) }) { Text("允许使用相机") }
                }
                Button(
                    onClick = {
                        hint = null
                        readingPhoto = true
                        try {
                            photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        } catch (failure: Exception) {
                            DiagnosticLog.get(context).record("pairing.photo_picker_failed", failure)
                            readingPhoto = false
                            hint = "无法打开相册，请使用相机扫描"
                        }
                    },
                    enabled = !readingPhoto,
                ) { Text("从相册识别") }
            }
        }
    }
}

private suspend fun scanPairingImage(context: Context, uri: Uri): List<String> = withContext(Dispatchers.IO) {
    val bitmap = if (Build.VERSION.SDK_INT >= 28) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val size = info.size
            val longest = maxOf(size.width, size.height)
            if (longest > 2048) {
                decoder.setTargetSize((size.width * 2048L / longest).toInt().coerceAtLeast(1),
                    (size.height * 2048L / longest).toInt().coerceAtLeast(1))
            }
        }
    } else null
    val image = if (bitmap == null) InputImage.fromFilePath(context, uri) else InputImage.fromBitmap(bitmap, 0)
    val options = BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    BarcodeScanning.getClient(options).use { scanner ->
        Tasks.await(scanner.process(image), 15, TimeUnit.SECONDS).mapNotNull { it.rawValue }
    }
}
