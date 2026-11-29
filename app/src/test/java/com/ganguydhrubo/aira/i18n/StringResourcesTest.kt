package com.ganguydhrubo.aira.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * English is the default UI text; it must not keep untranslated Han text.
 * Other languages ([others]) must also match English one to one, with plurals written out in full with each language's quantity words.
 */
class StringResourcesTest {
    /** One UI language other than English: the resource folder, and which quantity words the plurals of this language need (by CLDR plural rules). */
    private class Other(val folder: String, val locale: Locale, val quantities: Set<String>) {
        val texts by lazy { ResFileTexts(folder, locale) }
    }

    private val others = listOf(
        Other("values-ja", Locale.JAPANESE, setOf("other")),
        Other("values-ko", Locale.KOREAN, setOf("other")),
        Other("values-ar", Locale.forLanguageTag("ar"), setOf("zero", "one", "two", "few", "many", "other")),
        Other("values-fa", Locale.forLanguageTag("fa"), setOf("one", "other")),
        Other("values-es", Locale.forLanguageTag("es"), setOf("one", "many", "other")),
        Other("values-pt", Locale.forLanguageTag("pt"), setOf("one", "many", "other")),
        Other("values-ru", Locale.forLanguageTag("ru"), setOf("one", "few", "many", "other")),
        // The Indonesian resource folder keeps Android's old language code in
        Other("values-in", Locale.forLanguageTag("id"), setOf("other")),
        Other("values-tr", Locale.forLanguageTag("tr"), setOf("one", "other")),
        Other("values-vi", Locale.forLanguageTag("vi"), setOf("other")),
    )

    private val en = ResFileTexts.english

    /** An entry marked translatable="false" is only in the default file. */
    private val fixed: Set<String> = ResFileTexts.resFiles("values").flatMap { f ->
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).getElementsByTagName("string")
        (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.getAttribute("translatable") == "false" }.map { it.getAttribute("name") }
    }.toSet()

    @Test
    fun englishIsTheCompleteDefault() {
        assertTrue(en.strings.size > 300)
        // every plural has the "other" form Android falls back to
        for ((name, forms) in en.plurals) assertTrue(name, "other" in forms)
    }

    @Test
    fun otherLanguagesMatchEnglish() {
        for (o in others) {
            val t = o.texts
            assertEquals(o.folder, en.strings.keys - fixed, t.strings.keys)
            assertEquals(o.folder, en.plurals.keys, t.plurals.keys)
            for (name in t.strings.keys - setOf("date_month_day", "date_year_month_day")) {
                assertEquals("${o.folder}/$name", args(en.strings.getValue(name)), args(t.strings.getValue(name)))
            }
            for (name in t.plurals.keys) {
                val forms = t.plurals.getValue(name)
                assertEquals("${o.folder}/$name", o.quantities, forms.keys)
                val expected = args(en.plurals.getValue(name).getValue("other"))
                forms.forEach { (q, v) ->
                    val actual = args(v)
                    val mayOmitCount = o.folder == "values-ar" && q in setOf("one", "two") && "%1\$d" in expected
                    if (mayOmitCount) {
                        assertTrue("${o.folder}/$name/$q", actual == expected || actual == expected - "%1\$d")
                    } else {
                        assertEquals("${o.folder}/$name/$q", expected, actual)
                    }
                }
            }
        }
    }

    /** A language that does not use Han characters should not keep untranslated Han text; Japanese uses Han characters anyway and is not checked. */
    @Test
    fun otherLanguagesHaveNoHanLeftOver() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        for (o in others.filter { it.folder != "values-ja" }) {
            val left = o.texts.strings.filter { (_, v) -> cjk.containsMatchIn(v) }.keys +
                o.texts.plurals.filter { (_, forms) -> forms.values.any(cjk::containsMatchIn) }.keys
            assertEquals(o.folder, emptySet<String>(), left)
        }
    }

    /** Every UI language has a matching folder in the resources, and ui_locale is written for this language. */
    @Test
    fun everyAppLanguageHasItsTexts() {
        val byLanguage = others.associateBy { AppLanguage.modernCode(it.locale.language) }
        for (l in AppLanguage.entries) {
            val code = l.language ?: continue
            if (code == "en") continue
            val o = byLanguage[code]
            assertTrue("$l has no folder", o != null)
            assertEquals(l.toString(), code, AppLanguage.modernCode(Locale.forLanguageTag(o!!.texts.strings.getValue("ui_locale")).language))
        }
    }

    @Test
    fun englishHasNoHanLeftOver() {
        val cjk = Regex("[\\u4e00-\\u9fff]")
        val left = en.strings.filter { (k, v) -> k !in fixed && cjk.containsMatchIn(v) }.keys +
            en.plurals.filter { (_, forms) -> forms.values.any(cjk::containsMatchIn) }.keys
        assertEquals(emptySet<String>(), left)
    }

    @Test
    fun languageFromTag() {
        // Unit tests have no Android ICU, so script lookup is faked.
        val likely = { tag: String -> if (tag == "zh-x-hant") "Hant" else "Hans" }
        fun of(tag: String?) = AppLanguage.fromTag(tag, likely)
        assertEquals(AppLanguage.System, of(null))
        assertEquals(AppLanguage.System, of(""))
        // Languages Aira doesn't offer fall back to English.
        assertEquals(AppLanguage.English, of("en"))
        assertEquals(AppLanguage.English, of("zh"))
        assertEquals(AppLanguage.English, of("en"))
        assertEquals(AppLanguage.English, of("fr-FR"))
        assertEquals(AppLanguage.Arabic, of("ar"))
        assertEquals(AppLanguage.Arabic, of("ar-MA"))
        assertEquals(AppLanguage.Persian, of("fa-IR"))
        assertEquals(AppLanguage.Vietnamese, of("vi-VN"))
        // Other languages look only at the language code, the region is ignored
        assertEquals(AppLanguage.Japanese, of("ja-JP"))
        assertEquals(AppLanguage.Portuguese, of("pt-PT"))
        assertEquals(AppLanguage.Portuguese, of("pt-BR"))
        assertEquals(AppLanguage.Spanish, of("es-419"))
        // Indonesian: both the current code and the old code Android's Locale still uses are accepted
        assertEquals(AppLanguage.Indonesian, of("id-ID"))
        assertEquals(AppLanguage.Indonesian, of("in-ID"))
    }

    @Test
    fun eachLanguageHasItsOwnTag() {
        for (l in AppLanguage.entries) assertEquals(l, AppLanguage.fromTag(l.tag) { "Hans" })
    }

    private fun args(s: String): Set<String> = Regex("%(\\d+\\$)?[sd]").findAll(s).map { it.value }.toSet()
}
