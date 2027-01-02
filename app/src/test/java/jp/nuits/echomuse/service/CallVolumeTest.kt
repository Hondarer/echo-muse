package jp.nuits.echomuse.service

import android.app.Application
import android.content.Context
import android.media.AudioManager
import jp.nuits.echomuse.service.CallVolume.Ducked
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.protocol.SavedPairing
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.nio.file.Files
import java.time.Duration

class CallVolumeTest {
    @Test fun lowersTheMusicByTheSetting() {
        assertEquals(listOf(0, 1, 1, 1, 3, 4), listOf(0, 1, 2, 3, 10, 15).map { CallVolume.lowered(it, 25) })
        assertEquals(12, CallVolume.lowered(12, 100))
        assertEquals(0, CallVolume.lowered(12, 0))
    }

    @Test fun returnsToTheVolumeBeforeTheCall() {
        assertEquals(12, CallVolume.levelAfterCall(4, Ducked(12, 4)))
        // The phone answered with its own rounded volume.
        assertEquals(12, CallVolume.levelAfterCall(5, Ducked(12, 4)))
        // Also when the call changed nothing, as the broadcast may not have arrived.
        assertEquals(1, CallVolume.levelAfterCall(2, Ducked(1, 1)))
        assertEquals(4, CallVolume.levelAfterCall(3, Ducked(4, 4)))
        // A phone that kept raising the volume.
        assertEquals(8, CallVolume.levelAfterCall(12, CallVolume.givenUp(12, Ducked(8, 2))))
    }

    @Test fun keepsAVolumeThatSomeoneElseSet() {
        assertNull(CallVolume.levelAfterCall(9, Ducked(12, 4)))
        assertNull(CallVolume.levelAfterCall(2, Ducked(12, 4)))
        assertNull(CallVolume.levelAfterCall(3, Ducked(1, 1)))
    }

    @Test fun oneStepIsRoundingOnlyWhileTheMusicIsLowered() {
        assertEquals(listOf(false, true, true, true, false), (0..4).map { CallVolume.rounding(it, Ducked(8, 2), justStarted = false) })
        assertEquals(listOf(false, true, false), (3..5).map { CallVolume.rounding(it, Ducked(4, 4), justStarted = false) })
        // Music that starts has a volume of its own.
        assertEquals(listOf(false, true, true, true, false), (2..6).map { CallVolume.rounding(it, Ducked(4, 4), justStarted = true) })
    }

    @Test fun musicThatStartsNeverChangesTheChosenVolume() {
        val ducked = Ducked(8, 2)
        fun change(current: Int) = CallVolume.change(current, 2, ducked, justStarted = true)

        // A phone with a volume of its own, louder or quieter, or with the one before the call.
        for (current in listOf(12, 8, 7, 4, 0)) assertEquals("$current", CallVolume.Change.LOWER_AGAIN, change(current))
        // Already low, also after rounding.
        for (current in 1..3) assertEquals("$current", CallVolume.Change.NONE, change(current))
        assertEquals(CallVolume.Change.NONE, CallVolume.change(5, 4, Ducked(4, 4), justStarted = true))
        assertEquals(CallVolume.Change.LOWER_AGAIN, CallVolume.change(6, 4, Ducked(4, 4), justStarted = true))
    }

    @Test fun lowersMusicThatJumpsBackDuringTheCall() {
        val ducked = Ducked(8, 2)
        // The phone returns to the volume before the call, with or without a notice that it plays.
        for (current in 7..9) assertEquals("$current", CallVolume.Change.LOWER_AGAIN, CallVolume.change(current, 2, ducked, justStarted = false))
        assertEquals(CallVolume.Change.LOWER_AGAIN, CallVolume.change(8, 3, ducked, justStarted = false))
    }

    @Test fun aChangeOnThePhoneBecomesTheChosenVolume() {
        val ducked = Ducked(8, 2)
        fun change(current: Int, previous: Int = current - 1) = CallVolume.change(current, previous, ducked, justStarted = false)

        assertEquals(CallVolume.Change.NONE, change(3))
        for (current in 4..12) assertEquals("$current", CallVolume.Change.CHOSEN, change(current))
        assertEquals(CallVolume.Change.NONE, change(1, previous = 2))
        assertEquals(CallVolume.Change.CHOSEN, change(0, previous = 1))
        // Once chosen, the app lowers nothing, so that every step counts.
        val chosen = CallVolume.chosen(5)
        assertEquals(Ducked(5, 5), chosen)
        assertEquals(CallVolume.Change.NONE, CallVolume.change(5, 5, chosen, justStarted = false))
        for (current in listOf(4, 6)) assertEquals("$current", CallVolume.Change.CHOSEN, CallVolume.change(current, 5, chosen, justStarted = false))
    }

