package com.ganguydhrubo.aira.core.screen.map

import com.ganguydhrubo.aira.core.run.record.RunEvent

/**
 * merge gate self-check (design D7): two gates that must be 0, used as the self-check/test of `screen-map`, not as a run metric.
 * It blocks the "wrong merge" direction (two different pages taken as one, or a screen filed under the wrong app); there is no threshold for the "split" direction (D9).
 */
object ScreenMapMergeGate {
    /**
     * Screens labelled with different semantic names but recognised as the same screen by [ScreenRecognizer.identify] -> suspected wrong merge.
     * Returns pairs of (the id of the screen wrongly recognised, who it was recognised as); when [labeled] has no name (empty/unlabelled) no judgement is made (this version does not label screens, so it is naturally empty).
     */
    fun wrongMerge(nodes: List<ScreenNode>, labeled: Map<String, String>): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        for (a in nodes) {
            val labelA = labeled[a.id] ?: continue
            val rec = ScreenRecognizer.identify(a.anchors.keys.toSet(), nodes) ?: continue
            if (rec.id == a.id) continue
            val labelB = labeled[rec.id] ?: continue
            if (labelA != labelB) out += a.id to rec.id
        }
        return out
    }

    /**
     * A screen in the events was recorded under the wrong app: the same screen signature appears under two different non-empty package names (and both package names already have graphs).
     * Those attributed to system / unknown (package name null) or to a package name without a graph do not count (D7 "allowed, just not recorded"). Returns the signatures of the screens filed under the wrong app.
     */
    fun wrongOwner(events: List<RunEvent>, graphs: Map<String, ScreenGraph>): List<String> {
        val owners = mutableMapOf<String, MutableSet<String>>()
        for (e in events) {
            val at = e as? RunEvent.ActionTarget ?: continue
            if (at.incomplete) continue
            for (a in listOf(at.before, at.after)) {
                val pkg = a.packageName ?: continue
                if (pkg !in graphs) continue
                val sig = ScreenId.signature(a.texts)
                owners.getOrPut(sig) { mutableSetOf() }.add(pkg)
            }
        }
        return owners.filterValues { it.size > 1 }.keys.sorted()
    }
}
