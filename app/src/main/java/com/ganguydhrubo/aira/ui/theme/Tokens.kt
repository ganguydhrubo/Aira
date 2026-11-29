package com.ganguydhrubo.aira.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The wordmark "Aira" uses this one weight everywhere: one step lighter than a title, so the top bar, the sidebar and the answer head look like the same name. */
val WordmarkWeight = FontWeight.Medium

/** Font sizes and weights. Only size, weight and line height are set; the color is given where it is used. */
object AiraType {
    /** Large title: empty states, the welcome page. */
    val LargeTitle = TextStyle(fontSize = 28.sp, lineHeight = 35.sp, fontWeight = FontWeight.Bold)
    /** Page title: the top bar. */
    val Title = TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** Body text, row titles. */
    val Body = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal)
    /** Body text that needs emphasis, such as card titles. */
    val BodyStrong = TextStyle(fontSize = 15.5.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** Explanatory text. */
    val Caption = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal)
    /** Small group heading. */
    val Label = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
    /** Hints, footers. */
    val Hint = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal)
    /** The value at the end of a row. */
    val Value = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
    /** Badges, tags, very small counts. */
    val Micro = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Normal)
    /** Very large numbers: big numbers for display such as totals and verification codes. */
    val Display = TextStyle(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
}

/** Spacing. The page keeps [Page] on the left and right. */
object AiraSpace {
    val S4 = 4.dp
    val S8 = 8.dp
    val S12 = 12.dp
    val S16 = 16.dp
    val S20 = 20.dp
    val S24 = 24.dp
    val Page = 16.dp
}

/** Sizes of various elements. */
object AiraSize {
    val TopBar = 56.dp
    val IconButton = 40.dp
    val RowMin = 52.dp
    val Button = 52.dp
    val Composer = 52.dp
    val Icon = 22.dp
    /** The icon block at the left of a list row; the shape inside is [TileIcon]. */
    val Tile = 30.dp
    val TileIcon = 18.dp
    /** Small icons such as the arrow at the end of a row. */
    val SmallIcon = 16.dp
    const val IconStroke = 1.7f
}

/** Corner radii. */
object AiraRadius {
    /** Extra small: badges, dots. */
    val Micro = 4.dp
    val BubbleTail = 6.dp
    val Tile = 9.dp
    /** Small cards, images, chips. */
    val Chip = 12.dp
    val Button = 14.dp
    val Card = 16.dp
    val Bubble = 20.dp
    /** Corner radius of the user and answer bubbles in the chat. */
    val ChatBubble = 16.dp
    /** Large cards, dialogs, bottom sheets. */
    val Sheet = 24.dp
}

/** Common shapes; top-level constants, so none are created again on recomposition. */
object AiraShapes {
    val Micro = RoundedCornerShape(AiraRadius.Micro)
    val Card = RoundedCornerShape(AiraRadius.Card)
    val Chip = RoundedCornerShape(AiraRadius.Chip)
    val Sheet = RoundedCornerShape(AiraRadius.Sheet)
    /** Bottom sheet: the two upper corners rounded, and the lower ones square. */
    val SheetTop = RoundedCornerShape(topStart = AiraRadius.Bubble, topEnd = AiraRadius.Bubble)
    /** User message bubble: the lower right corner is the tail. */
    val UserBubble = RoundedCornerShape(AiraRadius.ChatBubble, AiraRadius.ChatBubble, AiraRadius.BubbleTail, AiraRadius.ChatBubble)
    /** Aira answer: the lower left corner is the tail, symmetric with the user bubble. */
    val AnswerBubble = RoundedCornerShape(AiraRadius.ChatBubble, AiraRadius.ChatBubble, AiraRadius.ChatBubble, AiraRadius.BubbleTail)
    /** The ones after when Aira sends several in a row: the upper left corner that joins the previous one is also made smaller. */
    val AnswerBubbleJoined = RoundedCornerShape(AiraRadius.BubbleTail, AiraRadius.ChatBubble, AiraRadius.ChatBubble, AiraRadius.BubbleTail)
    val Button = RoundedCornerShape(AiraRadius.Button)
    val Tile = RoundedCornerShape(AiraRadius.Tile)
    /** Input bar shell: a fixed corner radius, unchanged when there are several lines (unlike [Pill], which becomes rounder with the height). */
    val Composer = RoundedCornerShape(AiraRadius.Sheet)
    val Pill = CircleShape
}
