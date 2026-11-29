package com.ganguydhrubo.aira.download

import com.ganguydhrubo.aira.about.UpdateMirror
import com.ganguydhrubo.aira.voice.ondevice.VoicePackCatalog
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class DownloadUrlsTest {
    private val mirrors = listOf(UpdateMirror("m", "GhFast", "https://ghfast.top/"))
    private val release = "https://github.com/ganguydhrubo/Aira/releases/download/voice-models-v1/sensevoice-small-int8--tokens.txt"
    private val upstream = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt"

    /** Exactly the same as the original update rules: an official attachment, or "mirror prefix + official address", and both must be .apk. */
    @Test fun apkRulesUnchanged() {
        val official = "https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk"
        DownloadUrls.requireTrusted(official, official, mirrors, ".apk")
        DownloadUrls.requireTrusted("https://ghfast.top/$official", official, mirrors, ".apk")
        DownloadUrls.requireTrusted(official.replace(".apk", ".APK"), official.replace(".apk", ".APK"), mirrors, ".apk")
        for ((url, allowed) in listOf(
            "https://ghfast.top/$official" to emptyList(),
            "http://ghfast.top/$official" to mirrors,
            "https://evil.test/$official" to mirrors,
            "https://ghfast.top/$official?x=1" to mirrors,
            "https://user:pass@ghfast.top/$official" to mirrors,
            "https://ghfast.top/https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/other.apk" to mirrors,
            "https://ghfast.top/https://github.com/ganguydhrubo/Aira/releases/tag/v0.2.0" to mirrors,
        )) rejects { DownloadUrls.requireTrusted(url, official, allowed, ".apk") }
        for (url in listOf(
            "http://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com.evil.test/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com/other/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com/ganguydhrubo/Aira/releases/download/%2e%2e/%2E%2e/%2e%2e/%2e%2e/other/x.apk",
            "https://github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.zip",
            "https://user:pass@github.com/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            "https://github.com:8443/ganguydhrubo/Aira/releases/download/v0.2.0/Aira.apk",
            // The upstream host of a voice pack cannot be used as the official address of an update package.
            "https://huggingface.co/x/y/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/Aira.apk",
        )) rejects { DownloadUrls.requireTrusted(url, url, mirrors, ".apk") }
    }

    @Test fun packAcceptsReleaseAndMirrorPrefix() {
        DownloadUrls.requireTrusted(release, release, mirrors, null)
        DownloadUrls.requireTrusted("https://ghfast.top/$release", release, mirrors, null)
        DownloadUrls.requireTrusted(upstream, upstream, mirrors, null)
    }

    /** Every file's Release, mirror and upstream addresses in the manifest shipped with the APK can pass. */
    @Test fun packAcceptsEveryBundledCatalogUrl() {
        val catalog = VoicePackCatalog.parse(File("src/main/assets/voice-models/catalog.json").readText()) { _, _ -> true }
        for (entry in catalog.packs) for (f in entry.files) {
            val r = catalog.releaseUrl(entry, f)
            DownloadUrls.requireTrusted(r, r, mirrors, null)
            DownloadUrls.requireTrusted("https://ghfast.top/$r", r, mirrors, null)
            val u = catalog.upstreamUrl(entry, f)
            DownloadUrls.requireTrusted(u, u, mirrors, null)
        }
    }

    @Test fun packRejectsOtherHostsAndUserinfo() {
        for (url in listOf(
            "https://evil.test/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "http://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "https://user@huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "https://user:pass@github.com/ganguydhrubo/Aira/releases/download/voice-models-v1/x",
            "https://huggingface.co:8443/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            "https://huggingface.co.evil.test/csukuangfj/sherpa-onnx-whisper-base/resolve/bb53ee204431c90d314c1cc08d28d23e5b7927cc/base-tokens.txt",
            // Upstream accepts only pinned commits, not branches that change.
            "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt",
            "https://github.com/other/Aira/releases/download/voice-models-v1/x",
            "https://raw.githubusercontent.com/openai/whisper/main/LICENSE",
        )) rejects { DownloadUrls.requireTrusted(url, url, mirrors, null) }
        for ((url, official, allowed) in listOf(
            Triple("https://ghfast.top/$release", release, emptyList()),
            Triple("https://evil.test/$release", release, mirrors),
            Triple("https://user@ghfast.top/$release", release, mirrors),
            Triple("https://ghfast.top/$release?x=1", release, mirrors),
            Triple(release, upstream, mirrors),
            // A mirror mirrors only GitHub release attachments, and is not used to relay HuggingFace.
            Triple("https://ghfast.top/$upstream", upstream, mirrors),
        )) rejects { DownloadUrls.requireTrusted(url, official, allowed, null) }
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("expected rejection")
        } catch (_: IllegalArgumentException) {
        }
    }
}
