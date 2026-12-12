package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ActiveTransferState
import com.example.model.FastShareStrings
import com.example.model.FormatUtils
import com.example.model.IncomingTransferRequest
import com.example.model.UserSettings
import com.example.network.NetworkConnectivityStatus
import com.example.ui.components.ActiveTransferBanner
import com.example.ui.components.FastShareCard
import com.example.ui.components.TwoWayWebShareCard
import com.example.ui.theme.FastShareIcons
import com.example.ui.theme.LocalFastShareColors
import com.example.ui.theme.MonoFontFamily

@Composable
fun ReceiveTabContent(
    settings: UserSettings,
    strings: FastShareStrings,
    localIp: String?,
    connectivityStatus: NetworkConnectivityStatus,
    sessionPin: String,
    tcpPort: Int,
    httpPort: Int,
    isReceivingActive: Boolean,
    sharedFilesCount: Int,
    pendingRequest: IncomingTransferRequest?,
    activeTransfer: ActiveTransferState?,
    isExpanded: Boolean = false,
    onToggleReceiving: () -> Unit,
    onRegeneratePin: () -> Unit,
    onCopyWebUrl: (String) -> Unit,
    onRespondIncoming: (String, Boolean) -> Unit,
    onCancelTransfer: () -> Unit,
    onEnableWifi: () -> Unit,
    onEnableHotspot: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current

    val alertsBlock: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            AnimatedVisibility(visible = !connectivityStatus.isReadyForSharing) {
                OfflineConnectivityCard(
                    connectivityStatus = connectivityStatus,
                    strings = strings,
                    onEnableWifi = onEnableWifi,
                    onEnableHotspot = onEnableHotspot
                )
            }

            AnimatedVisibility(visible = pendingRequest != null) {
                pendingRequest?.let { req ->
                    IncomingRequestCard(
                        request = req,
                        strings = strings,
                        onAccept = { onRespondIncoming(req.requestId, true) },
                        onDecline = { onRespondIncoming(req.requestId, false) }
                    )
                }
            }

            AnimatedVisibility(visible = activeTransfer != null) {
                activeTransfer?.let { transfer ->
                    ActiveTransferBanner(
                        transfer = transfer,
                        strings = strings,
                        onCancel = onCancelTransfer
                    )
                }
            }
        }
    }

    val heroCard: @Composable () -> Unit = {
        ReceiveHeroCard(
            deviceName = settings.deviceName,
            localIp = localIp,
            connectivityStatus = connectivityStatus,
            strings = strings,
            sessionPin = sessionPin,
            isReceivingActive = isReceivingActive,
            onToggleReceiving = onToggleReceiving,
            onRegeneratePin = onRegeneratePin
        )
    }

    val browserCard: @Composable () -> Unit = {
        if (localIp != null) {
            TwoWayWebShareCard(
                strings = strings,
                localIp = localIp,
                httpPort = httpPort,
                sessionPin = sessionPin,
                isServerActive = isReceivingActive,
                sharedFilesCount = sharedFilesCount,
                onCopyWebUrl = onCopyWebUrl,
                onToggleServer = onToggleReceiving
            )
        } else if (isExpanded) {
            FastShareCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = FastShareIcons.Language,
                        contentDescription = null,
                        tint = fastShareColors.onPill,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = strings.browserShareTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = strings.wifiNotConnectedNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (isExpanded) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            alertsBlock()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.Top
            ) {
                Box(modifier = Modifier.weight(1f)) { heroCard() }
                Box(modifier = Modifier.weight(1f)) { browserCard() }
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            alertsBlock()
            heroCard()
            browserCard()
        }
    }
}

