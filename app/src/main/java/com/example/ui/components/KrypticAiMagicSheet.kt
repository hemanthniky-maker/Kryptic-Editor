package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.model.AiKeyVerificationState
import com.example.model.AiMagicEditState
import com.example.model.AiMagicPreset
import com.example.model.AiProvider
import com.example.model.AiProviderSettings
import com.example.model.AiProviderUsageSnapshot
import com.example.model.AiSubtitlesState
import com.example.model.CachedAiSrtInfo
import java.util.Locale

private val StatusGreen = Color(0xFF22C55E)
private val StatusAmber = Color(0xFFFFB74D)

@Composable
private fun AiUsagePercentCard(
    provider: AiProvider,
    usage: AiProviderUsageSnapshot?,
    compact: Boolean = false
) {
    val pct = usage?.displayUsedPercent
    val isLive = usage?.isLivePercent == true
    val barColor = when {
        pct == null -> MaterialTheme.colorScheme.primary
        pct >= 85 -> MaterialTheme.colorScheme.error
        pct >= 60 -> StatusAmber
        else -> StatusGreen
    }

    if (compact) {
        val label = when {
            pct != null && isLive -> "$pct% used"
            pct != null -> "~$pct% est."
            (usage?.todayRequests ?: 0) > 0 -> "${usage!!.todayRequests} calls"
            else -> "Usage"
        }
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = CircleShape,
            border = BorderStroke(1.dp, barColor.copy(alpha = 0.35f)),
            modifier = Modifier.testTag("ai_usage_compact_chip")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(barColor)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
            }
        }
        return
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("ai_usage_detail_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Rounded.DataUsage,
                    contentDescription = null,
                    tint = barColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isLive) "${usage?.liveWindowLabel ?: "Rate window"} (live)" else "Today's usage",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )
                if (pct != null) {
                    Text(
                        text = if (isLive) "$pct%" else "~$pct% est.",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = barColor
                    )
                }
            }

            if (pct != null) {
                LinearProgressIndicator(
                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                    color = barColor,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                )
            }

            val metaParts = buildList {
                if (isLive && usage?.liveResetSeconds != null) {
                    add("Resets in ${formatShortReset(usage.liveResetSeconds)}")
                }
                if ((usage?.todayRequests ?: 0) > 0) {
                    add("${usage!!.todayRequests} reqs")
                }
                if ((usage?.todayTokens ?: 0L) > 0L) {
                    add("${formatTokenCompact(usage!!.todayTokens)} tokens")
                }
                if ((usage?.todayAudioSec ?: 0.0) >= 1.0) {
                    val mins = usage!!.todayAudioSec / 60.0
                    add(String.format(Locale.US, "%.1f min audio", mins))
                }
                if ((usage?.todayCacheHits ?: 0) > 0) {
                    add("${usage!!.todayCacheHits} cached saved")
                }
            }

            Text(
                text = if (metaParts.isNotEmpty()) {
                    metaParts.joinToString(" · ")
                } else {
                    provider.freeTierSummary ?: "Usage updates automatically after your first call."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!isLive && usage?.estimatedDailyBasis != null) {
                Text(
                    text = "Provider doesn't return exact account balance · ${usage.estimatedDailyBasis}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                )
            }
        }
    }
}

private fun formatShortReset(sec: Long): String = when {
    sec >= 3600L -> "${sec / 3600L}h ${(sec % 3600L) / 60L}m"
    sec >= 60L -> "${sec / 60L}m ${sec % 60L}s"
    else -> "${sec}s"
}

private fun formatTokenCompact(tokens: Long): String = when {
    tokens >= 1_000_000L -> String.format(Locale.US, "%.1fM", tokens / 1_000_000.0)
    tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0)
    else -> tokens.toString()
}

