package com.ganguydhrubo.aira.core.screen.uistate

/**
 * Whether the accessibility tree of this screen is adequate; when inadequate it is written into the read result's treeQuality.
 * [Partial]: the tree is missing a piece (most controls have no name, or there is a lot of on-screen text not in the tree); [Unusable]: almost nothing can be read from the tree;
 * [Protected]: a screenshot-protected page, the picture cannot be seen either (still handled as protected as before).
 */
internal enum class TreeQuality(val wire: String) {
    Adequate("adequate"), Partial("partial"), Unusable("unusable"), Protected("protected"),
}

/** One judgement. [quality] null: the tree alone cannot decide, and on-screen text must be read to decide (stays null if no text can be read); [reason] is why it is inadequate, and when a picture is attached it is the imageReason. */
internal data class TreeCheck(val quality: TreeQuality?, val reason: String? = null) {
    /** The tree is missing something or unusable: the model must fill in with the picture or on-screen text. */
    val poor: Boolean get() = quality == TreeQuality.Partial || quality == TreeQuality.Unusable
}

/**
 * Use the cheap tree judgement first, and when unsure read the on-screen text (OCR) and compare. Only when the tree is "clearly adequate" is no text read: enough named elements, most controls named,
 * and no large region in the app window without a single character (canvas, map, image, a web page whose content cannot be read). Everything else unsure is read, preferring one extra read.
 */
internal object TreeAdequacy {
    /** Fewer named elements than this is unsure: a simple page with only a few words looks the same as a tree missing a large piece. */
    private const val ENOUGH_NAMED = 6
    /** At this many named elements the tree text is clearly adequate: even if the names of tappable controls are incomplete, it is not judged "missing a piece" and does not switch to OCR because of that. */
    private const val RICH_NAMED = 20
    /** A node whose subtree has not a single character and takes this much of the screen (0-1) is a blind area. */
    private const val BLIND_AREA = 0.2
    /** An element with this many named elements inside it is only a backing plate underneath (background image, container), and is not a blind area. */
    private const val NAMED_INSIDE = 3
    /** If OCR supplements this many lines not in the tree, the tree counts as missing a piece. */
    private const val MISSING_LINES = 3
    private const val APPLICATION = "application"

    fun ofTree(s: ScreenSnapshot): TreeCheck {
        if (s.protected) return TreeCheck(TreeQuality.Protected)
        if (s.unreadableApp != null && s.elements.none { it.meaningful }) return TreeCheck(TreeQuality.Unusable, "unreadable_window")
        if (!s.hasWindow && s.web == null) return TreeCheck(TreeQuality.Adequate)
        if (s.elements.isEmpty()) return TreeCheck(TreeQuality.Unusable, "empty_elements")
        val named = s.elements.filter { it.name.isNotBlank() }
        val controls = s.elements.filter { it.clickable || it.editable }
        // resourceId is often an internal developer id and cannot be taken as a control name the user can recognise.
        val namedControls = controls.count { it.name.isNotBlank() || !it.placeholder.isNullOrBlank() }
        // The tree already has enough named elements: the page text is rich, the model can understand and operate by ref, and a few unnamed controls do not make it "missing a piece"
        val richNamed = named.size >= RICH_NAMED
        if (!richNamed && controls.isNotEmpty() && (namedControls == 0 || (controls.size >= 4 && namedControls * 3 <= controls.size)))
            return TreeCheck(if (named.isEmpty()) TreeQuality.Unusable else TreeQuality.Partial, "unlabeled_controls")
        if (named.isEmpty()) return TreeCheck(TreeQuality.Unusable, "no_text")
        if (named.size < ENOUGH_NAMED || blindArea(s, named)) return TreeCheck(null)
        return TreeCheck(TreeQuality.Adequate)
    }

    /** When the tree cannot decide, settle by the OCR text not in the tree ([missing], misrecognised lines already removed); if no text was read ([missing] is null) it stays undecided as before. */
    fun withText(tree: TreeCheck, missing: List<VisibleTextLine>?): TreeCheck {
        if (tree.quality != null || missing == null) return tree
        return if (missing.size >= MISSING_LINES) TreeCheck(TreeQuality.Partial, "text_outside_tree") else TreeCheck(TreeQuality.Adequate)
    }

    /** The app window has a blind area: a subtree without a single character, large enough, and not a backing plate under named elements. */
    private fun blindArea(s: ScreenSnapshot, named: List<UiElement>): Boolean {
        var found = false
        // Return whether this subtree has any text; done in one pass, each node looked at once
        fun visit(node: UiTreeNode): Boolean {
            var text = !node.text.isNullOrBlank() || !node.description.isNullOrBlank() || !node.hintText.isNullOrBlank()
            for (child in node.children) if (visit(child)) text = true
            if (!text && !found && area(node.bounds) >= BLIND_AREA && named.count { inside(it.bounds, node.bounds) } < NAMED_INSIDE) found = true
            return text
        }
        s.windows.filter { it.type == APPLICATION }.forEach { w -> w.nodes.forEach { visit(it) } }
        return found
    }

    private fun area(b: List<Int>): Double =
        if (b.size != 4) 0.0 else (b[2] - b[0]).coerceAtLeast(0).toDouble() * (b[3] - b[1]).coerceAtLeast(0) / (999.0 * 999.0)

    private fun inside(e: List<Int>, b: List<Int>): Boolean {
        if (e.size != 4 || b.size != 4) return false
        val x = (e[0] + e[2]) / 2; val y = (e[1] + e[3]) / 2
        return x in b[0]..b[2] && y in b[1]..b[3]
    }
}
