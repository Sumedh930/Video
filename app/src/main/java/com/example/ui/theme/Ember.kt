package com.example.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// ---------------------------------------------------------------------------
// Shared drawing tokens
// ---------------------------------------------------------------------------
// Gradients, radii and alphas that repeat across the studio. Keeping them here means a card in the
// customise panel and a card in the preview screen are lit by exactly the same light source.
object BideoGradients {

    /** Brand fill for the primary action: amber into flame into crimson. */
    val Ember = Brush.linearGradient(
        colors = listOf(EmberAmber, EmberFlame, EmberCrimson),
        start = Offset.Zero,
        end = Offset.Infinite,
    )

    /** Left-to-right ember sweep, used where a horizontal bar reads better than a diagonal one. */
    val EmberSweep = Brush.horizontalGradient(
        colors = listOf(EmberAmber, EmberFlame, EmberCrimson),
    )

    /** Cool sweep for secondary accents (voice cards, mood pickers). */
    val Aurora = Brush.linearGradient(
        colors = listOf(AuroraViolet, AuroraCyan),
        start = Offset.Zero,
        end = Offset.Infinite,
    )

    /** Success fill for completed pipeline steps. */
    val Mint = Brush.horizontalGradient(
        colors = listOf(MintAccent, AuroraCyan),
    )

    /** Top-edge sheen that gives a flat dark card its glass thickness. */
    val CardSheen = Brush.verticalGradient(
        colors = listOf(Color.White.copy(alpha = 0.055f), Color.Transparent),
    )

    /** Hairline border: brighter at the top-left where the light hits, dimmer at the bottom. */
    val Hairline = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.16f),
            Color.White.copy(alpha = 0.07f),
            Color.White.copy(alpha = 0.03f),
        ),
        start = Offset.Zero,
        end = Offset.Infinite,
    )

    /** Selected-state border for chips and cards. */
    val EmberBorder = Brush.linearGradient(
        colors = listOf(EmberAmber.copy(alpha = 0.9f), EmberCrimson.copy(alpha = 0.75f)),
        start = Offset.Zero,
        end = Offset.Infinite,
    )

    /** Wordmark fill — the brand ramp applied to type. */
    val Wordmark = Brush.verticalGradient(
        colors = listOf(TextHigh, Color(0xFFB9C2D2)),
    )
}

object BideoRadii {
    val card = 24.dp
    val cardTight = 18.dp
    val control = 14.dp
    val tile = 12.dp
    val pill = 999.dp
}

object BideoSpace {
    val hair = 4.dp
    val xxs = 6.dp
    val xs = 8.dp
    val sm = 10.dp
    val md = 14.dp
    val lg = 18.dp
    val xl = 22.dp
    val xxl = 28.dp
}

// Ambient wash alphas for the studio backdrop.
const val AMBIENT_EMBER_ALPHA = 0.16f
const val AMBIENT_AURORA_ALPHA = 0.11f
