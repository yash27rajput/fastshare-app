package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.ActiveTransferState
import com.example.model.FastShareStrings
import com.example.model.FormatUtils
import com.example.model.ShareTab
import com.example.model.TransferDirection
import com.example.ui.theme.FastShareIcons
import com.example.ui.theme.LocalFastShareColors
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun FastShareTopBar(
    strings: FastShareStrings,
    onToggleLanguage: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.fast_share_logo),
                contentDescription = strings.appTitle,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
            )
            Text(
                text = strings.appTitle,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Language chip
            Surface(
                onClick = onToggleLanguage,
                shape = CircleShape,
                color = fastShareColors.card,
                border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
                shadowElevation = fastShareColors.cardShadowElevation,
                modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("language_toggle_chip")
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = strings.langToggleChip,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }

            // Settings button
            TopBarCircleAction(
                icon = FastShareIcons.Settings,
                contentDescription = stringResource(R.string.cd_settings),
                onClick = onOpenSettings,
                testTag = "settings_button"
            )
        }
    }
}

@Composable
fun QrFloatingActionButton(
    strings: FastShareStrings,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    ExtendedFloatingActionButton(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        elevation = FloatingActionButtonDefaults.elevation(
            defaultElevation = 6.dp,
            pressedElevation = 10.dp
        ),
        icon = {
            Icon(
                imageVector = FastShareIcons.QrCodeScanner,
                contentDescription = stringResource(R.string.cd_qr_hub),
                modifier = Modifier.size(22.dp)
            )
        },
        text = {
            Text(
                text = strings.qrHubTitle,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1
            )
        },
        modifier = modifier
            .minimumInteractiveComponentSize()
            .testTag("qr_hub_button")
    )
}

@Composable
private fun TopBarCircleAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    testTag: String
) {
    val fastShareColors = LocalFastShareColors.current
    Box(
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .testTag(testTag),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = fastShareColors.card,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = fastShareColors.cardShadowElevation,
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp),
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(start = 4.dp)
    )
}

@Composable
fun FastShareCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        color = fastShareColors.card,
        border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
        shadowElevation = fastShareColors.cardShadowElevation
    ) {
        Box(modifier = Modifier.padding(18.dp)) {
            content()
        }
    }
}

