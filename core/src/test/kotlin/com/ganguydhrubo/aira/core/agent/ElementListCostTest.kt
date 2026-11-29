package com.ganguydhrubo.aira.core.agent

import com.ganguydhrubo.aira.core.screen.uistate.ScreenJson
import com.ganguydhrubo.aira.core.screen.uistate.ScreenSnapshot
import com.ganguydhrubo.aira.core.screen.uistate.UiElement
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Test

/**
 * Cost breakdown of the element list (page structure): measures, with a screen close to a real one (dozens of elements),
 * the token difference of the current serialisation (bounds->size, lossless) against the old bounds format.
 * Measurement only, no production code is changed. How to run: ./gradlew :core:test --tests '*ElementListCostTest' --info
 */
class ElementListCostTest {

    private fun realisticScreen(): ScreenSnapshot {
        val els = mutableListOf<UiElement>()
        var n = 0
        fun el(role: String, name: String, y: Int, clickable: Boolean = false, editable: Boolean = false, scrollable: Boolean = false) {
            n++
            val top = (y - 40).coerceAtLeast(0)
            val bottom = (y + 40).coerceAtMost(2400)
            els += UiElement("@e$n", role, name, 540, y * 24 / 10, listOf(0, top, 999, bottom), null, clickable, editable, scrollable)
        }
        // Top bar + title
        el("text", "Back", 60, clickable = true)
        el("text", "Product details", 60)
        el("text", "Favourite", 60, clickable = true)
        el("image", "Product main image", 300)
        el("text", "[Flagship store] New wireless noise-cancelling headphones, active noise cancelling, Bluetooth 5.3, long battery life", 460)
        el("text", "¥ 899", 560)
        el("text", "12k+ sold", 620)
        // A row of service tags
        el("text", "Fake-goods compensation", 700)
        el("text", "Fast dispatch", 700)
        el("text", "7-day returns", 700)
        // Coupons, service
        el("text", "Get coupon", 780, clickable = true)
        el("text", "Spend 899 save 100", 780)
        el("text", "Service", 860, clickable = true)
        el("text", "Instalments supported · Official warranty", 860)
        // Choose a variant
        el("text", "Colour", 940, clickable = true)
        el("text", "Obsidian black · Ivory white · Peak blue", 940)
        el("text", "Quantity", 1020, clickable = true)
        el("edit", "Quantity 1", 1020, editable = true)
        // Reviews
        el("text", "Reviews (23k+)", 1120, clickable = true)
        el("text", "Great sound, obvious noise cancelling, comfortable to wear", 1200)
        el("text", "Strong battery, one charge a week for commuting", 1260)
        // Description with pictures
        el("text", "Description", 1360, clickable = true)
        el("text", "Store recommendations", 1460, clickable = true)
        el("text", "More from the same store", 1560, clickable = true)
        // You may also like (scrollable list)
        el("text", "You may also like", 1680)
        el("text", "Similar item 1 wireless earphones ¥399", 1780)
        el("text", "Similar item 2 over-ear headphones ¥599", 1880)
        el("text", "Similar item 3 sports earphones ¥299", 1980)
        el("text", "Similar item 4 charging case ¥129", 2080)
        el("text", "Similar item 5 storage bag ¥59", 2180)
        // Bottom action bar
        el("text", "Store", 2360, clickable = true)
        el("text", "Support", 2360, clickable = true)
        el("text", "Cart", 2360, clickable = true)
        el("button", "Add to cart", 2360, clickable = true)
        el("button", "Buy now", 2360, clickable = true)
        // Pop-up: choose a variant
        el("text", "Choose Colour / Quantity", 1200)
        el("text", "Obsidian black", 1300, clickable = true)
        el("text", "Ivory white", 1300, clickable = true)
        el("text", "Peak blue", 1300, clickable = true)
        el("button", "Confirm", 1500, clickable = true)
        return ScreenSnapshot("s1", "com.example.shop", els, 1080, 2400)
    }

    private fun resultWith(elements: JsonArray) = buildJsonObject {
        put("snapshotId", "s1")
        put("currentApp", "com.example.shop")
        put("elements", elements)
    }

