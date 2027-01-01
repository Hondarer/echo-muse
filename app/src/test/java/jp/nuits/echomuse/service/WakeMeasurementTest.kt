package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Test

class WakeMeasurementTest {
    @Test fun threeSecondsIncludeTheTriggerFrameAndKeepRawAndMeanPeaksSeparate() {
        val test = WakeMeasurement(WakeTest(10))
        repeat(74) { assertFalse(test.append(if (it == 8) 0.11f else 0f, it == 8)) }
        assertTrue(test.append(0.01f, false))
        val result = test.result(0.266f)
        assertFalse(result.running)
        assertTrue(result.detected)
        assertEquals(0.11f, result.peakMean, 0f)
        assertEquals(0.266f, result.peakScore, 0f)
        assertEquals(75, result.means.size)
    }

    @Test fun belowThresholdMeasurementsSurviveAndStaleCompletionsAreIgnored() {
        val request = WakeTest(WakeTest.HIGH)
        val test = WakeMeasurement(request)
        repeat(75) { test.append(0.11f, false) }
        val miss = test.result(0.266f)
        val state = EchoMuseUiState(wakeTuning = true, wakeTest = request)
        val done = state.finishWakeTest(request, miss)
        assertFalse(miss.detected)
        assertEquals(0.11f, done.wakeTest!!.peakMean, 0f)
        assertSame(done, done.finishWakeTest(request, request.copy(failed = true)))
        val retry = state.copy(wakeTest = request.copy())
        assertSame(retry, retry.finishWakeTest(request, miss))
        val closed = state.copy(wakeTuning = false, wakeTest = null)
        assertSame(closed, closed.finishWakeTest(request, miss))
    }

    @Test fun leavingTuningOnlyCommitsAnExplicitSave() {
        val ready = EchoMuseUiState(isPaired = true, hasSdkToken = true)
        EchoMuseRuntime.attachStoreForTest(null, initialState = ready)
        try {
            assertTrue(EchoMuseRuntime.beginWakeTuning())
            EchoMuseRuntime.startWakeTest(10)
            assertTrue(EchoMuseRuntime.state.value.wakeTest!!.running)
            EchoMuseRuntime.endWakeTuning()
            assertEquals(ready, EchoMuseRuntime.state.value)
            assertTrue(EchoMuseRuntime.beginWakeTuning())
            EchoMuseRuntime.endWakeTuning(11)
            assertEquals(ready.copy(wakeThreshold = 11), EchoMuseRuntime.state.value)
            EchoMuseRuntime.setWakeWordEnabled(false)
            assertFalse(EchoMuseRuntime.beginWakeTuning())
        } finally {
            EchoMuseRuntime.attachStoreForTest(null, initialState = EchoMuseUiState())
        }
    }

    private class Engine : WakeEngine {
        val calls = mutableListOf<String>()
        var score = 0f
        override fun feed24k(pcm: ShortArray, frames: Int) = false
        override fun takeScore() = score
        override fun takePeakScore() = 0.48f
        override fun resetWithThreshold(value: Float) = Unit
        override fun changeThreshold(value: Float) = Unit
        override fun resetWindow(value: Float) { calls += "window $value" }
        override fun reset() = Unit
        override fun close() = Unit
    }

    @Test fun theTapAndThePreparationDoNotCount() {
        val test = WakeMeasurement(WakeTest(22, startedAtMs = 1_000))
        val engine = Engine()
        val fed = mutableListOf<Long>()
        var result: WakeTest? = null
        var recorded = 800L
        while (result == null) {
            val at = recorded
            // Loud during the preparation, and once while it counts.
            engine.score = if (fed.size < WakeMeasurement.PREPARE_FRAMES) 0.9f else if (fed.size == 40) 0.25f else 0.04f
            result = test.feed(engine, at, { engine.calls += "ready ${fed.size}" }) { fed += at; fed.size == 3 || fed.size == 41 }
            recorded += 40
        }
        assertEquals(1_200L, fed.first())
        assertEquals(listOf("window 0.22", "ready 15"), engine.calls)
        assertEquals(15 + 75, fed.size)
        assertEquals(75, result.means.size)
        assertEquals(0.25f, result.peakMean, 0f)
        assertTrue(result.detected)
        assertTrue("Within the 6 seconds of the test", recorded < 1_000 + 6_000)
    }

    @Test fun theUserIsAskedToTalkOnlyAfterThePreparation() {
        val request = WakeTest(22)
        val state = EchoMuseUiState(wakeTuning = true, wakeTest = request)
        assertTrue(state.wakeTestPrepares)
        val ready = state.readyWakeTest(request)
        assertFalse(ready.wakeTestPrepares)
        assertTrue("A second test", ready.copy(wakeTest = request.copy()).wakeTestPrepares)
        assertFalse(ready.finishWakeTest(request, request.copy(running = false)).wakeTestPrepares)
    }

    @Test fun eachWordKeepsItsOwnLimits() {
        val hey = WakeWord.HEY_MUSE
        assertEquals(listOf(10, 13, 22, 26, 50), hey.levels.run { listOf(min, high, default, low, max) })
        val own = WakeWord("own", "Own", "own.onnx", 50)
        assertEquals(listOf(10, 30, 50, 70, 90), own.levels.run { listOf(min, high, default, low, max) })
        try {
            for ((word, most) in listOf(hey to 50, own to 90)) {
                EchoMuseRuntime.attachStoreForTest(null, initialState = EchoMuseUiState(isPaired = true, hasSdkToken = true, wakeWord = word))
                assertTrue(EchoMuseRuntime.beginWakeTuning())
                EchoMuseRuntime.endWakeTuning(99)
                assertEquals(most, EchoMuseRuntime.state.value.wakeThreshold)
            }
        } finally {
            EchoMuseRuntime.attachStoreForTest(null, initialState = EchoMuseUiState())
        }
    }
}
