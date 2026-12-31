package jp.nuits.echomuse.service

import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import jp.nuits.echomuse.audio.ScreenSound
import jp.nuits.echomuse.phone.MicLoan
import jp.nuits.muse.audio.AndroidMic24kCapture
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.wakeword.PreRollFrameBuffer
import jp.nuits.muse.wakeword.WakeWordBacklogException
import java.util.concurrent.atomic.AtomicLong

/** Each detector reset also invalidates any detection still waiting to start a call. */
internal class WakeCallGuard {
    private val revision = AtomicLong()
    val generation get() = revision.get()
    fun reset() { revision.incrementAndGet() }

    // Both registration and the decision to hang up run under the service's call lock.
    private var wakeCall: Long? = null

    fun register(call: Long, detection: Long?, enabled: Boolean): Boolean {
        if (detection != null && (!enabled || detection != generation)) return false
        wakeCall = if (detection != null) call else null
        return true
    }

    fun disable(activeCall: Long): Long? {
        reset()
        return wakeCall?.takeIf { it == activeCall }
    }
}

internal class AudioCaptureLoop(
    private val scope: CoroutineScope,
    private val _state: MutableStateFlow<EchoMuseUiState>,
    private val preRollBuffer: PreRollFrameBuffer,
    private val wakeCalls: WakeCallGuard,
    private val room: RoomNoise,
    private val loan: MicLoan,
    private val newDetector: (WakeWord) -> WakeEngine,
    private val isCallActive: () -> Boolean,
    private val canListen: () -> Boolean,
    /** Whether the wake word is not looked for in what was recorded from the first time on. The second one is now. */
    private val paused: (Long, Long) -> Boolean,
    /** Gets everything the microphone hears. The array must not be changed. */
    private val onSound: (ByteArray) -> Unit,
    private val onWake: (Long) -> Unit,
    private val onOverflow: () -> Unit,
) {
    private var audioLoopJob: Job? = null

    fun ensureAudioLoop() {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            while (isActive) {
                if (!_state.value.hasMicPermission) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(2000L)
                    continue
                }
                if (!loan.hold()) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(LOAN_LOOK_MS)
                    continue
                }
                var record: AndroidMic24kCapture? = null
                var detector: WakeEngine? = null
                try {
                    // As the microphone delivers it. The levels of [RoomNoise] and of speech, and the thresholds of the
                    // wake words, are measured without gain: with it, a silent room counts as one with a sound that goes on.
                    record = AndroidMic24kCapture(deviceRate = RealtimeVoiceCall.SAMPLE_RATE, highPassHz = 0.0, autoGain = false)

                    val frameShorts = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES)
                    var silentSamples = 0
                    val muteSamples = RealtimeVoiceCall.SAMPLE_RATE * 600 / 1000
                    var detectorGeneration = -1L
                    var detectorThreshold = 0f
                    var detectorWord: WakeWord? = null
                    var measurement: WakeMeasurement? = null
                    var wasPaused = false

                    while (isActive && _state.value.hasMicPermission && !loan.wanted) {
                        val generation = wakeCalls.generation
                        val captured = record.nextCapturedFrame()
                        val pcmBytes = captured.pcm24k
                        val nowElapsed = SystemClock.elapsedRealtime()
                        val recordedMs = (captured.captureEndElapsedMs ?: nowElapsed) -
                            pcmBytes.size / 2 * 1000L / RealtimeVoiceCall.SAMPLE_RATE
                        silentSamples = if (pcmBytes.all { it == 0.toByte() }) {
                            (silentSamples + pcmBytes.size / 2).coerceAtMost(muteSamples)
                        } else 0
                        val hwMuted = silentSamples >= muteSamples

                        val callActive = isCallActive()
                        if (callActive || hwMuted || _state.value.phone != null) room.forget()
                        else room.hear(RealtimeVoiceCall.pcmRms(pcmBytes), pcmBytes.size / 2 * 1000 / RealtimeVoiceCall.SAMPLE_RATE, nowElapsed)
                        onSound(pcmBytes)
                        // Never the sound of a phone call.
                        if (_state.value.phone == null) ScreenSound.mic(pcmBytes, captured.captureEndElapsedMs ?: nowElapsed)
                        if (callActive) {
                            try {
                                preRollBuffer.pushFrame(pcmBytes, nowElapsed)
                            } catch (_: WakeWordBacklogException) {
                                onOverflow()
                                continue
                            }
                        }

                        val curState = _state.value
                        if (generation != wakeCalls.generation) continue
                        val request = curState.wakeTest?.takeIf { it.running }
                        if (detectorWord != curState.wakeWord) {
                            detector?.close()
                            detector = null
                            detectorWord = curState.wakeWord
                            detectorGeneration = -1L
                            // Calls take their audio from this loop, so it must keep running without a detector.
                            detector = try {
                                newDetector(curState.wakeWord)
                            } catch (e: Exception) {
                                Log.w("EchoMuse", "Cannot load wake word ${curState.wakeWord.id}: ${e.message}")
                                null
                            }
                        }
                        val activeDetector = detector
                        // A test shows the setting itself.
                        val threshold = request?.let { it.threshold / 100f } ?: curState.wakeThresholdNow(room.ongoing)
                        if (detectorGeneration != generation || measurement?.request !== request) {
                            activeDetector?.resetWithThreshold(threshold)
                            detectorThreshold = threshold
                            detectorGeneration = generation
                            measurement = request?.let { WakeMeasurement(it) }
                        } else if (detectorThreshold != threshold) {
                            activeDetector?.changeThreshold(threshold)
                            detectorThreshold = threshold
                        }

                        val pausedNow = paused(captured.earliestStartElapsedMs ?: recordedMs, nowElapsed)
                        // What came before the pause does not belong to what comes after it.
                        if (wasPaused && !pausedNow && request == null) activeDetector?.reset()
                        wasPaused = pausedNow
                        val inCooldown = nowElapsed < curState.postHangupGuardUntilElapsedMs
                        val shouldDetect = activeDetector != null && !curState.wakeTuning && !callActive && canListen() && !pausedNow &&
                            !inCooldown &&
                            curState.wakeWordEnabled &&
                            curState.suspendedVmId == null &&
                            curState.isPaired &&
                            (curState.effectiveStage == ScreenStage.STANDBY || curState.alertPanel != null || curState.callCamera != null) &&
                            !hwMuted

                        var woke = false
                        if (activeDetector != null && (shouldDetect || measurement != null)) {
                            val readTotal = pcmBytes.size / 2
                            ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
                                .asShortBuffer().get(frameShorts, 0, readTotal)
                            val test = measurement
                            if (test != null) {
                                val result = when {
                                    hwMuted || callActive -> test.request.copy(running = false, failed = true)
                                    else -> test.feed(activeDetector, recordedMs, { _state.update { it.readyWakeTest(test.request) } }) {
                                        activeDetector.feed24k(frameShorts, readTotal)
                                    }
                                }
                                if (result != null) {
                                    _state.update { it.finishWakeTest(test.request, result) }
                                }
                            } else {
                                woke = activeDetector.feed24k(frameShorts, readTotal)
                            }
                        }

                        val cur = _state.value
                        if (woke || cur.wakeListeningActive != shouldDetect || cur.hardwareMicMuted != hwMuted) {
                            val score = if (woke) activeDetector?.takePeakScore() ?: 0f else 0f
                            _state.update { s ->
                                s.copy(
                                    wakeListeningActive = shouldDetect,
                                    hardwareMicMuted = hwMuted,
                                    lastWakeScore = if (score > 0f) score else s.lastWakeScore,
                                )
                            }
                        }

                        if (woke && !isCallActive()) {
                            activeDetector?.reset()
                            onWake(generation)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("EchoMuse", "Audio capture loop restarting after error: ${e.message}")
                    _state.update { state ->
                        val test = state.wakeTest
                        state.copy(
                            wakeListeningActive = false,
                            wakeTest = if (test?.running == true) test.copy(running = false, failed = true) else test,
                        )
                    }
                    delay(1500L)
                } finally {
                    try {
                        record?.close()
                    } catch (_: Exception) {
                    }
                    loan.release()
                    try {
                        detector?.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private companion object {
        const val LOAN_LOOK_MS = 100L
    }
}