@Composable
fun DeviceIdentityCard(
    deviceName: String,
    subtitle: String,
    icon: ImageVector,
    iconDescription: String,
    turboEnabled: Boolean,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    FastShareCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(fastShareColors.avatarBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = iconDescription,
                    tint = fastShareColors.avatarFg,
                    modifier = Modifier.size(24.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = deviceName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (turboEnabled) {
                Surface(
                    shape = CircleShape,
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(13.dp)
                        )
                        Text(
                            text = "TURBO",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ActiveTransferBanner(
    transfer: ActiveTransferState,
    strings: FastShareStrings,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    val title = if (transfer.direction == TransferDirection.SENT) {
        strings.sendingFile
    } else {
        strings.receivingFile
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = fastShareColors.pill.copy(alpha = 0.9f),
        border = BorderStroke(fastShareColors.cardBorderWidth, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    val headerText = buildString {
                        append(title)
                        append(" • ${transfer.chunkSizeKb} KB • ${transfer.integrityLabel}")
                        if (transfer.isResuming) append(" • ${strings.resumingBadge}")
                    }
                    Text(
                        text = headerText,
                        style = MaterialTheme.typography.labelMedium,
                        color = fastShareColors.onPill,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = transfer.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        color = fastShareColors.onPill,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag("cancel_transfer_button")
                ) {
                    Icon(
                        imageVector = FastShareIcons.Close,
                        contentDescription = strings.cancelAction,
                        tint = fastShareColors.onPill
                    )
                }
            }

            LinearProgressIndicator(
                progress = { transfer.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(CircleShape),
                color = MaterialTheme.colorScheme.primary,
                trackColor = fastShareColors.onPill.copy(alpha = 0.2f),
                strokeCap = StrokeCap.Round
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${FormatUtils.formatFileSize(transfer.transferredBytes)} / ${FormatUtils.formatFileSize(transfer.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = fastShareColors.onPill
                )
                Text(
                    text = "${FormatUtils.formatSpeed(transfer.speedBytesPerSec)} • ${(transfer.progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                    color = fastShareColors.onPill
                )
            }
        }
    }
}

@Composable
fun FloatingCurvedNavDock(
    selectedTab: ShareTab,
    strings: FastShareStrings,
    onSelectTab: (ShareTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = fastShareColors.card,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 10.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                DockNavItem(
                    label = strings.navReceive,
                    icon = FastShareIcons.DownloadForOffline,
                    contentDescription = stringResource(R.string.cd_nav_receive),
                    selected = selectedTab == ShareTab.RECEIVE,
                    onClick = { onSelectTab(ShareTab.RECEIVE) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("nav_receive_tab")
                )
                DockNavItem(
                    label = strings.navSend,
                    icon = FastShareIcons.NearMe,
                    contentDescription = stringResource(R.string.cd_nav_send),
                    selected = selectedTab == ShareTab.SEND,
                    onClick = { onSelectTab(ShareTab.SEND) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("nav_send_tab")
                )
                DockNavItem(
                    label = strings.navHistory,
                    icon = FastShareIcons.Schedule,
                    contentDescription = stringResource(R.string.cd_nav_history),
                    selected = selectedTab == ShareTab.HISTORY,
                    onClick = { onSelectTab(ShareTab.HISTORY) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("nav_history_tab")
                )
            }
        }
    }
}

@Composable
private fun DockNavItem(
    label: String,
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    val pillBg by animateColorAsState(
        targetValue = if (selected) fastShareColors.pill else Color.Transparent,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "dockPillBg"
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) fastShareColors.onPill else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "dockIconTint"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "dockTextColor"
    )

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
            .minimumInteractiveComponentSize()
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(30.dp)
                .clip(CircleShape)
                .background(pillBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = textColor,
            maxLines = 1
        )
    }
}

@Composable
fun FastShareNavigationRail(
    selectedTab: ShareTab,
    strings: FastShareStrings,
    onSelectTab: (ShareTab) -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    NavigationRail(
        modifier = modifier,
        containerColor = fastShareColors.card
    ) {
        val itemColors = NavigationRailItemDefaults.colors(
            indicatorColor = fastShareColors.pill,
            selectedIconColor = fastShareColors.onPill,
            selectedTextColor = MaterialTheme.colorScheme.primary,
            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
        NavigationRailItem(
            selected = selectedTab == ShareTab.RECEIVE,
            onClick = { onSelectTab(ShareTab.RECEIVE) },
            icon = { Icon(FastShareIcons.DownloadForOffline, stringResource(R.string.cd_nav_receive)) },
            label = { Text(strings.navReceive) },
            colors = itemColors,
            modifier = Modifier.testTag("rail_receive_tab")
        )
        NavigationRailItem(
            selected = selectedTab == ShareTab.SEND,
            onClick = { onSelectTab(ShareTab.SEND) },
            icon = { Icon(FastShareIcons.NearMe, stringResource(R.string.cd_nav_send)) },
            label = { Text(strings.navSend) },
            colors = itemColors,
            modifier = Modifier.testTag("rail_send_tab")
        )
        NavigationRailItem(
            selected = selectedTab == ShareTab.HISTORY,
            onClick = { onSelectTab(ShareTab.HISTORY) },
            icon = { Icon(FastShareIcons.Schedule, stringResource(R.string.cd_nav_history)) },
            label = { Text(strings.navHistory) },
            colors = itemColors,
            modifier = Modifier.testTag("rail_history_tab")
        )
    }
}

@Composable
fun LocalImageThumbnail(
    uri: Uri,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val fastShareColors = LocalFastShareColors.current
    var bitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(uri) {
        bitmap = withContext(Dispatchers.IO) {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
                var sample = 1
                while (maxSide / (sample * 2) >= 128) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    val loaded = bitmap
    if (loaded != null) {
        Image(
            bitmap = loaded.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
    } else {
        Box(
            modifier = modifier.background(fastShareColors.pill),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = FastShareIcons.Image,
                contentDescription = contentDescription,
                tint = fastShareColors.onPill,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun TwoWayWebShareCard(
    strings: FastShareStrings,
    localIp: String?,
    httpPort: Int,
    sessionPin: String,
    isServerActive: Boolean,
    sharedFilesCount: Int,
    onCopyWebUrl: (String) -> Unit,
    onShowWebQr: () -> Unit,
    onToggleServer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    val primaryColor = MaterialTheme.colorScheme.primary
    val hasLiveWeb = localIp != null && isServerActive && httpPort > 0
    val webUrl = if (hasLiveWeb) "http://$localIp:$httpPort" else null

    FastShareCard(modifier = modifier.testTag("two_way_web_share_card")) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(fastShareColors.pill),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = FastShareIcons.Language,
                        contentDescription = null,
                        tint = fastShareColors.onPill,
                        modifier = Modifier.size(21.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = strings.webShareCardTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = strings.webShareBothHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (webUrl != null) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = webUrl,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = primaryColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${strings.pinPrefix}: $sessionPin • " + if (sharedFilesCount > 0) {
                                    "$sharedFilesCount ${strings.webShareReadyCount}"
                                } else {
                                    strings.webSharePickToShare
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = { onCopyWebUrl(webUrl) },
                            modifier = Modifier.testTag("web_share_copy_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.ContentCopy,
                                contentDescription = stringResource(R.string.cd_copy_url),
                                tint = primaryColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = { onCopyWebUrl(webUrl) },
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.cardHigh,
                            contentColor = primaryColor
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("web_share_copy_pill")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(strings.copyLink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }

                    Button(
                        onClick = onShowWebQr,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = primaryColor,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("web_share_qr_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.QrCode2,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(strings.showWebQrAction, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else if (localIp != null && !isServerActive) {
                Button(
                    onClick = onToggleServer,
                    shape = CircleShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("start_web_server_button")
                ) {
                    Icon(
                        imageVector = FastShareIcons.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(strings.startWebServerAction)
                }
            }
        }
    }
}
