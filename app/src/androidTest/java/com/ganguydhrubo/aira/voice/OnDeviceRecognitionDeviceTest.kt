package com.ganguydhrubo.aira.voice

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceBackends
import com.ganguydhrubo.aira.voice.ondevice.OnDeviceEngines
import com.ganguydhrubo.aira.voice.ondevice.SherpaOnnxBackend
import com.ganguydhrubo.aira.voice.ondevice.VoicePackCatalog
import com.ganguydhrubo.aira.voice.ondevice.VoicePackStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real device: it uses the real sherpa-onnx and the SenseVoice voice pack to recognise a bundled English recording of a little over 3 seconds (`assets/ondevice/en-weather.wav`,
 * synthesised by macOS `say` as "Hello, the weather is really nice today. Let's go for a walk.", 16 kHz mono 16-bit),
 * and records the load and recognition times (logcat tag `OnDeviceSttTest`).
 *
 * The voice pack is not installed with the test, and it is skipped when not installed (assumeTrue). To install: download SenseVoice Small in the app's voice pack screen,
 * or put it by hand into the debug build's install directory `files/voice-models/sensevoice-small-int8/<version in the manifest>/` (decided by [VoicePackStore]),
 * the file names and sizes must match catalog.json, and the licence file `LICENSE` must be there too, otherwise [VoicePackStore.installed] does not recognise it
 * (the package name is `com.ganguydhrubo.aira.dev` for a `-PdevInstall` build):
 * ```
 * adb push model.int8.onnx tokens.txt LICENSE /data/local/tmp/sv/
 * adb shell run-as com.ganguydhrubo.aira mkdir -p files/voice-models/sensevoice-small-int8/1
 * adb shell run-as com.ganguydhrubo.aira cp /data/local/tmp/sv/model.int8.onnx /data/local/tmp/sv/tokens.txt \
 *     /data/local/tmp/sv/LICENSE files/voice-models/sensevoice-small-int8/1/
 * ```
 * It is also skipped on non-arm64 devices (this backend carries only arm64-v8a libraries).
 */
@RunWith(AndroidJUnit4::class)
class OnDeviceRecognitionDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun transcribesFixture() = runBlocking {
        assumeTrue("needs arm64-v8a", SherpaOnnxBackend().abiSupported())
        val backends = OnDeviceBackends()
        val entry = VoicePackCatalog.load(context, backends::supports).entry(PACK)!!
        val store = VoicePackStore(File(context.filesDir, "voice-models"))
        val pack = store.installed(entry)
        assumeTrue("voice pack ${entry.id} v${entry.version} not installed (${store.status(entry)})", pack != null)

        val wav = InstrumentationRegistry.getInstrumentation().context.assets.open(FIXTURE).use { it.readBytes() }
        val pcm = Wav.decode(wav)
        val audioMs = pcm.size * 1000L / Wav.RATE
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engines = OnDeviceEngines(backends, scope)
        try {
            val t0 = SystemClock.elapsedRealtime()
            val engine = engines.engine(pack!!)
            val loadMs = SystemClock.elapsedRealtime() - t0

            val t1 = SystemClock.elapsedRealtime()
            val forced = engine.transcribe(pcm, "en")
            val decodeMs = SystemClock.elapsedRealtime() - t1

            val t2 = SystemClock.elapsedRealtime()
            val auto = engine.transcribe(pcm, null)
            val autoMs = SystemClock.elapsedRealtime() - t2

            Log.i(TAG, "audio=${audioMs}ms load=${loadMs}ms decode(en)=${decodeMs}ms decode(auto)=${autoMs}ms en='$forced' auto='$auto'")
            assertTrue(forced, forced.lowercase().contains("weather"))
            assertTrue(auto, auto.lowercase().contains("weather"))
        } finally {
            engines.release()
            scope.cancel()
        }
    }

    private companion object {
        const val TAG = "OnDeviceSttTest"
        const val PACK = "sensevoice-small-int8"
        const val FIXTURE = "ondevice/en-weather.wav"
    }
}
