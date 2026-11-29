package com.ganguydhrubo.aira.plugin

import com.ganguydhrubo.aira.BuildConfig
import com.ganguydhrubo.aira.core.tool.PluginToolSpec
import com.ganguydhrubo.aira.core.learn.skills.PluginSkills
import com.ganguydhrubo.aira.core.tool.Risk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File

/**
 * The single entry for installed plugins and their enabled state. For the disk layout see `PluginInstaller`:
 * `files/plugins/<id>/` is the package content, and `files/plugins/registry.json` keeps only install info and the enable/disable switch.
 * At start it is reconciled against the manifests in the directories, and a record whose directory has disappeared is dropped automatically.
 */
class PluginRegistry(
    private val filesDir: File,
    private val scope: CoroutineScope,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val log: (String, Throwable?) -> Unit = { _, _ -> },
) {
    private val root = File(filesDir, "plugins")
    private val file = File(root, REGISTRY)
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true; encodeDefaults = true }
    private val lock = Any()
    private val _plugins = MutableStateFlow<List<PluginRecord>>(emptyList())

    val plugins: StateFlow<List<PluginRecord>> = _plugins.asStateFlow()

    private val skills = PluginSkillsProvider({ _plugins.value }, root, log)

    /** A read-only source for the skills directory: the enabled state is read afresh on every lookup. */
    val skillsProvider: PluginSkills get() = skills

    init {
        reload()
    }

    /** Fixed once when a task starts; enabling/disabling during this task takes effect from the next task. */
    fun skillsSnapshot(): PluginSkills = skills.snapshot()

    fun enabledPlugins(): List<PluginRecord> = _plugins.value.filter { it.enabled }

    fun record(id: String): PluginRecord? = _plugins.value.firstOrNull { it.id == id }

    fun manifest(id: String): PluginManifest? {
        if (!PluginManifest.ID.matches(id)) return null
        return runCatching { PluginManifest.parse(File(File(root, id), PluginInstaller.MANIFEST).readText()) }
            .onFailure { log("could not read manifest of $id", it) }
            .getOrNull()
    }

    /** The tool specs of enabled plugins (names are assembled as `plugin_<id without dots>_<tool name>`); the script directory is the plugin directory. */
    fun toolSpecs(): List<PluginToolSpec> = enabledPlugins().flatMap { record ->
        val m = manifest(record.id) ?: return@flatMap emptyList<PluginToolSpec>()
        val dir = pluginDir(record.id) ?: return@flatMap emptyList<PluginToolSpec>()
        m.tools.map { tool ->
            PluginToolSpec(
                name = "plugin_${record.id.replace('.', '_')}_${tool.name}",
                description = tool.description,
                scriptPath = tool.script ?: "",
                scriptDir = dir,
                inputSchema = tool.inputSchema ?: JsonObject(emptyMap()),
                timeoutSec = tool.timeoutSec,
                risk = tool.risk.toRisk(),
            )
        }.distinctBy { it.name }
    }

    /** Rescan the directories and reconcile; called at start and after an install. */
    fun reload() = synchronized(lock) {
        root.mkdirs()
        val stored = readRegistry()
        val known = stored.associateBy { it.id }
        val found = mutableListOf<PluginRecord>()
        val dirs = root.listFiles()
            ?.filter { it.isDirectory && it.name != STAGING && it.name != TRASH }
            .orEmpty()
            .sortedBy { it.name }
        for (dir in dirs) {
            val manifest = runCatching { PluginManifest.parse(File(dir, PluginInstaller.MANIFEST).readText()) }
                .onFailure { log("could not read ${dir.name}/manifest.json", it) }
                .getOrNull() ?: continue
            // The directory name must match the manifest id, to avoid reading another plugin's data
            if (manifest.id != dir.name) {
                log("ignoring ${dir.name}: manifest id is ${manifest.id}", null)
                continue
            }
            if (manifest.validate(appVersion).isNotEmpty()) continue
            val old = known[manifest.id]
            found += PluginRecord(
                id = manifest.id,
                name = manifest.name,
                version = manifest.version,
                enabled = old?.enabled ?: true,
                installedAt = old?.installedAt ?: dir.lastModified(),
                skillNames = manifest.skills.map { it.name },
                description = manifest.description,
                permissions = manifest.permissions,
            )
        }
        val next = found.sortedBy { it.name.lowercase() }
        _plugins.value = next
        if (next != stored) writeRegistry(next)
    }

    fun reloadAsync(): Job = scope.launch(Dispatchers.IO) { reload() }

    /** Registered after the installer successfully swaps the directory in; an upgrade with the same id keeps the original enabled state and install time. */
    fun install(record: PluginRecord) = synchronized(lock) {
        val old = _plugins.value.firstOrNull { it.id == record.id }
        val merged = record.copy(
            enabled = old?.enabled ?: true,
            installedAt = old?.installedAt ?: record.installedAt,
        )
        val next = (_plugins.value.filter { it.id != merged.id } + merged).sortedBy { it.name.lowercase() }
        _plugins.value = next
        writeRegistry(next)
    }

    fun setEnabled(id: String, enabled: Boolean) = synchronized(lock) {
        val next = _plugins.value.map { if (it.id == id) it.copy(enabled = enabled) else it }
        _plugins.value = next
        writeRegistry(next)
    }

    /** Delete the plugin directory and the registry entry; the user's conversations/memory are not affected. */
    fun uninstall(id: String): Boolean = synchronized(lock) {
        if (!PluginManifest.ID.matches(id)) return@synchronized false
        val next = _plugins.value.filter { it.id != id }
        if (next.size == _plugins.value.size) return@synchronized false
        File(root, id).deleteRecursively()
        _plugins.value = next
        writeRegistry(next)
        true
    }

    fun pluginDir(id: String): File? =
        if (PluginManifest.ID.matches(id) && _plugins.value.any { it.id == id }) File(root, id) else null

    private fun readRegistry(): List<PluginRecord> {
        if (!file.isFile) return emptyList()
        return runCatching { json.decodeFromString<RegistryFile>(file.readText()).plugins }
            .onFailure { log("could not read $REGISTRY", it) }
            .getOrDefault(emptyList())
    }

    private fun writeRegistry(records: List<PluginRecord>) {
        root.mkdirs()
        val tmp = File(root, "$REGISTRY.tmp")
        tmp.writeText(json.encodeToString(RegistryFile(plugins = records)))
        if (!tmp.renameTo(file)) {
            file.delete()
            check(tmp.renameTo(file)) { "cannot write $REGISTRY" }
        }
    }

    @Serializable
    private data class RegistryFile(val schema: Int = 1, val plugins: List<PluginRecord> = emptyList())

    private companion object {
        const val REGISTRY = "registry.json"
        const val STAGING = ".staging"
        const val TRASH = ".trash"
    }
}

/** The risk level a plugin tool declares (a string in the manifest) mapped to core's [Risk]; an unknown one is treated as read-only. */
private fun String?.toRisk(): Risk = when (this?.lowercase()) {
    "write" -> Risk.Write
    "external" -> Risk.External
    else -> Risk.Read
}
