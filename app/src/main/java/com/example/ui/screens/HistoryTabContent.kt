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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.example.data.local.FileCategory
import com.example.data.local.FileManagerHelper
import com.example.data.local.FileSortOrder
import com.example.data.local.StorageStatus
import com.example.data.local.TransferHistoryEntity
import com.example.model.ActiveTransferState
import com.example.model.FormatUtils
import com.example.model.HistoryFilter
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.FastShareStrings
import com.example.ui.components.ActiveTransferBanner
import com.example.ui.components.FastShareCard
import com.example.ui.components.LocalPathThumbnail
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
    modifier: Modifier = Modifier,
    activeTransfer: ActiveTransferState? = null,
    onCancelTransfer: () -> Unit = {},
    onPauseTransfer: () -> Unit = {},
    searchQuery: String = "",
    onSearchQueryChange: (String) -> Unit = {},
    onRetryEntry: (TransferHistoryEntity) -> Unit = {},
    selectedCategory: FileCategory = FileCategory.ALL,
    onCategoryChange: (FileCategory) -> Unit = {},
    sortOrder: FileSortOrder = FileSortOrder.DATE_DESC,
    onSortOrderChange: (FileSortOrder) -> Unit = {},
    storageStatus: StorageStatus? = null,
    onCleanTempFiles: () -> Unit = {},
    onInspectEntry: ((TransferHistoryEntity) -> Unit)? = null
) {
    val fastShareColors = LocalFastShareColors.current
    var displayLimit by rememberSaveable { mutableStateOf(30) }
    val filtered = remember(history, filter, selectedCategory, sortOrder, searchQuery) {
        val byDirection = when (filter) {
            HistoryFilter.ALL -> history
            HistoryFilter.RECEIVED -> history.filter { it.direction == TransferDirection.RECEIVED.name }
            HistoryFilter.SENT -> history.filter { it.direction == TransferDirection.SENT.name }
        }
        val byCategoryAndSort = FileManagerHelper.filterAndSort(
            entries = byDirection,
            category = selectedCategory,
            sortOrder = sortOrder
        )
        val query = searchQuery.trim()
        if (query.isEmpty()) {
            byCategoryAndSort
        } else {
            byCategoryAndSort.filter { entry ->
                entry.fileName.contains(query, ignoreCase = true) ||
                    entry.peerName.contains(query, ignoreCase = true) ||
                    entry.protocol.contains(query, ignoreCase = true)
            }
        }
    }
    val visibleHistory = remember(filtered, displayLimit) {
        if (filtered.size <= displayLimit) filtered else filtered.take(displayLimit)
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (activeTransfer != null) {
            ActiveTransferBanner(
                transfer = activeTransfer,
                strings = strings,
                onCancel = onCancelTransfer,
                onPause = if (activeTransfer.canPause) onPauseTransfer else null
            )
        }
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

        if (history.isNotEmpty() || searchQuery.isNotBlank()) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = { Text(strings.searchHistoryHint) },
                leadingIcon = {
                    Icon(
                        imageVector = FastShareIcons.Search,
                        contentDescription = stringResource(R.string.cd_search_history),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotBlank()) {
                        IconButton(
                            onClick = { onSearchQueryChange("") },
                            modifier = Modifier.testTag("history_clear_search_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.Close,
                                contentDescription = stringResource(R.string.cd_clear_search),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                singleLine = true,
                shape = CircleShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("history_search_input")
            )
        }

        // Category filter chips + Sort toggle (Module F2 & F3)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val catChipColors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = fastShareColors.pill,
                selectedLabelColor = fastShareColors.onPill,
                containerColor = fastShareColors.card,
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant
            )
            FileCategory.entries.forEach { category ->
                val catLabel = when (category) {
                    FileCategory.ALL -> strings.categoryAll
                    FileCategory.IMAGES -> strings.categoryImages
                    FileCategory.VIDEOS -> strings.categoryVideos
                    FileCategory.AUDIO -> strings.categoryAudio
                    FileCategory.DOCUMENTS -> strings.categoryDocuments
                    FileCategory.APK -> strings.categoryApk
                    FileCategory.OTHER -> strings.categoryOther
                }
                val catTag = when (category) {
                    FileCategory.ALL -> "history_cat_all"
                    FileCategory.IMAGES -> "history_cat_images"
                    FileCategory.VIDEOS -> "history_cat_videos"
                    FileCategory.AUDIO -> "history_cat_audio"
                    FileCategory.DOCUMENTS -> "history_cat_documents"
                    FileCategory.APK -> "history_cat_apk"
                    FileCategory.OTHER -> "history_cat_other"
                }
                FilterChip(
                    selected = selectedCategory == category,
                    onClick = { onCategoryChange(category) },
                    label = { Text(catLabel) },
                    shape = CircleShape,
                    colors = catChipColors,
                    modifier = Modifier.testTag(catTag)
                )
            }
            val nextSort = when (sortOrder) {
                FileSortOrder.DATE_DESC -> FileSortOrder.NAME_ASC
                FileSortOrder.NAME_ASC -> FileSortOrder.SIZE_DESC
                FileSortOrder.SIZE_DESC -> FileSortOrder.DATE_DESC
            }
            val sortLabel = when (sortOrder) {
                FileSortOrder.DATE_DESC -> strings.sortDateLabel
                FileSortOrder.NAME_ASC -> strings.sortNameLabel
                FileSortOrder.SIZE_DESC -> strings.sortSizeLabel
            }
            FilterChip(
                selected = sortOrder != FileSortOrder.DATE_DESC,
                onClick = { onSortOrderChange(nextSort) },
                label = { Text("↕ $sortLabel") },
                shape = CircleShape,
                colors = catChipColors,
                modifier = Modifier.testTag("history_sort_chip")
            )
        }

        // Available storage bar + app-owned temp file cleanup (Module F5)
        if (storageStatus != null && storageStatus.totalBytes > 0L) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = fastShareColors.card,
                border = androidx.compose.foundation.BorderStroke(1.dp, fastShareColors.innerOutline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("storage_status_bar")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${strings.storageAvailableLabel} ${FormatUtils.formatFileSize(storageStatus.availableBytes)}",
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                            color = if (storageStatus.isLowStorage) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                        if (storageStatus.isLowStorage) {
                            Text(
                                text = strings.lowStorageWarning,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    if (storageStatus.tempPartialBytes > 0L) {
                        TextButton(
                            onClick = onCleanTempFiles,
                            modifier = Modifier.testTag("clean_temp_files_chip")
                        ) {
                            Text(
                                text = "${strings.cleanTempAction} (${FormatUtils.formatFileSize(storageStatus.tempPartialBytes)})",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    }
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
                    visibleHistory.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            pair.forEach { entry ->
                                Box(modifier = Modifier.weight(1f)) {
                                    TransferHistoryRow(
                                        entry = entry,
                                        strings = strings,
                                        canInspect = onInspectEntry != null,
                                        onClick = { onInspectEntry?.invoke(entry) ?: onOpenEntry(entry) },
                                        onRetry = { onRetryEntry(entry) },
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
                    visibleHistory.forEach { entry ->
                        TransferHistoryRow(
                            entry = entry,
                            strings = strings,
                            canInspect = onInspectEntry != null,
                            onClick = { onInspectEntry?.invoke(entry) ?: onOpenEntry(entry) },
                            onRetry = { onRetryEntry(entry) },
                            onDelete = { onDeleteEntry(entry.id) }
                        )
                    }
                }

                if (filtered.size > displayLimit) {
                    TextButton(
                        onClick = { displayLimit += 30 },
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .testTag("history_show_more_button")
                    ) {
                        Text("${strings.showMoreHistory} (+${filtered.size - displayLimit})")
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
    canInspect: Boolean,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    val isReceived = entry.direction == TransferDirection.RECEIVED.name
    val canRetry = !isReceived &&
        entry.status != TransferStatus.DONE.name &&
        !entry.localFilePath.isNullOrBlank()
    val isVisualMedia = !entry.localFilePath.isNullOrBlank() &&
        (entry.mimeType.startsWith("image/") || entry.mimeType.startsWith("video/"))
    val statusBadge = when (entry.status) {
        TransferStatus.DONE.name -> strings.statusDone
        TransferStatus.PAUSED.name -> strings.statusPaused
        TransferStatus.CANCELLED.name -> strings.statusCancelled
        else -> strings.statusFailed
    }
    val statusBg = when (entry.status) {
        TransferStatus.DONE.name -> fastShareColors.pill
        TransferStatus.PAUSED.name -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.error.copy(alpha = 0.2f)
    }
    val statusFg = when (entry.status) {
        TransferStatus.DONE.name -> fastShareColors.onPill
        TransferStatus.PAUSED.name -> MaterialTheme.colorScheme.onSecondaryContainer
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
            .clickable(enabled = canInspect || !entry.localFilePath.isNullOrBlank(), onClick = onClick)
            .testTag("history_row_${entry.id}"),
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
            val mediaPath = entry.localFilePath
            if (isVisualMedia && mediaPath != null) {
                LocalPathThumbnail(
                    pathOrUri = mediaPath,
                    isVideo = entry.mimeType.startsWith("video/"),
                    contentDescription = entry.fileName,
                    fallbackIcon = if (isReceived) FastShareIcons.ArrowDownward else FastShareIcons.ArrowUpward,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
            } else {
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

            if (canRetry) {
                IconButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("retry_history_${entry.id}")
                ) {
                    Icon(
                        imageVector = FastShareIcons.Refresh,
                        contentDescription = stringResource(R.string.cd_retry_transfer),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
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
