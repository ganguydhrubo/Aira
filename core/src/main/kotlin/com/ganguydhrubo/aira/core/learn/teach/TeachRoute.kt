package com.ganguydhrubo.aira.core.learn.teach

/** One route step after folding. [kind] null means a synthesised launch/switch step, not an operation in the demonstration. */
data class RouteStep(val app: String?, val text: String, val kind: TeachKind?)

/** The apps actually used in this demonstration. [browser] is judged by the caller from the system default browser, and is only a hint. */
data class RouteApp(val packageName: String, val label: String, val browser: Boolean)

data class TeachRoute(
    val steps: List<RouteStep>,
    val apps: List<RouteApp>,
    val folded: List<String>,
) {
    /**
     * The deterministic first step of turning "human operations" into "Aira's way of doing it":
     * going to the home screen, looking for an icon and opening an app only get a human into the app, so the skill writes them as "launch/switch to/return to <app>".
     *
     * When the home screen cannot be recognised ([launcherPackages] is empty) the whole stretch is kept as it is, and no step is wrongly deleted.
     * When the browser cannot be recognised there is just no role hint, and folding is not affected.
     */
    companion object {
        fun fold(
            steps: List<TeachStep>,
            launcherPackages: Set<String>,
            browserPackages: Set<String>,
            label: (String) -> String,
        ): TeachRoute {
            if (launcherPackages.isEmpty()) return failOpen(steps, browserPackages, label)

            val apps = LinkedHashMap<String, RouteApp>()
            val out = ArrayList<RouteStep>(steps.size)
            val folded = ArrayList<String>()
            var lastApp: String? = null
            var viaLauncher = false

            steps.forEach { step ->
                val pkg = step.packageName
                if (pkg != null && pkg in launcherPackages) {
                    folded += foldLine(step)
                    viaLauncher = true
                    return@forEach
                }
                // A window itself is not an operation: it may be the leftmost screen, an input method or a system overlay, and the package must not be taken as the app to use this time because of it.
                if (step.kind == TeachKind.Window) return@forEach
                if (pkg == null) {
                    out += RouteStep(null, teachLine(step), step.kind)
                    return@forEach
                }
                val name = label(pkg).trim().ifEmpty { pkg }
                val previous = lastApp
                when {
                    previous == null && viaLauncher ->
                        out += RouteStep(pkg, "Launch $name", null)
                    viaLauncher && pkg == previous ->
                        out += RouteStep(pkg, "Return to $name", null)
                    previous != null && pkg != previous ->
                        out += RouteStep(pkg, (if (pkg in apps) "Return to " else "Switch to ") + name, null)
                }
                lastApp = pkg
                viaLauncher = false
                apps.getOrPut(pkg) { RouteApp(pkg, name, pkg in browserPackages) }
                // A window switch itself is not an operation: it is the result of the previous step, or is already expressed by a synthesised step.
                if (step.kind != TeachKind.Window) out += RouteStep(pkg, teachLine(step), step.kind)
            }
            return TeachRoute(out, apps.values.toList(), folded)
        }

        private fun failOpen(
            steps: List<TeachStep>,
            browserPackages: Set<String>,
            label: (String) -> String,
        ): TeachRoute {
            val apps = LinkedHashMap<String, RouteApp>()
            steps.forEach { step ->
                val pkg = step.packageName ?: return@forEach
                apps.getOrPut(pkg) { RouteApp(pkg, label(pkg).trim().ifEmpty { pkg }, pkg in browserPackages) }
            }
            return TeachRoute(
                steps = steps.map { RouteStep(it.packageName, teachLine(it), it.kind) },
                apps = apps.values.toList(),
                folded = emptyList(),
            )
        }

        /**
         * Only used to show people "what was omitted" and to give the model a comparison. A non-technical description without package names or windows.
         */
        private fun foldLine(step: TeachStep): String {
            val target = step.nodeName ?: step.viewId
            return when (step.kind) {
                TeachKind.Window -> step.window?.let { "Switched to \"$it\"" } ?: "Switched screens"
                TeachKind.Click -> target?.let { "Clicked \"$it\"" } ?: "Clicked once"
                TeachKind.LongClick -> target?.let { "Long-pressed \"$it\"" } ?: "Long-pressed once"
                TeachKind.Type -> target?.let { "Typed text in \"$it\"" } ?: "Typed text"
                TeachKind.Scroll -> "Scrolled"
            }
        }
    }
}
