package com.ganguydhrubo.aira.cap.phone.shell

/**
 * When the system interface cannot query which pages can take an Intent (on some systems the app-side query also reads settings, and the shell identity cannot read them and throws),
 * it asks `cmd package query-activities` instead: the query is done in the system service and recognises only the shell identity. It does not depend on Android classes, and unit tests call it directly.
 */
internal object ActivityQuery {
    /** Command arguments: [action], optional [type], [uri], [category]; when [packageName] is given only that package is queried; [user] is which user's copy to query (the current user by default). */
    fun args(action: String, type: String? = null, uri: String? = null, category: String? = null, packageName: String? = null, user: String = "current"): List<String> =
        listOf("cmd", "package", "query-activities", "--brief", "--user", user, "-a", action) +
            listOfNotNull(type?.let { "-t" }, type) + listOfNotNull(uri?.let { "-d" }, uri) +
            listOfNotNull(category?.let { "-c" }, category) + listOfNotNull(packageName?.let { "-p" }, packageName)

    /** Takes (package name, full class name) of each page from the output; a short class name starting with a dot gets the package name added. */
    fun parse(output: String): List<Pair<String, String>> = output.lineSequence().mapNotNull { line ->
        val m = COMPONENT.matchEntire(line.trim()) ?: return@mapNotNull null
        val (pkg, cls) = m.destructured
        pkg to if (cls.startsWith(".")) pkg + cls else cls
    }.distinct().toList()

    private val COMPONENT = Regex("""([A-Za-z][\w.]*)/([\w.$]+)""")
}
