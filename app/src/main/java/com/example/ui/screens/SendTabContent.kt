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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.example.model.PausedTransferState
import com.example.model.SelectedFileItem
import com.example.model.UserSettings
import com.example.network.NetworkConnectivityStatus
import com.example.ui.components.ActiveTransferBanner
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
    onToggleServer: () -> Unit,
    onCancelTransfer: () -> Unit,
    modifier: Modifier = Modifier,
    onPickFolder: () -> Unit = {},
    onOpenTextShare: () -> Unit = {},
    trustedDevices: Set<String> = emptySet(),
    onToggleTrustedDevice: (String) -> Unit = {},
    pausedTransfer: PausedTransferState? = null,
    onPauseTransfer: () -> Unit = {},
    onResumeTransfer: () -> Unit = {},
    onDiscardPausedTransfer: () -> Unit = {},
    duplicateFileNames: List<String> = emptyList(),
    isLowStorage: Boolean = false,
    isRouterIsolationLikely: Boolean = false
) {
    val fastShareColors = LocalFastShareColors.current
    var showBrowserShare by rememberSaveable { mutableStateOf(false) }
    var showAllSelected by rememberSaveable { mutableStateOf(false) }

    // Step 1: Pick files & preview selected files
    val step1PickFilesSection: @Composable () -> Unit = {
        FastShareCard(modifier = Modifier.testTag("selected_files_card")) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val headerText = if (selectedFiles.isEmpty()) {
                        strings.step1PickFiles
                    } else {
                        val totalBytes = selectedFiles.sumOf { it.sizeBytes }
                        "${strings.step1PickFiles} (${selectedFiles.size} • ${FormatUtils.formatFileSize(totalBytes)})"
                    }
                    SectionLabel(text = headerText)

                    if (selectedFiles.isNotEmpty()) {
                        TextButton(
                            onClick = onClearFiles,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.testTag("clear_selected_files_button")
                        ) {
                            Text(strings.clearAll, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }

                // Two clear, evenly labeled buttons: Files + Photos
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
                        contentPadding = PaddingValues(vertical = 13.dp, horizontal = 14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("select_files_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = strings.pickAnyFile,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FilledTonalButton(
                        onClick = onPickPhotos,
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.pill,
                            contentColor = fastShareColors.onPill
                        ),
                        contentPadding = PaddingValues(vertical = 13.dp, horizontal = 14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("select_photos_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.PhotoLibrary,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = strings.pickGallery,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Compact secondary actions: Folder sharing + Quick Text / Link sharing
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onPickFolder,
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.cardHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        border = BorderStroke(1.dp, fastShareColors.innerOutline),
                        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("select_folder_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = strings.pickFolderAction,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    FilledTonalButton(
                        onClick = onOpenTextShare,
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.cardHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        border = BorderStroke(1.dp, fastShareColors.innerOutline),
                        contentPadding = PaddingValues(vertical = 10.dp, horizontal = 12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_text_share_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Chat,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = strings.shareTextAction,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                AnimatedVisibility(visible = selectedFiles.isNotEmpty()) {
                    val visibleFiles = if (showAllSelected || selectedFiles.size <= 20) {
                        selectedFiles
                    } else {
                        selectedFiles.take(20)
                    }
                    Column(
                        modifier = Modifier.padding(top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        visibleFiles.forEach { file ->
                            SelectedFileRow(
                                file = file,
                                onRemove = { onRemoveFile(file.uri) }
                            )
                        }
                        if (selectedFiles.size > 20 && !showAllSelected) {
                            TextButton(
                                onClick = { showAllSelected = true },
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .testTag("show_more_selected_files_button")
                            ) {
                                Text("${strings.showMoreHistory} (+${selectedFiles.size - 20})")
                            }
                        }
                        if (duplicateFileNames.isNotEmpty()) {
                            Text(
                                text = "${strings.duplicateFileWarningPrefix} ${duplicateFileNames.take(3).joinToString(", ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .testTag("duplicate_files_warning")
                            )
                        }
                        if (isLowStorage) {
                            Text(
                                text = strings.lowStorageWarning,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .testTag("low_storage_warning")
                            )
                        }
                    }
                }
            }
        }
    }

    // Step 2: Choose nearby device (or Use IP) — compact once paired
    val step2DevicesSection: @Composable () -> Unit = {
        val isDeviceConnected = nearbyDevices.isNotEmpty()
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            FastShareCard(
                modifier = Modifier.testTag("nearby_devices_card"),
                contentPadding = if (isDeviceConnected) 14.dp else 20.dp
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(if (isDeviceConnected) 8.dp else 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            if (isDeviceConnected && !isScanning) {
                                Surface(
                                    shape = CircleShape,
                                    color = fastShareColors.success.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, fastShareColors.success.copy(alpha = 0.35f)),
                                    modifier = Modifier.testTag("device_connected_badge")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(fastShareColors.success)
                                        )
                                        Text(
                                            text = strings.deviceConnectedBadge,
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = fastShareColors.success,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            } else {
                                SectionLabel(text = strings.step2ChooseDevice)
                                if (isScanning) {
                                    Text(
                                        text = strings.scanningNearby,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(start = 4.dp, top = 2.dp)
                                    )
                                }
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (isDeviceConnected) {
                                Surface(
                                    onClick = onOpenManualConnect,
                                    shape = CircleShape,
                                    color = fastShareColors.cardHigh,
                                    border = BorderStroke(1.dp, fastShareColors.innerOutline),
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("connect_via_ip_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Icon(
                                            imageVector = FastShareIcons.AddLink,
                                            contentDescription = strings.ipShortAction,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Text(
                                            text = "IP",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            val angle = if (isScanning && !isDeviceConnected) {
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
                        }
                    }

                    if (nearbyDevices.isEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp, horizontal = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(fastShareColors.cardHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.Radar,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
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
                        }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            nearbyDevices.forEach { device ->
                                val isTrusted = trustedDevices.any { it.equals(device.name, ignoreCase = true) }
                                NearbyDeviceRow(
                                    device = device,
                                    strings = strings,
                                    isTrusted = isTrusted,
                                    onToggleTrust = { onToggleTrustedDevice(device.name) },
                                    onSend = { onSendToDevice(device) }
                                )
                            }
                        }
                    }

                    if (nearbyDevices.isEmpty() && isRouterIsolationLikely && !isScanning) {
                        Text(
                            text = strings.routerIsolationHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp)
                                .testTag("router_isolation_hint")
                        )
                    }

                    if (!isDeviceConnected) {
                        // Direct IP connect option when scanning or no device paired yet
                        FilledTonalButton(
                            onClick = onOpenManualConnect,
                            shape = CircleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = fastShareColors.cardHigh,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            border = BorderStroke(1.dp, fastShareColors.innerOutline),
                            contentPadding = PaddingValues(vertical = 11.dp, horizontal = 14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("connect_via_ip_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.AddLink,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = strings.ipShortAction,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Optional compact collapsible Browser/PC Share at the bottom
            if (localIp != null) {
                if (showBrowserShare) {
                    TwoWayWebShareCard(
                        strings = strings,
                        localIp = localIp,
                        httpPort = httpPort,
                        sessionPin = sessionPin,
                        isServerActive = isServerActive,
                        sharedFilesCount = selectedFiles.size,
                        onCopyWebUrl = onCopyWebUrl,
                        onToggleServer = onToggleServer
                    )
                } else {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable { showBrowserShare = true }
                            .testTag("expand_browser_share_card"),
                        shape = RoundedCornerShape(22.dp),
                        color = fastShareColors.card,
                        border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
                        shadowElevation = fastShareColors.cardShadowElevation
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(fastShareColors.cardHigh),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.Language,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = strings.browserShareTitle,
                                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = strings.browserShareHint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = fastShareColors.pill
                            ) {
                                Text(
                                    text = strings.openLinkChip,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = fastShareColors.onPill,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        AnimatedVisibility(visible = activeTransfer != null) {
            activeTransfer?.let { transfer ->
                ActiveTransferBanner(
                    transfer = transfer,
                    strings = strings,
                    onCancel = onCancelTransfer,
                    onPause = if (transfer.canPause) onPauseTransfer else null
                )
            }
        }

        AnimatedVisibility(visible = activeTransfer == null && pausedTransfer != null) {
            pausedTransfer?.let { paused ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paused_transfer_banner"),
                    shape = RoundedCornerShape(22.dp),
                    color = fastShareColors.card,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = strings.pausedTransferTitle,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${paused.currentFileName} • ${paused.device.name}",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        TextButton(
                            onClick = onDiscardPausedTransfer,
                            modifier = Modifier.testTag("discard_paused_transfer_button")
                        ) {
                            Text(strings.discardAction)
                        }
                        Button(
                            onClick = onResumeTransfer,
                            shape = CircleShape,
                            modifier = Modifier.testTag("resume_transfer_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.PlayArrow,
                                contentDescription = stringResource(R.string.cd_resume_transfer),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(strings.resumeAction)
                        }
                    }
                }
            }
        }

        if (isExpanded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(modifier = Modifier.weight(1f)) { step1PickFilesSection() }
                Box(modifier = Modifier.weight(1f)) { step2DevicesSection() }
            }
        } else {
            step1PickFilesSection()
            step2DevicesSection()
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
        shape = RoundedCornerShape(16.dp),
        color = fastShareColors.cardHigh,
        border = BorderStroke(1.dp, fastShareColors.innerOutline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val isMedia = file.mimeType.startsWith("image/") || file.mimeType.startsWith("video/")
            if (isMedia) {
                LocalImageThumbnail(
                    uri = file.uri,
                    contentDescription = file.displayName,
                    isVideo = file.mimeType.startsWith("video/"),
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(fastShareColors.pill),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = iconForMimeType(file.mimeType),
                        contentDescription = null,
                        tint = fastShareColors.onPill,
                        modifier = Modifier.size(19.dp)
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
    strings: FastShareStrings,
    isTrusted: Boolean,
    onToggleTrust: () -> Unit,
    onSend: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    Surface(
        onClick = onSend,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("send_to_${device.ipAddress}"),
        shape = RoundedCornerShape(16.dp),
        color = fastShareColors.cardHigh,
        border = BorderStroke(1.dp, fastShareColors.innerOutline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(fastShareColors.success.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = FastShareIcons.Devices,
                        contentDescription = null,
                        tint = fastShareColors.success,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.name,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val baseStatus = strings.deviceReadyShort
                    val statusWithTrust = if (isTrusted) {
                        "${strings.trustedBadge} • $baseStatus"
                    } else {
                        baseStatus
                    }
                    val statusText = if (device.deviceModel.isNotBlank()) {
                        "$statusWithTrust • ${device.deviceModel}"
                    } else {
                        statusWithTrust
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isTrusted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            IconButton(
                onClick = onToggleTrust,
                modifier = Modifier.testTag("trust_device_${device.ipAddress}")
            ) {
                Icon(
                    imageVector = if (isTrusted) FastShareIcons.Star else FastShareIcons.StarBorder,
                    contentDescription = if (isTrusted) strings.untrustDeviceAction else strings.trustDeviceAction,
                    tint = if (isTrusted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary
            ) {
                Text(
                    text = strings.sendAction,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onPrimary,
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
