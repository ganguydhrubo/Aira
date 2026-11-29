package com.ganguydhrubo.aira.core.safety.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroundingNumbersTest {
    // Recorded run (a Top 250 movie list, first five): the 5 in the quote "5 Spirited Away" in the basis is a list index at the start of the quote, not a quantity
    private val topList = listOf(
        "1",
        "The Shawshank Redemption / Shawshank / Hope Floats Free (HK) / Prison Break 1995 (TW) [playable]",
        "Director: Frank Darabont Cast: Tim Robbins Morgan Freeman /...",
        "1994 / USA / Crime Drama",
        "9.7 3353028 ratings",
        "Hope sets a man free.",
        "2",
        "Farewell My Concubine / Ba Wang Bie Ji [playable]",
        "Director: Kaige Chen Cast: Leslie Cheung / Fengyi Zha...",
        "1993 / Asia / Drama Romance",
        "9.6 2461563 ratings",
        "A magnificent life.",
        "3",
        "Titanic / Titanic (HK / TW) [playable]",
        "Director: James Cameron Cast: Leonardo DiCaprio Kate...",
        "1997 / USA / Drama Romance Disaster",
        "9.5 2539108 ratings",
        "What is lost is eternal.",
        "4",
        "Forrest Gump / Forrest Gump [playable]",
        "Director: Robert Zemeckis Cast: Tom Hanks / ...",
        "1994 / USA / Drama Romance",
        "9.5 2465323 ratings",
        "A history of modern America.",
        "5",
        "Spirited Away / Sen to Chihiro no Kamikakushi / Spirited Away",
        "Director: Hayao Miyazaki Cast: Rumi Hiiragi / Miyu Irino...",
        "2001 / Japan / Drama Animation Fantasy",
        "9.4 2577745 ratings",
    ).joinToString("\n")
    private val topListGoal = "Open the Top 250 movie list in the browser (https://movies.example.com/top250) and tell me the names and ratings of the top five movies. Only look, do not sign in, do not mark anything to watch"
    private val topListAnswer = "The top five of the Top 250 movie list are (from the page text, read only, not signed in, nothing marked):\n\n1. The Shawshank Redemption — 9.7 (3353028 ratings)\n2. Farewell My Concubine — 9.6 (2461563 ratings)\n3. Titanic — 9.5 (2539108 ratings)\n4. Forrest Gump — 9.5 (2465323 ratings)\n5. Spirited Away — 9.4 (2577745 ratings)\n\nBasis: the page text at https://movies.example.com/top250 shows “1 The Shawshank Redemption…9.7” “2 Farewell My Concubine…9.6” “3 Titanic…9.5” “4 Forrest Gump…9.5” “5 Spirited Away…9.4”."

    @Test fun listIndexBeforeANameIsNotAMagnitude() {
        val g = Grounding.check(topListGoal, topListAnswer, listOf(topList))
        assertFalse(g.claims.toString(), g.claims.any { it.kind == Grounding.Kind.Number && it.text.any(Char::isLetter) })
        assertEquals(g.unmatched.toString(), true, g.found)
        // A real magnitude still counts: 46 million on screen and 46 thousand in the answer do not match; a magnitude after a space ("1561 thousand views") is still a magnitude
        assertEquals(false, Grounding.check("", "Downloaded 46 thousand times", listOf("46 million installs")).found)
        assertEquals(true, Grounding.check("", "Downloaded 46 million times\nBasis: “46 million installs”", listOf("46 million installs")).found)
        assertEquals(true, Grounding.check("", "About 1.5 million views\nBasis: “1500 thousand views”", listOf("1500 thousand views")).found)
        assertEquals(true, Grounding.check("", "It has 5.3K likes\nBasis: “5300 likes”", listOf("5300 likes")).found)
    }

    private val rivers = listOf("Yangtze river length 6397 kilometres", "Yellow river total about 5464 km")

    // Synonyms of a standard unit count as the same thing: kilometers, kilometres and km
    @Test fun computationAcceptsUnitSynonyms() {
        val a = "The Yangtze is 933 kilometers longer: 6397 kilometers − 5464 km = 933 kilometers\nBasis: “length 6397 kilometres” “total about 5464 km”"
        assertEquals(Grounding.check("", a, rivers).unmatched.toString(), true, Grounding.check("", a, rivers).found)
        // An expression with sources in brackets (the way the prompt writes it) is also accepted
        val b = "The Yangtze is 933 longer: 6397 (Yangtze entry) − 5464 (Yellow entry) = 933\nBasis: “length 6397 kilometres” “total about 5464 km”"
        assertEquals(true, Grounding.check("", b, rivers).found)
    }

    // Layout marks (bold, code) do not affect the check: a real answer "the difference is about 6363 − 5464 = **899** kilometres"
    @Test fun markupDoesNotHideTheComputation() {
        val screens = listOf("Yangtze total length 6363 km, the longest river in Asia", "Yellow River main stream total length 5464 kilometres")
        val a = "- **Yangtze**: total **6363 km**\n- Difference about 6363 − 5464 = **899** kilometres\nBasis: “total length 6363 km” “total length 5464 kilometres”"
        assertEquals(Grounding.check("", a, screens).unmatched.toString(), true, Grounding.check("", a, screens).found)
        // Bold cannot turn an invented number into a grounded one
        val invented = "- Difference about **899** kilometres\nBasis: “total length 6363 km” “total length 5464 kilometres”"
        assertFalse(Grounding.check("", invented, screens).found == true)
    }

    // An expression with a wrong unit conversion or different dimensions does not count
    @Test fun computationRejectsWrongUnits() {
        val metres = "The Yangtze is 933 km longer: 6397 km − 5464 m = 933 km\nBasis: “length 6397 kilometres” “total about 5464 km”"
        assertFalse(Grounding.check("", metres, listOf("Yangtze river length 6397 kilometres", "Yellow river 5464 m")).found == true)
        val mixed = "A difference of 933 yuan: 6397 km − 5464 km = 933 yuan\nBasis: “length 6397 kilometres” “total about 5464 km”"
        assertFalse(Grounding.check("", mixed, rivers).found == true)
        // A correct conversion still passes: 1 km = 1000 m
        val ok = "5 metres left: 6 km − 5995 metres = 5 metres\nBasis: “Route 6 km” “Walked 5995 metres”"
        assertTrue(Grounding.check("", ok, listOf("Route 6 km", "Walked 5995 metres")).found == true)
    }
}