@Composable
private fun AiProviderPillHeader(
    provider: AiProvider,
    hasKey: Boolean,
    usage: AiProviderUsageSnapshot?,
    enabled: Boolean,
    onOpenKeys: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = CircleShape,
            border = BorderStroke(
                1.dp,
                if (hasKey) StatusGreen.copy(alpha = 0.45f) else MaterialTheme.colorScheme.error.copy(alpha = 0.6f)
            ),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onOpenKeys)
                .testTag("ai_magic_api_key_button")
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (hasKey) StatusGreen else MaterialTheme.colorScheme.error)
                )
                Text(
                    text = provider.displayName,
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = "Manage API key",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        AiUsagePercentCard(provider = provider, usage = usage, compact = true)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KrypticAiApiKeyDialog(
    settings: AiProviderSettings,
    verificationState: AiKeyVerificationState = AiKeyVerificationState.Idle,
    usageMap: Map<AiProvider, AiProviderUsageSnapshot> = emptyMap(),
    onVerifyAndSaveConfig: (provider: AiProvider, rawKey: String?, modelId: String, customBaseUrl: String?) -> Unit,
    onClearKey: (AiProvider) -> Unit,
    onResetVerification: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val uriHandler = LocalUriHandler.current
    val clipboardManager = LocalClipboardManager.current

    var selectedProvider by remember(settings.selectedProvider) {
        mutableStateOf(settings.selectedProvider)
    }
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
    val cloudflareIdParsed = if (selectedProvider == AiProvider.CLOUDFLARE) {
        AiProvider.extractCloudflareAccountId(customBaseUrlInput)
    } else null
    val isCustomValid = when (selectedProvider) {
        AiProvider.CUSTOM -> customBaseUrlInput.trim().startsWith("http://") ||
            customBaseUrlInput.trim().startsWith("https://")
        AiProvider.CLOUDFLARE -> cloudflareIdParsed != null
        else -> true
    }
    val canVerifyAndSave = !isTesting && (keyInput.isNotBlank() || hasKeyForSelected) && isCustomValid

    val orderedProviders = remember(settings) {
        AiProvider.entries.sortedWith(
            compareByDescending<AiProvider> { settings.hasKeyFor(it) }
                .thenByDescending { it.isFreeTierHighlighted }
                .thenByDescending { it.supportsAudioUpload }
        )
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isTesting) onDismiss() },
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
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Providers",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Keys stay encrypted on your device",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { if (!isTesting) onDismiss() },
                    modifier = Modifier.testTag("ai_keys_close_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            // Horizontal grouped provider cards
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .testTag("ai_provider_dropdown"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                orderedProviders.forEach { provider ->
                    val isSelected = provider == selectedProvider
                    val hasKey = settings.hasKeyFor(provider)
                    val cardBg = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    }
                    val borderColor = when {
                        isSelected -> MaterialTheme.colorScheme.primary
                        hasKey -> StatusGreen.copy(alpha = 0.45f)
                        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                    }
                    Surface(
                        color = cardBg,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(if (isSelected) 1.5.dp else 1.dp, borderColor),
                        modifier = Modifier
                            .width(154.dp)
                            .heightIn(min = 68.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !isTesting) {
                                selectedProvider = provider
                                onResetVerification()
                            }
                            .testTag("ai_provider_option_${provider.id}")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                hasKey -> StatusGreen
                                                provider.isFreeTierHighlighted -> StatusAmber
                                                else -> MaterialTheme.colorScheme.outline
                                            }
                                        )
                                )
                                Text(
                                    text = provider.displayName.substringBefore(" ("),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Text(
                                text = when {
                                    hasKey -> "Connected · ${provider.capabilityBadge}"
                                    provider.freeTierSummary != null -> provider.freeTierSummary!!
                                    else -> provider.capabilityBadge
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasKey) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Selected provider connection card
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = selectedProvider.displayName,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = buildString {
                                    append(selectedProvider.capabilityBadge)
                                    selectedProvider.freeTierSummary?.let { append(" · $it") }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (hasKeyForSelected) {
                            Surface(
                                color = StatusGreen.copy(alpha = 0.16f),
                                shape = CircleShape
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = StatusGreen,
                                        modifier = Modifier.size(13.dp)
                                    )
                                    Text(
                                        text = hintForSelected ?: "Saved",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = StatusGreen
                                    )
                                }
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
                            label = { Text("Base URL") },
                            placeholder = { Text(AiProvider.CUSTOM.baseUrl) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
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
                            placeholder = { Text("32-character ID or dashboard URL") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            isError = customBaseUrlInput.isNotBlank() && cloudflareIdParsed == null,
                            trailingIcon = {
                                if (cloudflareIdParsed != null) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = "Valid Account ID",
                                        tint = StatusGreen,
                                        modifier = Modifier.size(18.dp)
                                    )
                                } else {
                                    IconButton(
                                        onClick = {
                                            clipboardManager.getText()?.text?.trim()?.let { pasted ->
                                                customBaseUrlInput = pasted
                                                onResetVerification()
                                            }
                                        },
                                        modifier = Modifier.testTag("ai_cloudflare_paste_button")
                                    ) {
                                        Icon(
                                            Icons.Rounded.ContentPaste,
                                            contentDescription = "Paste Account ID",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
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
                            Text(if (hasKeyForSelected) "Replace API key" else "API key")
                        },
                        placeholder = { Text(selectedProvider.keyPlaceholder) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        visualTransformation = if (showKeyText) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        trailingIcon = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (keyInput.isEmpty() && !isTesting) {
                                    IconButton(
                                        onClick = {
                                            clipboardManager.getText()?.text?.trim()?.let { pasted ->
                                                keyInput = pasted
                                                onResetVerification()
                                            }
                                        },
                                        modifier = Modifier.testTag("gemini_api_key_paste_button")
                                    ) {
                                        Icon(
                                            Icons.Rounded.ContentPaste,
                                            contentDescription = "Paste API key",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = { showKeyText = !showKeyText },
                                    modifier = Modifier.testTag("gemini_api_key_visibility_toggle")
                                ) {
                                    Icon(
                                        imageVector = if (showKeyText) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = if (showKeyText) "Hide API key" else "Show API key",
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("gemini_api_key_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { runCatching { uriHandler.openUri(selectedProvider.keyPortalUrl) } },
                            shape = CircleShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("gemini_api_key_get_link")
                        ) {
                            Text(
                                text = if (selectedProvider.isFreeTierHighlighted) "Get free key" else "Get key",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Icon(
                                Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                        if (hasKeyForSelected && !isTesting) {
                            TextButton(
                                onClick = {
                                    onClearKey(selectedProvider)
                                    keyInput = ""
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("gemini_api_key_clear_button")
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Remove", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }

            // Live / tracked Usage % card
            AiUsagePercentCard(
                provider = selectedProvider,
                usage = usageMap[selectedProvider],
                compact = false
            )

            // Verification status banner
            AnimatedVisibility(visible = verificationState !is AiKeyVerificationState.Idle) {
                when (verificationState) {
                    is AiKeyVerificationState.Testing -> {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(
                                    text = "Verifying connection…",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        }
                    }
                    is AiKeyVerificationState.Verified -> {
                        Surface(
                            color = StatusGreen.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, StatusGreen.copy(alpha = 0.55f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("ai_key_verified_badge")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = StatusGreen, modifier = Modifier.size(18.dp))
                                Text(
                                    text = verificationState.message,
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = StatusGreen
                                )
                            }
                        }
                    }
                    is AiKeyVerificationState.Failed -> {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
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
            }

            Button(
                enabled = canVerifyAndSave,
                onClick = {
                    val effectiveKey = keyInput.trim().ifEmpty { null }
                    val effectiveBaseUrl = when (selectedProvider) {
                        AiProvider.CUSTOM -> customBaseUrlInput.trim().ifEmpty { AiProvider.CUSTOM.baseUrl }
                        AiProvider.CLOUDFLARE -> cloudflareIdParsed ?: customBaseUrlInput.trim()
                        else -> null
                    }
                    onVerifyAndSaveConfig(selectedProvider, effectiveKey, "", effectiveBaseUrl)
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("gemini_api_key_save_button")
            ) {
                if (isTesting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = if (isTesting) "Verifying…" else if (hasKeyForSelected && keyInput.isBlank()) "Re-verify & Set Active" else "Verify & Connect",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }
    }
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
    usageMap: Map<AiProvider, AiProviderUsageSnapshot> = emptyMap(),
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
    val activeProvider = providerSettings.selectedProvider
    val usage = usageMap[activeProvider]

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
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Magic Edit",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = targetClipName ?: "No video selected",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { if (!isRunning) onDismiss() },
                    modifier = Modifier.testTag("ai_magic_close_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            AiProviderPillHeader(
                provider = activeProvider,
                hasKey = providerSettings.hasActiveKey,
                usage = usage,
                enabled = !isRunning,
                onOpenKeys = onOpenApiKeySettings
            )

            // Style cards row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiMagicPreset.entries.forEach { preset ->
                    val isSelected = selectedPreset == preset
                    val icon = when (preset) {
                        AiMagicPreset.VIRAL_REEL -> Icons.Rounded.Bolt
                        AiMagicPreset.REMOVE_SILENCES -> Icons.Rounded.GraphicEq
                        AiMagicPreset.BEAT_SYNC -> Icons.Rounded.MusicNote
                    }
                    Surface(
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            if (isSelected) 1.5.dp else 1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier
                            .width(138.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !isRunning) {
                                selectedPreset = preset
                                promptText = preset.prompt
                            }
                            .testTag("ai_preset_${preset.name.lowercase()}")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = preset.label,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            Text(
                                text = preset.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = promptText,
                onValueChange = {
                    promptText = it.take(500)
                    selectedPreset = null
                },
                enabled = !isRunning,
                label = { Text("Direct your edit") },
                placeholder = { Text("e.g. Fast vertical reel with face tracking and captions") },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    if (promptText.isNotEmpty() && !isRunning) {
                        IconButton(
                            onClick = {
                                promptText = ""
                                selectedPreset = null
                            },
                            modifier = Modifier.testTag("ai_magic_clear_prompt_button")
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear prompt", modifier = Modifier.size(18.dp))
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("ai_magic_prompt_input")
            )

            // Grouped Options card
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (cachedSrtInfo != null) {
                        val usingCachedSrt = !forceRetranscribe
                        val speakerSuffix = if (cachedSrtInfo.speakerCount > 1) " · ${cachedSrtInfo.speakerCount} speakers" else ""
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .testTag("ai_magic_cached_srt_banner"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (usingCachedSrt) Icons.Rounded.ClosedCaption else Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = if (usingCachedSrt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (usingCachedSrt) "Saved SRT · ${cachedSrtInfo.cueCount} cues$speakerSuffix" else "Will re-transcribe audio",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (usingCachedSrt) "Skips audio upload to save quota" else "Updates saved transcript",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = { onToggleForceRetranscribe(!forceRetranscribe) },
                                enabled = !isRunning,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_magic_retranscribe_toggle")
                            ) {
                                Text(if (usingCachedSrt) "Refresh" else "Use SRT")
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                    }

                    // Music row
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.MusicNote, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Text(
                            text = aiMusicName ?: "Background music (optional)",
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
                                Icon(Icons.Rounded.Close, contentDescription = "Remove music", modifier = Modifier.size(16.dp))
                            }
                        }
                        TextButton(
                            onClick = onPickMusic,
                            enabled = !isRunning,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("ai_magic_pick_music_button")
                        ) {
                            Text(if (aiMusicName != null) "Change" else "Add")
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

                    // Privacy / Metadata toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Strip metadata on export",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Removes EXIF, location & device info",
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
                }
            }

            when (editState) {
                is AiMagicEditState.Running -> {
                    AiRunProgressCard(
                        stage = editState.stage,
                        progress = editState.progress,
                        onCancel = onCancelMagicEdit,
                        cancelTestTag = "ai_magic_cancel_button"
                    )
                }
                is AiMagicEditState.Failed -> {
                    AiErrorBanner(editState.message)
                    Button(
                        onClick = { onStartMagicEdit(promptText) },
                        enabled = targetClipName != null && promptText.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("ai_magic_retry_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Retry AI Edit", fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    Button(
                        onClick = { onStartMagicEdit(promptText) },
                        enabled = targetClipName != null && promptText.isNotBlank(),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("ai_magic_generate_button")
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generate AI Edit", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KrypticAiSubtitlesBottomSheet(
    targetClipName: String?,
    providerSettings: AiProviderSettings,
    subtitlesState: AiSubtitlesState,
    detectMultiSpeaker: Boolean,
    cachedSrtInfo: CachedAiSrtInfo? = null,
    forceRetranscribe: Boolean = false,
    usageMap: Map<AiProvider, AiProviderUsageSnapshot> = emptyMap(),
    onToggleMultiSpeaker: (Boolean) -> Unit,
    onToggleForceRetranscribe: (Boolean) -> Unit,
    onOpenApiKeySettings: () -> Unit,
    onGenerateSubtitles: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isRunning = subtitlesState is AiSubtitlesState.Running
    val activeProvider = providerSettings.selectedProvider
    val usage = usageMap[activeProvider]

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
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.ClosedCaption,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Subtitles",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Captions only · keeps your cuts & look untouched",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { if (!isRunning) onDismiss() },
                    modifier = Modifier.testTag("ai_subtitles_close_button")
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close")
                }
            }

            AiProviderPillHeader(
                provider = activeProvider,
                hasKey = providerSettings.hasActiveKey,
                usage = usage,
                enabled = !isRunning,
                onOpenKeys = onOpenApiKeySettings
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainer,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Detect multiple speakers",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Separates voices with distinct speaker colors",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = detectMultiSpeaker,
                            enabled = !isRunning,
                            onCheckedChange = onToggleMultiSpeaker,
                            modifier = Modifier.testTag("ai_subtitles_multispeaker_switch")
                        )
                    }

                    if (cachedSrtInfo != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                        val usingCachedSrt = !forceRetranscribe
                        val speakerSuffix = if (cachedSrtInfo.speakerCount > 1) " · ${cachedSrtInfo.speakerCount} speakers" else ""
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .testTag("ai_subtitles_cached_srt_banner"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = if (usingCachedSrt) Icons.Rounded.CheckCircle else Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = if (usingCachedSrt) StatusGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (usingCachedSrt) "Saved SRT ready (${cachedSrtInfo.cueCount} cues$speakerSuffix)" else "Re-transcribe from scratch",
                                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (usingCachedSrt) "Instant load · uses 0 API tokens" else "Runs fresh transcription & speaker pass",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            TextButton(
                                onClick = { onToggleForceRetranscribe(!forceRetranscribe) },
                                enabled = !isRunning,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("ai_subtitles_retranscribe_toggle")
                            ) {
                                Text(if (usingCachedSrt) "Re-run" else "Use SRT")
                            }
                        }
                    }
                }
            }

            if (!activeProvider.supportsAudioUpload) {
                AiErrorBanner("${activeProvider.displayName} doesn't support audio upload. Tap the provider bar above to pick Groq, Gemini, Cloudflare, Hugging Face, Vercel AI, or OpenAI.")
            }

            when (subtitlesState) {
                is AiSubtitlesState.Running -> {
                    AiRunProgressCard(
                        stage = subtitlesState.stage,
                        progress = subtitlesState.progress,
                        onCancel = onCancel,
                        cancelTestTag = "ai_subtitles_cancel_button"
                    )
                }
                is AiSubtitlesState.Failed -> {
                    AiErrorBanner(subtitlesState.message)
                    Button(
                        onClick = onGenerateSubtitles,
                        enabled = targetClipName != null && activeProvider.supportsAudioUpload,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("ai_subtitles_retry_button")
                    ) {
                        Icon(Icons.Rounded.ClosedCaption, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Retry Subtitles", fontWeight = FontWeight.Bold)
                    }
                }
                else -> {
                    Button(
                        onClick = onGenerateSubtitles,
                        enabled = targetClipName != null && activeProvider.supportsAudioUpload,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("ai_subtitles_generate_button")
                    ) {
                        Icon(Icons.Rounded.ClosedCaption, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (cachedSrtInfo != null && !forceRetranscribe) "Load Saved Subtitles" else "Generate Subtitles",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiRunProgressCard(
    stage: String,
    progress: Float,
    onCancel: () -> Unit,
    cancelTestTag: String
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stage,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "${(progress * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            LinearProgressIndicator(
                progress = { progress.coerceIn(0f, 1f) },
                strokeCap = StrokeCap.Round,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
            )
            OutlinedButton(
                onClick = onCancel,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag(cancelTestTag)
            ) {
                Text("Cancel")
            }
        }
    }
}

@Composable
private fun AiErrorBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
