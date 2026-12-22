package com.personal.allmodelsvoice.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HeadsetMic
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.personal.allmodelsvoice.data.ChatMessageEntity
import com.personal.allmodelsvoice.network.AllModelsDefaults
import com.personal.allmodelsvoice.network.RoutingPreset
import com.personal.allmodelsvoice.ui.components.ApiKeySetupDialog
import com.personal.allmodelsvoice.ui.components.ChatSettingsDialog
import com.personal.allmodelsvoice.ui.components.GlobalSettingsDialog
import com.personal.allmodelsvoice.ui.components.ModelSelectorDialog
import com.personal.allmodelsvoice.ui.components.ThreadsDialog
import com.personal.allmodelsvoice.ui.components.VoicePickerDialog
import kotlinx.coroutines.delay
import java.util.Locale

private const val MENU_AUTO_SHRINK_MS = 4_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceChatScreen(
    viewModel: VoiceChatViewModel,
    onRequestMicAndToggle: () -> Unit,
    onToggleBackgroundHandsFree: (Boolean) -> Unit,
    onCloseChat: () -> Unit,
    onOpenSystemTtsSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenUrl: (String) -> Unit
) {
    val globalSettings by viewModel.globalSettings.collectAsStateWithLifecycle()
    val chatSummaries by viewModel.chatSummaries.collectAsStateWithLifecycle()
    val activeSession by viewModel.activeSession.collectAsStateWithLifecycle()
    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()

    var menuExpanded by remember { mutableStateOf(false) }
    var showGlobalSettings by remember { mutableStateOf(false) }
    var showApiKeySetup by remember { mutableStateOf(false) }
    var showThreadsDialog by remember { mutableStateOf(false) }
    var showModelSelector by remember { mutableStateOf(false) }
    var showVoicePicker by remember { mutableStateOf(false) }
    var showChatSettings by remember { mutableStateOf(false) }
    var showNewChatSetup by remember { mutableStateOf(false) }
    var showKeyboardInput by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }

    // Auto-shrink the bottom-left button block after inactivity
    LaunchedEffect(menuExpanded) {
        if (menuExpanded) {
            delay(MENU_AUTO_SHRINK_MS)
            menuExpanded = false
        }
    }

    // Also shrink immediately when voice activity starts
    LaunchedEffect(uiState.phase) {
        if (uiState.phase != VoicePhase.IDLE) {
            menuExpanded = false
        }
    }

    LaunchedEffect(messages.size, uiState.streamingAssistantText.length) {
        val targetIndex = messages.size + if (uiState.streamingAssistantText.isNotEmpty()) 1 else 0
        if (targetIndex > 0) {
            listState.animateScrollToItem(targetIndex - 1)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column(
                        modifier = Modifier.clickable {
                            menuExpanded = false
                            viewModel.loadAvailableModels()
                            showModelSelector = true
                        }
                    ) {
                        Text(
                            text = activeSession?.title ?: "Unscripted",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        activeSession?.let { session ->
                            val presetLabel = RoutingPreset.fromName(session.routingPreset).label
                            val shortModel = session.model.substringAfterLast("/")
                            Text(
                                text = "$presetLabel • $shortModel",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = {
                        menuExpanded = false
                        onCloseChat()
                    }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close chat"
                        )
                    }
                }
            )
        },
        bottomBar = {
            VoiceBottomDock(
                phase = uiState.phase,
                rmsLevel = uiState.rmsLevel,
                partialTranscript = uiState.partialTranscript,
                menuExpanded = menuExpanded,
                handsFreeEnabled = activeSession?.handsFreeLoop ?: true,
                backgroundActive = uiState.backgroundSessionActive,
                showKeyboardInput = showKeyboardInput,
                draftText = draftText,
                onDraftTextChange = { draftText = it },
                onToggleMenu = { menuExpanded = !menuExpanded },
                onToggleKeyboard = {
                    menuExpanded = false
                    showKeyboardInput = !showKeyboardInput
                },
                onSendText = {
                    menuExpanded = false
                    viewModel.sendTextMessage(draftText)
                    draftText = ""
                },
                onToggleHandsFree = {
                    menuExpanded = false
                    viewModel.toggleHandsFreeForActiveChat()
                },
                onToggleBackground = {
                    menuExpanded = false
                    onToggleBackgroundHandsFree(!uiState.backgroundSessionActive)
                },
                onMicTapped = {
                    menuExpanded = false
                    onRequestMicAndToggle()
                },
                onStopTapped = {
                    menuExpanded = false
                    viewModel.stopAllAudioAndStreams()
                }
            )
        }
    ) { innerPadding ->
        // Remaining screen dedicated to scrollable chat history + floating auto-shrink menu anchor
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (globalSettings.apiKey.isBlank()) {
                    ApiKeyMissingBanner(onOpenSettings = {
                        menuExpanded = false
                        showApiKeySetup = true
                    })
                }

                if (uiState.backgroundSessionActive) {
                    BackgroundSessionBanner(
                        onEndSession = { onToggleBackgroundHandsFree(false) }
                    )
                }

                uiState.errorMessage?.let { error ->
                    ErrorBanner(
                        message = error,
                        onDismiss = { viewModel.clearError() }
                    )
                }

                if (messages.isEmpty() && uiState.streamingAssistantText.isEmpty()) {
                    EmptyChatView(
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(messages, key = { it.id }) { message ->
                            MessageBubble(
                                message = message,
                                onReplayTts = {
                                    menuExpanded = false
                                    viewModel.speakMessage(message.content)
                                }
                            )
                        }

                        if (uiState.streamingAssistantText.isNotEmpty()) {
                            item(key = "streaming") {
                                StreamingAssistantBubble(
                                    text = uiState.streamingAssistantText,
                                    provider = uiState.streamingProvider
                                )
                            }
                        }
                    }
                }
            }

            // Tap anywhere outside the expanded menu block to shrink it immediately
            if (menuExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { menuExpanded = false }
                )
            }

            // Floating expandable bottom-left button block: New (upper/largest) -> Threads -> Settings
            AnimatedVisibility(
                visible = menuExpanded,
                enter = expandVertically(expandFrom = Alignment.Bottom) + fadeIn(),
                exit = shrinkVertically(shrinkTowards = Alignment.Bottom) + fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 14.dp, bottom = 10.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                    tonalElevation = 8.dp,
                    shadowElevation = 10.dp,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.width(156.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Button(
                            onClick = {
                                menuExpanded = false
                                showNewChatSetup = true
                            },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "New",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }

                        FilledTonalButton(
                            onClick = {
                                menuExpanded = false
                                showThreadsDialog = true
                            },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Forum,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (chatSummaries.isNotEmpty()) "Threads (${chatSummaries.size})" else "Threads",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        FilledTonalButton(
                            onClick = {
                                menuExpanded = false
                                showGlobalSettings = true
                            },
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Settings",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Settings",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }

    if (showThreadsDialog) {
        ThreadsDialog(
            summaries = chatSummaries,
            activeChatId = activeSession?.id ?: -1L,
            onSelectThread = { id -> viewModel.selectChat(id) },
            onDeleteThread = { id -> viewModel.deleteChat(id) },
            onNewThread = {
                showThreadsDialog = false
                showNewChatSetup = true
            },
            onDismiss = { showThreadsDialog = false }
        )
    }

    if (showChatSettings && activeSession != null) {
        ChatSettingsDialog(
            initialSession = activeSession!!,
            isNewChat = false,
            onDismiss = { showChatSettings = false },
            onSave = { updated ->
                viewModel.updateActiveChatSettings(updated)
                showChatSettings = false
            },
            onSaveAsDefaultPrompt = { newDefault ->
                viewModel.saveGlobalSettings(globalSettings.copy(defaultSystemPrompt = newDefault))
            },
            onClearMessages = { viewModel.clearActiveChatHistory() }
        )
    }

    if (showNewChatSetup) {
        ChatSettingsDialog(
            initialSession = globalSettings.toNewChatSession(),
            isNewChat = true,
            onDismiss = { showNewChatSetup = false },
            onSave = { configured ->
                viewModel.startNewChat(configured)
                showNewChatSetup = false
            },
            onSaveAsDefaultPrompt = { newDefault ->
                viewModel.saveGlobalSettings(globalSettings.copy(defaultSystemPrompt = newDefault))
            }
        )
    }

    if (showGlobalSettings) {
        GlobalSettingsDialog(
            settings = globalSettings,
            activeChatModelId = activeSession?.model ?: globalSettings.defaultModel,
            activeChatSystemPrompt = activeSession?.systemPrompt ?: globalSettings.defaultSystemPrompt,
            activeTtsEngine = uiState.activeTtsEngine,
            backgroundSessionActive = uiState.backgroundSessionActive,
            credits = uiState.credits,
            isCheckingCredits = uiState.isCheckingCredits,
            creditsError = uiState.creditsError,
            onOpenApiKeySetup = {
                showGlobalSettings = false
                showApiKeySetup = true
            },
            onOpenSystemPrompt = {
                showGlobalSettings = false
                showChatSettings = true
            },
            onOpenBilling = { onOpenUrl(AllModelsDefaults.BILLING_URL) },
            onOpenModelSelector = {
                showGlobalSettings = false
                viewModel.loadAvailableModels()
                showModelSelector = true
            },
            onOpenVoicePicker = {
                showGlobalSettings = false
                viewModel.refreshVoices()
                showVoicePicker = true
            },
            onToggleBackgroundHandsFree = { enabled -> onToggleBackgroundHandsFree(enabled) },
            onOpenBatterySettings = onOpenBatterySettings,
            onRefreshCredits = { viewModel.refreshCredits() },
            onOpenSystemTtsSettings = onOpenSystemTtsSettings,
            onDismiss = { showGlobalSettings = false },
            onSave = { updated -> viewModel.saveGlobalSettings(updated) }
        )
    }

    if (showApiKeySetup) {
        ApiKeySetupDialog(
            existingApiKey = globalSettings.apiKey,
            isSecureStorageAvailable = globalSettings.isSecureStorageAvailable,
            activeModelId = activeSession?.model ?: globalSettings.defaultModel,
            onOpenDashboard = { onOpenUrl(AllModelsDefaults.DASHBOARD_URL) },
            onOpenBilling = { onOpenUrl(AllModelsDefaults.BILLING_URL) },
            onVerifyAndSave = { rawKey -> viewModel.verifyAndSaveApiKey(rawKey) },
            onTestRoute = { rawKey -> viewModel.testModelRoute(rawKey) },
            onClearKey = { viewModel.clearApiKey() },
            onDismiss = { showApiKeySetup = false }
        )
    }

    if (showModelSelector) {
        ModelSelectorDialog(
            currentModelId = activeSession?.model ?: globalSettings.defaultModel,
            models = uiState.availableModels,
            isLoading = uiState.isLoadingModels,
            error = uiState.modelsError,
            onRefresh = { viewModel.loadAvailableModels(forceRefresh = true) },
            onSelectModel = { modelId, applyToCurrent, setAsDefault ->
                viewModel.applyModelSelection(modelId, applyToCurrent, setAsDefault)
            },
            onDismiss = { showModelSelector = false }
        )
    }

    if (showVoicePicker) {
        VoicePickerDialog(
            selectedVoiceName = globalSettings.ttsVoiceName,
            activeEngineName = uiState.activeTtsEngine,
            voices = uiState.availableVoices,
            onRefreshVoices = { viewModel.refreshVoices() },
            onPreviewVoice = { voiceName -> viewModel.previewVoice(voiceName) },
            onSelectVoice = { voiceName -> viewModel.selectVoice(voiceName) },
            onOpenSystemTtsSettings = onOpenSystemTtsSettings,
            onDismiss = { showVoicePicker = false }
        )
    }
}

@Composable
private fun ApiKeyMissingBanner(onOpenSettings: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Add your AllModels API key in Settings to start.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(onClick = onOpenSettings) {
                Text("Set Key")
            }
        }
    }
}

