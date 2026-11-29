package com.ganguydhrubo.aira.core.screen.visual

/** The cells and thresholds used for the rough comparison of the two frames before and after an action (supporting evidence for judging the action effect). */
object FrameTuning {
    /** The number of columns and rows of the picture grid. */
    const val GRID_COLS = 24
    const val GRID_ROWS = 48
    /** A cell counts as changed when its brightness difference exceeds this much. */
    const val CELL_DELTA = 16
    /** At least this many cells of the whole screen (about 1%) must change to count as a visible change. */
    const val FRAME_VISIBLE = 0.01
    /** At least this many cells in the target region must change to count as a visible change in the region. */
    const val REGION_VISIBLE = 0.15
    /** This many cells of the whole screen changing counts as a large-area change. */
    const val FRAME_LARGE = 0.25
}