    /** Restore the current size format to the old bounds format ([l,t,r,b]), simulating what was sent before the change. */
    private fun toOldBounds(e: JsonElement): JsonElement {
        val o = e.jsonObject
        val c = o["center"]?.jsonObject
        val sz = o["size"] as? JsonArray
        val cx = (c?.get("x") as? JsonPrimitive)?.content?.toIntOrNull()
        val cy = (c?.get("y") as? JsonPrimitive)?.content?.toIntOrNull()
        val w = (sz?.getOrNull(0) as? JsonPrimitive)?.content?.toIntOrNull()
        val h = (sz?.getOrNull(1) as? JsonPrimitive)?.content?.toIntOrNull()
        return buildJsonObject {
            o.forEach { (k, v) ->
                if (k == "size" && cx != null && cy != null && w != null && h != null)
                    put("bounds", JsonArray(listOf(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2).map(::JsonPrimitive)))
                else put(k, v)
            }
        }
    }

    private fun dropField(elements: JsonArray, drop: String) = JsonArray(elements.map { e ->
        val o = e.jsonObject
        buildJsonObject { o.forEach { (k, v) -> if (k != drop) put(k, v) } }
    })

    @Test fun measure() {
        val s = realisticScreen()
        val (full, _) = ScreenJson.elements(s, Int.MAX_VALUE)
        val oldBounds = JsonArray(full.map(::toOldBounds))
        val noSize = dropField(full, "size")
        val noCenter = dropField(full, "center")

        val fullRaw = resultWith(full).toString()
        val oldBoundsRaw = resultWith(oldBounds).toString()
        val noSizeRaw = resultWith(noSize).toString()
        val noCenterRaw = resultWith(noCenter).toString()
        val fullTable = ScreenElementTable.text(resultWith(full), true)
        val oldBoundsTable = ScreenElementTable.text(resultWith(oldBounds), true)

        val t = { x: String -> TokenEstimate.of(x) }
        val n = s.elements.size
        val sb = StringBuilder()
        sb.append("=== Element list cost breakdown ($n elements, one real screen) ===\n\n")
        sb.append("%-24s %8s %8s\n".format("Serialisation", "token", "vs old format"))
        sb.append("%-24s %8d %8s\n".format("Old format bounds (before)", t(oldBoundsRaw), "—"))
        sb.append("%-24s %8d %7.0f%%\n".format("Current size (lossless, D)", t(fullRaw), t(fullRaw) * 100.0 / t(oldBoundsRaw)))
        sb.append("%-24s %8d %7.0f%%\n".format("Then drop size", t(noSizeRaw), t(noSizeRaw) * 100.0 / t(oldBoundsRaw)))
        sb.append("%-24s %8d %7.0f%%\n".format("Then drop center", t(noCenterRaw), t(noCenterRaw) * 100.0 / t(oldBoundsRaw)))
        sb.append("%-24s %8d %7.0f%%\n".format("Old format + table compression", t(oldBoundsTable), t(oldBoundsTable) * 100.0 / t(oldBoundsRaw)))
        sb.append("%-24s %8d %7.0f%%\n".format("Current + table compression (on)", t(fullTable), t(fullTable) * 100.0 / t(oldBoundsRaw)))
        sb.append("\n")

        fun fieldCost(drop: String): Int = t(fullRaw) - t(resultWith(dropField(full, drop)).toString())
        val perElem = t(fullRaw).toDouble() / n
        sb.append("Average %6.1f tokens per element; share of each field (tokens saved by dropping that field from the current JSON / full):\n".format(perElem))
        for (f in listOf("size", "center", "name", "role", "ref", "resourceId", "hint")) {
            val cost = fieldCost(f)
            if (cost > 0) sb.append("  %-12s %5d token  (%4.0f%%)\n".format(f, cost, cost * 100.0 / t(fullRaw)))
        }

        // Converted to one task: 8 screen reads, 16 rounds, the full list resent each round (the diff chain breaks every 5 times, so the full list is a part; counting everything as full is the upper bound)
        val perScreenSave = t(oldBoundsRaw) - t(fullRaw)
        sb.append("\nD (bounds->size) saves %d tokens per screen; 8 screen reads = about %d tokens saved (%d billing units, 1.25x first write).\n".format(
            perScreenSave, perScreenSave * 8, (perScreenSave * 8 * 1.25).toInt()))
        println(sb)
    }
}
