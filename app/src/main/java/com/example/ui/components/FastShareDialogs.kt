package com.example.ui.components

import android.util.Patterns
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.widthIn
import com.example.ui.theme.FastShareIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R
import com.example.data.local.FileManagerHelper
import com.example.data.local.SavedPeerEntity
import com.example.data.local.TransferHistoryEntity
import com.example.model.AppLanguage
import com.example.model.FastShareStrings
import com.example.model.FormatUtils
import com.example.model.NearbyDevice
import com.example.model.ReceivedTextMessage
import com.example.model.ShareTab
import com.example.model.ThemeMode
import com.example.model.TransferCompleteSummary
import com.example.model.TransferDirection
import com.example.model.TransferStatus
import com.example.model.UserSettings
import com.example.model.stringsFor
import com.example.network.LocalShareServer
import com.example.network.NetworkConnectivityStatus
import com.example.network.NetworkUtils
import com.example.reliability.DiagnosticEvent
import com.example.reliability.DiagnosticSeverity
import com.example.ui.theme.LocalFastShareColors
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsModalDialog(
    currentSettings: UserSettings,
    onPickSaveFolder: () -> Unit,
    onResetSaveFolder: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (UserSettings) -> Unit,
    savedPeers: List<SavedPeerEntity> = emptyList(),
    onRemoveSavedPeer: (String) -> Unit = {},
    diagnosticEvents: List<DiagnosticEvent> = emptyList(),
    onClearDiagnostics: () -> Unit = {}
) {
    var draftName by remember(currentSettings.deviceName) { mutableStateOf(currentSettings.deviceName) }
    var draftLanguage by remember(currentSettings.language) { mutableStateOf(currentSettings.language) }
    var draftAutoAccept by remember(currentSettings.autoAccept) { mutableStateOf(currentSettings.autoAccept) }
    var draftFeedbackAlerts by remember(currentSettings.feedbackAlertsEnabled) {
        mutableStateOf(currentSettings.feedbackAlertsEnabled)
    }
    var draftTrustedDevices by remember(currentSettings.trustedDevices) {
        mutableStateOf(currentSettings.trustedDevices)
    }
    var draftThemeMode by remember(currentSettings.themeMode) { mutableStateOf(currentSettings.themeMode) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }

    val dialogStrings = stringsFor(draftLanguage)
    val fastShareColors = LocalFastShareColors.current

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 540.dp)
                .padding(horizontal = 18.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Row(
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
                            imageVector = FastShareIcons.Settings,
                            contentDescription = null,
                            tint = fastShareColors.onPill,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = dialogStrings.settingsTitle,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                // Identity, Language & System/Dark/Light Theme card
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = fastShareColors.card,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = draftName,
                            onValueChange = { draftName = it.take(32) },
                            label = { Text(dialogStrings.deviceNameLabel) },
                            singleLine = true,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_device_name_input")
                        )

                        Text(
                            text = dialogStrings.languageLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        val chipColors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = fastShareColors.pill,
                            selectedLabelColor = fastShareColors.onPill,
                            containerColor = fastShareColors.cardHigh,
                            labelColor = MaterialTheme.colorScheme.onSurface
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilterChip(
                                selected = draftLanguage == AppLanguage.GUJARATI,
                                onClick = { draftLanguage = AppLanguage.GUJARATI },
                                label = { Text("ગુજરાતી") },
                                shape = CircleShape,
                                colors = chipColors,
                                modifier = Modifier.testTag("settings_lang_gu_chip")
                            )
                            FilterChip(
                                selected = draftLanguage == AppLanguage.ENGLISH,
                                onClick = { draftLanguage = AppLanguage.ENGLISH },
                                label = { Text("English") },
                                shape = CircleShape,
                                colors = chipColors,
                                modifier = Modifier.testTag("settings_lang_en_chip")
                            )
                        }

                        Text(
                            text = dialogStrings.appearanceLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            FilterChip(
                                selected = draftThemeMode == ThemeMode.SYSTEM,
                                onClick = { draftThemeMode = ThemeMode.SYSTEM },
                                label = { Text(dialogStrings.systemThemeLabel, maxLines = 1) },
                                shape = CircleShape,
                                colors = chipColors,
                                modifier = Modifier.testTag("settings_theme_system_chip")
                            )
                            FilterChip(
                                selected = draftThemeMode == ThemeMode.DARK,
                                onClick = { draftThemeMode = ThemeMode.DARK },
                                label = { Text(dialogStrings.darkModeLabel, maxLines = 1) },
                                shape = CircleShape,
                                colors = chipColors,
                                modifier = Modifier.testTag("settings_theme_dark_chip")
                            )
                            FilterChip(
                                selected = draftThemeMode == ThemeMode.LIGHT,
                                onClick = { draftThemeMode = ThemeMode.LIGHT },
                                label = { Text(dialogStrings.lightModeLabel, maxLines = 1) },
                                shape = CircleShape,
                                colors = chipColors,
                                modifier = Modifier.testTag("settings_theme_light_chip")
                            )
                        }
                    }
                }

                // File Save Folder Path Selector Card (SAF)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = fastShareColors.card,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = dialogStrings.saveFolderLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )

                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = fastShareColors.cardHigh,
                            border = BorderStroke(1.dp, fastShareColors.innerOutline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.FolderOpen,
                                    contentDescription = stringResource(R.string.cd_choose_save_folder),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = currentSettings.saveFolderDisplayPath
                                        ?: dialogStrings.defaultSaveFolder,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalButton(
                                onClick = onPickSaveFolder,
                                shape = CircleShape,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = fastShareColors.pill,
                                    contentColor = fastShareColors.onPill
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("settings_choose_folder_button")
                            ) {
                                Icon(
                                    imageVector = FastShareIcons.FolderOpen,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text(dialogStrings.chooseFolderAction, maxLines = 1)
                            }

                            if (!currentSettings.saveFolderUri.isNullOrBlank()) {
                                TextButton(
                                    onClick = onResetSaveFolder,
                                    modifier = Modifier.testTag("settings_reset_folder_button")
                                ) {
                                    Text(dialogStrings.resetDefaultAction)
                                }
                            }
                        }
                    }
                }

                // Essential Transfer Preference card (Auto-Optimization & Turbo run automatically in background)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = fastShareColors.card,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingsSwitchRow(
                            title = dialogStrings.autoAcceptTitle,
                            subtitle = dialogStrings.autoAcceptSubtitle,
                            checked = draftAutoAccept,
                            onCheckedChange = { draftAutoAccept = it },
                            testTag = "settings_auto_accept_switch"
                        )
                        SettingsSwitchRow(
                            title = dialogStrings.feedbackAlertsTitle,
                            subtitle = dialogStrings.feedbackAlertsSubtitle,
                            checked = draftFeedbackAlerts,
                            onCheckedChange = { draftFeedbackAlerts = it },
                            testTag = "settings_feedback_alerts_switch"
                        )
                    }
                }

                // Trusted Devices Management card
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = fastShareColors.card,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = dialogStrings.trustedDevicesLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        if (draftTrustedDevices.isEmpty()) {
                            Text(
                                text = dialogStrings.trustedDevicesEmpty,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                draftTrustedDevices.sorted().forEach { name ->
                                    Surface(
                                        shape = CircleShape,
                                        color = fastShareColors.pill,
                                        border = BorderStroke(1.dp, fastShareColors.innerOutline)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = FastShareIcons.Star,
                                                contentDescription = null,
                                                tint = fastShareColors.onPill,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Text(
                                                text = name,
                                                style = MaterialTheme.typography.labelMedium,
                                                color = fastShareColors.onPill,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            IconButton(
                                                onClick = { draftTrustedDevices = draftTrustedDevices - name },
                                                modifier = Modifier.testTag("remove_trusted_${name}")
                                            ) {
                                                Icon(
                                                    imageVector = FastShareIcons.Close,
                                                    contentDescription = dialogStrings.untrustDeviceAction,
                                                    tint = fastShareColors.onPill,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Saved Devices history card (Module B3)
                if (savedPeers.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = fastShareColors.card,
                        border = BorderStroke(1.dp, fastShareColors.innerOutline)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = dialogStrings.savedDevicesLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            savedPeers.take(6).forEach { peer ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = peer.deviceName,
                                            style = MaterialTheme.typography.titleSmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val modelSuffix = if (peer.deviceModel.isNotBlank()) " • ${peer.deviceModel}" else ""
                                        Text(
                                            text = "${peer.ipAddress}$modelSuffix",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveSavedPeer(peer.ipAddress) },
                                        modifier = Modifier.testTag("remove_saved_peer_${peer.ipAddress}")
                                    ) {
                                        Icon(
                                            imageVector = FastShareIcons.Close,
                                            contentDescription = dialogStrings.removeSavedDeviceAction,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Collapsible Diagnostics Log card (Module G5 — secret-redacted)
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = fastShareColors.card,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${dialogStrings.diagnosticsLabel} (${diagnosticEvents.size})",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (showDiagnostics && diagnosticEvents.isNotEmpty()) {
                                    TextButton(
                                        onClick = onClearDiagnostics,
                                        modifier = Modifier.testTag("clear_diagnostics_button")
                                    ) {
                                        Text(dialogStrings.clearDiagnosticsAction)
                                    }
                                }
                                TextButton(
                                    onClick = { showDiagnostics = !showDiagnostics },
                                    modifier = Modifier.testTag("settings_diagnostics_toggle")
                                ) {
                                    Text(if (showDiagnostics) dialogStrings.hideWebPinAction else dialogStrings.openLinkChip)
                                }
                            }
                        }
                        if (showDiagnostics) {
                            if (diagnosticEvents.isEmpty()) {
                                Text(
                                    text = dialogStrings.diagnosticsEmpty,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 180.dp)
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    diagnosticEvents.take(25).forEach { ev ->
                                        val sevColor = when (ev.severity) {
                                            DiagnosticSeverity.ERROR -> MaterialTheme.colorScheme.error
                                            DiagnosticSeverity.WARN -> MaterialTheme.colorScheme.tertiary
                                            DiagnosticSeverity.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
                                        }
                                        Text(
                                            text = "[${ev.category.name}] ${ev.code}: ${ev.message}",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                            color = sevColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("settings_cancel_button")
                    ) {
                        Text(dialogStrings.cancelAction)
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Button(
                        onClick = {
                            onSave(
                                currentSettings.copy(
                                    deviceName = draftName.trim(),
                                    language = draftLanguage,
                                    autoAccept = draftAutoAccept,
                                    themeMode = draftThemeMode,
                                    trustedDevices = draftTrustedDevices,
                                    feedbackAlertsEnabled = draftFeedbackAlerts
                                )
                            )
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("settings_save_button")
                    ) {
                        Text(dialogStrings.saveAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}

@Composable
fun ManualConnectDialog(
    strings: FastShareStrings,
    hasSelectedFiles: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (ip: String, port: String, pin: String) -> Unit
) {
    var ip by remember { mutableStateOf("") }
    var port by remember { mutableStateOf(LocalShareServer.PREFERRED_TCP_PORT.toString()) }
    val fastShareColors = LocalFastShareColors.current

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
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
                            imageVector = FastShareIcons.AddLink,
                            contentDescription = null,
                            tint = fastShareColors.onPill
                        )
                    }
                    Text(
                        text = strings.manualConnectTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                OutlinedTextField(
                    value = ip,
                    onValueChange = { ip = it },
                    label = { Text(strings.ipAddressLabel) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_ip_input")
                )

                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5) },
                    label = { Text(strings.portLabel) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("manual_port_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(strings.cancelAction)
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Button(
                        onClick = { onConfirm(ip, port, "") },
                        shape = CircleShape,
                        modifier = Modifier.testTag("manual_connect_submit_button")
                    ) {
                        Text(
                            if (hasSelectedFiles) {
                                strings.connectAndSend
                            } else {
                                strings.addDeviceAction
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun PinEntryDialog(
    device: NearbyDevice,
    strings: FastShareStrings,
    onDismiss: () -> Unit,
    onConfirmPin: (String) -> Unit
) {
    var pin by remember { mutableStateOf("") }
    val fastShareColors = LocalFastShareColors.current

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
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
                            imageVector = FastShareIcons.Lock,
                            contentDescription = null,
                            tint = fastShareColors.onPill
                        )
                    }
                    Column {
                        Text(
                            text = strings.enterPinDialogTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${device.name} • ${device.ipAddress}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    text = strings.enterPinPrompt,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it.filter(Char::isDigit).take(4) },
                    label = { Text(strings.pinLabel) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("peer_pin_input")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(strings.cancelAction)
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Button(
                        onClick = { onConfirmPin(pin) },
                        enabled = pin.length == 4,
                        shape = CircleShape,
                        modifier = Modifier.testTag("confirm_pin_send_button")
                    ) {
                        Text(strings.sendAction)
                    }
                }
            }
        }
    }
}

@Composable
fun ClearHistoryConfirmDialog(
    strings: FastShareStrings,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.clearHistoryTitle) },
        text = { Text(strings.clearHistoryMessage) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = CircleShape,
                modifier = Modifier.testTag("confirm_clear_history_button")
            ) {
                Text(strings.clearAction)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancelAction)
            }
        }
    )
}

@Composable
fun ConnectivityPromptDialog(
    connectivityStatus: NetworkConnectivityStatus,
    strings: FastShareStrings,
    selectedTab: ShareTab = ShareTab.RECEIVE,
    onEnableWifi: () -> Unit,
    onEnableHotspot: () -> Unit,
    onDismiss: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    val recommendHotspotOnly = selectedTab == ShareTab.RECEIVE
    val showWifiOption = !recommendHotspotOnly && connectivityStatus.needsWifiPrompt
    val showHotspotOption = recommendHotspotOnly && connectivityStatus.needsHotspotPrompt

    val promptTitle = when {
        showHotspotOption -> strings.hotspotOnlyPromptTitle
        else -> strings.wifiOnlyPromptTitle
    }
    val promptBody = when {
        showHotspotOption -> strings.hotspotOnlyPromptBody
        else -> strings.wifiOnlyPromptBody
    }
    val wifiButtonLabel = if (connectivityStatus.isWifiEnabled) {
        strings.connectWifiAction
    } else {
        strings.enableWifiAction
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(fastShareColors.pill),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (!showWifiOption && showHotspotOption) {
                                FastShareIcons.WifiTethering
                            } else {
                                FastShareIcons.WifiOff
                            },
                            contentDescription = null,
                            tint = fastShareColors.onPill,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Text(
                        text = promptTitle,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Text(
                    text = promptBody,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (showWifiOption) {
                    Button(
                        onClick = onEnableWifi,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("prompt_enable_wifi_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Wifi,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(wifiButtonLabel)
                    }
                }

                if (showHotspotOption) {
                    if (showWifiOption) {
                        FilledTonalButton(
                            onClick = onEnableHotspot,
                            shape = CircleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = fastShareColors.pill,
                                contentColor = fastShareColors.onPill
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("prompt_enable_hotspot_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.WifiTethering,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(strings.enableHotspotAction)
                        }
                    } else {
                        Button(
                            onClick = onEnableHotspot,
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("prompt_enable_hotspot_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.WifiTethering,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(strings.enableHotspotAction)
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("prompt_connectivity_later_button")
                    ) {
                        Text(strings.laterAction)
                    }
                }
            }
        }
    }
}

@Composable
fun TransferCompleteDialog(
    summary: TransferCompleteSummary,
    strings: FastShareStrings,
    onViewHistory: () -> Unit,
    onDismiss: () -> Unit,
    onRetryFailed: (() -> Unit)? = null
) {
    val fastShareColors = LocalFastShareColors.current
    val doneCount = summary.succeededCount
    val countLabel = when (summary.direction) {
        TransferDirection.SENT -> if (doneCount == 1) strings.fileSentSummaryLabel else strings.filesSentSummaryLabel
        TransferDirection.RECEIVED -> if (doneCount == 1) strings.fileReceivedSummaryLabel else strings.filesReceivedSummaryLabel
    }
    val summaryMeta = buildString {
        append("$doneCount $countLabel • ${FormatUtils.formatFileSize(summary.totalBytes)}")
        if (summary.averageSpeedBytesPerSec > 0L) {
            append(" • ${FormatUtils.formatSpeed(summary.averageSpeedBytesPerSec)}")
        }
    }
    val canRetryFailed = onRetryFailed != null &&
        summary.direction == TransferDirection.SENT &&
        summary.failedCount > 0 &&
        summary.files.any { it.status != TransferStatus.DONE && !it.sourceUri.isNullOrBlank() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 500.dp)
                .padding(horizontal = 18.dp)
                .testTag("transfer_complete_dialog"),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(fastShareColors.success.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Check,
                            contentDescription = null,
                            tint = fastShareColors.success,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.transferCompleteTitle,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = summary.peerName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = fastShareColors.pill,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = summaryMeta,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontFamily = MonoFontFamily,
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = fastShareColors.onPill,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }

                if (summary.failedCount > 0) {
                    Text(
                        text = strings.someFilesFailedNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                // Scrollable complete file list so all transferred files (even 10+) are fully visible
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    summary.files.forEachIndexed { index, item ->
                        val isDone = item.status == TransferStatus.DONE
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = fastShareColors.cardHigh,
                            border = BorderStroke(1.dp, fastShareColors.innerOutline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isDone) {
                                                fastShareColors.success.copy(alpha = 0.16f)
                                            } else {
                                                MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (isDone) FastShareIcons.Check else FastShareIcons.Close,
                                        contentDescription = null,
                                        tint = if (isDone) fastShareColors.success else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${index + 1}. ${item.fileName}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = FormatUtils.formatFileSize(item.sizeBytes),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Surface(
                                    shape = CircleShape,
                                    color = if (isDone) {
                                        fastShareColors.pill
                                    } else {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
                                    }
                                ) {
                                    Text(
                                        text = when (item.status) {
                                            TransferStatus.DONE -> strings.statusDone
                                            TransferStatus.PAUSED -> strings.statusPaused
                                            TransferStatus.CANCELLED -> strings.statusCancelled
                                            TransferStatus.FAILED -> strings.statusFailed
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isDone) fastShareColors.onPill else MaterialTheme.colorScheme.error,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                if (canRetryFailed) {
                    OutlinedButton(
                        onClick = onRetryFailed,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("transfer_complete_retry_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(strings.retryFailedAction)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalButton(
                        onClick = onViewHistory,
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.pill,
                            contentColor = fastShareColors.onPill
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfer_complete_view_history_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.History,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = strings.viewHistoryAction,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = onDismiss,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("transfer_complete_done_button")
                    ) {
                        Text(
                            text = strings.doneAction,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextShareDialog(
    strings: FastShareStrings,
    nearbyDevices: List<NearbyDevice>,
    clipboardText: String?,
    onDismiss: () -> Unit,
    onOpenManualConnect: () -> Unit,
    onSendText: (String, NearbyDevice) -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    var text by remember { mutableStateOf("") }
    var selectedDeviceId by remember(nearbyDevices) {
        mutableStateOf(nearbyDevices.firstOrNull()?.id)
    }
    val selectedDevice = nearbyDevices.firstOrNull { it.id == selectedDeviceId } ?: nearbyDevices.firstOrNull()

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 500.dp)
                .padding(horizontal = 18.dp)
                .testTag("text_share_dialog"),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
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
                            imageVector = FastShareIcons.Chat,
                            contentDescription = null,
                            tint = fastShareColors.onPill,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = strings.shareTextDialogTitle,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(32_000) },
                    placeholder = { Text(strings.textMessagePlaceholder) },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("text_share_input")
                )

                if (!clipboardText.isNullOrBlank()) {
                    FilledTonalButton(
                        onClick = { text = clipboardText.take(32_000) },
                        shape = CircleShape,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = fastShareColors.cardHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        modifier = Modifier.testTag("text_share_paste_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(strings.pasteAction)
                    }
                }

                if (nearbyDevices.isNotEmpty()) {
                    Text(
                        text = strings.sendToDeviceLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val chipColors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = fastShareColors.pill,
                            selectedLabelColor = fastShareColors.onPill,
                            containerColor = fastShareColors.cardHigh,
                            labelColor = MaterialTheme.colorScheme.onSurface
                        )
                        nearbyDevices.forEach { device ->
                            FilterChip(
                                selected = selectedDevice?.id == device.id,
                                onClick = { selectedDeviceId = device.id },
                                label = { Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                shape = CircleShape,
                                colors = chipColors,
                                modifier = Modifier.testTag("text_target_${device.ipAddress}")
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = fastShareColors.cardHigh,
                        border = BorderStroke(1.dp, fastShareColors.innerOutline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = strings.selectDeviceFirstNotice,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            TextButton(
                                onClick = {
                                    onDismiss()
                                    onOpenManualConnect()
                                }
                            ) {
                                Text(strings.ipShortAction)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("text_share_cancel_button")
                    ) {
                        Text(strings.cancelAction)
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Button(
                        onClick = {
                            val target = selectedDevice ?: return@Button
                            onSendText(text, target)
                        },
                        enabled = text.isNotBlank() && selectedDevice != null,
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier.testTag("text_share_send_button")
                    ) {
                        Text(strings.sendAction)
                    }
                }
            }
        }
    }
}

@Composable
fun ReceivedTextDialog(
    message: ReceivedTextMessage,
    strings: FastShareStrings,
    onCopyText: (String) -> Unit,
    onOpenUrl: ((String) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val fastShareColors = LocalFastShareColors.current
    val firstUrl = remember(message.text) {
        val trimmed = message.text.trim()
        val matcher = Patterns.WEB_URL.matcher(trimmed)
        if (matcher.find()) {
            val found = matcher.group().orEmpty()
            if (found.startsWith("http://", ignoreCase = true) ||
                found.startsWith("https://", ignoreCase = true)
            ) {
                found
            } else {
                null
            }
        } else {
            null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 500.dp)
                .padding(horizontal = 18.dp)
                .testTag("received_text_dialog"),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(fastShareColors.pill),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = FastShareIcons.Chat,
                            contentDescription = null,
                            tint = fastShareColors.onPill,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.receivedTextTitle,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = message.senderName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                ) {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (firstUrl != null && onOpenUrl != null) {
                        FilledTonalButton(
                            onClick = { onOpenUrl(firstUrl) },
                            shape = CircleShape,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = fastShareColors.pill,
                                contentColor = fastShareColors.onPill
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("received_text_open_url_button")
                        ) {
                            Icon(
                                imageVector = FastShareIcons.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.size(6.dp))
                            Text(strings.openUrlAction, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Button(
                        onClick = {
                            onCopyText(message.text)
                            onDismiss()
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("received_text_copy_button")
                    ) {
                        Icon(
                            imageVector = FastShareIcons.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(strings.copyTextAction, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("received_text_close_button")
                    ) {
                        Text(strings.doneAction)
                    }
                }
            }
        }
    }
}

@Composable
fun FileDetailsDialog(
    entry: TransferHistoryEntity,
    strings: FastShareStrings,
    isGujarati: Boolean,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    onRequestRename: () -> Unit,
    onRequestDeleteFile: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val fastShareColors = LocalFastShareColors.current
    val fileExists = remember(entry.localFilePath) {
        FileManagerHelper.doesEntryFileExist(context, entry.localFilePath)
    }
    val formattedDate = remember(entry.timestamp) {
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(entry.timestamp))
    }
    val resolvedMime = remember(entry.fileName, entry.mimeType) {
        NetworkUtils.resolveMimeTypeForFileName(entry.fileName, entry.mimeType)
    }
    val locationText = remember(entry.localFilePath, isGujarati) {
        FileManagerHelper.buildDisplayLocation(entry.localFilePath, isGujarati)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 500.dp)
                .padding(horizontal = 18.dp)
                .testTag("file_details_dialog"),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val localPath = entry.localFilePath
                    val isVisual = !localPath.isNullOrBlank() &&
                        (resolvedMime.startsWith("image/") || resolvedMime.startsWith("video/"))
                    if (isVisual && fileExists && localPath != null) {
                        LocalPathThumbnail(
                            pathOrUri = localPath,
                            isVideo = resolvedMime.startsWith("video/"),
                            contentDescription = entry.fileName,
                            fallbackIcon = FastShareIcons.Description,
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(fastShareColors.pill),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = FastShareIcons.Description,
                                contentDescription = stringResource(R.string.cd_file_details),
                                tint = fastShareColors.onPill,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = strings.fileDetailsTitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = entry.fileName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = fastShareColors.cardHigh,
                    border = BorderStroke(1.dp, fastShareColors.innerOutline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        FileDetailLine(strings.fileSizeLabel, FormatUtils.formatFileSize(entry.sizeBytes))
                        FileDetailLine(strings.fileTypeLabel, resolvedMime)
                        FileDetailLine(strings.fileDateLabel, formattedDate)
                        FileDetailLine(strings.fileLocationLabel, locationText)
                    }
                }

                if (!fileExists) {
                    Text(
                        text = strings.fileMissingNotice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("file_details_missing_notice")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onOpen,
                        enabled = fileExists,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("file_detail_open_button")
                    ) {
                        Text(strings.openFileAction, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledTonalButton(
                        onClick = onShare,
                        enabled = fileExists,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("file_detail_share_button")
                    ) {
                        Text(strings.shareFileAction, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onRequestRename,
                        enabled = fileExists,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("file_detail_rename_button")
                    ) {
                        Text(strings.renameFileAction, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    OutlinedButton(
                        onClick = onRequestDeleteFile,
                        enabled = fileExists,
                        shape = CircleShape,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("file_detail_delete_button")
                    ) {
                        Text(
                            text = strings.deleteFileAction,
                            color = if (fileExists) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(strings.doneAction)
                    }
                }
            }
        }
    }
}

@Composable
private fun FileDetailLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 12.dp)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun RenameFileDialog(
    entry: TransferHistoryEntity,
    strings: FastShareStrings,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var draftName by remember(entry.id, entry.fileName) { mutableStateOf(entry.fileName) }
    val fastShareColors = LocalFastShareColors.current

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(fastShareColors.cardBorderWidth, fastShareColors.subtleOutline)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = strings.renameFileAction,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(160) },
                    label = { Text(strings.renameFilePrompt) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("rename_file_input")
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(strings.cancelAction)
                    }
                    Spacer(modifier = Modifier.size(8.dp))
                    Button(
                        onClick = { onConfirm(draftName) },
                        enabled = draftName.trim().isNotBlank(),
                        shape = CircleShape,
                        modifier = Modifier.testTag("rename_file_confirm_button")
                    ) {
                        Text(strings.saveAction)
                    }
                }
            }
        }
    }
}

@Composable
fun DeleteFileConfirmDialog(
    entry: TransferHistoryEntity,
    strings: FastShareStrings,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val messageBody = if (entry.direction.equals("SENT", ignoreCase = true)) {
        strings.deleteSentFileConfirmMessage
    } else {
        strings.deleteFileConfirmMessage
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.deleteFileConfirmTitle) },
        text = { Text("${entry.fileName}\n\n$messageBody") },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                modifier = Modifier.testTag("delete_file_confirm_button")
            ) {
                Text(strings.deleteFileAction)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancelAction)
            }
        }
    )
}