@Composable
private fun BackgroundSessionBanner(onEndSession: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.HeadsetMic,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Background hands-free active • safe to switch apps",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onEndSession, modifier = Modifier.size(26.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "End background session",
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onDismiss: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.18f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss error",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun EmptyChatView(
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = "Ready to Talk",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Tap the mic below to speak. Replies stream sentence-by-sentence over your Fast ZDR route.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MessageBubble(
    message: ChatMessageEntity,
    onReplayTts: () -> Unit
) {
    val isUser = message.role == "user"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            color = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isUser) 16.dp else 4.dp,
                bottomEnd = if (isUser) 4.dp else 16.dp
            ),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = message.content,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
                )
                if (!isUser) {
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val metaParts = buildList {
                            message.provider?.takeIf { it.isNotBlank() }?.let { add(it) }
                            message.ttftMs?.let { ms ->
                                add(String.format(Locale.US, "%.1fs TTFT", ms / 1000.0))
                            }
                        }
                        Text(
                            text = metaParts.joinToString(" • "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        IconButton(
                            onClick = onReplayTts,
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = "Replay voice",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(text: String, provider: String?) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Start
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomEnd = 16.dp, bottomStart = 4.dp),
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = provider?.let { "Streaming via $it..." } ?: "Streaming...",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun VoiceBottomDock(
    phase: VoicePhase,
    rmsLevel: Float,
    partialTranscript: String,
    menuExpanded: Boolean,
    handsFreeEnabled: Boolean,
    backgroundActive: Boolean,
    showKeyboardInput: Boolean,
    draftText: String,
    onDraftTextChange: (String) -> Unit,
    onToggleMenu: () -> Unit,
    onToggleKeyboard: () -> Unit,
    onSendText: () -> Unit,
    onToggleHandsFree: () -> Unit,
    onToggleBackground: () -> Unit,
    onMicTapped: () -> Unit,
    onStopTapped: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            AnimatedVisibility(visible = partialTranscript.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                ) {
                    Text(
                        text = "\"$partialTranscript\"",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }

            AnimatedVisibility(visible = showKeyboardInput) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = onDraftTextChange,
                        placeholder = { Text("Type a message...") },
                        maxLines = 3,
                        modifier = Modifier.weight(1f)
                    )
                    FilledIconButton(
                        onClick = onSendText,
                        enabled = draftText.isNotBlank()
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send message")
                    }
                }
            }

            Box(
                modifier = Modifier.fillMaxWidth()
            ) {
                // Bottom-left corner: Compact auto-shrinking Menu / Gear toggle button
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 2.dp)
                ) {
                    FilledIconButton(
                        onClick = onToggleMenu,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (menuExpanded) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (menuExpanded) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurface
                        )
                    ) {
                        Icon(
                            imageVector = if (menuExpanded) Icons.Default.Close else Icons.Default.Settings,
                            contentDescription = if (menuExpanded) "Close menu" else "Open New / Threads / Settings"
                        )
                    }
                    Text(
                        text = if (menuExpanded) "Close" else "Menu",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (menuExpanded) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Bottom-center: Status + Reactive Voice Orb + Hands-Free / BG pills
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    val statusText = when (phase) {
                        VoicePhase.IDLE -> "Tap to talk"
                        VoicePhase.LISTENING -> "Listening..."
                        VoicePhase.THINKING -> "Thinking..."
                        VoicePhase.SPEAKING -> "Speaking..."
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelSmall,
                        color = when (phase) {
                            VoicePhase.LISTENING -> MaterialTheme.colorScheme.tertiary
                            VoicePhase.THINKING, VoicePhase.SPEAKING -> MaterialTheme.colorScheme.primary
                            VoicePhase.IDLE -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )

                    val orbScale by animateFloatAsState(
                        targetValue = when (phase) {
                            VoicePhase.LISTENING -> 1f + (rmsLevel * 0.22f)
                            VoicePhase.SPEAKING -> 1.06f
                            else -> 1f
                        },
                        label = "orbScale"
                    )
                    val orbColor = when (phase) {
                        VoicePhase.IDLE -> MaterialTheme.colorScheme.primary
                        VoicePhase.LISTENING -> MaterialTheme.colorScheme.tertiary
                        VoicePhase.THINKING -> MaterialTheme.colorScheme.secondary
                        VoicePhase.SPEAKING -> MaterialTheme.colorScheme.primary
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(84.dp)
                    ) {
                        if (phase != VoicePhase.IDLE) {
                            Box(
                                modifier = Modifier
                                    .size(74.dp)
                                    .scale(orbScale)
                                    .clip(CircleShape)
                                    .background(orbColor.copy(alpha = 0.25f))
                            )
                        }
                        Surface(
                            color = orbColor,
                            shape = CircleShape,
                            shadowElevation = 6.dp,
                            modifier = Modifier
                                .size(66.dp)
                                .clip(CircleShape)
                                .clickable(onClick = onMicTapped)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = when (phase) {
                                        VoicePhase.LISTENING, VoicePhase.SPEAKING -> Icons.Default.GraphicEq
                                        else -> Icons.Default.Mic
                                    },
                                    contentDescription = "Voice button",
                                    tint = Color(0xFF06131F),
                                    modifier = Modifier.size(30.dp)
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = handsFreeEnabled,
                            onClick = onToggleHandsFree,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Autorenew,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = if (handsFreeEnabled) "Hands-Free" else "Manual",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.height(28.dp)
                        )

                        FilterChip(
                            selected = backgroundActive,
                            onClick = onToggleBackground,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.HeadsetMic,
                                    contentDescription = null,
                                    modifier = Modifier.size(13.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = if (backgroundActive) "BG On" else "BG",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            modifier = Modifier.height(28.dp)
                        )
                    }
                }

                // Bottom-right corner: Stop (when active) or Type toggle
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = 2.dp)
                ) {
                    if (phase != VoicePhase.IDLE) {
                        FilledIconButton(
                            onClick = onStopTapped,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.error.copy(alpha = 0.2f),
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.Stop, contentDescription = "Stop")
                        }
                        Text(
                            text = "Stop",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        FilledIconButton(
                            onClick = onToggleKeyboard,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = if (showKeyboardInput) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (showKeyboardInput) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        ) {
                            Icon(Icons.Default.Keyboard, contentDescription = "Toggle text input")
                        }
                        Text(
                            text = "Type",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
