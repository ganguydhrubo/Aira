package com.ganguydhrubo.aira.chat.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ganguydhrubo.aira.ui.theme.AiraShapes
import com.ganguydhrubo.aira.ui.theme.AiraType

/** How long the jump-target row stays highlighted (milliseconds). */
internal const val JUMP_HIGHLIGHT_MS = 1_800L

/** Position of the vertical line (from the left); the centers of step dots and spinners are both on this line. */
internal val StepRail = 8.dp

/** Left and right padding of the input bar shell; the recommended cards in the empty state also align with the input box by it. */
internal val ComposerInset = 12.dp

internal val FileTileShape = AiraShapes.Tile
internal val EmptyLead = AiraType.Value
/** The greeting of an empty conversation: one level lighter than the big title (medium weight), with slightly tighter letter spacing. */
internal val EmptyGreeting = AiraType.LargeTitle.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, letterSpacing = (-0.3).sp)
internal val BubbleText = AiraType.Body.copy(fontSize = 15.sp)
/** Answer: body font size, justified (so whole CJK paragraphs have neat line ends, except the last line). */
/** Aira answer body: left-aligned (justification would stretch the letters), line height about 1.55 times (compact within a paragraph, with paragraphs separated by paragraph spacing), slightly looser letter spacing. */
internal val AnswerText = AiraType.Body.copy(fontSize = 15.sp, lineHeight = 23.5.sp, letterSpacing = 0.2.sp, textAlign = TextAlign.Start)
internal val NowText = AiraType.Value
internal val ClockText = AiraType.Hint.copy(fontFeatureSettings = "tnum")
internal val StepText = AiraType.Caption
internal val StepCurrentText = AiraType.Caption.copy(fontWeight = FontWeight.Medium)
/** Small text for interjections: 14sp, slightly lighter than the body. */
internal val SupplementText = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
/** The capsule on the right for an interjection while working: a size smaller than the user bubble, with a tail corner at the bottom right. */
internal val SteerPillShape = RoundedCornerShape(14.dp, 14.dp, 5.dp, 14.dp)
internal val NoteText = AiraType.Hint
internal val DoneText = AiraType.Caption
internal val NeedTitle = AiraType.Value.copy(fontWeight = FontWeight.SemiBold)
internal val CardBody = AiraType.Body
private val PillText = AiraType.Caption
private val ChipText = AiraType.Hint.copy(fontWeight = FontWeight.Medium)
internal val FileName = AiraType.Body.copy(fontWeight = FontWeight.Medium)
internal val FileMeta = AiraType.Hint

/**
 * Markdown layout of chat answers: body in dark gray, bold in pure black, paragraph spacing 14 (about half a line more than the line spacing), headings not enlarged, list bullets light,
 * quotes and inline code on a light background one level darker than the answer bubble.
 */
internal fun chatMarkdownLook(c: com.ganguydhrubo.aira.ui.theme.AiraColors): com.ganguydhrubo.aira.ui.MarkdownLook {
    val deeper = if (c.isDark) androidx.compose.ui.graphics.Color(0x14FFFFFF) else androidx.compose.ui.graphics.Color(0xFFE9EBEF)
    return com.ganguydhrubo.aira.ui.MarkdownLook(
        gap = 14,
        flatHeadings = true,
        bodyInk = if (c.isDark) androidx.compose.ui.graphics.Color(0xFFE2E2E6) else androidx.compose.ui.graphics.Color(0xFF2B2E34),
        strongInk = c.ink,
        markerInk = c.ink3,
        quoteFill = deeper,
        codeFill = deeper,
    )
}
