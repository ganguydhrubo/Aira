package com.ganguydhrubo.aira.core.screen.uistate

/** One accessibility window on a screen. When the root node cannot be read the window is still kept, so the model knows there is a covering or loading UI. */
data class UiWindowTree(
    val id: Int,
    val type: String,
    val layer: Int,
    val title: String?,
    val packageName: String?,
    val active: Boolean,
    val focused: Boolean,
    val nodes: List<UiTreeNode>,
)

/** A visible accessibility node; only a node that can be resolved from this screen's element table carries a [ref]. */
data class UiTreeNode(
    val role: String,
    val bounds: List<Int>,
    val ref: String? = null,
    val text: String? = null,
    val description: String? = null,
    val hintText: String? = null,
    val resourceId: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val focused: Boolean = false,
    val secret: Boolean = false,
    /** Looks like a wheel picker (time, date, region... turned one notch at a time): use the tool that turns wheels to reach the value in one go. */
    val wheel: Boolean = false,
    val children: List<UiTreeNode> = emptyList(),
) {
    /** Stable refs replace only the model's addressing; the node itself and the Android-side reference table are untouched. */
    fun withRefs(refs: Map<String, String>): UiTreeNode = copy(
        ref = ref?.let { refs[it] ?: it },
        children = children.map { it.withRefs(refs) },
    )
}
