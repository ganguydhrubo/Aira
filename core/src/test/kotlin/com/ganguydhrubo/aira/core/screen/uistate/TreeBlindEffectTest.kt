package com.ganguydhrubo.aira.core.screen.uistate

import com.ganguydhrubo.aira.core.prompt.Feedback
import com.ganguydhrubo.aira.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the tree cannot read the spot of the tap, no visible change is honestly said as "cannot see a change", not "most likely not tapped"; the kind is still no_effect. */
class TreeBlindEffectTest {
    private val button = UiElement("@e1", "button", "Settings", 500, 100, listOf(400, 50, 600, 150), null, true, false, false)
    private val before = ScreenSnapshot("s1", "com.example.chat", listOf(button), 1080, 2400)
    private val onButton = listOf(480, 80, 520, 120)
    private val offTree = listOf(480, 880, 520, 920)

    @Test fun unusableTreeIsBlindForTapsAndGestures() {
        assertTrue(ActionEffect.treeBlind(Verb.Tap, TreeQuality.Unusable, before, null, offTree))
        assertTrue(ActionEffect.treeBlind(Verb.Tap, TreeQuality.Unusable, before, button, null))
        assertTrue(ActionEffect.treeBlind(Verb.PhoneGesture, TreeQuality.Unusable, before, null, null))
        // No visible change for back, swipe and key presses has a different wording
        assertFalse(ActionEffect.treeBlind(Verb.Back, TreeQuality.Unusable, before, null, null))
        assertFalse(ActionEffect.treeBlind(Verb.Swipe, TreeQuality.Unusable, before, null, offTree))
    }

    @Test fun partialTreeIsBlindOnlyOffItsElements() {
        assertTrue(ActionEffect.treeBlind(Verb.Tap, TreeQuality.Partial, before, null, offTree))
        assertFalse(ActionEffect.treeBlind(Verb.Tap, TreeQuality.Partial, before, null, onButton))
        assertFalse(ActionEffect.treeBlind(Verb.Tap, TreeQuality.Partial, before, button, onButton))
    }

    @Test fun adequateOrUnknownTreeKeepsTheUsualVerdict() {
        assertFalse(ActionEffect.treeBlind(Verb.Tap, TreeQuality.Adequate, before, null, offTree))
        assertFalse(ActionEffect.treeBlind(Verb.Tap, null, before, null, offTree))
    }

    @Test fun hintFollowsTheFlagAndKindStaysNoEffect() {
        val plain = ActionEffect(EffectKind.NoEffect)
        assertEquals(Feedback["effect.no_effect"], EffectFeedback.hint(plain, Verb.Tap, portSwitched = false))
        val blind = plain.copy(treeBlind = true)
        assertEquals(Feedback["effect.no_visible_change"], EffectFeedback.hint(blind, Verb.Tap, portSwitched = false))
        assertEquals("no_effect", blind.toJson()["kind"].toString().trim('"'))
        assertEquals("true", blind.toJson()["treeBlind"].toString())
        assertFalse("treeBlind" in plain.toJson())
    }
}
