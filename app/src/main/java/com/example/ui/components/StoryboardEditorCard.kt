package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.MovieCreation
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.SurfaceRaised
import com.example.data.EditableScene
import com.example.data.StoryboardDraft

@Composable
fun StoryboardEditorCard(
    draft: StoryboardDraft,
    onNarrationChange: (sceneId: String, value: String) -> Unit,
    onVisualChange: (sceneId: String, value: String) -> Unit,
    onMoveScene: (index: Int, delta: Int) -> Unit,
    onRemoveScene: (sceneId: String) -> Unit,
    onAddScene: () -> Unit,
    onRenderFinalVideo: () -> Unit,
    onDismiss: () -> Unit,
    musicEnabled: Boolean = true,
    sfxEnabled: Boolean = true,
    captionsEnabled: Boolean = true,
    onToggleMusic: () -> Unit = {},
    onToggleSfx: () -> Unit = {},
    onToggleCaptions: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    BideoCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("storyboard_editor_card"),
        contentPadding = BideoSpace.md,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(BideoSpace.md),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
                ) {
                    IconBadge(
                        icon = Icons.Filled.MovieCreation,
                        size = 36.dp,
                        iconSize = 18.dp,
                        tint = EmberAmber,
                        container = MaterialTheme.colorScheme.surfaceContainerLow,
                    )
                    Column {
                        Text(
                            text = "Scene Storyboard",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "${draft.scenes.size} scenes · Edit lines or visuals before creating",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_storyboard_button"),
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(SurfaceRaised)
                            .border(1.dp, BideoGradients.Hairline, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Close storyboard",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            draft.scenes.forEachIndexed { idx, scene ->
                SceneDraftItem(
                    index = idx,
                    total = draft.scenes.size,
                    scene = scene,
                    onNarrationChange = { onNarrationChange(scene.id, it) },
                    onVisualChange = { onVisualChange(scene.id, it) },
                    onMoveUp = { onMoveScene(idx, -1) },
                    onMoveDown = { onMoveScene(idx, 1) },
                    onDelete = { onRemoveScene(scene.id) },
                )
            }

            if (draft.scenes.size < 12) {
                EmberGhostButton(
                    onClick = onAddScene,
                    label = "Add Scene",
                    icon = Icons.Filled.Add,
                    height = 48.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_scene_button"),
                )
            }

            AudioCaptionQuickTogglesRow(
                musicEnabled = musicEnabled,
                sfxEnabled = sfxEnabled,
                captionsEnabled = captionsEnabled,
                onToggleMusic = onToggleMusic,
                onToggleSfx = onToggleSfx,
                onToggleCaptions = onToggleCaptions,
            )

            EmberButton(
                onClick = onRenderFinalVideo,
                label = "Create Final Video",
                icon = Icons.Filled.MovieCreation,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("render_storyboard_button"),
            )
        }
    }
}

@Composable
private fun SceneDraftItem(
    index: Int,
    total: Int,
    scene: EditableScene,
    onNarrationChange: (String) -> Unit,
    onVisualChange: (String) -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    BideoCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(BideoRadii.cardTight),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentPadding = BideoSpace.md,
    ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BideoSpace.xs),
                ) {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(BideoGradients.EmberSweep),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "${index + 1}",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = Color(0xFF080A0F),
                        )
                    }
                    Text(
                        text = "Scene ${index + 1}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SceneRingAction(
                        icon = Icons.Filled.ArrowUpward,
                        description = "Move scene up",
                        enabled = index > 0,
                        tint = MaterialTheme.colorScheme.onSurface,
                        onClick = onMoveUp,
                    )
                    SceneRingAction(
                        icon = Icons.Filled.ArrowDownward,
                        description = "Move scene down",
                        enabled = index < total - 1,
                        tint = MaterialTheme.colorScheme.onSurface,
                        onClick = onMoveDown,
                    )
                    if (total > 1) {
                        SceneRingAction(
                            icon = Icons.Filled.DeleteOutline,
                            description = "Remove scene",
                            enabled = true,
                            tint = MaterialTheme.colorScheme.error,
                            onClick = onDelete,
                        )
                    }
                }
            }

            OutlinedTextField(
                value = scene.narration,
                onValueChange = onNarrationChange,
                label = { Text("Voiceover line") },
                shape = RoundedCornerShape(12.dp),
                colors = bideoFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = scene.visualKeyword,
                onValueChange = onVisualChange,
                label = { Text("Visual scene idea") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = bideoFieldColors(),
                modifier = Modifier.fillMaxWidth(),
            )
    }
}

/** 48dp touch target wrapping a 32dp hairline ring — reorder and delete affordances per scene. */
@Composable
private fun SceneRingAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    tint: Color,
    onClick: () -> Unit,
) {
    val tick = rememberBideoTick()
    IconButton(onClick = { tick(); onClick() }, enabled = enabled) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(if (enabled) SurfaceRaised else Color.Transparent)
                .border(
                    width = 1.dp,
                    brush = if (enabled) {
                        BideoGradients.Hairline
                    } else {
                        SolidColor(Color.White.copy(alpha = 0.06f))
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = if (enabled) tint else tint.copy(alpha = 0.32f),
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