    @Test fun aPhoneThatKeepsRaisingTheVolumeKeepsIt() {
        assertEquals(Ducked(8, 12), CallVolume.givenUp(12, Ducked(8, 2)))
        // Its own rounding is no change afterwards.
        assertEquals(CallVolume.Change.NONE, CallVolume.change(11, 12, Ducked(8, 12), justStarted = false))
    }

    @Test fun matchesTheVoiceToTheMusic() {
        val db = mapOf(1 to -24f, 2 to -16f, 3 to -8f, 4 to 0f)
        fun match(target: Float) = CallVolume.voiceLevel(target, 1..4) { db.getValue(it) }

        assertEquals(3 to 1f, match(-8f))
        val (index, gain) = match(-14f)
        assertEquals(3, index)
        assertEquals(0.501f, gain, 0.001f) // -6 dB
        // Quieter than the voice stream goes on its own.
        val (lowest, quiet) = match(-44f)
        assertEquals(1, lowest)
        assertEquals(0.1f, quiet, 0.001f)
        // A boost cannot go above the maximum.
        assertEquals(4 to 1f, match(3f))
    }

    @Test fun aVolumeInPercentCanBeBetweenTwoSteps() {
        val db = mapOf(1 to -40f, 2 to -20f, 3 to -10f, 4 to 0f)
        fun share(percent: Int) = CallVolume.shareDb(percent, 4) { db.getValue(it) }
        assertEquals(listOf(-40f, -40f, -20f, -15f, 0f), listOf(5, 25, 50, 63, 100).map { Math.round(share(it)).toFloat() })
    }

    /** The volume commands against the real CallVolume and the AudioManager of Robolectric. Music has 15 steps. */
    @RunWith(RobolectricTestRunner::class)
    @Config(sdk = [30], application = Application::class)
    class OnTheDevice {
        private val music = AudioManager.STREAM_MUSIC
        private lateinit var ctx: Context
        private lateinit var audio: AudioManager
        private lateinit var dir: java.io.File
        private lateinit var handler: DeviceCommandHandler
        private var closed = 0

        @Before fun setUp() {
            ctx = RuntimeEnvironment.getApplication()
            audio = ctx.getSystemService(AudioManager::class.java)
            dir = Files.createTempDirectory("volume").toFile()
            val store = GadgetStateStore(dir).apply {
                saveNewPairing(SavedPairing("test", "refresh", "device", "", "", "", "", 0, "none", "gadget-123abc", pairingId = "owner"))
            }
            handler = DeviceCommandHandler(MutableStateFlow(EchoMuseUiState()), { store }, { ctx }, { closed++ })
            // CallVolume is one object for all tests.
            CallVolume.end(ctx)
            CallVolume.musicPercent = CallVolume.DEFAULT_PERCENT
            CallVolume.musicStarted(ctx)
            later()
            audio.setStreamVolume(music, 9, 0)
        }

        @After fun tearDown() {
            CallVolume.phoneEnds(ctx)
            CallVolume.endReading(ctx)
            CallVolume.end(ctx)
            dir.deleteRecursively()
        }

        private fun set(percent: Int) = handler.executeDeviceCommand("echo_muse.audio.set_volume", JSONObject().put("percent", percent), "owner")
        private fun get() = handler.executeDeviceCommand("echo_muse.audio.get_volume", JSONObject(), "owner")

        /** Set, then get: both tell the same volume. */
        private fun setAndGet(percent: Int): JSONObject {
            val set = set(percent)
            val got = get()
            assertEquals(set.toString(), got.toString())
            return got
        }

        /** The phone changes the music volume, and the broadcast arrives. */
        private fun phone(level: Int) {
            audio.setStreamVolume(music, level, 0)
            CallVolume.volumeChanged(ctx)
        }

        /** Music starts on the phone with a volume of its own. */
        private fun starts(level: Int) {
            audio.setStreamVolume(music, level, 0)
            CallVolume.musicStarted(ctx)
        }

        /** Past the time in which music has just started. */
        private fun later() = ShadowSystemClock.advanceBy(Duration.ofSeconds(10))

        private val stream get() = audio.getStreamVolume(music)
        private val prefs get() = ctx.getSharedPreferences("call_volume", Context.MODE_PRIVATE)
        private fun JSONObject.percent() = getInt("percent")
        private fun JSONObject.musicPercent() = getInt("music_percent")
        private fun JSONObject.lowering() = getBoolean("call_lowering_music")

        private val voiceCall = AudioManager.STREAM_VOICE_CALL