@Composable
private fun ReceiveHeroCard(
    deviceName: String,
    localIp: String?,
    connectivityStatus: NetworkConnectivityStatus,
    strings: FastShareStrings,
    sessionPin: String,
    isReceivingActive: Boolean,
    onToggleReceiving: () -> Unit,
    onRegeneratePin: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val statusSubtext = when {
        !isReceivingActive -> strings.statusPausedShort
        localIp != null -> "${strings.statusReadyShort} • $localIp"
        connectivityStatus.isHotspotActive -> strings.hotspotActiveNotice
        else -> strings.wifiNotConnectedNotice
    }

    FastShareCard(modifier = Modifier.testTag("ready_to_receive_card")) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top device identity + simple On/Pause pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("receive_identity_card"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (isReceivingActive) fastShareColors.avatarBg else fastShareColors.cardHigh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = FastShareIcons.Smartphone,
                        contentDescription = stringResource(R.string.cd_device_avatar),
                        tint = if (isReceivingActive) fastShareColors.avatarFg else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = deviceName,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isReceivingActive && connectivityStatus.isReadyForSharing) {
                                        fastShareColors.success
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                    }
                                )
                        )
                        Text(
                            text = statusSubtext,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    onClick = onToggleReceiving,
                    shape = CircleShape,
                    color = if (isReceivingActive) fastShareColors.cardHigh else fastShareColors.pill,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isReceivingActive) fastShareColors.innerOutline else primaryColor.copy(alpha = 0.3f)
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("receive_status_toggle_pill")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = if (isReceivingActive) FastShareIcons.Pause else FastShareIcons.PlayArrow,
                            contentDescription = null,
                            tint = if (isReceivingActive) MaterialTheme.colorScheme.onSurfaceVariant else fastShareColors.onPill,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isReceivingActive) strings.pauseAction else strings.turnOnAction,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isReceivingActive) MaterialTheme.colorScheme.onSurfaceVariant else fastShareColors.onPill
                        )
                    }
                }
            }

            HorizontalDivider(color = fastShareColors.innerOutline)

            // Compact live radar + big clear 4-digit PIN
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onToggleReceiving)
                        .testTag("toggle_receive_emblem"),
                    contentAlignment = Alignment.Center
                ) {
                    if (isReceivingActive) {
                        val infiniteTransition = rememberInfiniteTransition(label = "radarPulse")
                        val pulseScale by infiniteTransition.animateFloat(
                            initialValue = 0.65f,
                            targetValue = 1.32f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "pulseScale"
                        )
                        val pulseAlpha by infiniteTransition.animateFloat(
                            initialValue = 0.45f,
                            targetValue = 0f,
                            animationSpec = infiniteRepeatable(
                                animation = tween(durationMillis = 1900, easing = FastOutSlowInEasing),
                                repeatMode = RepeatMode.Restart
                            ),
                            label = "pulseAlpha"
                        )
                        Canvas(modifier = Modifier.matchParentSize()) {
                            val maxRadius = size.minDimension / 2f
                            drawCircle(
                                color = primaryColor.copy(alpha = pulseAlpha),
                                radius = (maxRadius * pulseScale).coerceAtMost(maxRadius),
                                style = Stroke(width = 2.dp.toPx())
                            )
                            drawCircle(
                                color = primaryColor.copy(alpha = 0.14f),
                                radius = maxRadius * 0.68f
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(CircleShape)
                                .background(fastShareColors.cardHigh)
                        )
                    }

                    Icon(
                        imageVector = FastShareIcons.DownloadForOffline,
                        contentDescription = stringResource(R.string.cd_receive_ready),
                        tint = if (isReceivingActive) primaryColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Text(
                    text = if (isReceivingActive) strings.readyToReceive else strings.receivingPaused,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center
                )

                // Large, unmistakable PIN pill
                Surface(
                    shape = CircleShape,
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Row(
                        modifier = Modifier.padding(start = 20.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = "${strings.pinPrefix}  ",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = sessionPin,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 3.sp
                            ),
                            color = primaryColor
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        IconButton(
                            onClick = onRegeneratePin,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("refresh_pin_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(primaryColor.copy(alpha = 0.12f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.Refresh,
                                    contentDescription = stringResource(R.string.cd_refresh_pin),
                                    tint = primaryColor,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineConnectivityCard(
    connectivityStatus: NetworkConnectivityStatus,
    strings: FastShareStrings,
    onEnableWifi: () -> Unit,
    onEnableHotspot: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    val showWifi = connectivityStatus.needsWifiPrompt
    val showHotspot = connectivityStatus.needsHotspotPrompt
    val cardTitle = when {
        showWifi && !showHotspot -> strings.wifiOnlyPromptTitle
        !showWifi && showHotspot -> strings.hotspotOnlyPromptTitle
        else -> strings.connectivityPromptTitle
    }
    val wifiLabel = if (connectivityStatus.isWifiEnabled) {
        strings.connectWifiAction
    } else {
        strings.enableWifiAction
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_connectivity_card"),
        shape = RoundedCornerShape(24.dp),
        color = fastShareColors.card,
        border = BorderStroke(fastShareColors.cardBorderWidth, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
        shadowElevation = fastShareColors.cardShadowElevation
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(fastShareColors.pill),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (!showWifi && showHotspot) {
                            FastShareIcons.WifiTethering
                        } else {
                            FastShareIcons.WifiOff
                        },
                        contentDescription = null,
                        tint = fastShareColors.onPill,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cardTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = strings.wifiNotConnectedNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showWifi) {
                    Button(
                        onClick = onEnableWifi,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("offline_enable_wifi_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = wifiLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                if (showHotspot) {
                    FilledTonalButton(
                        onClick = onEnableHotspot,
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.pill,
                            contentColor = fastShareColors.onPill
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("offline_enable_hotspot_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.WifiTethering,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = strings.enableHotspotAction,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun IncomingRequestCard(
    request: IncomingTransferRequest,
    strings: FastShareStrings,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = fastShareColors.pill,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f))
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = strings.incomingFileTitle,
                style = MaterialTheme.typography.labelLarge,
                color = fastShareColors.onPill
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = request.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    color = fastShareColors.onPill,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${request.senderName} • ${FormatUtils.formatFileSize(request.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = fastShareColors.onPill.copy(alpha = 0.85f)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, fastShareColors.onPill.copy(alpha = 0.5f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = fastShareColors.onPill),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("decline_incoming_button")
                ) {
                    Icon(FastShareIcons.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(strings.declineAction)
                }
                Button(
                    onClick = onAccept,
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("accept_incoming_button")
                ) {
                    Icon(FastShareIcons.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(strings.acceptAction)
                }
            }
        }
    }
}
