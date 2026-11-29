package com.ganguydhrubo.aira

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guard for the network security config: self-hosted services on a corporate intranet connect directly through these two declarations (plain-text http + user-installed CAs),
 * and deleting either degrades to "an encrypted endpoint that trusts only system certificates", so the scenario of #361 can no longer connect.
 */
class NetworkSecurityConfigTest {

    private fun baseConfig(): Element {
        val file = File("src/main/res/xml/network_security_config.xml")
        assertTrue("network security config not found from ${File(".").absolutePath}", file.exists())
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val configs = doc.getElementsByTagName("base-config")
        assertEquals("expected exactly one base-config", 1, configs.length)
        return configs.item(0) as Element
    }

    /** Model services the user runs on this device or the LAN mostly speak only http, and if this is deleted none of them can connect. */
    @Test
    fun cleartextStaysPermitted() {
        assertEquals("true", baseConfig().getAttribute("cleartextTrafficPermitted"))
    }

    /**
     * Self-hosted endpoints issued by a company's internal CA (GPUStack/vLLM and the like) rely entirely on the user-CA entry: once an anchor is explicitly declared the system default
     * no longer accepts user certificates, and an ordinary user without root cannot install into the system trust store. Installing a CA needs the user to act actively in system settings.
     */
    @Test
    fun trustAnchorsIncludeUserInstalledCertificates() {
        val anchors = baseConfig().getElementsByTagName("certificates")
        val sources = (0 until anchors.length).map { (anchors.item(it) as Element).getAttribute("src") }
        assertEquals(setOf("system", "user"), sources.toSet())
    }
}
