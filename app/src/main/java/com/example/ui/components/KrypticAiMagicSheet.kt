package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AiKeyVerificationState
import com.example.model.AiMagicEditState
import com.example.model.AiMagicPreset
import com.example.model.AiProvider
import com.example.model.AiProviderSettings
import com.example.model.CachedAiSrtInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KrypticAiApiKeyDialog(
    settings: AiProviderSettings,
    verificationState: AiKeyVerificationState = AiKeyVerificationState.Idle,
    onVerifyAndSaveConfig: (provider: AiProvider, rawKey: String?, modelId: String, customBaseUrl: String?) -> Unit,
    onClearKey: (AiProvider) -> Unit,
    onResetVerification: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val uriHandler = LocalUriHandler.current
    var selectedProvider by remember(settings.selectedProvider) {
        mutableStateOf(settings.selectedProvider)
    }
    var providerMenuExpanded by remember { mutableStateOf(false) }
    var keyInput by remember(selectedProvider) { mutableStateOf("") }
    var customBaseUrlInput by remember(selectedProvider, settings) {
        mutableStateOf(
            when (selectedProvider) {
                AiProvider.CLOUDFLARE -> settings.accountIdFor(AiProvider.CLOUDFLARE).orEmpty()
                else -> settings.baseUrlFor(AiProvider.CUSTOM)
            }
        )
    }
    var showKeyText by remember { mutableStateOf(false) }

    val hasKeyForSelected = settings.hasKeyFor(selectedProvider)
    val hintForSelected = settings.hintFor(selectedProvider)
    val isTesting = verificationState is AiKeyVerificationState.Testing
    val isCustomValid = when (selectedProvider) {
        AiProvider.CUSTOM -> customBaseUrlInput.trim().startsWith("http://") ||
            customBaseUrlInput.trim().startsWith("https://")
        AiProvider.CLOUDFLARE -> AiProvider.extractCloudflareAccountId(customBaseUrlInput) != null
        else -> true
    }
    val canVerifyAndSave = !isTesting && (keyInput.isNotBlank() || hasKeyForSelected) && isCustomValid

    AlertDialog(
        onDismissRequest = { if (!isTesting) onDismiss() },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
        },
        title = { Text("AI Provider & API Key") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Select an AI provider and verify your connection. Keys are AES-GCM encrypted via Android Keystore and stored only on-device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // 10-Provider Dropdown Selector
                ExposedDropdownMenuBox(
                    expanded = providerMenuExpanded && !isTesting,
                    onExpandedChange = { if (!isTesting) providerMenuExpanded = it },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = selectedProvider.displayName,
                        onValueChange = {},
                        readOnly = true,
                        enabled = !isTesting,
                        label = { Text("AI Provider") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = providerMenuExpanded)
                        },
                        colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = !isTesting)
                            .testTag("ai_provider_dropdown")
                    )
                    ExposedDropdownMenu(
                        expanded = providerMenuExpanded && !isTesting,
                        onDismissRequest = { providerMenuExpanded = false }
                    ) {
                        AiProvider.entries.forEach { provider ->
                            val hasProviderKey = settings.hasKeyFor(provider)
                            val freeTierHint = when (provider) {
                                AiProvider.GROQ -> "Free ~2h audio/day"
                                AiProvider.CLOUDFLARE -> "Free ~214 min audio/day"
                                AiProvider.HUGGINGFACE -> "Free monthly credits"
                                AiProvider.VERCEL_AI -> "Free $5 credits/30d"
                                AiProvider.GEMINI -> "Free tier available"
                                else -> null
                            }
                            val subtitle = when {
                                hasProviderKey && freeTierHint != null -> "Key saved · $freeTierHint"
                                hasProviderKey -> "Key saved"
                                freeTierHint != null -> freeTierHint
                                else -> "Tap to configure"
                            }
                            DropdownMenuItem(
                                text = {
                                    Column {
                                        Text(
                                            text = provider.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontWeight = if (provider == selectedProvider) FontWeight.SemiBold else FontWeight.Normal
                                            )
                                        )
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (hasProviderKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                onClick = {
                                    selectedProvider = provider
                                    providerMenuExpanded = false
                                    onResetVerification()
                                },
                                modifier = Modifier.testTag("ai_provider_option_${provider.id}")
                            )
                        }
                    }
                }

                if (hasKeyForSelected) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "${selectedProvider.displayName} key saved: ${hintForSelected ?: "••••"}",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                if (selectedProvider == AiProvider.CUSTOM) {
                    OutlinedTextField(
                        value = customBaseUrlInput,
                        onValueChange = {
                            customBaseUrlInput = it.trim()
                            onResetVerification()
                        },
                        enabled = !isTesting,
                        label = { Text("Base URL (OpenAI-compatible)") },
                        placeholder = { Text(AiProvider.CUSTOM.baseUrl) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ai_custom_base_url_input")
                    )
                } else if (selectedProvider == AiProvider.CLOUDFLARE) {
                    OutlinedTextField(
                        value = customBaseUrlInput,
                        onValueChange = {
                            customBaseUrlInput = it.trim()
                            onResetVerification()
                        },
                        enabled = !isTesting,
                        label = { Text("Cloudflare Account ID") },
                        placeholder = { Text("32-char ID from dash.cloudflare.com") },
                        supportingText = { Text("Find it in your Cloudflare dashboard URL or Overview sidebar.") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ai_cloudflare_account_id_input")
                    )
                }

                OutlinedTextField(
                    value = keyInput,
                    onValueChange = {
                        keyInput = it.trim()
                        onResetVerification()
                    },
                    enabled = !isTesting,
                    label = {
                        Text(
                            if (hasKeyForSelected) "Replace ${selectedProvider.displayName} API key"
                            else "Paste ${selectedProvider.displayName} API key"
                        )
                    },
                    placeholder = { Text(selectedProvider.keyPlaceholder) },
                    singleLine = true,
                    visualTransformation = if (showKeyText) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(
                            onClick = { showKeyText = !showKeyText },
                            modifier = Modifier.testTag("gemini_api_key_visibility_toggle")
                        ) {
                            Icon(
                                imageVector = if (showKeyText) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = if (showKeyText) "Hide API key" else "Show API key"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("gemini_api_key_input")
                )

                when (verificationState) {
                    is AiKeyVerificationState.Testing -> {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                                Text(
                                    text = "Testing connection...",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }

                    is AiKeyVerificationState.Verified -> {
                        val successGreen = Color(0xFF22C55E)
                        Surface(
                            color = successGreen.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, successGreen.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_key_verified_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = successGreen,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Verified & Connected",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                        color = successGreen
                                    )
                                    Text(
                                        text = verificationState.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }

                    is AiKeyVerificationState.Failed -> {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = verificationState.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    AiKeyVerificationState.Idle -> Unit
                }

                Text(
                    text = selectedProvider.keyPortalLabel,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = MaterialTheme.colorScheme.primary,
                        textDecoration = TextDecoration.Underline,
                        fontWeight = FontWeight.Medium
                    ),
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable {
                            runCatching { uriHandler.openUri(selectedProvider.keyPortalUrl) }
                        }
                        .padding(vertical = 6.dp)
                        .testTag("gemini_api_key_get_link")
                )

                if (hasKeyForSelected && !isTesting) {
                    TextButton(
                        onClick = {
                            onClearKey(selectedProvider)
                            keyInput = ""
                        },
                        modifier = Modifier.testTag("gemini_api_key_clear_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Clear ${selectedProvider.displayName} key", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canVerifyAndSave,
                onClick = {
                    val effectiveKey = keyInput.trim().ifEmpty { null }
                    val effectiveBaseUrl = when (selectedProvider) {
                        AiProvider.CUSTOM -> customBaseUrlInput.trim().ifEmpty { AiProvider.CUSTOM.baseUrl }
                        AiProvider.CLOUDFLARE -> AiProvider.extractCloudflareAccountId(customBaseUrlInput)
                            ?: customBaseUrlInput.trim()
                        else -> null
                    }
                    onVerifyAndSaveConfig(selectedProvider, effectiveKey, "", effectiveBaseUrl)
                },
                modifier = Modifier.testTag("gemini_api_key_save_button")
            ) {
                Text(if (isTesting) "Testing..." else "Verify & Save Key")
            }
        },
        dismissButton = {
            TextButton(
                enabled = !isTesting,
                onClick = onDismiss
            ) {
                Text(if (verificationState is AiKeyVerificationState.Verified) "Done" else "Close")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KrypticAiMagicBottomSheet(
    targetClipName: String?,
    providerSettings: AiProviderSettings,
    aiMusicName: String?,
    stripMetadata: Boolean,
    editState: AiMagicEditState,
    cachedSrtInfo: CachedAiSrtInfo? = null,
    forceRetranscribe: Boolean = false,
    onToggleForceRetranscribe: (Boolean) -> Unit = {},
    onToggleStripMetadata: (Boolean) -> Unit,
    onPickMusic: () -> Unit,
    onClearMusic: () -> Unit,
    onOpenApiKeySettings: () -> Unit,
    onStartMagicEdit: (String) -> Unit,
    onCancelMagicEdit: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var promptText by remember { mutableStateOf(AiMagicPreset.VIRAL_REEL.prompt) }
    var selectedPreset by remember { mutableStateOf<AiMagicPreset?>(AiMagicPreset.VIRAL_REEL) }
    val isRunning = editState is AiMagicEditState.Running
    val hasActiveKey = providerSettings.hasActiveKey

    ModalBottomSheet(
        onDismissRequest = { if (!isRunning) onDismiss() },
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Magic Edit",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${providerSettings.selectedProvider.displayName} · ${targetClipName ?: "No video"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = onOpenApiKeySettings,
                    enabled = !isRunning,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(
                        1.dp,
                        if (hasActiveKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    ),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ai_magic_api_key_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = if (hasActiveKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "API Key",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (hasActiveKey) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                }
            }

            // Quick preset chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val chipColors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.primary
                )
                AiMagicPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = selectedPreset == preset,
                        enabled = !isRunning,
                        onClick = {
                            selectedPreset = preset
                            promptText = preset.prompt
                        },
                        label = { Text(preset.label) },
                        colors = chipColors,
                        modifier = Modifier.testTag("ai_preset_${preset.name.lowercase()}")
                    )
                }
            }

            OutlinedTextField(
                value = promptText,
                onValueChange = {
                    promptText = it.take(500)
                    selectedPreset = null
                },
                enabled = !isRunning,
                label = { Text("Describe your edit") },
                placeholder = { Text("e.g. Vertical 9:16 reel with tight cuts, face-centered framing, and captions") },
                minLines = 2,
                maxLines = 4,
                trailingIcon = {
                    if (promptText.isNotEmpty() && !isRunning) {
                        IconButton(
                            onClick = {
                                promptText = ""
                                selectedPreset = null
                            },
                            modifier = Modifier.testTag("ai_magic_clear_prompt_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear prompt",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_magic_prompt_input")
            )

            // Saved SRT transcript cache banner (avoids repeated audio uploads/credits)
            if (cachedSrtInfo != null) {
                val usingCachedSrt = !forceRetranscribe
                Surface(
                    color = if (usingCachedSrt) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        1.dp,
                        if (usingCachedSrt) {
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_magic_cached_srt_banner")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = if (usingCachedSrt) Icons.Rounded.ClosedCaption else Icons.Rounded.Refresh,
                            contentDescription = null,
                            tint = if (usingCachedSrt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            val speakerSuffix = if (cachedSrtInfo.speakerCount > 1) {
                                " · ${cachedSrtInfo.speakerCount} speakers"
                            } else {
                                ""
                            }
                            Text(
                                text = if (usingCachedSrt) {
                                    "Saved SRT ready · ${cachedSrtInfo.cueCount} cues$speakerSuffix"
                                } else {
                                    "Will re-transcribe audio"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (usingCachedSrt) {
                                    "Reuses saved SRT without re-sending audio"
                                } else {
                                    "Refreshes saved SRT from clip audio"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        OutlinedButton(
                            onClick = { onToggleForceRetranscribe(!forceRetranscribe) },
                            enabled = !isRunning,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("ai_magic_retranscribe_toggle")
                        ) {
                            Text(
                                text = if (usingCachedSrt) "Re-transcribe" else "Use SRT",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                        }
                    }
                }
            }

            // Optional background music picker
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = aiMusicName ?: "Optional background music",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (aiMusicName != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (aiMusicName != null && !isRunning) {
                        IconButton(
                            onClick = onClearMusic,
                            modifier = Modifier.testTag("ai_magic_clear_music_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Remove background music",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = onPickMusic,
                        enabled = !isRunning,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier
                            .height(48.dp)
                            .padding(vertical = 4.dp)
                            .testTag("ai_magic_pick_music_button")
                    ) {
                        Text(if (aiMusicName != null) "Change" else "Choose")
                    }
                }
            }

            // Strip Metadata switch (LGPL privacy compliance)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Strip Metadata (EXIF/Location/Device Info)",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Populates editable timeline cuts & captions · Hardware H.264 export",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = stripMetadata,
                    enabled = !isRunning,
                    onCheckedChange = onToggleStripMetadata,
                    modifier = Modifier.testTag("ai_magic_strip_metadata_switch")
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            when (editState) {
                is AiMagicEditState.Running -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = editState.stage,
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "${(editState.progress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        LinearProgressIndicator(
                            progress = { editState.progress.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                        )
                        OutlinedButton(
                            onClick = onCancelMagicEdit,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("ai_magic_cancel_button")
                        ) {
                            Text("Cancel")
                        }
                    }
                }

                is AiMagicEditState.Failed -> {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = editState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Button(
                        onClick = { onStartMagicEdit(promptText) },
                        enabled = targetClipName != null && promptText.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("ai_magic_retry_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Retry AI Magic Edit")
                    }
                }

                else -> {
                    Button(
                        onClick = { onStartMagicEdit(promptText) },
                        enabled = targetClipName != null && promptText.isNotBlank(),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("ai_magic_generate_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generate AI Edit")
                    }
                }
            }
        }
    }
}
