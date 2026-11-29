package com.ganguydhrubo.aira.core.safety.gate

/** Kinds of irreversible actions (shared by the confirmation card, the classification result and the declaration). */
@Suppress("EnumEntryName")
enum class IrrevAction { send, pay, delete, order, submit, other }

/**
 * What a tool declares it is judged by for irreversibility: Tap the tapped element or coordinates; FileControl a tapped file control (judged like a tap, but never a point found by looking at the image);
 * Enter the Enter after typing; Key a key press; Swipe a horizontal swipe (swipe to delete); Interact key combos, drags and dropdown selects on a web page.
 */
enum class GateTarget { Tap, FileControl, Enter, Key, Swipe, Interact }
