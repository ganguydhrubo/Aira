package com.ganguydhrubo.aira.voice

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class SystemTtsDiscoveryTest {
    @Test fun defaultEngineComesFirstThenByName() {
        val sorted = SystemTtsDiscovery.sortEngines(
            listOf(
                SystemTtsEngineInfo("com.example.b", "beta"),
                SystemTtsEngineInfo("com.example.c", "Gamma", isDefault = true),
                SystemTtsEngineInfo("com.example.a", "Alpha"),
            ),
        )

        assertEquals(listOf("com.example.c", "com.example.a", "com.example.b"), sorted.map { it.packageName })
    }

    @Test fun voicesInTheAppLanguageComeFirst() {
        val sorted = SystemTtsDiscovery.sortVoices(
            listOf(
                SystemTtsVoiceInfo("en-1", Locale.US, "English · en-1"),
                SystemTtsVoiceInfo("fr-2", Locale.FRANCE, "Français · fr-2"),
                SystemTtsVoiceInfo("fr-1", Locale.CANADA_FRENCH, "Français · fr-1"),
                SystemTtsVoiceInfo("x", null, "x"),
            ),
            Locale.forLanguageTag("fr-FR"),
        )

        assertEquals(listOf("fr-1", "fr-2", "en-1", "x"), sorted.map { it.name })
    }
}