        /** What Muse's sounds play at: the voice stream and the gain of the voice tracks. */
        private val voice get() = audio.getStreamVolume(voiceCall) to CallVolume.voiceGain

        /** A voice volume that no match gives now, as an iPhone call or Android may set it. */
        private fun otherVoice(): Int {
            val now = audio.getStreamVolume(voiceCall)
            val other = if (now == audio.getStreamMaxVolume(voiceCall)) audio.getStreamMinVolume(voiceCall) else now + 1
            audio.setStreamVolume(voiceCall, other, 0)
            return other
        }

        /** A sound begins, as a notice without a volume of its own does. The voice is what a new match gives. */
        private fun assertMatched(message: String) {
            CallVolume.beginReading(ctx, null)
            val now = voice
            CallVolume.matchVoice(ctx)
            assertEquals(message, voice, now)
        }

        @Test fun theVoiceFollowsTheMusicOutsideACall() {
            setAndGet(60)
            CallVolume.matchVoice(ctx)
            val loud = voice
            setAndGet(20)
            assertMatched("set_volume")
            assertNotEquals(loud, voice)
            phone(9) // A key.
            assertMatched("key")
            assertEquals(loud, voice)
            shadowOf(audio).setIsStreamMute(music, true)
            CallVolume.volumeChanged(ctx)
            assertMatched("mute")
            assertEquals(0f, CallVolume.voiceGain)
            shadowOf(audio).setIsStreamMute(music, false)
            CallVolume.volumeChanged(ctx)
            assertMatched("unmute")
            assertEquals(loud, voice)
        }

        @Test fun aChangeOfTheVoiceAloneDoesNotMatchAgain() {
            setAndGet(60)
            CallVolume.matchVoice(ctx)
            val other = otherVoice()
            CallVolume.volumeChanged(ctx)
            assertEquals(other, audio.getStreamVolume(voiceCall))
        }

        @Test fun aReadingKeepsItsVolumeWhileTheMusicChanges() {
            setAndGet(60)
            CallVolume.beginReading(ctx, 30)
            val reading = voice
            phone(3)
            setAndGet(100)
            assertEquals(reading, voice)
            CallVolume.endReading(ctx)
            val now = voice
            CallVolume.matchVoice(ctx)
            assertEquals(voice, now)
        }

        @Test fun anIphoneCallKeepsItsVolumeAndItsEndMatches() {
            setAndGet(60)
            CallVolume.matchVoice(ctx)
            val loud = voice
            CallVolume.phoneBegins()
            val other = otherVoice() // The card of the call.
            CallVolume.volumeChanged(ctx)
            setAndGet(20)
            phone(5)
            CallVolume.beginReading(ctx, null)
            assertEquals(other, audio.getStreamVolume(voiceCall))
            assertTrue(CallVolume.phoneEnds(ctx))
            assertMatched("end")
            // The same music as before the call still matches the voice, as it has the call's volume.
            phone(9)
            CallVolume.phoneBegins()
            otherVoice()
            assertTrue(CallVolume.phoneEnds(ctx))
            assertEquals(loud, voice)
            // Without a call, or again after its end, nothing happens.
            assertFalse(CallVolume.phoneEnds(ctx))
        }

        @Test fun matchesLateAfterAnIphoneCallUnlessTheNextOneBegan() {
            setAndGet(60)
            CallVolume.matchVoice(ctx)
            val loud = voice
            CallVolume.phoneBegins()
            CallVolume.phoneEnds(ctx)
            otherVoice() // Android restores its own volume.
            CallVolume.afterPhone(ctx)
            assertEquals(loud, voice)
            CallVolume.phoneBegins()
            val other = otherVoice()
            CallVolume.afterPhone(ctx)
            assertEquals(other, audio.getStreamVolume(voiceCall))
        }

        @Test fun withoutACall() {
            val volume = setAndGet(60)
            assertEquals(9, volume.getInt("level"))
            assertEquals(15, volume.getInt("max_level"))
            assertFalse(volume.getBoolean("muted"))
            assertFalse(volume.lowering())
            assertEquals(60, volume.musicPercent())
            assertEquals(40, setAndGet(40).percent())
            assertEquals(6, stream)
        }

        @Test fun musicPlaysThenACallStarts() {
            assertEquals(60, setAndGet(60).percent())
            CallVolume.musicStarted(ctx)
            CallVolume.begin(ctx)
            val volume = get()
            assertEquals(60, volume.percent())
            assertTrue(volume.lowering())
            assertEquals(13, volume.musicPercent())
            assertEquals(2, stream)
        }

