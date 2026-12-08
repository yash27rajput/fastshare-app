package com.example.ui.screens

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.model.ActiveTransferState
import com.example.model.FastShareStrings
import com.example.model.FormatUtils
import com.example.model.NearbyDevice
import com.example.model.SelectedFileItem
import com.example.model.UserSettings
import com.example.network.NetworkConnectivityStatus
import com.example.ui.components.ActiveTransferBanner
import com.example.ui.components.DeviceIdentityCard
import com.example.ui.components.FastShareCard
import com.example.ui.components.LocalImageThumbnail
import com.example.ui.components.SectionLabel
import com.example.ui.components.TwoWayWebShareCard
import com.example.ui.theme.FastShareIcons
import com.example.ui.theme.LocalFastShareColors
import com.example.ui.theme.MonoFontFamily

@Composable
fun SendTabContent(
    settings: UserSettings,
    strings: FastShareStrings,
    localIp: String?,
    connectivityStatus: NetworkConnectivityStatus,
    httpPort: Int,
    sessionPin: String,
    isServerActive: Boolean,
    selectedFiles: List<SelectedFileItem>,
    nearbyDevices: List<NearbyDevice>,
    isScanning: Boolean,
    activeTransfer: ActiveTransferState?,
    isExpanded: Boolean = false,
    onPickFiles: () -> Unit,
    onPickPhotos: () -> Unit,
    onRemoveFile: (Uri) -> Unit,
    onClearFiles: () -> Unit,
    onRescanDevices: () -> Unit,
    onOpenManualConnect: () -> Unit,
    onSendToDevice: (NearbyDevice) -> Unit,
    onCopyWebUrl: (String) -> Unit,
    onShowWebQr: () -> Unit,
    onToggleServer: () -> Unit,
    onCancelTransfer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current

    val statusText = when {
        localIp != null -> "${strings.wifiReady} • $localIp"
        connectivityStatus.isHotspotActive -> strings.hotspotActiveNotice
        else -> strings.wifiNotConnectedNotice
    }

    val filePickerAndQueueSection: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            DeviceIdentityCard(
                deviceName = settings.deviceName,
                subtitle = statusText,
                icon = FastShareIcons.Wifi,
                iconDescription = stringResource(R.string.cd_wifi_status),
                turboEnabled = settings.turboMode,
                modifier = Modifier.testTag("send_identity_card")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onPickFiles,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 18.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("select_files_button")
                ) {
                    Text(
                        text = strings.selectFilesCta,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                FilledTonalButton(
                    onClick = onPickPhotos,
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = fastShareColors.card,
                        contentColor = MaterialTheme.colorScheme.primary
                    ),
                    border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
                    contentPadding = PaddingValues(vertical = 14.dp, horizontal = 14.dp),
                    modifier = Modifier.testTag("select_photos_button")
                ) {
                    Icon(
                        imageVector = FastShareIcons.PhotoLibrary,
                        contentDescription = strings.selectPhotosCta,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            AnimatedVisibility(visible = selectedFiles.isNotEmpty()) {
                FastShareCard(modifier = Modifier.testTag("selected_files_card")) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val totalBytes = selectedFiles.sumOf { it.sizeBytes }
                            SectionLabel(
                                text = "${strings.selectedFilesTitle} (${selectedFiles.size} • ${FormatUtils.formatFileSize(totalBytes)})"
                            )
                            TextButton(
                                onClick = onClearFiles,
                                modifier = Modifier.testTag("clear_selected_files_button")
                            ) {
                                Text(strings.clearAll, style = MaterialTheme.typography.labelMedium)
                            }
                        }

                        selectedFiles.forEach { file ->
                            SelectedFileRow(
                                file = file,
                                onRemove = { onRemoveFile(file.uri) }
                            )
                        }
                    }
                }
            }

            if (localIp != null) {
                TwoWayWebShareCard(
                    strings = strings,
                    localIp = localIp,
                    httpPort = httpPort,
                    sessionPin = sessionPin,
                    isServerActive = isServerActive,
                    sharedFilesCount = selectedFiles.size,
                    onCopyWebUrl = onCopyWebUrl,
                    onShowWebQr = onShowWebQr,
                    onToggleServer = onToggleServer
                )
            }
        }
    }

    val devicesAndTransferSection: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            AnimatedVisibility(visible = activeTransfer != null) {
                activeTransfer?.let { transfer ->
                    ActiveTransferBanner(
                        transfer = transfer,
                        strings = strings,
                        onCancel = onCancelTransfer
                    )
                }
            }

            FastShareCard(modifier = Modifier.testTag("nearby_devices_card")) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            SectionLabel(text = strings.nearbyDevicesTitle)
                            if (isScanning) {
                                Text(
                                    text = strings.scanningNearby,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                )
                            }
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val angle = if (isScanning) {
                                val spinTransition = rememberInfiniteTransition(label = "scanSpin")
                                val animatedAngle by spinTransition.animateFloat(
                                    initialValue = 0f,
                                    targetValue = 360f,
                                    animationSpec = infiniteRepeatable(
                                        animation = tween(1400, easing = LinearEasing),
                                        repeatMode = RepeatMode.Restart
                                    ),
                                    label = "scanAngle"
                                )
                                animatedAngle
                            } else {
                                0f
                            }
                            IconButton(
                                onClick = onRescanDevices,
                                modifier = Modifier.testTag("rescan_devices_button")
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.Refresh,
                                    contentDescription = stringResource(R.string.cd_scan_devices),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.rotate(angle)
                                )
                            }
                            IconButton(
                                onClick = onOpenManualConnect,
                                modifier = Modifier.testTag("manual_connect_icon_button")
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.AddLink,
                                    contentDescription = stringResource(R.string.cd_manual_connect),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    if (nearbyDevices.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(fastShareColors.cardHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.Radar,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                            Text(
                                text = strings.noDevicesTitle,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = strings.noDevicesSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            FilledTonalButton(
                                onClick = onOpenManualConnect,
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = fastShareColors.pill,
                                    contentColor = fastShareColors.onPill
                                ),
                                modifier = Modifier.testTag("connect_via_ip_button")
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.AddLink,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(strings.connectViaIp)
                            }
                        }
                    } else {
                        nearbyDevices.forEach { device ->
                            NearbyDeviceRow(
                                device = device,
                                sendLabel = strings.sendAction,
                                onSend = { onSendToDevice(device) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (isExpanded) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(modifier = Modifier.weight(1f)) {
                filePickerAndQueueSection()
            }
            Box(modifier = Modifier.weight(1f)) {
                devicesAndTransferSection()
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            filePickerAndQueueSection()
            devicesAndTransferSection()
        }
    }
}

@Composable
private fun SelectedFileRow(
    file: SelectedFileItem,
    onRemove: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = fastShareColors.cardHigh,
        border = BorderStroke(1.dp, fastShareColors.innerOutline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (file.mimeType.startsWith("image/")) {
                LocalImageThumbnail(
                    uri = file.uri,
                    contentDescription = file.displayName,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(fastShareColors.pill),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = iconForMimeType(file.mimeType),
                        contentDescription = null,
                        tint = fastShareColors.onPill,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = file.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = FormatUtils.formatFileSize(file.sizeBytes),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            IconButton(
                onClick = onRemove,
                modifier = Modifier.testTag("remove_file_${file.displayName}")
            ) {
                Icon(
                    imageVector = FastShareIcons.Close,
                    contentDescription = stringResource(R.string.cd_remove_file),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun NearbyDeviceRow(
    device: NearbyDevice,
    sendLabel: String,
    onSend: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = fastShareColors.cardHigh,
        border = BorderStroke(1.dp, fastShareColors.innerOutline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(fastShareColors.card),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = FastShareIcons.Devices,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = if (!device.prefilledPin.isNullOrBlank()) {
                        "${device.ipAddress} • ${device.protocolLabel} • PIN ✓"
                    } else {
                        "${device.ipAddress} • ${device.protocolLabel}"
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.size(8.dp))

            Surface(
                onClick = onSend,
                shape = CircleShape,
                color = fastShareColors.pill,
                modifier = Modifier.testTag("send_to_${device.ipAddress}")
            ) {
                Text(
                    text = sendLabel,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = fastShareColors.onPill,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                )
            }
        }
    }
}

private fun iconForMimeType(mimeType: String): ImageVector = when {
    mimeType.startsWith("image/") -> FastShareIcons.Image
    mimeType.startsWith("video/") -> FastShareIcons.VideoFile
    mimeType.startsWith("audio/") -> FastShareIcons.AudioFile
    mimeType.contains("zip") || mimeType.contains("compressed") || mimeType.contains("archive") ->
        FastShareIcons.FolderZip
    else -> FastShareIcons.Description
}
