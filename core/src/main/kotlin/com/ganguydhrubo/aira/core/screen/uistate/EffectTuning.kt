package com.ganguydhrubo.aira.core.screen.uistate

/**
 * All the thresholds for judging action effects, in one place. They are initial values set first, to be calibrated against runs recorded on real devices (the UI and results before and after actions),
 * and when changing them look at the samples of ActionEffectTest and FrameDiffTest together. All coordinates are normalised to 0-999.
 */
object EffectTuning {
    // ---- UI structure ----
    /** A clear change: at least this many changes... */
    const val MAJOR_MIN = 3
    /** ...and at least this fraction of the elements. */
    const val MAJOR_SHARE = 0.10
    /** Text changed in the same input field: the centers before and after are no further apart than this. */
    const val NEAR = 50
    /** Recognise the same input field when reading back: the centers are no further apart than this. */
    const val SAME_FIELD = 120
    /** When elements that carry information are fewer than this (self-drawn UI), a large area of picture change also counts as a clear change. */
    const val FEW_ELEMENTS = 3

    // ---- Picture (supporting evidence; grid and thresholds see FrameTuning) ----
    /** How large an area around the landing point a coordinate action looks at (half width). */
    const val POINT_REGION = 60

    // ---- Waiting ----
    /** When the port did not wait for the UI during the action, the upper limit of waiting for the UI to settle before judging the effect. */
    const val SETTLE_MS = 1_500L
    /** When it looks unchanged, wait this much longer and look again (the UI may update asynchronously). */
    const val RECHECK_MS = 700L
    /** The most time spent looking once before the action; if too late, judge only from the port's facts. */
    const val PROBE_MS = 1_000L
    /** The most extra time spent judging the effect after the action (waiting plus reading the UI); at the limit it concludes from the facts available. */
    const val BUDGET_MS = 2_500L
}
