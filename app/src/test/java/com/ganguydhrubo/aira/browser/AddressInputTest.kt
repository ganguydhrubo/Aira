package com.ganguydhrubo.aira.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddressInputTest {
    private fun bing(q: String) = "https://www.bing.com/search?q=$q"

    @Test
    fun blankIsNothing() {
        assertNull(AddressInput.resolve(""))
        assertNull(AddressInput.resolve("   "))
    }

    @Test
    fun addressesWithSchemeOpenAsTyped() {
        assertEquals("https://example.com/a?b=1", AddressInput.resolve("  https://example.com/a?b=1 "))
        assertEquals("http://example.com", AddressInput.resolve("http://example.com"))
        assertEquals("HTTPS://Example.com", AddressInput.resolve("HTTPS://Example.com"))
        // Other schemes are also handed out as they are, to be blocked by the URL rules
        assertEquals("ftp://example.com", AddressInput.resolve("ftp://example.com"))
    }

    @Test
    fun bareDomainsGetHttps() {
        assertEquals("https://example.com", AddressInput.resolve("example.com"))
        assertEquals("https://www.example.co.uk/path?q=1#top", AddressInput.resolve("www.example.co.uk/path?q=1#top"))
        assertEquals("https://sub-1.example.org:8443/x", AddressInput.resolve("sub-1.example.org:8443/x"))
        assertEquals("https://xn--fsq.xn--0zwm56d", AddressInput.resolve("xn--fsq.xn--0zwm56d"))
    }

    @Test
    fun localhostAndIpsGetHttp() {
        assertEquals("http://localhost", AddressInput.resolve("localhost"))
        assertEquals("http://localhost:8080/app", AddressInput.resolve("localhost:8080/app"))
        assertEquals("http://192.168.1.10", AddressInput.resolve("192.168.1.10"))
        assertEquals("http://10.0.0.1:3000/", AddressInput.resolve("10.0.0.1:3000/"))
        assertEquals("http://[::1]:8080/", AddressInput.resolve("[::1]:8080/"))
    }

    @Test
    fun everythingElseIsSearched() {
        assertEquals(bing("hello+world"), AddressInput.resolve("hello world"))
        assertEquals(bing("example.com+login"), AddressInput.resolve("example.com login"))
        assertEquals(bing("kotlin"), AddressInput.resolve("kotlin"))
        assertEquals(bing("m%C3%A9t%C3%A9o"), AddressInput.resolve("météo"))
        assertEquals(bing("caf%C3%A9.b%C3%BCcher"), AddressInput.resolve("café.bücher"))
        assertEquals(bing("user%40example.com"), AddressInput.resolve("user@example.com"))
        // Things like version numbers, decimals, an out-of-range IP, an incomplete domain name, an out-of-range port
        assertEquals(bing("1.5"), AddressInput.resolve("1.5"))
        assertEquals(bing("999.1.1.1"), AddressInput.resolve("999.1.1.1"))
        assertEquals(bing("example.c"), AddressInput.resolve("example.c"))
        assertEquals(bing("localhost%3A99999"), AddressInput.resolve("localhost:99999"))
        assertEquals(bing("a%26b%3Dc"), AddressInput.resolve("a&b=c"))
    }

    @Test
    fun eachEngineSearchesAndReadsBack() {
        for (e in SearchEngine.entries) {
            val url = e.searchUrl("météo prévisions")
            assertEquals("météo prévisions", e.queryOf(url))
            assertEquals(url, AddressInput.search("météo prévisions", e))
            assertEquals(url, AddressInput.resolve("météo prévisions", e))
            assertEquals("météo prévisions", AddressInput.searchQuery(url))
            assertEquals(e, SearchEngineSpec.of(url, SearchEngine.entries))
        }
    }

    @Test
    fun customEngineSearchesAndReadsBack() {
        val custom = CustomSearchEngine.create("Example", "https://search.example.com/find?q=%s")!!
        val url = custom.searchUrl("météo prévisions")
        assertEquals("https://search.example.com/find?q=%E5%A4%A9%E6%B0%94+%E9%A2%84%E6%8A%A5", url)
        assertEquals("météo prévisions", custom.queryOf(url))
        assertEquals(url, AddressInput.resolve("météo prévisions", custom))
        val engines = SearchEngine.entries + custom
        assertEquals(custom, SearchEngineSpec.of(url, engines))
        assertEquals("météo prévisions", AddressInput.searchQuery(url, engines))
        assertEquals(null, AddressInput.searchQuery(url))
    }

    @Test
    fun customEngineWithSuffixReadsBackWords() {
        val custom = CustomSearchEngine.create("Example", "https://search.example.com/?q=%s&lang=zh")!!
        assertEquals("météo", custom.queryOf(custom.searchUrl("météo")))
        // It is also recognised when the site adds more parameters after it
        assertEquals("météo", custom.queryOf(custom.searchUrl("météo") + "&source=nav"))
    }

    @Test
    fun customEngineSuffixInsideTheQueryIsNotMistakenForTheEnd() {
        val custom = CustomSearchEngine.create("Example", "https://search.example.com/?q=%s_zh-cn")!!
        assertEquals("weather_zh-cn", custom.queryOf(custom.searchUrl("weather_zh-cn")))
    }

    @Test
    fun googleAndBaiduUseTheirOwnUrls() {
        assertEquals("https://www.google.com/search?q=hello+world", AddressInput.resolve("hello world", SearchEngine.Google))
        assertEquals("https://www.baidu.com/s?wd=hello+world", AddressInput.resolve("hello world", SearchEngine.Baidu))
        assertEquals("https://duckduckgo.com/?q=hello+world", AddressInput.resolve("hello world", SearchEngine.DuckDuckGo))
    }

    @Test
    fun searchQueryReadsBackTheWords() {
        assertEquals("météo prévisions", AddressInput.searchQuery(AddressInput.search("météo prévisions")))
        assertEquals("a&b", AddressInput.searchQuery(AddressInput.search("a&b") + "&form=x"))
        assertEquals(null, AddressInput.searchQuery("https://www.example.com/a/b"))
        assertEquals(null, AddressInput.searchQuery(SearchEngine.Bing.searchUrl("")))
        assertEquals(null, AddressInput.searchQuery(SearchEngine.Google.searchUrl("   ")))
    }
}
