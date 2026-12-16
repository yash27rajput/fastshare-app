package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.FilterChip
import com.example.ui.theme.FastShareIcons
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.TransferHistoryEntity
import com.example.model.FormatUtils
import com.example.model.HistoryFilter
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.FastShareStrings
import com.example.ui.components.FastShareCard
import com.example.ui.components.SectionLabel
import com.example.ui.theme.LocalFastShareColors
import com.example.ui.theme.MonoFontFamily

@Composable
fun HistoryTabContent(
    history: List<TransferHistoryEntity>,
    filter: HistoryFilter,
    strings: FastShareStrings,
    isExpanded: Boolean = false,
    onFilterChange: (HistoryFilter) -> Unit,
    onOpenEntry: (TransferHistoryEntity) -> Unit,
    onDeleteEntry: (Long) -> Unit,
    onRequestClearAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fastShareColors = LocalFastShareColors.current
    val filtered = remember(history, filter) {
        when (filter) {
            HistoryFilter.ALL -> history
            HistoryFilter.RECEIVED -> history.filter { it.direction == TransferDirection.RECEIVED.name }
            HistoryFilter.SENT -> history.filter { it.direction == TransferDirection.SENT.name }
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Filter chips + Clear History button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val chipColors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = fastShareColors.pill,
                    selectedLabelColor = fastShareColors.onPill,
                    containerColor = fastShareColors.card,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FilterChip(
                    selected = filter == HistoryFilter.ALL,
                    onClick = { onFilterChange(HistoryFilter.ALL) },
                    label = { Text(strings.filterAll) },
                    shape = CircleShape,
                    colors = chipColors,
                    modifier = Modifier.testTag("history_filter_all")
                )
                FilterChip(
                    selected = filter == HistoryFilter.RECEIVED,
                    onClick = { onFilterChange(HistoryFilter.RECEIVED) },
                    label = { Text(strings.filterReceived) },
                    shape = CircleShape,
                    colors = chipColors,
                    modifier = Modifier.testTag("history_filter_received")
                )
                FilterChip(
                    selected = filter == HistoryFilter.SENT,
                    onClick = { onFilterChange(HistoryFilter.SENT) },
                    label = { Text(strings.filterSent) },
                    shape = CircleShape,
                    colors = chipColors,
                    modifier = Modifier.testTag("history_filter_sent")
                )
            }

            if (history.isNotEmpty()) {
                IconButton(
                    onClick = onRequestClearAll,
                    modifier = Modifier.testTag("clear_history_button")
                ) {
                    Icon(
                        imageVector = FastShareIcons.DeleteSweep,
                        contentDescription = stringResource(R.string.cd_clear_history),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        FastShareCard(modifier = Modifier.testTag("recent_transfers_card")) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val headerTitle = if (filtered.isEmpty()) {
                    strings.recentTransfersTitle
                } else {
                    "${strings.recentTransfersTitle} (${filtered.size})"
                }
                SectionLabel(text = headerTitle)

                if (filtered.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(CircleShape)
                                .background(fastShareColors.cardHigh),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = FastShareIcons.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                        Text(
                            text = strings.historyEmptyTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = strings.historyEmptySubtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                } else if (isExpanded) {
                    filtered.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            pair.forEach { entry ->
                                Box(modifier = Modifier.weight(1f)) {
                                    TransferHistoryRow(
                                        entry = entry,
                                        strings = strings,
                                        onClick = { onOpenEntry(entry) },
                                        onDelete = { onDeleteEntry(entry.id) }
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    filtered.forEach { entry ->
                        TransferHistoryRow(
                            entry = entry,
                            strings = strings,
                            onClick = { onOpenEntry(entry) },
                            onDelete = { onDeleteEntry(entry.id) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TransferHistoryRow(
    entry: TransferHistoryEntity,
    strings: FastShareStrings,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    val isReceived = entry.direction == TransferDirection.RECEIVED.name
    val statusBadge = when (entry.status) {
        TransferStatus.DONE.name -> strings.statusDone
        TransferStatus.CANCELLED.name -> strings.statusCancelled
        else -> strings.statusFailed
    }
    val statusBg = when (entry.status) {
        TransferStatus.DONE.name -> fastShareColors.pill
        else -> MaterialTheme.colorScheme.error.copy(alpha = 0.2f)
    }
    val statusFg = when (entry.status) {
        TransferStatus.DONE.name -> fastShareColors.onPill
        else -> MaterialTheme.colorScheme.error
    }

    val speedPart = if (entry.speedBytesPerSec > 0L) {
        " • ${FormatUtils.formatSpeed(entry.speedBytesPerSec)} • ${FormatUtils.formatSpeedPerMinute(entry.speedBytesPerSec)}"
    } else {
        ""
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(enabled = !entry.localFilePath.isNullOrBlank(), onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        color = fastShareColors.cardHigh,
        border = androidx.compose.foundation.BorderStroke(1.dp, fastShareColors.innerOutline)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(fastShareColors.card),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isReceived) FastShareIcons.ArrowDownward else FastShareIcons.ArrowUpward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.fileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${FormatUtils.formatFileSize(entry.sizeBytes)}$speedPart",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = entry.peerName,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Normal),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Surface(
                shape = CircleShape,
                color = statusBg
            ) {
                Text(
                    text = statusBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusFg,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }

            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("delete_history_${entry.id}")
            ) {
                Icon(
                    imageVector = FastShareIcons.DeleteOutline,
                    contentDescription = stringResource(R.string.cd_delete_transfer),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
