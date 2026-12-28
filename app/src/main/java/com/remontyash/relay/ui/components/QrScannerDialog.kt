package com.remontyash.relay.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalClipboard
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
import com.remontyash.relay.core.QrCodeDecoder
import com.remontyash.relay.core.QrPayloadResult
import com.remontyash.relay.ui.haptics.HapticKind
import com.remontyash.relay.ui.haptics.LocalAstatHaptics
import com.remontyash.relay.ui.theme.GolosFamily
import com.remontyash.relay.ui.theme.LocalRelayColors
import com.remontyash.relay.ui.theme.UnboundedFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Full-screen Liquid Glass QR code scanner modal:
 * - CameraX PreviewView + offline ZXing decoding on the Y luminance plane (zero Play Services).
 * - Smooth animated corner reticle + soft glowing scan line.
 * - Gallery image import via Android Photo Picker (no storage permission needed).
 * - Clipboard paste fallback, torch toggle, and clean permission recovery.
 */
@Composable
fun QrScannerDialog(
    onPayloadScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val colors = LocalRelayColors.current
    val haptics = LocalAstatHaptics.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraRequestedOnce by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var hasFlash by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }
    var statusError by remember { mutableStateOf<String?>(null) }
    val scanConsumed = remember { AtomicBoolean(false) }
    var lastRejectedAtMs by remember { mutableStateOf(0L) }

    val handleDecodedText: (String) -> Unit = { raw ->
        when (val res = QrCodeDecoder.classifyPayload(raw)) {
            is QrPayloadResult.Valid -> {
                if (scanConsumed.compareAndSet(false, true)) {
                    haptics.connectSuccess()
                    onPayloadScanned(res.payload)
                }
            }
            is QrPayloadResult.Invalid -> {
                val now = System.currentTimeMillis()
                if (now - lastRejectedAtMs > 1800L) {
                    lastRejectedAtMs = now
                    statusError = res.reason
                    haptics.tick()
                }
            }
        }
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        cameraRequestedOnce = true
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            statusError = null
            scope.launch {
                val decoded = withContext(Dispatchers.IO) {
                    runCatching { QrCodeDecoder.decodeUri(context, uri) }.getOrNull()
                }
                if (decoded != null) {
                    handleDecodedText(decoded)
                } else {
                    statusError = "QR-код на выбранном изображении не найден"
                    haptics.tick()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission && !cameraRequestedOnce) {
            cameraRequestedOnce = true
            permLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val disposed = remember { AtomicBoolean(false) }
    var boundProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var boundUseCases by remember { mutableStateOf<List<androidx.camera.core.UseCase>>(emptyList()) }
    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            runCatching { boundCamera?.cameraControl?.enableTorch(false) }
            runCatching {
                if (boundUseCases.isNotEmpty()) {
                    boundProvider?.unbind(*boundUseCases.toTypedArray())
                }
            }
            boundUseCases = emptyList()
            boundCamera = null
            analysisExecutor.shutdownNow()
        }
    }

    val scanAnim = rememberInfiniteTransition(label = "qr_scan")
    val scanProgress by scanAnim.animateFloat(
        initialValue = 0.08f,
        targetValue = 0.92f,
        animationSpec = infiniteRepeatable(
            animation = tween(2200, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "qr_line",
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        PredictiveBackDialogContainer(onDismiss = onDismiss) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFF05070C)),
            ) {
                if (hasCameraPermission) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            val previewView = PreviewView(ctx).apply {
                                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                                scaleType = PreviewView.ScaleType.FILL_CENTER
                            }
                            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                            cameraProviderFuture.addListener({
                                if (disposed.get()) return@addListener
                                runCatching {
                                    val provider = cameraProviderFuture.get()
                                    if (disposed.get()) return@addListener
                                    val preview = Preview.Builder().build().also {
                                        it.surfaceProvider = previewView.surfaceProvider
                                    }
                                    val analysis = ImageAnalysis.Builder()
                                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                                        .build()
                                        .also { imgAnalysis ->
                                            imgAnalysis.setAnalyzer(analysisExecutor) { proxy ->
                                                try {
                                                    if (!disposed.get() && !scanConsumed.get()) {
                                                        val text = QrCodeDecoder.decodeImageProxy(proxy)
                                                        if (text != null && !disposed.get()) {
                                                            previewView.post {
                                                                if (!disposed.get()) handleDecodedText(text)
                                                            }
                                                        }
                                                    }
                                                } finally {
                                                    proxy.close()
                                                }
                                            }
                                        }
                                    if (boundUseCases.isNotEmpty()) {
                                        runCatching { provider.unbind(*boundUseCases.toTypedArray()) }
                                    }
                                    val cam = provider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        analysis,
                                    )
                                    boundProvider = provider
                                    boundUseCases = listOf(preview, analysis)
                                    boundCamera = cam
                                    hasFlash = cam.cameraInfo.hasFlashUnit()
                                }.onFailure {
                                    if (!disposed.get()) {
                                        statusError = "Не удалось открыть камеру на устройстве"
                                    }
                                }
                            }, ContextCompat.getMainExecutor(ctx))
                            previewView
                        },
                    )

                    // Sculpted viewfinder scrim + crisp corner brackets + soft glowing scan line
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val side = min(size.width, size.height) * 0.68f
                        val cappedSide = side.coerceIn(220.dp.toPx(), 360.dp.toPx())
                        val left = (size.width - cappedSide) * 0.5f
                        val top = (size.height - cappedSide) * 0.44f
                        val rect = Rect(left, top, left + cappedSide, top + cappedSide)
                        val radius = 28.dp.toPx()

                        val holePath = Path().apply {
                            addRoundRect(RoundRect(rect, CornerRadius(radius, radius)))
                        }
                        clipPath(holePath, clipOp = ClipOp.Difference) {
                            drawRect(Color.Black.copy(alpha = 0.58f))
                        }

                        // Subtle glass frame border
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.24f),
                            topLeft = rect.topLeft,
                            size = Size(rect.width, rect.height),
                            cornerRadius = CornerRadius(radius, radius),
                            style = Stroke(width = 1.dp.toPx()),
                        )

                        // Luminous corner brackets
                        val cornerLen = 30.dp.toPx()
                        val stroke = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round)
                        val accent = colors.accent
                        val r = radius
                        val x1 = rect.left
                        val y1 = rect.top
                        val x2 = rect.right
                        val y2 = rect.bottom

                        // Top-left
                        drawPath(Path().apply {
                            moveTo(x1, y1 + cornerLen)
                            lineTo(x1, y1 + r)
                            quadraticTo(x1, y1, x1 + r, y1)
                            lineTo(x1 + cornerLen, y1)
                        }, accent, style = stroke)
                        // Top-right
                        drawPath(Path().apply {
                            moveTo(x2 - cornerLen, y1)
                            lineTo(x2 - r, y1)
                            quadraticTo(x2, y1, x2, y1 + r)
                            lineTo(x2, y1 + cornerLen)
                        }, accent, style = stroke)
                        // Bottom-left
                        drawPath(Path().apply {
                            moveTo(x1, y2 - cornerLen)
                            lineTo(x1, y2 - r)
                            quadraticTo(x1, y2, x1 + r, y2)
                            lineTo(x1 + cornerLen, y2)
                        }, accent, style = stroke)
                        // Bottom-right
                        drawPath(Path().apply {
                            moveTo(x2 - cornerLen, y2)
                            lineTo(x2 - r, y2)
                            quadraticTo(x2, y2, x2, y2 - r)
                            lineTo(x2, y2 - cornerLen)
                        }, accent, style = stroke)

                        // Soft glowing scan line inside viewfinder
                        val lineY = rect.top + rect.height * scanProgress
                        val pad = 18.dp.toPx()
                        drawLine(
                            brush = Brush.horizontalGradient(
                                colors = listOf(Color.Transparent, accent.copy(alpha = 0.85f), Color.White, accent.copy(alpha = 0.85f), Color.Transparent),
                                startX = x1 + pad,
                                endX = x2 - pad,
                            ),
                            start = Offset(x1 + pad, lineY),
                            end = Offset(x2 - pad, lineY),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                } else {
                    // Graceful camera permission denied / no-camera fallback
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            modifier = Modifier
                                .widthIn(max = 380.dp)
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(0.75.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(24.dp))
                                .padding(22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.QrCodeScanner,
                                contentDescription = null,
                                tint = colors.accent,
                                modifier = Modifier.size(44.dp),
                            )
                            Text(
                                text = "Нужен доступ к камере",
                                fontFamily = UnboundedFamily,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 16.sp,
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "Разрешите камеру для сканирования QR-кодов или выберите изображение из галереи ниже.",
                                fontFamily = GolosFamily,
                                fontSize = 13.sp,
                                color = Color.White.copy(alpha = 0.76f),
                                textAlign = TextAlign.Center,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { permLauncher.launch(Manifest.permission.CAMERA) },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                                ) {
                                    Text("Разрешить", fontFamily = GolosFamily, fontWeight = FontWeight.Bold)
                                }
                                Button(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.fromParts("package", context.packageName, null),
                                                ),
                                            )
                                        }
                                    },
                                    shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color.White.copy(alpha = 0.14f), contentColor = Color.White),
                                ) {
                                    Text("Настройки", fontFamily = GolosFamily)
                                }
                            }
                        }
                    }
                }

                // Top floating glass header bar
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.Black.copy(alpha = 0.42f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.QrCodeScanner,
                            contentDescription = null,
                            tint = colors.accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Сканировать QR",
                            fontFamily = UnboundedFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = Color.White,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasCameraPermission && hasFlash) {
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    val next = !torchEnabled
                                    torchEnabled = next
                                    runCatching { boundCamera?.cameraControl?.enableTorch(next) }
                                },
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(if (torchEnabled) colors.accent.copy(alpha = 0.30f) else Color.Black.copy(alpha = 0.42f))
                                    .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) Icons.Default.FlashOn else Icons.Default.FlashOff,
                                    contentDescription = "Фонарик",
                                    tint = if (torchEnabled) colors.accent else Color.White,
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                haptics.tick()
                                onDismiss()
                            },
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.42f))
                                .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color.White)
                        }
                    }
                }

                // Bottom floating glass action bar
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val hintText = statusError ?: "Подписка HTTPS или VLESS / Hysteria 2 / Trojan / SS / TUIC / WG"
                    Text(
                        text = hintText,
                        fontFamily = GolosFamily,
                        fontSize = 12.sp,
                        color = if (statusError != null) Color(0xFFFF8F8F) else Color.White.copy(alpha = 0.80f),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.Black.copy(alpha = 0.46f))
                            .border(0.6.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    )
                    Row(
                        modifier = Modifier.widthIn(max = 420.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            onClick = {
                                haptics.tap()
                                galleryLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.14f),
                                contentColor = Color.White,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("Галерея", fontFamily = GolosFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                        Button(
                            onClick = {
                                haptics.tap()
                                scope.launch {
                                    val clip = clipboard.getClipEntry()
                                        ?.clipData
                                        ?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)
                                        ?.text
                                        ?.toString()
                                        .orEmpty()
                                    if (clip.isNotBlank()) handleDecodedText(clip)
                                    else statusError = "Буфер обмена пуст"
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color.White.copy(alpha = 0.14f),
                                contentColor = Color.White,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("Буфер", fontFamily = GolosFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}
