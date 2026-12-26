package com.example.ui.components

import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.GeneratedVideo
import com.example.ui.theme.BideoGradients
import com.example.ui.theme.BideoRadii
import com.example.ui.theme.BideoSpace
import com.example.ui.theme.EmberAmber
import com.example.ui.theme.TextMid

@Composable
fun RecentVideosStrip(
    videos: List<GeneratedVideo>,
    activeJobId: String?,
    onOpenVideo: (GeneratedVideo) -> Unit,
    onDeleteVideo: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (videos.isEmpty()) {
        RecentVideosEmptyState(modifier = modifier)
        return
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("recent_videos_section"),
        verticalArrangement = Arrangement.spacedBy(BideoSpace.sm),
    ) {
        SectionEyebrow(
            text = "Recent videos",
            trailing = {
                Text(
                    text = "${videos.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = EmberAmber,
                )
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
        ) {
            videos.forEach { video ->
                RecentVideoTile(
                    video = video,
                    selected = video.jobId == activeJobId,
                    onOpen = { onOpenVideo(video) },
                    onDelete = { onDeleteVideo(video.jobId) },
                    modifier = Modifier.testTag("recent_video_${video.jobId}"),
                )
            }
        }
    }
}

@Composable
private fun RecentVideoTile(
    video: GeneratedVideo,
    selected: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(BideoRadii.cardTight)
    BideoCardRow(
        modifier = modifier
            .width(214.dp)
            .clip(shape)
            .clickable(onClick = onOpen),
        shape = shape,
        containerColor = if (selected) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        contentPadding = BideoSpace.md,
        selected = selected,
        horizontalArrangement = Arrangement.spacedBy(BideoSpace.sm),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(BideoRadii.tile))
                .background(
                    if (selected) {
                        BideoGradients.EmberSweep
                    } else {
                        Brush.linearGradient(listOf(Color(0xFF1B2130), Color(0xFF151A25)))
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Play recent video",
                tint = if (selected) Color(0xFF080A0F) else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = video.prompt,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "${video.language} · ${video.styleLabel}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Remove recent video",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

/** First-run state: explains where finished reels will appear instead of leaving dead space. */
@Composable
private fun RecentVideosEmptyState(
    modifier: Modifier = Modifier,
) {
    BideoCard(
        modifier = modifier.fillMaxWidth(),
        contentPadding = BideoSpace.lg,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BideoSpace.xs),
        ) {
            Image(
                painter = painterResource(R.drawable.il_empty_reels),
                contentDescription = null,
                modifier = Modifier.size(84.dp),
            )
            Text(
                text = "Your finished reels land here",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Every video you generate stays one tap away for a quick re-edit.",
                style = MaterialTheme.typography.bodySmall,
                color = TextMid,
                textAlign = TextAlign.Center,
                maxLines = 2,
                modifier = Modifier.padding(horizontal = BideoSpace.lg),
            )
        }
    }
}
