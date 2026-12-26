package com.example.ui.theme

import androidx.compose.ui.graphics.Color

// ---------------------------------------------------------------------------
// Bideo "Obsidian Ember" palette
// ---------------------------------------------------------------------------
// A video studio reads its own output best on a dark, neutral canvas, so the app is built on
// layered obsidian surfaces with a single warm ember accent taken from the launcher mark.
// Everything here is a raw token; the Material role mapping lives in Theme.kt and the gradients,
// radii and spacing live in Ember.kt.

// Canvas + layered surfaces
val InkCanvas = Color(0xFF080A0F)
val InkCanvasRaised = Color(0xFF0C0F16)
val SurfaceBase = Color(0xFF12161F)
val SurfaceRaised = Color(0xFF181D28)
val SurfaceSunken = Color(0xFF0D1118)
val SurfaceHighest = Color(0xFF222938)
val Hairline = Color(0xFF2A3242)
val HairlineSoft = Color(0xFF1D2330)

// Text
val TextHigh = Color(0xFFF1F4FA)
val TextMid = Color(0xFF9BA6B9)
val TextLow = Color(0x99687386)
val TextFaint = Color(0xFF5A6474)

// Ember brand ramp (amber → flame → crimson)
val EmberAmber = Color(0xFFFFC061)
val EmberFlame = Color(0xFFFF8A3D)
val EmberCrimson = Color(0xFFF2445A)
val EmberDeep = Color(0xFF8F3B18)
val EmberTint = Color(0xFF2A1B10)

// Aurora support ramp (violet → cyan) for secondary accents
val AuroraViolet = Color(0xFF9E8CFF)
val AuroraCyan = Color(0xFF4FD8E8)
val AuroraTint = Color(0xFF1A1B33)

// Semantic
val MintAccent = Color(0xFF35D6A0)
val MintDeep = Color(0xFF128C68)
val MintTint = Color(0xFF0E2A22)
val WarnAmber = Color(0xFFFFB020)
val ErrorRose = Color(0xFFFF7A85)
val ErrorTint = Color(0xFF33151C)

// ---------------------------------------------------------------------------
// Legacy aliases
// ---------------------------------------------------------------------------
// Older components were written against the light palette and still import these names. They now
// resolve to the dark equivalents so a single token change retunes the whole app.
val CanvasOffWhite = InkCanvas
val CardPureWhite = SurfaceBase
val SoftSurfaceTint = SurfaceRaised
val HairlineBorder = Hairline
val InkBlack = TextHigh
val InkCharcoal = TextMid
val MutedSlate = TextFaint
val SubtlePlaceholder = Color(0x8C556070)
val SoftErrorBg = ErrorTint
val SoftErrorBorder = Color(0xFF5A2430)
val SoftErrorText = ErrorRose
val SoftMintBg = MintTint
val SoftMintBorder = Color(0xFF1D5647)
val EmeraldAccent = MintAccent
val EmeraldDeep = MintDeep
