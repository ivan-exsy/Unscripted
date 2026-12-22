package com.personal.allmodelsvoice.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.personal.allmodelsvoice.data.ChatSessionEntity
import com.personal.allmodelsvoice.network.AllModelsDefaults
import com.personal.allmodelsvoice.network.ReasoningEffort
import com.personal.allmodelsvoice.network.RoutingPreset
import java.util.Locale

private data class PromptTemplate(val label: String, val prompt: String)

private val PROMPT_TEMPLATES = listOf(
    PromptTemplate(
        label = "Concise Voice",
        prompt = AllModelsDefaults.DEFAULT_SYSTEM_PROMPT
    ),
    PromptTemplate(
        label = "Casual Partner",
        prompt = "You are a warm, candid, witty conversation partner speaking over voice. " +
            "Keep replies natural, brief, and conversational—usually 1 to 3 sentences—with no markdown or bullet lists."
    ),
    PromptTemplate(
        label = "Brainstorming",
        prompt = "You are a sharp brainstorming partner over voice. Ask focused follow-up questions, " +
            "challenge assumptions constructively, and speak in concise plain sentences without markdown."
    ),
    PromptTemplate(
        label = "Deep Dive",
        prompt = "You are a knowledgeable explainer speaking aloud. Be thorough yet clear, " +
            "structure ideas verbally using natural transitions, and avoid markdown or symbols."
    )
)

