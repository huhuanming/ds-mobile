package com.dsmobile.app.ui

import android.annotation.SuppressLint
import android.util.Size
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dsmobile.app.store.DiagnosticLog
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.ZoomSuggestionOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalGetImage::class)
@SuppressLint("ClickableViewAccessibility")
@Composable
internal fun PairingCameraPreview(
    modifier: Modifier = Modifier,
    onCodes: (List<String>) -> Unit,
    onFailure: () -> Unit,
    torchButton: @Composable (isOn: Boolean, toggle: () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val diagnostics = remember(context) { DiagnosticLog.get(context) }
    val codes by rememberUpdatedState(onCodes)
    val failure by rememberUpdatedState(onFailure)
    val view = remember(context) {
        PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
    }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var torchOn by remember { mutableStateOf(false) }

    AndroidView(factory = { view }, modifier = modifier)
    DisposableEffect(view, lifecycle) {
        val main = ContextCompat.getMainExecutor(context)
        val executor = Executors.newSingleThreadExecutor()
        val stopped = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var analysis: ImageAnalysis? = null
        var preview: Preview? = null

        val scanner = BarcodeScanning.getClient(BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .setZoomSuggestionOptions(ZoomSuggestionOptions.Builder { suggestedZoom ->
                val active = camera
                val zoom = active?.cameraInfo?.zoomState?.value
                if (stopped.get() || active == null || zoom == null) return@Builder false
                active.cameraControl.setZoomRatio(suggestedZoom.coerceIn(zoom.minZoomRatio, minOf(zoom.maxZoomRatio, 3f)))
                true
            }.setMaxSupportedZoomRatio(3f).build())
            .build())
        val torchObserver = Observer<Int> { torchOn = it == TorchState.ON }

        fun reportFailure(error: Exception) {
            if (stopped.get() || !failed.compareAndSet(false, true)) return
            diagnostics.record("pairing.camera_failed", error)
            failure()
        }

        future.addListener({
            if (stopped.get()) return@addListener
            try {
                val cameraProvider = future.get()
                provider = cameraProvider
                val rotation = view.display?.rotation ?: Surface.ROTATION_0
                val cameraPreview = Preview.Builder().setTargetRotation(rotation).build().also {
                    preview = it
                    it.surfaceProvider = view.surfaceProvider
                }
                val frames = ImageAnalysis.Builder()
                    .setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setResolutionSelector(ResolutionSelector.Builder()
                        .setResolutionStrategy(ResolutionStrategy(Size(1280, 960),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                        .build())
                    .build()
                analysis = frames
                frames.setAnalyzer(executor) { frame ->
                    val image = frame.image
                    if (image == null || stopped.get() || failed.get()) {
                        frame.close()
                        return@setAnalyzer
                    }
                    try {
                        scanner.process(InputImage.fromMediaImage(image, frame.imageInfo.rotationDegrees))
                            .addOnCompleteListener(main) { task ->
                                try {
                                    if (!stopped.get()) {
                                        if (task.isSuccessful) {
                                            codes(task.result.orEmpty().mapNotNull { it.rawValue })
                                        } else {
                                            task.exception?.let(::reportFailure)
                                        }
                                    }
                                } finally {
                                    frame.close()
                                }
                            }
                    } catch (error: RuntimeException) {
                        frame.close()
                        main.execute { reportFailure(error) }
                    }
                }
                val bound = cameraProvider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, cameraPreview, frames)
                camera = bound
                bound.cameraInfo.torchState.observe(lifecycle, torchObserver)
                view.setOnTouchListener { _, event ->
                    if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performClick()
                        val point = view.meteringPointFactory.createPoint(event.x, event.y)
                        val focus = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                            .setAutoCancelDuration(3, TimeUnit.SECONDS)
                            .build()
                        if (bound.cameraInfo.isFocusMeteringSupported(focus)) {
                            bound.cameraControl.startFocusAndMetering(focus)
                        }
                    }
                    true
                }
            } catch (error: Exception) {
                reportFailure(error)
            }
        }, main)

        onDispose {
            stopped.set(true)
            view.setOnTouchListener(null)
            camera?.cameraInfo?.torchState?.removeObserver(torchObserver)
            camera = null
            analysis?.clearAnalyzer()
            val useCases = listOfNotNull(preview, analysis)
            if (useCases.isNotEmpty()) provider?.unbind(*useCases.toTypedArray())
            scanner.close()
            executor.shutdown()
        }
    }

    camera?.takeIf { it.cameraInfo.hasFlashUnit() }?.let { active ->
        torchButton(torchOn) { active.cameraControl.enableTorch(!torchOn) }
    }
}
