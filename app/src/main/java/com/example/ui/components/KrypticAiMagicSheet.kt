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
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DataUsage
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Preview
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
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
import androidx.compose.runtime.rememberUpdatedState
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
import com.example.model.AiCopilotTurn
import com.example.model.AiKeyVerificationState
import com.example.model.AiMagicEditState
import com.example.model.AiMagicPreset
import com.example.model.AiPendingPlanPreview
import com.example.model.AiProvider
import com.example.model.AiProviderSettings
import com.example.model.AiProviderUsageSnapshot
import com.example.model.AiSubtitleScope
import com.example.model.AiSubtitlesState
import com.example.model.CachedAiSrtInfo
import com.example.model.OfflineWhisperState
import java.util.Locale

private val StatusGreen = Color(0xFF22C55E)
private val StatusAmber = Color(0xFFFFB74D)

private fun rateLimitDashboardUrlFor(provider: AiProvider): String = when (provider) {
    AiProvider.GEMINI -> "https://aistudio.google.com/rate-limit"
    AiProvider.CLOUDFLARE -> "https://dash.cloudflare.com"
    AiProvider.GROQ -> "https://console.groq.com/settings/limits"
    AiProvider.OPENAI -> "https://platform.openai.com/usage"
    AiProvider.CLAUDE -> "https://console.anthropic.com/settings/limits"
    AiProvider.HUGGINGFACE -> "https://huggingface.co/settings/billing"
    AiProvider.VERCEL_AI -> "https://vercel.com/dashboard/ai-gateway"
    AiProvider.OPENROUTER -> "https://openrouter.ai/activity"
    AiProvider.NVIDIA_NIM -> "https://build.nvidia.com/settings/api-keys"
    AiProvider.REQUESTY -> "https://app.requesty.ai/usage"
    else -> provider.keyPortalUrl
}

private fun presetModelsForProvider(provider: AiProvider): List<String> = when (provider) {
    AiProvider.GEMINI -> listOf("auto", "gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.5-pro")
    AiProvider.OPENAI -> listOf("gpt-4o-mini", "gpt-4.1-mini", "gpt-4o")
    AiProvider.CLAUDE -> listOf("claude-haiku-4-5", "claude-sonnet-4-5", "claude-3-7-sonnet-latest")
    AiProvider.GROQ -> listOf("auto", "llama-3.3-70b-versatile", "llama-3.1-8b-instant", "openai/gpt-oss-120b")
    AiProvider.CLOUDFLARE -> listOf("auto", "@cf/meta/llama-3.3-70b-instruct-fp8-fast", "@cf/meta/llama-3.1-8b-instruct-fast", "@cf/qwen/qwen2.5-14b-instruct")
    AiProvider.HUGGINGFACE -> listOf("auto", "meta-llama/Llama-3.3-70B-Instruct", "Qwen/Qwen2.5-72B-Instruct")
    AiProvider.VERCEL_AI -> listOf("auto", "openai/gpt-4o-mini", "google/gemini-2.5-flash")
    AiProvider.OPENROUTER -> listOf("google/gemini-2.5-flash-lite", "openai/gpt-4o-mini", "anthropic/claude-haiku-4.5")
    AiProvider.OPENCODE -> listOf("opencode/big-pickle", "gpt-4o-mini")
    AiProvider.NVIDIA_NIM -> listOf("auto", "meta/llama-3.3-70b-instruct", "qwen/qwen2.5-72b-instruct", "nvidia/llama-3.1-nemotron-70b-instruct")
    AiProvider.REQUESTY -> listOf("auto", "google/gemini-2.5-flash", "openai/gpt-4o-mini", "anthropic/claude-sonnet-4-5")
    AiProvider.CUSTOM -> listOf(provider.defaultModelId)
}