private val MODEL_SHORTCUTS = listOf(
    "Latest Flash" to "deepseek/deepseek-v4.1-flash-abliterated",
    "1214 Pin" to "deepseek/deepseek-v4.1-flash-1214-abliterated",
    "1017 Pin" to "deepseek/deepseek-v4.1-flash-1017-abliterated"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatSettingsDialog(
    initialSession: ChatSessionEntity,
    isNewChat: Boolean,
    onDismiss: () -> Unit,
    onSave: (ChatSessionEntity) -> Unit,
    onSaveAsDefaultPrompt: ((String) -> Unit)? = null,
    onClearMessages: (() -> Unit)? = null
) {
    var title by remember(initialSession) { mutableStateOf(initialSession.title) }
    var systemPrompt by remember(initialSession) { mutableStateOf(initialSession.systemPrompt) }
    var saveAsDefaultPrompt by remember { mutableStateOf(false) }
    var model by remember(initialSession) { mutableStateOf(initialSession.model) }
    var routingPreset by remember(initialSession) {
        mutableStateOf(RoutingPreset.fromName(initialSession.routingPreset))
    }
    var customOrder by remember(initialSession) { mutableStateOf(initialSession.customProviderOrder) }
    var zdrOnly by remember(initialSession) { mutableStateOf(initialSession.zdrOnly) }
    var allowFallbacks by remember(initialSession) { mutableStateOf(initialSession.allowFallbacks) }
    var reasoningEffort by remember(initialSession) { mutableStateOf(initialSession.reasoningEffort) }
    var temperature by remember(initialSession) { mutableFloatStateOf(initialSession.temperature) }
    var maxContext by remember(initialSession) { mutableIntStateOf(initialSession.maxContextMessages) }
    var speechRate by remember(initialSession) { mutableFloatStateOf(initialSession.speechRate) }
    var handsFree by remember(initialSession) { mutableStateOf(initialSession.handsFreeLoop) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (isNewChat) "New Thread Setup" else "System Prompt & Thread Settings")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Chat Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text(
                    text = "System Prompt (for this chat)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    PROMPT_TEMPLATES.forEach { preset ->
                        FilterChip(
                            selected = systemPrompt.trim() == preset.prompt.trim(),
                            onClick = { systemPrompt = preset.prompt },
                            label = { Text(preset.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = { systemPrompt = it },
                    label = { Text("System instructions") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )

                if (onSaveAsDefaultPrompt != null) {
                    SettingSwitchRow(
                        title = "Use as default for new threads",
                        subtitle = "Also update the default system prompt for future chats",
                        checked = saveAsDefaultPrompt,
                        onCheckedChange = { saveAsDefaultPrompt = it }
                    )
                }

                HorizontalDivider()

                Text(
                    text = "Model & Fast ZDR Routing",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    MODEL_SHORTCUTS.forEach { (label, id) ->
                        FilterChip(
                            selected = model.trim() == id,
                            onClick = { model = id },
                            label = { Text(label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("AllModels Model ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    RoutingPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = routingPreset == preset,
                            onClick = { routingPreset = preset },
                            label = { Text(preset.label) }
                        )
                    }
                }
                Text(
                    text = routingPreset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (routingPreset == RoutingPreset.CUSTOM) {
                    OutlinedTextField(
                        value = customOrder,
                        onValueChange = { customOrder = it },
                        label = { Text("Provider order (comma-separated)") },
                        placeholder = { Text("hopper,lyber,nodecode") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                SettingSwitchRow(
                    title = "Zero Data Retention (ZDR) only",
                    subtitle = "Require providers that retain zero prompt/output logs",
                    checked = zdrOnly,
                    onCheckedChange = { zdrOnly = it }
                )

                SettingSwitchRow(
                    title = "Automatic provider failover",
                    subtitle = "Fall back to next eligible provider if first fails",
                    checked = allowFallbacks,
                    onCheckedChange = { allowFallbacks = it }
                )

                HorizontalDivider()

                Text(
                    text = "Reasoning Effort",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ReasoningEffort.entries.forEach { level ->
                        FilterChip(
                            selected = reasoningEffort == level.apiValue,
                            onClick = { reasoningEffort = level.apiValue },
                            label = { Text(level.label) }
                        )
                    }
                }

                Column {
                    Text(
                        text = "Temperature: ${String.format(Locale.US, "%.2f", temperature)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = temperature,
                        onValueChange = { temperature = it },
                        valueRange = 0f..1.5f
                    )
                }

                Column {
                    val contextLabel = if (maxContext >= 100) "Unlimited" else "Last $maxContext messages"
                    Text(
                        text = "Thread Context Sent: $contextLabel",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "AllModels ZDR is stateless; the app replays thread history from local storage.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Slider(
                        value = maxContext.toFloat(),
                        onValueChange = { maxContext = it.toInt() },
                        valueRange = 10f..100f,
                        steps = 8
                    )
                }

                HorizontalDivider()

                Text(
                    text = "Voice Behavior",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                Column {
                    Text(
                        text = "TTS Speech Speed: ${String.format(Locale.US, "%.2fx", speechRate)}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Slider(
                        value = speechRate,
                        onValueChange = { speechRate = it },
                        valueRange = 0.7f..1.6f
                    )
                }

                SettingSwitchRow(
                    title = "Hands-free continuous loop",
                    subtitle = "Automatically listen again after AI finishes speaking",
                    checked = handsFree,
                    onCheckedChange = { handsFree = it }
                )

                if (!isNewChat && onClearMessages != null) {
                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedButton(
                        onClick = {
                            onClearMessages()
                            onDismiss()
                        },
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Clear Messages in This Chat")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val resolvedMaxContext = if (maxContext >= 100) 0 else maxContext
                    val trimmedPrompt = systemPrompt.trim()
                    if (saveAsDefaultPrompt) {
                        onSaveAsDefaultPrompt?.invoke(trimmedPrompt)
                    }
                    onSave(
                        initialSession.copy(
                            title = title.trim().ifEmpty { "New Chat" },
                            systemPrompt = trimmedPrompt,
                            model = model.trim().ifEmpty { AllModelsDefaults.DEFAULT_MODEL },
                            routingPreset = routingPreset.name,
                            customProviderOrder = customOrder.trim(),
                            zdrOnly = zdrOnly,
                            allowFallbacks = allowFallbacks,
                            reasoningEffort = reasoningEffort,
                            temperature = temperature,
                            maxContextMessages = resolvedMaxContext,
                            speechRate = speechRate,
                            handsFreeLoop = handsFree
                        )
                    )
                }
            ) {
                Text(if (isNewChat) "Start Thread" else "Save")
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
fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
