package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall

/** Thresholds use hundredths so that repeated +/- taps never drift. */
data class WakeTest(
    val threshold: Int,
    val running: Boolean = true,
    val detected: Boolean = false,
    val peakScore: Float = 0f,
    val peakMean: Float = 0f,
    val means: List<Float> = emptyList(),
    val failed: Boolean = false,
    /** As [android.os.SystemClock.elapsedRealtime]. */
    val startedAtMs: Long = 0L,
) {
    companion object {
        const val LOW = 26
        const val DEFAULT = 22
        const val HIGH = 13
        const val MIN_THRESHOLD = 10
        const val MAX_THRESHOLD = 50
    }
}

/** What a frame of the microphone is for in a test. */
internal enum class WakeTestStep {
    /** Not used: it may contain the tap that started the test. */
    SKIP,
    /** Gets the detector used to the room, as it is in standby. The scores do not count. */
    PREPARE,
    MEASURE,
}

/** Audio-thread only. Keep one maximum per 40 ms frame, never the microphone PCM. */
internal class WakeMeasurement(val request: WakeTest) {
    private val means = mutableListOf<Float>()
    private var detected = false
    private var prepared = 0
    val ready get() = prepared == PREPARE_FRAMES

    /** [recordedMs] is when the frame began, not when it was read. */
    fun step(recordedMs: Long): WakeTestStep = when {
        ready -> WakeTestStep.MEASURE
        prepared == 0 && recordedMs < request.startedAtMs + TAP_MS -> WakeTestStep.SKIP
        else -> WakeTestStep.PREPARE.also { prepared++ }
    }

    fun append(mean: Float, woke: Boolean): Boolean {
        means.add(mean)
        detected = detected || woke
        return means.size * RealtimeVoiceCall.FRAME_SAMPLES >= 3 * RealtimeVoiceCall.SAMPLE_RATE
    }

    fun result(peakScore: Float) = request.copy(
        running = false, detected = detected, peakScore = peakScore,
        peakMean = means.max(), means = means.toList(),
    )

    companion object {
        const val TAP_MS = 200L
        /** 600 ms */
        const val PREPARE_FRAMES = 15
    }
}

/** Takes one frame. Returns the test when it is complete. */
internal fun WakeMeasurement.feed(engine: WakeEngine, recordedMs: Long, onReady: () -> Unit, feed: () -> Boolean): WakeTest? {
    when (step(recordedMs)) {
        WakeTestStep.SKIP -> Unit
        WakeTestStep.PREPARE -> {
            feed()
            if (ready) {
                engine.resetWindow(request.threshold / 100f)
                onReady()
            }
        }
        WakeTestStep.MEASURE -> {
            val hit = feed()
            if (append(engine.takeScore(), hit)) return result(engine.takePeakScore())
        }
    }
    return null
}

/** The user is not asked to talk yet. */
internal val EchoMuseUiState.wakeTestPrepares get() = wakeTest?.running == true && wakeTestReady !== wakeTest

internal fun EchoMuseUiState.readyWakeTest(request: WakeTest): EchoMuseUiState =
    if (wakeTuning && wakeTest === request) copy(wakeTestReady = request) else this

internal fun EchoMuseUiState.finishWakeTest(request: WakeTest, result: WakeTest): EchoMuseUiState =
    if (wakeTuning && wakeTest === request) copy(wakeTest = result, wakeTestReady = null) else this
