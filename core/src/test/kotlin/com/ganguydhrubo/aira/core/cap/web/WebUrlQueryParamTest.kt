package com.ganguydhrubo.aira.core.cap.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A question mark in a fragment is not a query string, and the package name must not be read from it. */
class WebUrlQueryParamTest {
    @Test fun aQuestionMarkInsideTheFragmentIsNotAQueryString() {
        val link = WebUrlPolicy.external("market://details#frag?id=com.evil.app")!!
        assertNull(link.packageName)
    }

    @Test fun realQueryParametersStillWorkWithAFragment() {
        assertEquals(
            "com.example.app",
            WebUrlPolicy.external("market://details?id=com.example.app#frag")!!.packageName,
        )
        assertEquals(
            "com.example.app",
            WebUrlPolicy.external("https://play.google.com/store/apps/details?id=com.example.app")!!.packageName,
        )
    }
}