        @Test fun musicThatStartsAndStopsInACallKeepsTheChosenVolume() {
            setAndGet(60)
            CallVolume.begin(ctx)
            later()
            for (own in listOf(12, 0)) {
                starts(own) // Louder, then quieter than the lowered music.
                assertEquals("$own", 2, stream)
                assertEquals("$own", 60, get().percent())
                later() // It stops, and nothing changes.
                assertEquals("$own", 60, get().percent())
            }
            // Rounding of the lowered volume stays.
            starts(3)
            assertEquals(3, stream)
            assertEquals(60, get().percent())
            CallVolume.end(ctx)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
        }

        @Test fun setDuringACallThenTheEnd() {
            setAndGet(60)
            CallVolume.begin(ctx)
            val volume = setAndGet(40)
            assertTrue(volume.lowering())
            assertEquals(13, volume.musicPercent())
            CallVolume.end(ctx)
            val after = get()
            assertEquals(40, after.percent())
            assertFalse(after.lowering())
            assertEquals(40, after.musicPercent())
            assertEquals(6, stream)
        }

        @Test fun recoversTheChosenVolumeAfterARestart() {
            setAndGet(60)
            CallVolume.begin(ctx)
            // A new process knows only what was saved.
            CallVolume::class.java.getDeclaredField("ducked").apply { isAccessible = true }.set(CallVolume, null)
            assertEquals(13, get().percent())
            CallVolume.recover(ctx)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
        }

        @Test fun aChangeUpAndDownOnThePhoneBecomesTheVolume() {
            setAndGet(60)
            CallVolume.begin(ctx)
            phone(3) // Rounding.
            assertEquals(60, get().percent())
            for ((level, percent) in listOf(4 to 27, 5 to 33, 4 to 27, 3 to 20)) {
                phone(level)
                val volume = get()
                assertEquals("$level", percent, volume.percent())
                assertEquals("$level", percent, volume.musicPercent())
                assertFalse(volume.lowering())
                assertEquals(level to level, prefs.getInt("level", -1) to prefs.getInt("lowered", -1))
            }
            CallVolume.end(ctx)
            assertEquals(20, get().percent())
            assertEquals(3, stream)
        }

        @Test fun aChangeDownToSilenceOnThePhoneBecomesTheVolume() {
            setAndGet(60)
            CallVolume.begin(ctx)
            phone(1) // Rounding.
            assertEquals(60, get().percent())
            phone(0)
            assertEquals(0, get().percent())
            assertTrue(get().getBoolean("muted"))
            phone(1)
            assertEquals(7, get().percent())
            // Muse can set it again, and the music is lowered.
            assertEquals(60, setAndGet(60).percent())
            assertEquals(2, stream)
            CallVolume.end(ctx)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
        }

        @Test fun aPhoneThatKeepsRaisingTheVolumeKeepsItUntilTheEnd() {
            setAndGet(60)
            CallVolume.begin(ctx)
            starts(12)
            phone(12)
            phone(12)
            assertEquals(2, stream)
            phone(12) // No lowerings are left.
            assertEquals(12, stream)
            val volume = get()
            assertEquals(60, volume.percent())
            assertEquals(80, volume.musicPercent())
            assertTrue(volume.lowering())
            assertEquals(9 to 12, prefs.getInt("level", -1) to prefs.getInt("lowered", -1))
            CallVolume.end(ctx)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
        }

        @Test fun getVolumeChangesNothing() {
            setAndGet(60)
            CallVolume.begin(ctx)
            fun now() = listOf(stream, audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL), prefs.all.toString(), CallVolume.voiceGain)
            val before = now()
            val first = get().toString()
            assertEquals(first, get().toString())
            assertEquals(before, now())
            CallVolume.end(ctx)
            val outside = now()
            get()
            assertEquals(outside, now())
            assertEquals(0, closed)
        }

        @Test fun tellsAMutedDevice() {
            shadowOf(audio).setIsStreamMute(music, true)
            assertTrue(get().getBoolean("muted"))
            assertTrue(setAndGet(0).getBoolean("muted"))
            assertEquals(1, closed)
            shadowOf(audio).setIsStreamMute(music, false)
            setAndGet(60)
            CallVolume.begin(ctx)
            val silent = setAndGet(0)
            assertTrue(silent.getBoolean("muted"))
            assertFalse(silent.lowering())
            assertFalse(setAndGet(40).getBoolean("muted"))
        }

        @Test fun rejectsAnotherPairing() {
            for (owner in listOf(null, "other")) {
                val failure = try {
                    handler.executeDeviceCommand("echo_muse.audio.get_volume", JSONObject(), owner)
                    null
                } catch (e: jp.nuits.muse.protocol.CommandFailure) {
                    e
                }
                assertEquals("unpaired", failure?.code)
            }
        }
    }
}
