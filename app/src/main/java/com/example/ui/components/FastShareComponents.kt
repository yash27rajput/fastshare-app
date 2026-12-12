package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.ripple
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
private fun TopBarCircleAction(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    testTag: String
) {
    val fastShareColors = LocalFastShareColors.current
    Box(
        modifier = Modifier.minimumInteractiveComponentSize(),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = fastShareColors.card,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = fastShareColors.cardShadowElevation,
            modifier = Modifier
                .size(40.dp)
                .testTag(testTag)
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
    val pct = (transfer.progress * 100).toInt()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = fastShareColors.pill.copy(alpha = 0.92f),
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
                    val headerText = if (transfer.isResuming) {
                        "$title • ${strings.resumingBadge}"
                    } else {
                        title
                    }
                    Text(
                        text = headerText,
                        style = MaterialTheme.typography.labelMedium,
                        color = fastShareColors.onPill.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = transfer.fileName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = fastShareColors.onPill,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Text(
                    text = "$pct%",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.Bold
                    ),
                    color = fastShareColors.onPill,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )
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
                    text = FormatUtils.formatSpeed(transfer.speedBytesPerSec),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = MonoFontFamily,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = fastShareColors.onPill
                )
            }

            if (transfer.speedBytesPerSec > 0L) {
                val perMinText = FormatUtils.formatSpeedPerMinute(transfer.speedBytesPerSec)
                val etaText = FormatUtils.formatEta(transfer.remainingSeconds, strings.etaRemainingSuffix)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = perMinText,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                        color = fastShareColors.onPill.copy(alpha = 0.88f)
                    )
                    if (etaText.isNotBlank()) {
                        Text(
                            text = etaText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = fastShareColors.onPill
                        )
                    }
                }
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
    val selectedIndex = when (selectedTab) {
        ShareTab.RECEIVE -> 0
        ShareTab.SEND -> 1
        ShareTab.HISTORY -> 2
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(30.dp),
            color = fastShareColors.card,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 12.dp
        ) {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp)
            ) {
                val tabWidth = maxWidth / 3
                val indicatorOffsetX by animateDpAsState(
                    targetValue = tabWidth * selectedIndex,
                    animationSpec = spring(
                        dampingRatio = 0.72f,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "dockSlidingIndicatorX"
                )

                // Smooth sliding active pill behind the selected tab
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffsetX)
                        .width(tabWidth)
                        .height(64.dp)
                        .padding(horizontal = 4.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(fastShareColors.pill)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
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
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val density = LocalDensity.current

    val iconTint by animateColorAsState(
        targetValue = if (selected) fastShareColors.onPill else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "dockIconTint"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) fastShareColors.onPill else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "dockTextColor"
    )
    val iconScale by animateFloatAsState(
        targetValue = when {
            isPressed -> 0.90f
            selected -> 1.14f
            else -> 1.0f
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "dockIconScale"
    )
    val iconLiftDp by animateDpAsState(
        targetValue = if (selected) (-2).dp else 0.dp,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "dockIconLift"
    )

    Column(
        modifier = modifier
            .height(64.dp)
            .padding(horizontal = 4.dp)
            .clip(RoundedCornerShape(22.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick
            )
            .minimumInteractiveComponentSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier
                .size(27.dp)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                    translationY = with(density) { iconLiftDp.toPx() }
                }
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
            ),
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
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

        @Composable
        fun RailAnimatedIcon(icon: ImageVector, cd: String, selected: Boolean) {
            val scale by animateFloatAsState(
                targetValue = if (selected) 1.12f else 1.0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                ),
                label = "railIconScale"
            )
            Icon(
                imageVector = icon,
                contentDescription = cd,
                modifier = Modifier
                    .size(27.dp)
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                    }
            )
        }

        NavigationRailItem(
            selected = selectedTab == ShareTab.RECEIVE,
            onClick = { onSelectTab(ShareTab.RECEIVE) },
            icon = {
                RailAnimatedIcon(
                    FastShareIcons.DownloadForOffline,
                    stringResource(R.string.cd_nav_receive),
                    selectedTab == ShareTab.RECEIVE
                )
            },
            label = { Text(strings.navReceive) },
            colors = itemColors,
            modifier = Modifier.testTag("rail_receive_tab")
        )
        NavigationRailItem(
            selected = selectedTab == ShareTab.SEND,
            onClick = { onSelectTab(ShareTab.SEND) },
            icon = {
                RailAnimatedIcon(
                    FastShareIcons.NearMe,
                    stringResource(R.string.cd_nav_send),
                    selectedTab == ShareTab.SEND
                )
            },
            label = { Text(strings.navSend) },
            colors = itemColors,
            modifier = Modifier.testTag("rail_send_tab")
        )
        NavigationRailItem(
            selected = selectedTab == ShareTab.HISTORY,
            onClick = { onSelectTab(ShareTab.HISTORY) },
            icon = {
                RailAnimatedIcon(
                    FastShareIcons.Schedule,
                    stringResource(R.string.cd_nav_history),
                    selectedTab == ShareTab.HISTORY
                )
            },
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
            } catch (_: Throwable) {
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
                    shape = RoundedCornerShape(14.dp),
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = webUrl,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = MonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = primaryColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = fastShareColors.pill
                        ) {
                            Text(
                                text = "${strings.pinPrefix} $sessionPin",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = MonoFontFamily,
                                    fontWeight = FontWeight.Bold
                                ),
                                color = fastShareColors.onPill,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (sharedFilesCount > 0) {
                    Text(
                        text = "$sharedFilesCount ${strings.webShareReadyCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Button(
                    onClick = { onCopyWebUrl(webUrl) },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = primaryColor,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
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
