package com.ganguydhrubo.aira.about

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkIntegrityTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun acceptsOfficialApk() {
        ApkIntegrity.requireOfficialUrl("https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk")
    }

    @Test fun rejectsUntrustedDownloads() {
        for (url in listOf(
            "http://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com.evil.test/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com/other/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com/ganguydhrubo/Aira/releases/download/../../other.apk",
            "https://github.com/ganguydhrubo/Aira/releases/download/%2e%2e/%2E%2e/%2e%2e/%2e%2e/other/x.apk",
            "https://objects.githubusercontent.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.zip",
            "https://github.com/ganguydhrubo/Aira/releases/tag/v0.2.0",
            "https://user:pass@github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com:8443/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
        )) rejects { ApkIntegrity.requireOfficialUrl(url) }
    }

    /** The download address trusts only official GitHub, or exactly the "mirror prefix + official address" form; other hosts, paths and parameters are not allowed. */
    @Test fun acceptsOnlyOfficialOrConfiguredMirrorUrls() {
        val official = "https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk"
        val mirrors = listOf(UpdateMirror("m", "GhFast", "https://ghfast.top/"))
        ApkIntegrity.requireTrustedDownloadUrl(official, official, mirrors)
        ApkIntegrity.requireTrustedDownloadUrl("https://ghfast.top/$official", official, mirrors)
        for ((url, allowed) in listOf(
            "https://ghfast.top/$official" to emptyList(),
            "http://ghfast.top/$official" to mirrors,
            "https://evil.test/$official" to mirrors,
            "https://ghfast.top/$official?x=1" to mirrors,
            "https://user:pass@ghfast.top/$official" to mirrors,
            "https://ghfast.top/https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/other.apk" to mirrors,
            "https://ghfast.top/https://github.com/ganguydhrubo/Aira/releases/tag/v0.2.0" to mirrors,
        )) {
            rejects { ApkIntegrity.requireTrustedDownloadUrl(url, official, allowed) }
        }
    }

    @Test fun verifiesSizeAndDigestAndRejectsPartialOrModifiedFiles() {
        val file = temp.newFile().apply { writeText("abc") }
        val digest = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        ApkIntegrity.verify(file, 3, digest)
        ApkIntegrity.verify(file, null, null) // Compatible with old release metadata that has no asset digest.
        rejects { ApkIntegrity.verify(file, 4, digest) }
        rejects { ApkIntegrity.verify(file, 3, "sha256:bad") }
        rejects { ApkIntegrity.verify(file, 3, "md5:" + "0".repeat(64)) }
        file.writeText("abd")
        rejects { ApkIntegrity.verify(file, 3, digest) }
        file.writeText("")
        rejects { ApkIntegrity.verify(file, null, null) }
    }

    @Test fun archiveVersionMustMatchRelease() {
        ApkIntegrity.requireReleaseVersion("0.3.0", "v0.3.0")
        rejects { ApkIntegrity.requireReleaseVersion("0.2.0", "v0.3.0") }
        rejects { ApkIntegrity.requireReleaseVersion(null, "v0.3.0") }
    }

    @Test fun signerMustMatchInstalledOrCarryItInHistory() {
        ApkIntegrity.requireSameSigner(setOf("a"), setOf("a"), setOf("a"))
        // The new package rotated to a new certificate, and the old certificate is in the signing history
        ApkIntegrity.requireSameSigner(setOf("a"), setOf("b"), setOf("a", "b"))
        for ((installed, archive, history) in listOf(
            Triple(setOf("a"), setOf("b"), setOf("b")),
            Triple(setOf("a"), emptySet(), emptySet()),
            Triple(emptySet(), setOf("a"), setOf("a")),
            Triple(setOf("a", "b"), setOf("a"), emptySet()),
        )) {
            try {
                ApkIntegrity.requireSameSigner(installed, archive, history)
                throw AssertionError("A different signature should be rejected: $installed / $archive")
            } catch (e: ApkRejected) {
                assertEquals(ApkRejected.Reason.Signer, e.reason)
            }
        }
    }

    @Test fun progressHandlesUnknownSizeAndLargeApks() {
        assertNull(ApkDownloadState(bytes = 10).percent)
        assertEquals(50, ApkDownloadState(bytes = 3_000_000_000, total = 6_000_000_000).percent)
        assertEquals(100, ApkDownloadState(bytes = 101, total = 100).percent)
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        } catch (e: ApkRejected) {
            assertEquals(ApkRejected.Reason.Corrupt, e.reason)
            return
        }
        throw AssertionError("An untrusted or incomplete APK should be rejected")
    }
}
