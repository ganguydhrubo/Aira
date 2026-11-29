package com.ganguydhrubo.aira.browser

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/** The search engines the browser can choose from: the current one and the ones the user added. */
data class SearchEngineChoices(val selected: SearchEngineSpec, val custom: List<CustomSearchEngine>) {
    /** Everything in the choice list: built-in first, custom after. */
    val all: List<SearchEngineSpec> get() = SearchEngine.entries + custom
}

/**
 * The search engine the user chose on the start page and the custom search engines, kept the same the next time it is opened.
 * Kept in a JSON file in the App's private directory; when the file does not exist, is broken or cannot be recognised, [SearchEngine.Bing] is used and there are no custom ones.
 */
class SearchEngineStore(dir: File) {
    private val file = File(dir, FILE)
    private val _choices = MutableStateFlow(load())

    val choices: StateFlow<SearchEngineChoices> = _choices.asStateFlow()

    @Synchronized
    fun set(engine: SearchEngineSpec) {
        val c = _choices.value
        if (c.selected.id == engine.id) return
        _choices.value = c.copy(selected = engine)
        save(_choices.value)
    }

    /** Add a custom search engine and switch to it; if the same id already exists, leave it alone. */
    @Synchronized
    fun addCustom(engine: CustomSearchEngine) {
        val c = _choices.value
        if (c.custom.any { it.id == engine.id }) return
        _choices.value = SearchEngineChoices(engine, c.custom + engine)
        save(_choices.value)
    }

    /** Delete a custom search engine; if the one deleted is the current choice, switch back to Bing. */
    @Synchronized
    fun removeCustom(id: String) {
        val c = _choices.value
        val rest = c.custom.filterNot { it.id == id }
        if (rest.size == c.custom.size) return
        val selected = if (c.selected.id == id) SearchEngine.Bing else c.selected
        _choices.value = SearchEngineChoices(selected, rest)
        save(_choices.value)
    }

    private fun load(): SearchEngineChoices {
        if (!file.isFile) return SearchEngineChoices(SearchEngine.Bing, emptyList())
        return runCatching {
            val root = Json.parseToJsonElement(file.readText()) as? JsonObject ?: return@runCatching null
            val custom = (root["custom"] as? JsonArray)?.mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val id = (o["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                val name = (o["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                val template = (o["template"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNull null
                CustomSearchEngine.create(id, name, template)
            }.orEmpty().distinctBy { it.id }
            val selectedId = (root["selected"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            SearchEngineChoices(custom.firstOrNull { it.id == selectedId } ?: SearchEngine.fromId(selectedId) ?: SearchEngine.Bing, custom)
        }.getOrNull() ?: SearchEngineChoices(SearchEngine.Bing, emptyList())
    }

    private fun save(choices: SearchEngineChoices) {
        runCatching {
            file.parentFile?.mkdirs()
            val json = buildJsonObject {
                put("selected", choices.selected.id)
                put(
                    "custom",
                    JsonArray(
                        choices.custom.map { e ->
                            buildJsonObject {
                                put("id", e.id)
                                put("name", e.displayName)
                                put("template", e.template)
                            }
                        },
                    ),
                )
            }.toString()
            // Write a temporary file first and then rename, so being killed half-way does not leave half a file
            val tmp = File(file.parentFile, "$FILE.tmp")
            tmp.writeText(json)
            if (!tmp.renameTo(file)) {
                file.writeText(json)
                tmp.delete()
            }
        }
    }

    private companion object {
        const val FILE = "browser_search_engines.json"
    }
}
