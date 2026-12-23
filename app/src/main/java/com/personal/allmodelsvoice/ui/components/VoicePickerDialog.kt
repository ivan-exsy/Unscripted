package com.personal.allmodelsvoice.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.allmodelsvoice.voice.TtsVoiceOption

@Composable
fun VoicePickerDialog(
    selectedVoiceName: String,
    activeEngineName: String,
    voices: List<TtsVoiceOption>,
    onRefreshVoices: () -> Unit,
    onPreviewVoice: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onOpenSystemTtsSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    var filterText by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        onRefreshVoices()
    }

    val filtered = remember(voices, filterText) {
        val q = filterText.trim().lowercase()
        if (q.isEmpty()) voices
        else voices.filter {
            it.displayLabel.lowercase().contains(q) ||
                it.name.lowercase().contains(q) ||
                it.localeTag.lowercase().contains(q) ||
                (it.subtitle?.lowercase()?.contains(q) == true) ||
                (it.cloudModelId?.lowercase()?.contains(q) == true)
        }
    }

    val cloudVoices = remember(filtered) { filtered.filter { it.isCloud } }
    val localVoices = remember(filtered) { filtered.filterNot { it.isCloud } }
    val showSystemDefault = remember(filterText) {
        val q = filterText.trim().lowercase()
        q.isEmpty() || "system default".contains(q) || "free".contains(q) || "android".contains(q)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Speaking Voice", style = MaterialTheme.typography.titleLarge)
                IconButton(onClick = onRefreshVoices) {
                    Icon(Icons.Default.Refresh, contentDescription = "Reload voices")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 500.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Active: $activeEngineName. Tap Play to preview any voice, then tap a row to select.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = filterText,
                    onValueChange = { filterText = it },
                    placeholder = { Text("Filter (Fish, Hannah, Female, en-US)...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyColumn(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // 1. Fish S3-Pro (AllModels Expressive Cloud) — FIRST options at top of selector
                    if (cloudVoices.isNotEmpty()) {
                        item(key = "header_fish_s3_pro") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "fish/s3-pro • Expressive AI Voice (~\$0.32/hr)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        items(cloudVoices, key = { it.name }) { voice ->
                            VoiceRowItem(
                                voice = voice,
                                isSelected = voice.name == selectedVoiceName,
                                onPreview = { onPreviewVoice(voice.name) },
                                onSelect = {
                                    onSelectVoice(voice.name)
                                    onDismiss()
                                }
                            )
                        }
                    }

                    // 2. Free On-Device Voices section below
                    if (showSystemDefault || localVoices.isNotEmpty()) {
                        item(key = "divider_local") {
                            Column(modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)) {
                                if (cloudVoices.isNotEmpty()) {
                                    HorizontalDivider()
                                    Spacer(Modifier.height(6.dp))
                                }
                                Text(
                                    text = "Free On-Device Voices (\$0)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (showSystemDefault) {
                        item(key = "system_default_voice") {
                            val isSelected = selectedVoiceName.isBlank()
                            Surface(
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        onSelectVoice("")
                                        onDismiss()
                                    }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "System Default Voice",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium
                                        )
                                        Text(
                                            text = "Free Android built-in speech engine",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconButton(onClick = { onPreviewVoice("") }, modifier = Modifier.size(34.dp)) {
                                            Icon(
                                                Icons.Default.PlayArrow,
                                                contentDescription = "Preview default voice",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        if (isSelected) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = "Selected",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (localVoices.isNotEmpty()) {
                        items(localVoices, key = { it.name }) { voice ->
                            VoiceRowItem(
                                voice = voice,
                                isSelected = voice.name == selectedVoiceName,
                                onPreview = { onPreviewVoice(voice.name) },
                                onSelect = {
                                    onSelectVoice(voice.name)
                                    onDismiss()
                                }
                            )
                        }
                    } else if (cloudVoices.isEmpty() && !showSystemDefault) {
                        item(key = "no_matches") {
                            Text(
                                text = "No matching voices found. Clear the filter or install more packs below.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                OutlinedButton(
                    onClick = onOpenSystemTtsSettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Install More On-Device Voices (Android TTS)")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun VoiceRowItem(
    voice: TtsVoiceOption,
    isSelected: Boolean,
    onPreview: () -> Unit,
    onSelect: () -> Unit
) {
    Surface(
        color = when {
            isSelected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            voice.isCloud -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
            else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        },
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelect)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = voice.displayLabel,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (isSelected || voice.isCloud) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = voice.subtitle ?: voice.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onPreview,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = "Preview voice",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            if (isSelected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
