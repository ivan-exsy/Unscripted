package com.personal.allmodelsvoice.ui.components

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.view.WindowManager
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.personal.allmodelsvoice.network.AllModelsClient
import com.personal.allmodelsvoice.network.ApiKeyVerificationResult
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun ApiKeySetupDialog(
    existingApiKey: String,
    isSecureStorageAvailable: Boolean,
    activeModelId: String,
    onOpenDashboard: () -> Unit,
    onOpenBilling: () -> Unit,
    onVerifyAndSave: suspend (String) -> ApiKeyVerificationResult,
    onTestRoute: suspend (String) -> Result<String>,
    onClearKey: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Prevent screenshots and recent-apps thumbnails while viewing/pasting API keys.
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        val hadFlagSecure = window != null &&
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!hadFlagSecure) {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    var keyInput by remember(existingApiKey) { mutableStateOf(existingApiKey) }
    var showKey by remember { mutableStateOf(false) }
    var clipboardNotice by remember { mutableStateOf<String?>(null) }

    var isVerifying by remember { mutableStateOf(false) }
    var verificationResult by remember { mutableStateOf<ApiKeyVerificationResult?>(null) }

    var isTestingRoute by remember { mutableStateOf(false) }
    var routeTestStatus by remember { mutableStateOf<Pair<Boolean, String>?>(null) }

    val hasVerifiedKey = verificationResult is ApiKeyVerificationResult.ValidWithBalance ||
        verificationResult is ApiKeyVerificationResult.ValidZeroBalance

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (existingApiKey.isBlank()) "Connect AllModels API Key" else "AllModels API Key")
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 540.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Step 1: Guided creation with Guardrail recommendation
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "1. Create a capped key at AllModels",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "New accounts include \$0.25 free credits. Create a dedicated key for Unscripted and attach a Guardrail spend cap (e.g. \$2/day or \$5/month) for safety.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedButton(
                            onClick = onOpenDashboard,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Open AllModels Dashboard")
                        }
                    }
                }

                // Step 2: Safe Paste + Keyboard-Hardened Masked Input
                Text(
                    text = "2. Paste key safely",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                OutlinedTextField(
                    value = keyInput,
                    onValueChange = {
                        keyInput = it
                        verificationResult = null
                        routeTestStatus = null
                    },
                    label = { Text("AllModels API Key") },
                    placeholder = { Text("am_...") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false
                    ),
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = "Toggle key visibility"
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val pasted = readAndClearClipboard(context)
                            if (pasted != null) {
                                keyInput = pasted
                                verificationResult = null
                                routeTestStatus = null
                                clipboardNotice = "Pasted & cleared clipboard."
                            } else {
                                clipboardNotice = "Clipboard is empty."
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentPaste,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Paste & Clear")
                    }

                    if (existingApiKey.isNotBlank()) {
                        OutlinedButton(
                            onClick = {
                                onClearKey()
                                keyInput = ""
                                verificationResult = null
                                routeTestStatus = null
                                clipboardNotice = "Saved key removed from device."
                            },
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteOutline,
                                contentDescription = "Forget saved key",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Forget")
                        }
                    }
                }

                clipboardNotice?.let { note ->
                    Text(
                        text = note,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Step 3: Live Zero-Cost Verification & Optional 1-Token Route Test
                HorizontalDivider()

                Text(
                    text = "3. Verify & save (\$0 check)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )

                Button(
                    onClick = {
                        scope.launch {
                            isVerifying = true
                            routeTestStatus = null
                            verificationResult = onVerifyAndSave(keyInput)
                            isVerifying = false
                        }
                    },
                    enabled = !isVerifying && keyInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isVerifying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Verifying key...")
                    } else {
                        Text("Verify & Save Key")
                    }
                }

                verificationResult?.let { res ->
                    VerificationBanner(
                        result = res,
                        onOpenBilling = onOpenBilling
                    )
                }

                // Optional 1-token Guardrail route check
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            isTestingRoute = true
                            routeTestStatus = null
                            val res = onTestRoute(keyInput)
                            routeTestStatus = res.fold(
                                onSuccess = { msg -> true to msg },
                                onFailure = { err -> false to (err.message ?: "Route test failed") }
                            )
                            isTestingRoute = false
                        }
                    },
                    enabled = !isTestingRoute && !isVerifying && keyInput.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isTestingRoute) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Testing Fast ZDR route...")
                    } else {
                        val shortModel = activeModelId.substringAfterLast("/")
                        Text("Test Route (1 token • $shortModel)")
                    }
                }

                routeTestStatus?.let { (ok, msg) ->
                    Surface(
                        color = if (ok) MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                        else MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                // Storage & Transport Security Notice
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = if (isSecureStorageAvailable) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (isSecureStorageAvailable) {
                            "Encrypted via Android Keystore • HTTPS-only to api.allmodels.io • Screenshots blocked here."
                        } else {
                            "Android Keystore unavailable on this device: key is kept in memory for this session only (never saved in plaintext)."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            if (hasVerifiedKey) {
                Button(onClick = onDismiss) {
                    Text("Done")
                }
            } else {
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }
        }
    )
}

@Composable
private fun VerificationBanner(
    result: ApiKeyVerificationResult,
    onOpenBilling: () -> Unit
) {
    when (result) {
        is ApiKeyVerificationResult.ValidWithBalance -> {
            Surface(
                color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.18f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "Connected & Saved!",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                        Text(
                            text = "Balance: \$${String.format(Locale.US, "%.4f", result.credits.remainingUsd)} USD available.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        is ApiKeyVerificationResult.ValidZeroBalance -> {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "Key valid & saved, but balance is \$0.00",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Text(
                        text = "Add credits at AllModels Billing so chat requests succeed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(Modifier.height(2.dp))
                    OutlinedButton(
                        onClick = onOpenBilling,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open Billing (dash.allmodels.io/billing)")
                    }
                }
            }
        }

        is ApiKeyVerificationResult.InvalidKey -> {
            ErrorVerificationCard(title = "Invalid API Key", message = result.message)
        }

        is ApiKeyVerificationResult.AccountRestricted -> {
            ErrorVerificationCard(title = "Access Restricted", message = result.message)
        }

        is ApiKeyVerificationResult.NetworkError -> {
            ErrorVerificationCard(title = "Could Not Verify", message = result.message)
        }
    }
}

@Composable
private fun ErrorVerificationCard(title: String, message: String) {
    Surface(
        color = MaterialTheme.colorScheme.error.copy(alpha = 0.16f),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Column {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.error
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

private fun readAndClearClipboard(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    val raw = clip.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
    val clean = AllModelsClient.sanitizeApiKey(raw)
    if (clean.isEmpty()) return null

    // Clear clipboard immediately so the API key does not linger in clipboard history.
    runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            cm.clearPrimaryClip()
        } else {
            cm.setPrimaryClip(ClipData.newPlainText("", ""))
        }
    }
    return clean
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
