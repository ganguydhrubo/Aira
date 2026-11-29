package com.ganguydhrubo.aira.voice.ondevice

import com.ganguydhrubo.aira.voice.Wav

/** The time budget of local recognition: a recording is given [FACTOR] times the audio duration, at least [MIN_MS]; loading the model is counted separately as [LOAD_TIMEOUT_MS]. */
object OnDeviceTimeout {
    const val MIN_MS = 30_000L
    const val FACTOR = 3
    const val LOAD_TIMEOUT_MS = 60_000L

    fun budgetMs(samples: Int, rate: Int = Wav.RATE): Long =
        maxOf(MIN_MS, samples.toLong() * 1000L * FACTOR / rate)
}
