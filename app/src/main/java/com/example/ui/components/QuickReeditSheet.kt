package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.TextMid
import com.example.data.BackgroundMusicMood
import com.example.data.CaptionPosition
import com.example.data.CaptionStyle
import com.example.data.ExportQuality
import com.example.data.TextFontStyle
import com.example.ui.BideoUiState
import kotlin.math.roundToInt

/**
 * Clean bottom sheet for Instant Re-edit on PreviewScreen:
 * adjust Music/SFX/Captions/Position/Quality/Hook/Progress/Watermark and re-render the cached MP4
 * in seconds without re-fetching footage or re-running AI story/TTS.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickReeditSheet(
    uiState: BideoUiState,
    onDismiss: () -> Unit,
    onBackgroundMusicSelect: (BackgroundMusicMood) -> Unit,
    onMusicVolumeChange: (Float) -> Unit,
    onSfxEnabledChange: (Boolean) -> Unit,
    onSfxVolumeChange: (Float) -> Unit,
    onCaptionStyleSelect: (CaptionStyle) -> Unit,
    onCaptionPositionSelect: (CaptionPosition) -> Unit,
    onTextFontStyleSelect: (TextFontStyle) -> Unit,
    onExportQualitySelect: (ExportQuality) -> Unit,
    onHookTitleEnabledChange: (Boolean) -> Unit,
    onProgressBarEnabledChange: (Boolean) -> Unit,
    onWatermarkTextChange: (String) -> Unit,
    onApplyReedit: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.72f),
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .width(38.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(BideoRadii.pill))
                        .background(BideoGradients.EmberSweep),
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("quick_reedit_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
            ) {
                IconBadge(
                    icon = Icons.Filled.AutoFixHigh,
                    size = 36.dp,
                    iconSize = 18.dp,
                    tint = EmberAmber,
                    container = MaterialTheme.colorScheme.surface,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.quick_reedit_title),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.quick_reedit_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            BideoDivider()

            // Music mood + Volume
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SectionEyebrow(text = "Background Music")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    BackgroundMusicMood.entries.forEach { mood ->
                        FilterChip(
                            selected = uiState.selectedBackgroundMusic == mood,
                            onClick = { onBackgroundMusicSelect(mood) },
                            label = { Text(mood.label) },
                        )
                    }
                }
                if (uiState.selectedBackgroundMusic != BackgroundMusicMood.NONE) {
                    LabeledVolumeSlider(
                        label = stringResource(R.string.music_volume_label),
                        value = uiState.musicVolume,
                        onValueChange = onMusicVolumeChange,
                        tag = "reedit_music_volume_slider",
                    )
                }
            }

            // SFX switch + Volume
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    SectionEyebrow(
                        text = stringResource(R.string.sound_effects_label),
                        modifier = Modifier.weight(1f),
                        fillWidth = false,
                    )
                    BideoSwitch(
                        checked = uiState.sfxEnabled,
                        onCheckedChange = onSfxEnabledChange,
                        tag = "reedit_sfx_switch",
                    )
                }
                if (uiState.sfxEnabled) {
                    LabeledVolumeSlider(
                        label = stringResource(R.string.sfx_volume_label),
                        value = uiState.sfxVolume,
                        onValueChange = onSfxVolumeChange,
                        tag = "reedit_sfx_volume_slider",
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            // Caption Style + Position + Font
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionEyebrow(text = "Captions")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CaptionStyle.entries.forEach { style ->
                        FilterChip(
                            selected = uiState.selectedCaptionStyle == style,
                            onClick = { onCaptionStyleSelect(style) },
                            label = { Text(style.label) },
                        )
                    }
                }
                if (uiState.selectedCaptionStyle != CaptionStyle.OFF) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CaptionPosition.entries.forEach { pos ->
                            SheetOptionPill(
                                label = pos.label,
                                selected = uiState.captionPosition == pos,
                                onClick = { onCaptionPositionSelect(pos) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("reedit_caption_pos_${pos.apiValue}"),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextFontStyle.entries.forEach { font ->
                            FilterChip(
                                selected = uiState.selectedTextFontStyle == font,
                                onClick = { onTextFontStyleSelect(font) },
                                label = { Text(font.label) },
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outline)

            // Export Quality + Hook Title + Progress Bar + Watermark
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionEyebrow(text = stringResource(R.string.export_quality_label))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ExportQuality.entries.forEach { quality ->
                        SheetOptionPill(
                            label = "${quality.label} · ${quality.shortBadge}",
                            selected = uiState.exportQuality == quality,
                            onClick = { onExportQualitySelect(quality) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("reedit_quality_${quality.apiValue}"),
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SheetOptionPill(
                        label = if (uiState.hookTitleEnabled) "Hook Title: On" else "Hook Title: Off",
                        selected = uiState.hookTitleEnabled,
                        onClick = { onHookTitleEnabledChange(!uiState.hookTitleEnabled) },
                        modifier = Modifier.weight(1f),
                    )
                    SheetOptionPill(
                        label = if (uiState.progressBarEnabled) "Timeline Bar: On" else "Timeline Bar: Off",
                        selected = uiState.progressBarEnabled,
                        onClick = { onProgressBarEnabledChange(!uiState.progressBarEnabled) },
                        modifier = Modifier.weight(1f),
                    )
                }

                OutlinedTextField(
                    value = uiState.watermarkText,
                    onValueChange = { onWatermarkTextChange(it.take(28)) },
                    label = { Text(stringResource(R.string.watermark_label)) },
                    placeholder = { Text(stringResource(R.string.watermark_placeholder)) },
                    singleLine = true,
                    shape = RoundedCornerShape(BideoRadii.tile),
                    colors = bideoFieldColors(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("reedit_watermark_input"),
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            EmberButton(
                onClick = onApplyReedit,
                label = stringResource(R.string.apply_reedit_cta),
                icon = Icons.Filled.AutoFixHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("apply_reedit_button"),
            )
        }
    }
}

@Composable
internal fun LabeledVolumeSlider(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "${(value.coerceIn(0f, 1f) * 100f).roundToInt()}%",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (value <= 0.001f) TextMid else EmberAmber,
            )
        }
        Slider(
            value = value.coerceIn(0f, 1f),
            onValueChange = onValueChange,
            valueRange = 0f..1f,
            steps = 0,
            colors = bideoSliderColors(),
            modifier = Modifier
                .fillMaxWidth()
                .testTag(tag),
        )
    }
}

@Composable
private fun SheetOptionPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BideoChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
    )
}
