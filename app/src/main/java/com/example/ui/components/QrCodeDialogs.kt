package com.example.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import com.example.ui.theme.FastShareIcons
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.model.FastShareStrings
import com.example.network.ParsedQrResult
import com.example.network.QrCodeUtils
import com.example.ui.theme.LocalFastShareColors
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private enum class QrHubTab {
    SHOW,
    SCAN
}

@Composable
fun QrCodeHubDialog(
    strings: FastShareStrings,
    deviceName: String,
    localIp: String?,
    tcpPort: Int,
    httpPort: Int,
    sessionPin: String,
    initialScanTab: Boolean = false,
    initialBrowserMode: Boolean = false,
    onRegeneratePin: () -> Unit,
    onCopyPayload: (String) -> Unit,
    onQrScanned: (String) -> Unit,
    onPickQrImage: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    var activeTab by remember(initialScanTab, initialBrowserMode) {
        mutableStateOf(if (initialScanTab && !initialBrowserMode) QrHubTab.SCAN else QrHubTab.SHOW)
    }
    var torchEnabled by remember { mutableStateOf(false) }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    // Reset torch state whenever leaving Scan tab
    LaunchedEffect(activeTab) {
        if (activeTab != QrHubTab.SCAN) {
            torchEnabled = false
            boundCamera = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 20.dp
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(fastShareColors.pill),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (activeTab == QrHubTab.SHOW) {
                                    FastShareIcons.QrCode2
                                } else {
                                    FastShareIcons.QrCodeScanner
                                },
                                contentDescription = null,
                                tint = fastShareColors.onPill,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        Column {
                            Text(
                                text = strings.qrHubTitle,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = deviceName,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (activeTab == QrHubTab.SCAN && boundCamera?.cameraInfo?.hasFlashUnit() == true) {
                            IconButton(
                                onClick = {
                                    val next = !torchEnabled
                                    torchEnabled = next
                                    boundCamera?.cameraControl?.enableTorch(next)
                                },
                                modifier = Modifier.testTag("qr_torch_button")
                            ) {
                                Icon(
                                    imageVector = if (torchEnabled) FastShareIcons.FlashOn else FastShareIcons.FlashOff,
                                    contentDescription = stringResource(R.string.cd_torch_toggle),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("close_qr_hub_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.Close,
                                contentDescription = strings.closeAction,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                // Unified Segmented Switcher: Show QR vs Scan QR
                Surface(
                    shape = CircleShape,
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        QrSegmentedTab(
                            label = strings.qrTabShow,
                            icon = FastShareIcons.QrCode2,
                            selected = activeTab == QrHubTab.SHOW,
                            onClick = { activeTab = QrHubTab.SHOW },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("qr_hub_tab_show")
                        )
                        QrSegmentedTab(
                            label = strings.qrTabScan,
                            icon = FastShareIcons.QrCodeScanner,
                            selected = activeTab == QrHubTab.SCAN,
                            onClick = { activeTab = QrHubTab.SCAN },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("qr_hub_tab_scan")
                        )
                    }
                }

                // Tab Content
                when (activeTab) {
                    QrHubTab.SHOW -> ShowQrSection(
                        strings = strings,
                        deviceName = deviceName,
                        localIp = localIp,
                        tcpPort = tcpPort,
                        httpPort = httpPort,
                        sessionPin = sessionPin,
                        initialBrowserMode = initialBrowserMode,
                        onRegeneratePin = onRegeneratePin,
                        onCopyPayload = onCopyPayload,
                        onClose = onDismiss
                    )

                    QrHubTab.SCAN -> ScanQrSection(
                        strings = strings,
                        onCameraBound = { boundCamera = it },
                        onQrScanned = onQrScanned,
                        onPickQrImage = onPickQrImage,
                        onCancel = onDismiss
                    )
                }
            }
        }
    }
}

@Composable
private fun QrSegmentedTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    val bg by animateColorAsState(
        targetValue = if (selected) fastShareColors.pill else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "qrSegBg"
    )
    val fg by animateColorAsState(
        targetValue = if (selected) fastShareColors.onPill else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "qrSegFg"
    )

    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.size(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = fg,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ShowQrSection(
    strings: FastShareStrings,
    deviceName: String,
    localIp: String?,
    tcpPort: Int,
    httpPort: Int,
    sessionPin: String,
    initialBrowserMode: Boolean = false,
    onRegeneratePin: () -> Unit,
    onCopyPayload: (String) -> Unit,
    onClose: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    var showBrowserMode by remember(initialBrowserMode) { mutableStateOf(initialBrowserMode) }

    val qrPayload = remember(localIp, tcpPort, httpPort, sessionPin, deviceName, showBrowserMode) {
        if (localIp.isNullOrBlank()) {
            null
        } else if (showBrowserMode) {
            QrCodeUtils.buildWebQrPayload(localIp, httpPort, sessionPin)
        } else {
            QrCodeUtils.buildAppQrPayload(localIp, tcpPort, httpPort, sessionPin, deviceName)
        }
    }

    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(qrPayload) {
        qrBitmap = if (qrPayload != null) {
            withContext(Dispatchers.Default) {
                QrCodeUtils.generateQrBitmap(qrPayload, sizePx = 640)
            }
        } else {
            null
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
        ) {
            val chipColors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = fastShareColors.pill,
                selectedLabelColor = fastShareColors.onPill,
                containerColor = fastShareColors.cardHigh,
                labelColor = MaterialTheme.colorScheme.onSurface
            )
            FilterChip(
                selected = !showBrowserMode,
                onClick = { showBrowserMode = false },
                label = { Text(strings.qrAppModeLabel) },
                shape = CircleShape,
                colors = chipColors,
                modifier = Modifier.testTag("qr_mode_app_chip")
            )
            FilterChip(
                selected = showBrowserMode,
                onClick = { showBrowserMode = true },
                label = { Text(strings.qrWebModeLabel) },
                shape = CircleShape,
                colors = chipColors,
                modifier = Modifier.testTag("qr_mode_web_chip")
            )
        }

        if (localIp != null && qrBitmap != null) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color.White,
                border = BorderStroke(1.25.dp, fastShareColors.subtleOutline),
                shadowElevation = 2.dp
            ) {
                Image(
                    bitmap = qrBitmap!!.asImageBitmap(),
                    contentDescription = strings.showQrTitle,
                    modifier = Modifier
                        .size(220.dp)
                        .padding(14.dp)
                        .testTag("generated_qr_image")
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Surface(
                    shape = CircleShape,
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Text(
                        text = if (showBrowserMode) {
                            "http://$localIp:$httpPort • ${strings.pinPrefix}: $sessionPin"
                        } else {
                            "$localIp:$tcpPort • ${strings.pinPrefix}: $sessionPin"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.Medium
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }
                IconButton(
                    onClick = onRegeneratePin,
                    modifier = Modifier.testTag("qr_refresh_pin_button")
                ) {
                    Icon(
                        imageVector = FastShareIcons.Refresh,
                        contentDescription = stringResource(R.string.cd_refresh_pin),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = if (showBrowserMode) strings.qrWebHint else strings.qrShowHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = { qrPayload?.let(onCopyPayload) },
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = fastShareColors.cardHigh,
                        contentColor = MaterialTheme.colorScheme.primary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("copy_qr_payload_button")
                ) {
                    Icon(FastShareIcons.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(strings.copyLink)
                }

                Button(
                    onClick = onClose,
                    shape = CircleShape,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(strings.closeAction)
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(fastShareColors.cardHigh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = FastShareIcons.WifiOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp)
                    )
                }
                Text(
                    text = strings.qrOfflineHint,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
                Button(onClick = onClose, shape = CircleShape) {
                    Text(strings.closeAction)
                }
            }
        }
    }
}

@Composable
private fun ScanQrSection(
    strings: FastShareStrings,
    onCameraBound: (Camera?) -> Unit,
    onQrScanned: (String) -> Unit,
    onPickQrImage: (Uri) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    val fastShareColors = LocalFastShareColors.current

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    val qrImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let(onPickQrImage)
    }

    val hasAnyCamera = remember {
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
    }
    var cameraUnavailable by remember { mutableStateOf(!hasAnyCamera) }

    LaunchedEffect(hasAnyCamera) {
        if (hasAnyCamera && !hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (cameraUnavailable) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = fastShareColors.cardHigh,
                border = BorderStroke(1.dp, fastShareColors.innerOutline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = FastShareIcons.CameraAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = strings.noCameraFallbackTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = strings.noCameraFallbackBody,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else if (hasCameraPermission) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                CameraQrPreview(
                    onCameraBound = onCameraBound,
                    onCameraUnavailable = { cameraUnavailable = true },
                    onCodeDetected = onQrScanned
                )
                QrScannerOverlay(
                    accentColor = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxSize()
                )
            }

            Text(
                text = strings.qrScanHint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        } else {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = fastShareColors.cardHigh,
                border = BorderStroke(1.dp, fastShareColors.innerOutline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = FastShareIcons.CameraAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp)
                    )
                    Text(
                        text = strings.cameraPermissionTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = strings.cameraPermissionBody,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) },
                        shape = CircleShape,
                        modifier = Modifier.testTag("grant_camera_permission_button")
                    ) {
                        Text(strings.grantPermissionAction)
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = {
                    qrImagePickerLauncher.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                shape = CircleShape,
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = fastShareColors.pill,
                    contentColor = fastShareColors.onPill
                ),
                modifier = Modifier.testTag("scan_qr_from_gallery_button")
            ) {
                Icon(
                    imageVector = FastShareIcons.PhotoLibrary,
                    contentDescription = stringResource(R.string.cd_pick_qr_image),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(strings.scanFromGallery, maxLines = 1)
            }

            TextButton(onClick = onCancel) {
                Text(strings.cancelAction)
            }
        }
    }
}

@Composable
private fun CameraQrPreview(
    onCameraBound: (Camera?) -> Unit,
    onCameraUnavailable: () -> Unit,
    onCodeDetected: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val alreadyHandled = remember { AtomicBoolean(false) }
    val lastInvalidNoticeMs = remember { AtomicLong(0L) }

    DisposableEffect(lifecycleOwner) {
        val disposed = AtomicBoolean(false)
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        val mainExecutor = ContextCompat.getMainExecutor(context)

        cameraProviderFuture.addListener(
            {
                if (disposed.get()) return@addListener
                try {
                    val cameraProvider = cameraProviderFuture.get()
                    if (disposed.get()) {
                        cameraProvider.unbindAll()
                        return@addListener
                    }
                    val selector = when {
                        cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) ->
                            CameraSelector.DEFAULT_BACK_CAMERA
                        cameraProvider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) ->
                            CameraSelector.DEFAULT_FRONT_CAMERA
                        else -> null
                    }
                    if (selector == null) {
                        onCameraBound(null)
                        onCameraUnavailable()
                        return@addListener
                    }
                    val preview = Preview.Builder().build().apply {
                        surfaceProvider = previewView.surfaceProvider
                    }
                    val imageAnalysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()

                    imageAnalysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        try {
                            if (!alreadyHandled.get() && !disposed.get()) {
                                val yPlane = imageProxy.planes.firstOrNull()
                                if (yPlane != null) {
                                    val width = imageProxy.width
                                    val height = imageProxy.height
                                    val rowStride = yPlane.rowStride
                                    val buffer = yPlane.buffer
                                    buffer.rewind()
                                    val tightY = ByteArray(width * height)
                                    if (rowStride == width) {
                                        buffer.get(tightY, 0, minOf(tightY.size, buffer.remaining()))
                                    } else {
                                        val rowBuffer = ByteArray(rowStride)
                                        for (row in 0 until height) {
                                            val remaining = buffer.remaining()
                                            if (remaining <= 0) break
                                            val toRead = if (row == height - 1) {
                                                minOf(width, remaining)
                                            } else {
                                                minOf(rowStride, remaining)
                                            }
                                            buffer.get(rowBuffer, 0, toRead)
                                            System.arraycopy(
                                                rowBuffer,
                                                0,
                                                tightY,
                                                row * width,
                                                minOf(width, toRead)
                                            )
                                        }
                                    }
                                    val decoded = QrCodeUtils.decodeFromYuvPlane(
                                        yBytes = tightY,
                                        width = width,
                                        height = height
                                    )
                                    if (!decoded.isNullOrBlank()) {
                                        val parsed = QrCodeUtils.parseQrPayload(decoded)
                                        if (parsed is ParsedQrResult.FastSharePeer) {
                                            if (alreadyHandled.compareAndSet(false, true)) {
                                                mainExecutor.execute {
                                                    if (!disposed.get()) onCodeDetected(decoded)
                                                }
                                            }
                                        } else {
                                            val now = System.currentTimeMillis()
                                            val prev = lastInvalidNoticeMs.get()
                                            if (now - prev >= 1_500L && lastInvalidNoticeMs.compareAndSet(prev, now)) {
                                                mainExecutor.execute {
                                                    if (!disposed.get()) onCodeDetected(decoded)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            imageProxy.close()
                        }
                    }

                    cameraProvider.unbindAll()
                    val camera = cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        selector,
                        preview,
                        imageAnalysis
                    )
                    onCameraBound(camera)
                } catch (_: Exception) {
                    if (!disposed.get()) {
                        onCameraBound(null)
                        onCameraUnavailable()
                    }
                }
            },
            mainExecutor
        )

        onDispose {
            disposed.set(true)
            if (cameraProviderFuture.isDone) {
                try {
                    cameraProviderFuture.get().unbindAll()
                } catch (_: Exception) {
                }
            }
            onCameraBound(null)
            analysisExecutor.shutdownNow()
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = Modifier.fillMaxSize()
    )
}

@Composable
private fun QrScannerOverlay(
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "qrScanLine")
    val lineFraction by infiniteTransition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.78f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1700, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "qrLineY"
    )

    Canvas(modifier = modifier) {
        val boxSide = size.minDimension * 0.64f
        val left = (size.width - boxSide) / 2f
        val top = (size.height - boxSide) / 2f

        drawRoundRect(
            color = accentColor,
            topLeft = Offset(left, top),
            size = Size(boxSide, boxSide),
            cornerRadius = CornerRadius(20.dp.toPx(), 20.dp.toPx()),
            style = Stroke(width = 3.dp.toPx())
        )

        val scanY = size.height * lineFraction
        drawLine(
            color = accentColor.copy(alpha = 0.85f),
            start = Offset(left + 12.dp.toPx(), scanY),
            end = Offset(left + boxSide - 12.dp.toPx(), scanY),
            strokeWidth = 2.5.dp.toPx()
        )
    }
}
