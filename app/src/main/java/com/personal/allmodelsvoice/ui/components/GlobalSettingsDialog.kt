package com.personal.allmodelsvoice.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.allmodelsvoice.data.GlobalSettings
import com.personal.allmodelsvoice.network.AllModelsDefaults
import com.personal.allmodelsvoice.network.CreditsData
import com.personal.allmodelsvoice.network.ReasoningEffort
import com.personal.allmodelsvoice.network.RoutingPreset
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlobalSettingsDialog(
    settings: GlobalSettings,
    activeChatModelId: String,
    activeChatSystemPrompt: String,
    activeTtsEngine: String,
    backgroundSessionActive: Boolean,
    credits: CreditsData?,
    isCheckingCredits: Boolean,
    creditsError: String?,
    onOpenSystemPrompt: () -> Unit,
    onOpenBilling: () -> Unit,
    onOpenModelSelector: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onToggleBackgroundHandsFree: (Boolean) -> Unit,
    onOpenBatterySettings: () -> Unit,
    onRefreshCredits: () -> Unit,
    onOpenSystemTtsSettings: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (GlobalSettings) -> Unit
) {
    var apiKey by remember(settings) { mutableStateOf(settings.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var defaultSystemPrompt by remember(settings) { mutableStateOf(settings.defaultSystemPrompt) }
    var defaultRouting by remember(settings) { mutableStateOf(settings.defaultRoutingPreset) }
    var defaultCustomOrder by remember(settings) { mutableStateOf(settings.defaultCustomProviderOrder) }
    var defaultZdr by remember(settings) { mutableStateOf(settings.defaultZdrOnly) }
    var defaultFallbacks by remember(settings) { mutableStateOf(settings.defaultAllowFallbacks) }
    var defaultReasoning by remember(settings) { mutableStateOf(settings.defaultReasoningEffort) }
    var defaultTemp by remember(settings) { mutableFloatStateOf(settings.defaultTemperature) }
    var defaultSpeechRate by remember(settings) { mutableFloatStateOf(settings.defaultSpeechRate) }
    var ttsPitch by remember(settings) { mutableFloatStateOf(settings.ttsPitch) }
    var defaultHandsFree by remember(settings) { mutableStateOf(settings.defaultHandsFreeLoop) }
    var sttLanguage by remember(settings) { mutableStateOf(settings.sttLanguageTag) }
    var preferOfflineStt by remember(settings) { mutableStateOf(settings.preferOfflineStt) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 530.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Quick navigation cards: Voice (picker), System Prompt, Model Selector, Billing
                SettingsActionCard(
                    icon = Icons.Default.RecordVoiceOver,
                    title = "Voice (Picker)",
                    subtitle = settings.ttsVoiceName.ifBlank { "System default ($activeTtsEngine) • Female / Male" },
                    trailingIcon = Icons.Default.ChevronRight,
                    onClick = onOpenVoicePicker
                )

                SettingsActionCard(
                    icon = Icons.Default.Tune,
                    title = "System Prompt",
                    subtitle = activeChatSystemPrompt.ifBlank { "Tap to configure this thread's system prompt" },
                    trailingIcon = Icons.Default.ChevronRight,
                    onClick = onOpenSystemPrompt
                )

                SettingsActionCard(
                    icon = Icons.Default.Memory,
                    title = "Model Selector (allmodels.io)",
                    subtitle = activeChatModelId.ifBlank { settings.defaultModel },
                    trailingIcon = Icons.Default.ChevronRight,
                    onClick = onOpenModelSelector
                )

                SettingsActionCard(
                    icon = Icons.Default.AccountBalanceWallet,
                    title = "Billing & Credits",
                    subtitle = when {
                        isCheckingCredits -> "Checking balance..."
                        credits != null -> "Balance: \$${String.format(Locale.US, "%.4f", credits.remainingUsd)} USD • Open dash.allmodels.io/billing"
                        else -> "Open dash.allmodels.io/billing"
                    },
                    trailingIcon = Icons.AutoMirrored.Filled.OpenInNew,
                    onClick = onOpenBilling
                )

                HorizontalDivider()

                // 2. API Key & Live Balance Check
                Text(
                    text = "AllModels API Key",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    label = { Text("API Key (stored encrypted)") },
                    placeholder = { Text("am_...") },
                    singleLine = true,
                    visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showApiKey = !showApiKey }) {
                            Icon(
                                imageVector = if (showApiKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle API key visibility"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = creditsError ?: "Direct calls to api.allmodels.io/oai",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (creditsError != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            onSave(settings.copy(apiKey = apiKey.trim()))
                            onRefreshCredits()
                        },
                        enabled = !isCheckingCredits && apiKey.isNotBlank()
                    ) {
                        Text("Check Balance")
                    }
                }

                HorizontalDivider()

                // 3. Speech & Voice Tuning
                Text(
                    text = "Voice & Speech Tuning (\$0 On-Device)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                Column {
                    Text(
                        text = "Default Speech Speed: ${String.format(Locale.US, "%.2fx", defaultSpeechRate)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = defaultSpeechRate,
                        onValueChange = { defaultSpeechRate = it },
                        valueRange = 0.7f..1.6f
                    )
                }

                Column {
                    Text(
                        text = "Voice Pitch: ${String.format(Locale.US, "%.2fx", ttsPitch)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = ttsPitch,
                        onValueChange = { ttsPitch = it },
                        valueRange = 0.75f..1.35f
                    )
                }

                OutlinedButton(
                    onClick = onOpenSystemTtsSettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Android System TTS Engine Settings")
                }

                OutlinedTextField(
                    value = sttLanguage,
                    onValueChange = { sttLanguage = it },
                    label = { Text("Speech Recognition Language (optional)") },
                    placeholder = { Text("Blank = device default (e.g. en-US)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                SettingSwitchRow(
                    title = "Background Hands-Free Mode",
                    subtitle = if (backgroundSessionActive) {
                        "Active — voice stays live while other apps are open (see notification)"
                    } else {
                        "Run a microphone foreground service with notification controls"
                    },
                    checked = backgroundSessionActive || settings.backgroundHandsFreeEnabled,
                    onCheckedChange = { enabled -> onToggleBackgroundHandsFree(enabled) }
                )

                OutlinedButton(
                    onClick = onOpenBatterySettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("App Battery Settings (Set Unrestricted)")
                }

                SettingSwitchRow(
                    title = "Prefer offline speech recognition",
                    subtitle = "Use downloaded on-device Android speech pack when available",
                    checked = preferOfflineStt,
                    onCheckedChange = { preferOfflineStt = it }
                )

                HorizontalDivider()

                // 4. Routing & Defaults for New Chats
                Text(
                    text = "Routing & Defaults for New Chats",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                OutlinedTextField(
                    value = defaultSystemPrompt,
                    onValueChange = { defaultSystemPrompt = it },
                    label = { Text("Default System Prompt") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    RoutingPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = defaultRouting == preset,
                            onClick = { defaultRouting = preset },
                            label = { Text(preset.label) }
                        )
                    }
                }

                if (defaultRouting == RoutingPreset.CUSTOM) {
                    OutlinedTextField(
                        value = defaultCustomOrder,
                        onValueChange = { defaultCustomOrder = it },
                        label = { Text("Default Provider Order") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SettingSwitchRow(
                    title = "Zero Data Retention (ZDR) only",
                    subtitle = "Enforce ZDR providers on all new chats",
                    checked = defaultZdr,
                    onCheckedChange = { defaultZdr = it }
                )

                SettingSwitchRow(
                    title = "Automatic provider failover",
                    subtitle = "Automatically fall back on provider errors",
                    checked = defaultFallbacks,
                    onCheckedChange = { defaultFallbacks = it }
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ReasoningEffort.entries.forEach { level ->
                        FilterChip(
                            selected = defaultReasoning == level.apiValue,
                            onClick = { defaultReasoning = level.apiValue },
                            label = { Text(level.label) }
                        )
                    }
                }

                Column {
                    Text(
                        text = "Default Temperature: ${String.format(Locale.US, "%.2f", defaultTemp)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = defaultTemp,
                        onValueChange = { defaultTemp = it },
                        valueRange = 0f..1.5f
                    )
                }

                SettingSwitchRow(
                    title = "Default hands-free loop",
                    subtitle = "Auto-listen after AI finishes speaking on new chats",
                    checked = defaultHandsFree,
                    onCheckedChange = { defaultHandsFree = it }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        settings.copy(
                            apiKey = apiKey.trim(),
                            defaultSystemPrompt = defaultSystemPrompt.trim(),
                            defaultModel = settings.defaultModel.ifBlank { AllModelsDefaults.DEFAULT_MODEL },
                            defaultRoutingPreset = defaultRouting,
                            defaultCustomProviderOrder = defaultCustomOrder.trim(),
                            defaultZdrOnly = defaultZdr,
                            defaultAllowFallbacks = defaultFallbacks,
                            defaultReasoningEffort = defaultReasoning,
                            defaultTemperature = defaultTemp,
                            defaultSpeechRate = defaultSpeechRate,
                            ttsPitch = ttsPitch,
                            defaultHandsFreeLoop = defaultHandsFree,
                            sttLanguageTag = sttLanguage.trim(),
                            preferOfflineStt = preferOfflineStt
                        )
                    )
                    onDismiss()
                }
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
private fun SettingsActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingIcon: ImageVector,
    onClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}