@Composable
private fun AiUsagePercentCard(
    provider: AiProvider,
    usage: AiProviderUsageSnapshot?,
    compact: Boolean = false,
    onResetUsage: (() -> Unit)? = null
) {
    val pct = usage?.displayUsedPercent
    val isLive = usage?.isLivePercent == true
    val uriHandler = LocalUriHandler.current
    val barColor = when {
        pct == null -> MaterialTheme.colorScheme.primary
        pct >= 85 -> MaterialTheme.colorScheme.error
        pct >= 60 -> StatusAmber
        else -> StatusGreen
    }

    if (compact) {
        val label = when {
            pct != null && isLive -> "$pct% used"
            pct != null -> "~$pct% app"
            (usage?.todayRequests ?: 0) > 0 -> "${usage!!.todayRequests} app calls"
            else -> "App usage"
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
                    text = if (isLive) "${usage?.liveWindowLabel ?: "Rate window"} (live)" else "Tracked in app today",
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
                    provider.freeTierSummary ?: "Counts only API calls made inside Kryptic today."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (!isLive) {
                val extra = usage?.estimatedDailyBasis?.let { " · $it" }.orEmpty()
                Text(
                    text = "Counts only API calls made inside Kryptic today$extra",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = { runCatching { uriHandler.openUri(rateLimitDashboardUrlFor(provider)) } },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("ai_usage_check_limits_button")
                ) {
                    Text("Check limits", style = MaterialTheme.typography.labelMedium)
                    Spacer(modifier = Modifier.width(4.dp))
                    Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(13.dp))
                }
                Spacer(modifier = Modifier.weight(1f))
                if (onResetUsage != null && usage?.hasAnyData == true) {
                    TextButton(
                        onClick = onResetUsage,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("ai_usage_reset_button")
                    ) {
                        Text("Reset", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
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
    discoveredModelsMap: Map<AiProvider, List<String>> = emptyMap(),
    onVerifyAndSaveConfig: (provider: AiProvider, rawKey: String?, modelId: String, customBaseUrl: String?) -> Unit,
    onSwitchProvider: (provider: AiProvider, modelId: String, customBaseUrl: String?) -> Unit = { _, _, _ -> },
    onRefreshModels: (provider: AiProvider, rawKeyOverride: String?, customBaseUrlOverride: String?) -> Unit = { _, _, _ -> },
    onCancelVerification: () -> Unit = {},
    onResetUsage: (AiProvider) -> Unit = {},
    onClearKey: (AiProvider) -> Unit,
    onResetVerification: () -> Unit = {},
    offlineWhisperState: OfflineWhisperState = OfflineWhisperState.NotInstalled,
    installedWhisperModels: Set<com.example.model.OfflineWhisperModel> = emptySet(),
    onSelectWhisperModel: (com.example.model.OfflineWhisperModel) -> Unit = {},
    onDownloadWhisper: () -> Unit = {},
    onCancelWhisperDownload: () -> Unit = {},
    onDeleteWhisper: () -> Unit = {},
    onToggleAutoUseWhisper: (Boolean) -> Unit = {},
    onDismiss: () -> Unit
) {
    val isTesting = verificationState is AiKeyVerificationState.Testing
    val latestIsTesting by rememberUpdatedState(isTesting)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !latestIsTesting }
    )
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
    var selectedModelInput by remember(selectedProvider, settings) {
        mutableStateOf(settings.modelIdFor(selectedProvider))
    }
    var showModelDropdown by remember { mutableStateOf(false) }
    var showKeyText by remember { mutableStateOf(false) }

    val hasKeyForSelected = settings.hasKeyFor(selectedProvider)
    val hintForSelected = settings.hintFor(selectedProvider)
    val cloudflareIdParsed = if (selectedProvider == AiProvider.CLOUDFLARE) {
        AiProvider.extractCloudflareAccountId(customBaseUrlInput)
    } else null
    val isCustomValid = when (selectedProvider) {
        AiProvider.CUSTOM -> customBaseUrlInput.trim().startsWith("http://") ||
            customBaseUrlInput.trim().startsWith("https://")
        AiProvider.CLOUDFLARE -> cloudflareIdParsed != null
        else -> true
    }
    val effectiveModelInput = selectedModelInput.trim().ifEmpty { selectedProvider.defaultModelId }
    val isModelUnchanged = effectiveModelInput == settings.modelIdFor(selectedProvider)
    val isUrlUnchanged = when (selectedProvider) {
        AiProvider.CUSTOM -> customBaseUrlInput.trim().trimEnd('/') == settings.baseUrlFor(AiProvider.CUSTOM)
        AiProvider.CLOUDFLARE -> (cloudflareIdParsed ?: customBaseUrlInput.trim()) == settings.accountIdFor(AiProvider.CLOUDFLARE).orEmpty()
        else -> true
    }
    val isActiveConnectedUnchanged = selectedProvider == settings.selectedProvider &&
        hasKeyForSelected && keyInput.isBlank() && isUrlUnchanged && isModelUnchanged
    val effectiveBaseUrl = when (selectedProvider) {
        AiProvider.CUSTOM -> customBaseUrlInput.trim().ifEmpty { AiProvider.CUSTOM.baseUrl }
        AiProvider.CLOUDFLARE -> cloudflareIdParsed ?: customBaseUrlInput.trim()
        else -> null
    }
    val modelChoices = remember(selectedProvider, discoveredModelsMap[selectedProvider]) {
        buildList {
            discoveredModelsMap[selectedProvider].orEmpty().forEach { if (it !in this) add(it) }
            presetModelsForProvider(selectedProvider).forEach { if (it !in this) add(it) }
        }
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
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !isTesting),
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
                    enabled = !isTesting,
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

                    // Per-provider AI Model selector + editable model ID + live refresh
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = selectedModelInput,
                                onValueChange = {
                                    selectedModelInput = it
                                    onResetVerification()
                                },
                                enabled = !isTesting,
                                label = { Text("Model (${selectedProvider.displayName.substringBefore(" (")})") },
                                placeholder = { Text(selectedProvider.defaultModelId) },
                                singleLine = true,
                                leadingIcon = {
                                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                },
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if ((hasKeyForSelected || keyInput.isNotBlank()) && !isTesting) {
                                            IconButton(
                                                onClick = {
                                                    onRefreshModels(
                                                        selectedProvider,
                                                        keyInput.trim().ifEmpty { null },
                                                        effectiveBaseUrl
                                                    )
                                                },
                                                modifier = Modifier.testTag("ai_model_refresh_button")
                                            ) {
                                                Icon(
                                                    Icons.Rounded.Refresh,
                                                    contentDescription = "Refresh available models",
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                        }
                                        IconButton(
                                            enabled = !isTesting,
                                            onClick = { showModelDropdown = true },
                                            modifier = Modifier.testTag("ai_model_dropdown_button")
                                        ) {
                                            Icon(
                                                Icons.Rounded.ArrowDropDown,
                                                contentDescription = "Choose model",
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_model_input")
                            )
                            DropdownMenu(
                                expanded = showModelDropdown,
                                onDismissRequest = { showModelDropdown = false }
                            ) {
                                modelChoices.forEach { choice ->
                                    val isCurrent = choice == selectedModelInput.trim()
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (choice.equals("auto", ignoreCase = true)) {
                                                    "auto (Best available)"
                                                } else choice,
                                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        },
                                        onClick = {
                                            selectedModelInput = choice
                                            showModelDropdown = false
                                            onResetVerification()
                                        }
                                    )
                                }
                            }
                        }
                    }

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
                compact = false,
                onResetUsage = { onResetUsage(selectedProvider) }
            )

            // On-demand downloadable Offline Speech Models (Base / Small / Large v3 Turbo)
            OfflineWhisperModelCard(
                selectedModel = settings.selectedWhisperModel,
                installedModels = installedWhisperModels,
                whisperState = offlineWhisperState,
                autoUseEnabled = settings.autoUseOfflineWhisper,
                enabled = !isTesting,
                onSelectModel = onSelectWhisperModel,
                onDownload = onDownloadWhisper,
                onCancel = onCancelWhisperDownload,
                onDelete = onDeleteWhisper,
                onToggleAutoUse = onToggleAutoUseWhisper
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

            if (isTesting) {
                Button(
                    enabled = false,
                    onClick = {},
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("gemini_api_key_save_button")
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Verifying…",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
                OutlinedButton(
                    onClick = onCancelVerification,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("ai_key_cancel_verification_button")
                ) {
                    Text("Cancel verification", fontWeight = FontWeight.SemiBold)
                }
            } else if (isActiveConnectedUnchanged) {
                Button(
                    enabled = false,
                    onClick = {},
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("gemini_api_key_save_button")
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Connected & Active",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
                OutlinedButton(
                    onClick = {
                        onVerifyAndSaveConfig(selectedProvider, null, effectiveModelInput, effectiveBaseUrl)
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("ai_key_retest_button")
                ) {
                    Text("Re-test connection", fontWeight = FontWeight.SemiBold)
                }
            } else if (hasKeyForSelected && keyInput.isBlank() && isCustomValid) {
                Button(
                    enabled = true,
                    onClick = {
                        onSwitchProvider(selectedProvider, effectiveModelInput, effectiveBaseUrl)
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("gemini_api_key_save_button")
                ) {
                    Text(
                        text = if (selectedProvider == settings.selectedProvider) {
                            "Save Model Settings"
                        } else {
                            "Switch to ${selectedProvider.displayName.substringBefore(" (")}"
                        },
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
                OutlinedButton(
                    onClick = {
                        onVerifyAndSaveConfig(selectedProvider, null, effectiveModelInput, effectiveBaseUrl)
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("ai_key_retest_button")
                ) {
                    Text("Re-test & Save", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Button(
                    enabled = canVerifyAndSave,
                    onClick = {
                        val effectiveKey = keyInput.trim().ifEmpty { null }
                        onVerifyAndSaveConfig(selectedProvider, effectiveKey, effectiveModelInput, effectiveBaseUrl)
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("gemini_api_key_save_button")
                ) {
                    Text(
                        text = "Verify & Connect",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
                    )
                }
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
    onDismiss: () -> Unit,
    copilotHistory: List<AiCopilotTurn> = emptyList(),
    pendingPlanPreview: AiPendingPlanPreview? = null,
    canUndo: Boolean = false,
    onUndoLastEdit: () -> Unit = {},
    onClearCopilotHistory: () -> Unit = {},
    onTogglePreviewBeforeApply: (Boolean) -> Unit = {},
    onSaveCustomRules: (String) -> Unit = {},
    onConfirmPendingPlan: () -> Unit = {},
    onDismissPendingPlan: () -> Unit = {},
    onTogglePendingOp: (Int) -> Unit = {}
) {
    var promptText by remember { mutableStateOf("") }
    var selectedPreset by remember { mutableStateOf<AiMagicPreset?>(null) }
    val isRunning = editState is AiMagicEditState.Running
    val latestIsRunning by rememberUpdatedState(isRunning)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !latestIsRunning }
    )
    val activeProvider = providerSettings.selectedProvider
    val usage = usageMap[activeProvider]

    ModalBottomSheet(
        onDismissRequest = { if (!isRunning) onDismiss() },
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !isRunning),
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
                    enabled = !isRunning,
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
                        AiMagicPreset.DOCUMENTARY -> Icons.Rounded.Movie
                        AiMagicPreset.REMOVE_SILENCES -> Icons.Rounded.GraphicEq
                        AiMagicPreset.PODCAST -> Icons.Rounded.Podcasts
                        AiMagicPreset.BEAT_SYNC -> Icons.Rounded.MusicNote
                        AiMagicPreset.AUDIO_CAPTIONS_CLEAN -> Icons.Rounded.Tune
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

            if (selectedPreset == AiMagicPreset.VIRAL_REEL) {
                Text(
                    text = "Tip: Viral 9:16 builds a fresh vertical edit and may replace current cuts. Turn on \"Preview plan before applying\" or use Undo anytime.",
                    style = MaterialTheme.typography.labelSmall,
                    color = StatusAmber
                )
            }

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

                    // Preview plan toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Preview,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Preview plan before applying",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Review checklist & warnings before editing timeline",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = providerSettings.previewPlanBeforeApply,
                            enabled = !isRunning,
                            onCheckedChange = onTogglePreviewBeforeApply,
                            modifier = Modifier.testTag("ai_preview_plan_switch")
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))

                    // Strip metadata toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Strip metadata on export",
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "Remove location, EXIF & device info from final video",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = stripMetadata,
                            enabled = !isRunning,
                            onCheckedChange = onToggleStripMetadata,
                            modifier = Modifier.testTag("ai_strip_metadata_switch")
                        )
                    }

                    // Collapsible Custom Editing Rules
                    var showCustomRules by remember { mutableStateOf(false) }
                    var rulesDraft by remember(providerSettings.customEditingRules) {
                        mutableStateOf(providerSettings.customEditingRules)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(enabled = !isRunning) { showCustomRules = !showCustomRules }
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .testTag("ai_custom_rules_toggle"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Text(
                            text = if (providerSettings.customEditingRules.isNotBlank()) "Custom editing rules (active)" else "Custom editing rules (optional)",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Icon(Icons.Rounded.ArrowDropDown, contentDescription = "Toggle custom rules", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    AnimatedVisibility(visible = showCustomRules) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp)
                                .padding(bottom = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = rulesDraft,
                                onValueChange = { rulesDraft = it.take(800) },
                                enabled = !isRunning,
                                placeholder = { Text("e.g. Always keep B-roll muted, warm film grade, bold uppercase hook titles") },
                                minLines = 2,
                                maxLines = 4,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_custom_rules_input")
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(
                                    onClick = {
                                        onSaveCustomRules(rulesDraft)
                                        showCustomRules = false
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("ai_custom_rules_save_button")
                                ) {
                                    Text("Save Rules", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }

            // Recent Copilot turns with 1-tap Undo
            if (copilotHistory.isNotEmpty() && pendingPlanPreview == null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_copilot_history_card")
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Recent AI edits (${copilotHistory.size})",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f)
                            )
                            if (canUndo) {
                                TextButton(
                                    onClick = onUndoLastEdit,
                                    enabled = !isRunning,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("ai_copilot_undo_button")
                                ) {
                                    Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Undo")
                                }
                            }
                            TextButton(
                                onClick = onClearCopilotHistory,
                                enabled = !isRunning,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text("Clear", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        copilotHistory.takeLast(3).reversed().forEach { turn ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = turn.prompt,
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = turn.summary,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // Plan Diff Preview Card (when Preview Plan Before Applying is enabled)
            if (pendingPlanPreview != null) {
                val hasInteractiveOps = pendingPlanPreview.usePatchMode && pendingPlanPreview.operations.isNotEmpty()
                val approvedCount = pendingPlanPreview.approvedOpIndices.size
                val canApplyPlan = !hasInteractiveOps || approvedCount > 0
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(
                        1.dp,
                        if (pendingPlanPreview.hasRevisionConflict) StatusAmber.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ai_pending_plan_card")
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (hasInteractiveOps) {
                                "Preview Planned Edits ($approvedCount/${pendingPlanPreview.operations.size} selected)"
                            } else {
                                "Preview Planned Edits (${pendingPlanPreview.actionLines.size})"
                            },
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (pendingPlanPreview.hasRevisionConflict && !pendingPlanPreview.conflictMessage.isNullOrBlank()) {
                            Surface(
                                color = StatusAmber.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.45f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("ai_plan_conflict_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Warning,
                                        contentDescription = "Timeline changed warning",
                                        tint = StatusAmber,
                                        modifier = Modifier
                                            .padding(top = 1.dp)
                                            .size(16.dp)
                                    )
                                    Text(
                                        text = pendingPlanPreview.conflictMessage,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                        if (hasInteractiveOps) {
                            pendingPlanPreview.operations.take(24).forEachIndexed { idx, op ->
                                val isChecked = idx in pendingPlanPreview.approvedOpIndices
                                val line = pendingPlanPreview.actionLines.getOrNull(idx)
                                    ?: "${op.op}${op.clipId?.let { " ($it)" } ?: ""}"
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onTogglePendingOp(idx) }
                                        .padding(end = 6.dp)
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { onTogglePendingOp(idx) },
                                        modifier = Modifier
                                            .minimumInteractiveComponentSize()
                                            .testTag("ai_plan_op_checkbox_$idx")
                                    )
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isChecked) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        } else {
                            pendingPlanPreview.actionLines.take(12).forEach { line ->
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = StatusGreen,
                                        modifier = Modifier
                                            .padding(top = 2.dp)
                                            .size(14.dp)
                                    )
                                    Text(
                                        text = line,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                        val skippedIssues = pendingPlanPreview.validationIssues.filter { it.wasSkipped }
                        if (skippedIssues.isNotEmpty()) {
                            Text(
                                text = "Skipped (${skippedIssues.size}): " + skippedIssues.take(3).joinToString("; ") { it.reason },
                                style = MaterialTheme.typography.labelSmall,
                                color = StatusAmber
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onDismissPendingPlan,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("ai_plan_cancel_button")
                            ) {
                                Text("Revise")
                            }
                            Button(
                                onClick = onConfirmPendingPlan,
                                enabled = canApplyPlan,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("ai_plan_apply_button")
                            ) {
                                val applyLabel = when {
                                    hasInteractiveOps && pendingPlanPreview.hasRevisionConflict -> "Apply Valid ($approvedCount)"
                                    hasInteractiveOps -> "Apply ($approvedCount)"
                                    pendingPlanPreview.hasRevisionConflict -> "Apply Valid Ops"
                                    else -> "Apply Plan"
                                }
                                Text(applyLabel, fontWeight = FontWeight.Bold)
                            }
                        }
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
                    if (pendingPlanPreview == null) {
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
                            Text(
                                text = if (providerSettings.previewPlanBeforeApply) "Draft Edit Plan" else "Generate AI Edit",
                                fontWeight = FontWeight.Bold
                            )
                        }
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
    onDismiss: () -> Unit,
    subtitleScope: AiSubtitleScope = AiSubtitleScope.ALL_SPEAKING_CLIPS,
    onSelectSubtitleScope: (AiSubtitleScope) -> Unit = {},
    offlineWhisperState: OfflineWhisperState = OfflineWhisperState.NotInstalled,
    installedWhisperModels: Set<com.example.model.OfflineWhisperModel> = emptySet(),
    onSelectWhisperModel: (com.example.model.OfflineWhisperModel) -> Unit = {},
    onDownloadWhisper: () -> Unit = {},
    onCancelWhisperDownload: () -> Unit = {},
    onDeleteWhisper: () -> Unit = {},
    onToggleAutoUseWhisper: (Boolean) -> Unit = {}
) {
    val isRunning = subtitlesState is AiSubtitlesState.Running
    val latestIsRunning by rememberUpdatedState(isRunning)
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !latestIsRunning }
    )
    val activeProvider = providerSettings.selectedProvider
    val usage = usageMap[activeProvider]
    val whisperReady = offlineWhisperState is OfflineWhisperState.Ready
    val canRunSubtitles = targetClipName != null && (whisperReady || (providerSettings.hasActiveKey && activeProvider.supportsAudioUpload))

    ModalBottomSheet(
        onDismissRequest = { if (!isRunning) onDismiss() },
        sheetState = sheetState,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = !isRunning),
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
                    enabled = !isRunning,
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
                    if (cachedSrtInfo != null) {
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
                                    text = if (usingCachedSrt) "Instant load · uses 0 API tokens" else "Runs fresh transcription pass",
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
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ClosedCaption,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Fast single-speaker verbatim captions · edit speaker labels anytime in Subtitle Studio.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Scope selector: All speaking clips vs Selected clip only
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AiSubtitleScope.entries.forEach { scope ->
                    val selected = scope == subtitleScope
                    Surface(
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceContainer,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            if (selected) 1.5.dp else 1.dp,
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !isRunning) { onSelectSubtitleScope(scope) }
                            .testTag("ai_subtitle_scope_${scope.name.lowercase()}")
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = scope.label,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = scope.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // On-demand downloadable Offline Speech Models (Base / Small / Large v3 Turbo)
            OfflineWhisperModelCard(
                selectedModel = providerSettings.selectedWhisperModel,
                installedModels = installedWhisperModels,
                whisperState = offlineWhisperState,
                autoUseEnabled = providerSettings.autoUseOfflineWhisper,
                enabled = !isRunning,
                onSelectModel = onSelectWhisperModel,
                onDownload = onDownloadWhisper,
                onCancel = onCancelWhisperDownload,
                onDelete = onDeleteWhisper,
                onToggleAutoUse = onToggleAutoUseWhisper
            )

            if (!whisperReady && installedWhisperModels.isEmpty() && !activeProvider.supportsAudioUpload) {
                AiErrorBanner("Download an offline Whisper model above, or tap the provider bar to pick Groq, Gemini, Cloudflare, Hugging Face, Vercel AI, or OpenAI.")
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
                        enabled = canRunSubtitles,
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
                    val willUseOffline = whisperReady && (
                        providerSettings.autoUseOfflineWhisper ||
                            !providerSettings.hasActiveKey ||
                            !activeProvider.supportsAudioUpload
                        )
                    Button(
                        onClick = onGenerateSubtitles,
                        enabled = canRunSubtitles,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("ai_subtitles_generate_button")
                    ) {
                        Icon(Icons.Rounded.ClosedCaption, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = when {
                                cachedSrtInfo != null && !forceRetranscribe -> "Load Saved Subtitles"
                                willUseOffline -> "Generate Subtitles (Offline)"
                                else -> "Generate Subtitles (${activeProvider.displayName.substringBefore(" (")})"
                            },
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun OfflineWhisperModelCard(
    whisperState: OfflineWhisperState,
    autoUseEnabled: Boolean,
    enabled: Boolean,
    onDownload: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onToggleAutoUse: (Boolean) -> Unit,
    selectedModel: com.example.model.OfflineWhisperModel = com.example.model.OfflineWhisperModel.SMALL,
    installedModels: Set<com.example.model.OfflineWhisperModel> = emptySet(),
    onSelectModel: (com.example.model.OfflineWhisperModel) -> Unit = {}
) {
    val isDownloading = whisperState is OfflineWhisperState.Downloading
    val isSelectedReady = selectedModel in installedModels ||
        (whisperState is OfflineWhisperState.Ready && whisperState.model == selectedModel)
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            1.dp,
            if (isSelectedReady) StatusGreen.copy(alpha = 0.4f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("offline_whisper_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = when (whisperState) {
                        is OfflineWhisperState.Ready -> Icons.Rounded.CheckCircle
                        is OfflineWhisperState.Error -> Icons.Rounded.ErrorOutline
                        else -> Icons.Rounded.Download
                    },
                    contentDescription = null,
                    tint = when (whisperState) {
                        is OfflineWhisperState.Ready -> StatusGreen
                        is OfflineWhisperState.Error -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(20.dp)
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Offline Speech Model (${selectedModel.displayName})",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    val subtitle = when {
                        whisperState is OfflineWhisperState.Downloading && whisperState.model == selectedModel ->
                            "${whisperState.currentFileLabel} · ${whisperState.bytesRead / (1024 * 1024)} / ${whisperState.totalBytes / (1024 * 1024)} MB"
                        whisperState is OfflineWhisperState.Ready && whisperState.model == selectedModel ->
                            "Ready · ${whisperState.sizeBytes / (1024 * 1024)} MB on device · ${whisperState.variantLabel}"
                        whisperState is OfflineWhisperState.Error && whisperState.model == selectedModel ->
                            whisperState.message
                        else -> selectedModel.description
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (whisperState is OfflineWhisperState.Error && whisperState.model == selectedModel) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // 3-model selector: Base (~144 MB), Small (~300 MB), Large v3 Turbo (~760 MB)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                com.example.model.OfflineWhisperModel.entries.forEach { model ->
                    val isSelected = model == selectedModel
                    val isReady = model in installedModels
                    FilterChip(
                        selected = isSelected,
                        enabled = enabled && !isDownloading,
                        onClick = { onSelectModel(model) },
                        label = {
                            Text(
                                text = "${model.shortLabel} · ${model.approxTotalMb} MB" + if (isReady) " ✓" else "",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
                            )
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("whisper_model_chip_${model.id}")
                    )
                }
            }

            when (whisperState) {
                OfflineWhisperState.NotInstalled -> {
                    OutlinedButton(
                        onClick = onDownload,
                        enabled = enabled,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("whisper_download_button")
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Download ${selectedModel.shortLabel} (~${selectedModel.approxTotalMb} MB)", fontWeight = FontWeight.SemiBold)
                    }
                }
                is OfflineWhisperState.Downloading -> {
                    LinearProgressIndicator(
                        progress = { whisperState.progress.coerceIn(0f, 1f) },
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
                            .testTag("whisper_cancel_button")
                    ) {
                        Text("Cancel Download")
                    }
                }
                is OfflineWhisperState.Ready -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Auto-use for non-dialogue filter & subtitles",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = autoUseEnabled,
                            enabled = enabled,
                            onCheckedChange = onToggleAutoUse,
                            modifier = Modifier.testTag("whisper_auto_use_switch")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = onDelete,
                            enabled = enabled,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("whisper_delete_button")
                        ) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete Model", color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                is OfflineWhisperState.Error -> {
                    OutlinedButton(
                        onClick = onDownload,
                        enabled = enabled,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("whisper_retry_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Retry Download", fontWeight = FontWeight.SemiBold)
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
