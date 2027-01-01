// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.enpguard.app.qr.QrDecoder
import org.enpguard.app.ui.components.M3PrimaryButton
import org.enpguard.app.ui.components.M3TonalButton
import org.enpguard.app.ui.i18n.AppStrings
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-screen Material 3 QR scanner dialog built on CameraX + ZXing.
 * Supports live camera scanning and decoding from system Photo Picker.
 */
@Composable
fun QrScannerDialog(
    strings: AppStrings,
    onDismiss: () -> Unit,
    onDecoded: (String) -> Unit,
    onError: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val decodedOnce = remember { AtomicBoolean(false) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraPermissionRequested by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var decodingImage by remember { mutableStateOf(false) }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            decodingImage = true
            val result = withContext(Dispatchers.IO) {
                runCatching { QrDecoder.decodeImageUri(context, uri) }.getOrNull()
            }
            decodingImage = false
            if (!result.isNullOrBlank()) {
                if (decodedOnce.compareAndSet(false, true)) {
                    onDecoded(result)
                }
            } else {
                onError(strings.qrNotFound)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !cameraPermissionRequested) {
            cameraPermissionRequested = true
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceContainerLow)
                    .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = strings.qrTitle,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = strings.qrClose,
                        tint = colors.onSurface,
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .background(Color(0xFF111318)),
                contentAlignment = Alignment.Center,
            ) {
                if (hasCameraPermission) {
                    CameraXQrPreview(
                        onCameraBound = { cam ->
                            boundCamera = cam
                            torchEnabled = false
                        },
                        onQrFound = { raw ->
                            if (decodedOnce.compareAndSet(false, true)) {
                                onDecoded(raw)
                            }
                        },
                        onCameraError = { msg -> onError(msg) },
                    )
                    QrReticleOverlay(
                        hint = strings.qrCameraHint,
                        frameColor = colors.primary,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = strings.qrNoPermission,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                        M3PrimaryButton(
                            text = strings.qrGrantCamera,
                            onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
                            icon = Icons.Rounded.PhotoCamera,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceContainerLow)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                M3TonalButton(
                    text = if (decodingImage) "…" else strings.qrFromImage,
                    onClick = {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    enabled = !decodingImage,
                    icon = Icons.Rounded.Image,
                    modifier = Modifier.weight(1f),
                )

                val canTorch = hasCameraPermission && (boundCamera?.cameraInfo?.hasFlashUnit() == true)
                if (canTorch) {
                    M3TonalButton(
                        text = strings.qrTorch,
                        onClick = {
                            val next = !torchEnabled
                            torchEnabled = next
                            boundCamera?.cameraControl?.enableTorch(next)
                        },
                        icon = if (torchEnabled) Icons.Rounded.FlashOn else Icons.Rounded.FlashOff,
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraXQrPreview(
    onCameraBound: (Camera) -> Unit,
    onQrFound: (String) -> Unit,
    onCameraError: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(lifecycleOwner, previewView) {
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val providerFuture = ProcessCameraProvider.getInstance(context)
        var boundProvider: ProcessCameraProvider? = null

        providerFuture.addListener(
            {
                runCatching {
                    val provider = providerFuture.get()
                    boundProvider = provider

                    val preview = Preview.Builder().build().also {
                        it.surfaceProvider = previewView.surfaceProvider
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { ia ->
                            ia.setAnalyzer(analyzerExecutor) { imageProxy ->
                                try {
                                    val text = QrDecoder.decodeImageProxy(imageProxy)
                                    if (!text.isNullOrBlank()) {
                                        mainExecutor.execute { onQrFound(text) }
                                    }
                                } finally {
                                    imageProxy.close()
                                }
                            }
                        }

                    provider.unbindAll()
                    val camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                    onCameraBound(camera)
                }.onFailure { err ->
                    onCameraError("Camera init failed: ${err.message}")
                }
            },
            mainExecutor,
        )

        onDispose {
            runCatching { boundProvider?.unbindAll() }
            analyzerExecutor.shutdown()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun QrReticleOverlay(
    hint: String,
    frameColor: Color,
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen),
        ) {
            val boxSize = minOf(size.width, size.height) * 0.66f
            val left = (size.width - boxSize) / 2f
            val top = (size.height - boxSize) / 2f
            val corner = CornerRadius(24.dp.toPx(), 24.dp.toPx())

            drawRect(color = Color(0x99111318))

            drawRoundRect(
                color = Color.Transparent,
                topLeft = Offset(left, top),
                size = Size(boxSize, boxSize),
                cornerRadius = corner,
                blendMode = BlendMode.Clear,
            )

            drawRoundRect(
                color = frameColor.copy(alpha = 0.85f),
                topLeft = Offset(left, top),
                size = Size(boxSize, boxSize),
                cornerRadius = corner,
                style = Stroke(width = 2.dp.toPx()),
            )
        }

        Text(
            text = hint,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFFE2E2E9).copy(alpha = 0.9f),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 28.dp, vertical = 28.dp),
        )
    }
}
