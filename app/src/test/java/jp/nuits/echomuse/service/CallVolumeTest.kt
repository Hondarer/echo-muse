package jp.nuits.echomuse.service

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import jp.nuits.echomuse.service.CallVolume.Curve
import jp.nuits.echomuse.service.CallVolume.Ducked
import jp.nuits.echomuse.service.CallVolume.Saved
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
import java.nio.file.Files
import kotlin.math.roundToInt

class CallVolumeTest {
    /** Steps of the music that are far apart when quiet, as on a real device. */
    private val music = Curve(1, listOf(-60f, -52f, -45f, -39f, -34f, -29.5f, -25.5f, -22f, -18.5f, -15.5f, -12.5f, -9.5f, -6.5f, -3.5f, 0f))

    private fun at(v: Float) = Saved(v, v, 0f, silent = false, m = 0)

    @Test fun lowersTheMusicByTheSetting() {
        assertEquals(listOf(0, 1, 1, 1, 3, 4), listOf(0, 1, 2, 3, 10, 15).map { CallVolume.lowered(it, 25) })
        assertEquals(12, CallVolume.lowered(12, 100))
        assertEquals(0, CallVolume.lowered(12, 0))
    }

    @Test fun aCurveIsLinearInDbBetweenSteps() {
        assertEquals(-18.5f, music.dbAt(60f), 0f)
        assertEquals(-17f, music.dbAt(950f / 15), 0.001f)
        assertEquals(0f, music.dbAt(100f), 0f)
        // Below the first step.
        assertEquals(-60f, music.dbAt(1f), 0f)
        assertEquals(60f, music.percentOf(-18.5f), 0f)
        assertEquals(100f, music.percentOf(5f), 0f)
        assertEquals(100f / 15, music.percentOf(-70f), 0.0001f)
        for (percent in 7..100) assertEquals("$percent", percent.toFloat(), music.percentOf(music.dbAt(percent.toFloat())), 0.01f)
        assertTrue(music.increasing)
        assertFalse(Curve(1, listOf(0f, 0f)).increasing)
        val even = Curve.even(1, 15)
        assertTrue(even.increasing)
        assertEquals(0f, even.db(15), 0f)
        assertEquals(50f / 15, even.db(15) - even.db(14), 0.0001f)
    }

    @Test fun theMusicIsTheSetDifferenceBelowEchoMuse() {
        assertEquals(9, CallVolume.target(at(60f), 0, music))
        // 12 dB below -18.5 is -30.5, nearest to -29.5.
        assertEquals(6, CallVolume.target(at(60f), 12, music))
        assertEquals(0, CallVolume.target(at(0f), 0, music))
        assertEquals(0, CallVolume.target(at(60f).copy(silent = true), 0, music))
        // Never below the first step, nor above the last.
        assertEquals(1, CallVolume.target(at(7f), 20, music))
        assertEquals(15, CallVolume.target(at(100f).copy(t = 10f), 0, music))
    }

    @Test fun theMusicStaysWhereThePhoneSetIt() {
        for (boost in listOf(0, 12, 20)) for (v in listOf(7f, 33f, 60f, 100f)) for (step in 1..15) {
            val phone = CallVolume.fromPhone(at(v), step, boost, music)
            assertEquals("$boost $v $step", at(v).copy(t = phone.t, m = step), phone)
            assertEquals("$boost $v $step", step, CallVolume.target(phone, boost, music))
        }
    }

    @Test fun theVolumeToEitherEndAndBackKeepsThePhonesChange() {
        for (boost in listOf(0, 12, 20)) for (step in 1..15) {
            val phone = CallVolume.fromPhone(at(60f), step, boost, music)
            for (end in listOf(100f, 0f)) {
                val there = CallVolume.withVolume(phone, end, boost, music)
                if (end == 0f) assertEquals(0, there.m)
                assertEquals("$boost $step $end", phone, CallVolume.withVolume(there, 60f, boost, music))
            }
        }
    }

    @Test fun silenceOnThePhoneKeepsItsChange() {
        val phone = CallVolume.fromPhone(at(60f), 11, 12, music)
        val silent = CallVolume.fromPhone(phone, 0, 12, music)
        assertEquals(phone.copy(silent = true, m = 0), silent)
        // Echo Muse alone does not bring the music back.
        assertEquals(0, CallVolume.withVolume(silent, 80f, 12, music).m)
        // The old step brings the old change.
        assertEquals(phone, CallVolume.fromPhone(silent, 11, 12, music))
    }

    @Test fun aChangeWhileEchoMuseIsSilentCountsFromItsLastVolume() {
        val silent = CallVolume.withVolume(at(60f), 0f, 0, music)
        val phone = CallVolume.fromPhone(silent, 11, 0, music)
        assertEquals(0f, phone.v)
        assertEquals(11, CallVolume.withVolume(phone, 60f, 0, music).m)
    }

    @Test fun roundingIsOnlyNearTheLoweredMusic() {
        assertEquals(listOf(false, true, true, true, false), (0..4).map { CallVolume.rounding(it, Ducked(9, 2)) })
        // Nothing is lowered.
        assertEquals(listOf(false, false, false), (3..5).map { CallVolume.rounding(it, Ducked(4, 4)) })
        // Silence is a change, unless the lowered music is silent.
        assertFalse(CallVolume.rounding(0, Ducked(9, 1)))
        assertTrue(CallVolume.rounding(0, Ducked(9, 0)))
        assertTrue(CallVolume.rounding(1, Ducked(9, 0)))
    }

    @Test fun aKeyGoesToTheNextMusicStep() {
        val step = 100f / 15
        assertEquals(10 * step, CallVolume.keyed(60f, 15, up = true), 0.0001f)
        assertEquals(8 * step, CallVolume.keyed(60f, 15, up = false), 0.0001f)
        assertEquals(10 * step, CallVolume.keyed(61f, 15, up = true), 0.0001f)
        assertEquals(60f, CallVolume.keyed(61f, 15, up = false), 0f)
        assertEquals(100f, CallVolume.keyed(100f, 15, up = true), 0f)
        assertEquals(0f, CallVolume.keyed(0f, 15, up = false), 0f)
        // Every step up and down, without drifting.
        var v = 0f
        repeat(15) { v = CallVolume.keyed(v, 15, up = true) }
        assertEquals(100f, v, 0f)
        repeat(15) { v = CallVolume.keyed(v, 15, up = false) }
        assertEquals(0f, v, 0f)
    }

    @Test fun anUpgradeSoundsAsBefore() {
        for (step in 1..15) {
            val plain = CallVolume.upgraded(step, 0, music)
            assertEquals(Saved(100f * step / 15, 100f * step / 15, 0f, silent = false, m = step), plain)
            for (boost in listOf(12, 20)) {
                val saved = CallVolume.upgraded(step, boost, music)
                assertEquals("$step $boost", step, CallVolume.target(saved, boost, music))
                assertEquals(saved.v, saved.lastV)
                // Muse is as loud as it was, the music and the boost, unless that is above the maximum.
                if (saved.v < 100f) assertEquals("$step $boost", music.db(step) + boost, music.dbAt(saved.v), 0.001f)
                else assertTrue(music.db(step) + boost >= 0f)
            }
        }
        assertEquals(Saved(0f, 30f, 0f, silent = false, m = 0), CallVolume.upgraded(0, 12, music))
    }

    @Test fun anOwnNotificationVolumeSoundsAsBeforeAfterAnUpgrade() {
        for (percent in 7..100) assertEquals("$percent", percent, CallVolume.upgradedNotice(percent, 0, music))
        assertEquals(0, CallVolume.upgradedNotice(0, 12, music))
        assertEquals(-1, CallVolume.upgradedNotice(-1, 12, music))
        for (percent in 1..100) {
            val now = CallVolume.upgradedNotice(percent, 12, music)
            if (now < 100) assertEquals("$percent", music.dbAt(percent.toFloat()) + 12, music.dbAt(now.toFloat()), 1f)
        }
        assertEquals(100, CallVolume.upgradedNotice(90, 12, music))
    }

    @Test fun matchesTheVoiceToTheVolume() {
        val voice = Curve(1, listOf(-24f, -16f, -8f, 0f))
        fun match(target: Float) = CallVolume.voiceLevel(target, voice)

        assertEquals(3 to 1f, match(-8f))
        val (index, gain) = match(-14f)
        assertEquals(3, index)
        assertEquals(0.501f, gain, 0.001f) // -6 dB
        // Quieter than the voice stream goes on its own.
        val (lowest, quiet) = match(-44f)
        assertEquals(1, lowest)
        assertEquals(0.1f, quiet, 0.001f)
        // Nothing goes above the maximum.
        assertEquals(4 to 1f, match(3f))
    }

    /**
     * The volume commands against the real CallVolume and the AudioManager of Robolectric. Music has 15 steps, and
     * both streams have 100 dB over their range.
     */
    @RunWith(RobolectricTestRunner::class)
    @Config(sdk = [30], application = Application::class)
    class OnTheDevice {
        private val music = AudioManager.STREAM_MUSIC
        private val voiceCall = AudioManager.STREAM_VOICE_CALL
        private lateinit var curve: Curve
        private lateinit var voiceCurve: Curve
        private lateinit var ctx: Context
        private lateinit var audio: AudioManager
        private lateinit var dir: java.io.File
        private lateinit var handler: DeviceCommandHandler
        private var closed = 0

        @Before fun setUp() {
            ctx = RuntimeEnvironment.getApplication()
            audio = ctx.getSystemService(AudioManager::class.java)
            curve = curveOf(music, 1)
            voiceCurve = curveOf(voiceCall, audio.getStreamMinVolume(voiceCall).coerceAtLeast(1))
            assertEquals(15, curve.max)
            assertTrue(curve.increasing && voiceCurve.increasing)
            dir = Files.createTempDirectory("volume").toFile()
            val store = GadgetStateStore(dir).apply {
                saveNewPairing(SavedPairing("test", "refresh", "device", "", "", "", "", 0, "none", "gadget-123abc", pairingId = "owner"))
            }
            handler = DeviceCommandHandler(MutableStateFlow(EchoMuseUiState()), { store }, { ctx }, { closed++ })
            CallVolume.musicPercent = CallVolume.DEFAULT_PERCENT
            upgrade(9)
        }

        @After fun tearDown() {
            CallVolume.phoneEnds(ctx)
            CallVolume.endReading(ctx)
            CallVolume.end(ctx)
            dir.deleteRecursively()
        }

        /** The first start after an upgrade, with the music at [step]. CallVolume is one object for all tests. */
        private fun upgrade(step: Int, boost: Int = 0, notice: Int? = null, ducked: Ducked? = null): Int? {
            CallVolume.end(ctx)
            prefs.edit().clear().commit()
            kept.edit().clear().commit()
            if (ducked != null) prefs.edit().putInt("level", ducked.level).putInt("lowered", ducked.lowered).commit()
            shadowOf(audio).setIsStreamMute(music, false)
            audio.setStreamVolume(music, step, 0)
            CallVolume.voiceBoost = boost
            return CallVolume.recover(ctx, notice).also { after("upgrade") }
        }

        /** A new start of the app, which knows only what was saved. */
        private fun restart() {
            CallVolume.recover(ctx, null)
            after("restart")
        }

        private fun set(percent: Int) = handler.executeDeviceCommand("echo_muse.audio.set_volume", JSONObject().put("percent", percent), "owner")
        private fun get() = handler.executeDeviceCommand("echo_muse.audio.get_volume", JSONObject(), "owner")

        /** Set, then get: both tell the same volume. */
        private fun setAndGet(percent: Int): JSONObject {
            val set = set(percent)
            val got = get()
            assertEquals(set.toString(), got.toString())
            after("set $percent")
            return got
        }

        private fun key(up: Boolean): Int? = CallVolume.step(ctx, up).also { after("key") }

        private fun begin() {
            CallVolume.begin(ctx)
            after("begin")
        }

        private fun end() {
            CallVolume.end(ctx)
            after("end")
        }

        private fun boost(db: Int) {
            CallVolume.changeBoost(ctx, db)
            after("boost $db")
        }

        /** The phone changes the music volume, and the broadcast arrives. */
        private fun phone(step: Int) {
            audio.setStreamVolume(music, step, 0)
            CallVolume.volumeChanged(ctx)
            after("phone $step")
        }

        /** Music starts on the phone with a volume of its own. */
        private fun starts(step: Int) {
            audio.setStreamVolume(music, step, 0)
            CallVolume.musicStarted(ctx)
            after("starts $step")
        }

        private fun mute(on: Boolean) {
            shadowOf(audio).setIsStreamMute(music, on)
            CallVolume.volumeChanged(ctx)
            after("mute $on")
        }

        private val stream get() = audio.getStreamVolume(music)
        private val prefs get() = ctx.getSharedPreferences("call_volume", Context.MODE_PRIVATE)
        private val kept get() = ctx.getSharedPreferences("volume", Context.MODE_PRIVATE)
        private val m get() = kept.getInt("m", -1)
        private fun JSONObject.percent() = getInt("percent")
        private fun JSONObject.musicPercent() = getInt("music_percent")
        private fun JSONObject.lowering() = getBoolean("call_lowering_music")

        /** What Muse's sounds play at: the voice stream and the gain of the voice tracks. */
        private val voice get() = audio.getStreamVolume(voiceCall) to CallVolume.voiceGain

        private fun curveOf(stream: Int, first: Int) =
            Curve(first, (first..audio.getStreamMaxVolume(stream)).map { audio.getStreamVolumeDb(stream, it, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) })

        /** The voice that is [db] loud. */
        private fun voiceAt(db: Float): Pair<Int, Float> = CallVolume.voiceLevel(db, voiceCurve)

        private fun assertVoice(expected: Pair<Int, Float>) {
            assertEquals(expected.first, voice.first)
            assertEquals(expected.second, voice.second, 0.001f)
        }

        /** A voice volume that no match gives now, as an iPhone call or Android may set it. */
        private fun otherVoice(): Int {
            val now = audio.getStreamVolume(voiceCall)
            val other = if (now == audio.getStreamMaxVolume(voiceCall)) audio.getStreamMinVolume(voiceCall) else now + 1
            audio.setStreamVolume(voiceCall, other, 0)
            return other
        }

        /** Everything that the app keeps and plays at. */
        private fun everything() = listOf(stream, voice, prefs.all.toString(), kept.all.toString(), get().toString())

        /**
         * After an own change: its broadcast changes nothing, so there is no loop. A notice without a volume of its
         * own sounds like Echo Muse, as the voice is what a new match gives.
         */
        private fun after(what: String) {
            val before = everything()
            CallVolume.volumeChanged(ctx)
            assertEquals(what, before, everything())
            CallVolume.beginReading(ctx, null)
            val now = voice
            CallVolume.matchVoice(ctx)
            assertEquals(what, now, voice)
        }

        @Test fun getTellsTheVolumeThatWasSetForEveryPercent() {
            for (boost in listOf(0, 12, 20)) for (inCall in listOf(false, true)) {
                upgrade(9, boost)
                if (inCall) begin()
                var last = 0
                for (percent in 0..100) {
                    val at = "$boost dB, call $inCall, $percent%"
                    val volume = setAndGet(percent)
                    assertEquals(at, percent, volume.percent())
                    // A volume above 0 has a step.
                    assertEquals(at, if (percent == 0) 0 else (percent * 15 / 100f).roundToInt().coerceAtLeast(1), volume.getInt("level"))
                    assertEquals(at, 15, volume.getInt("max_level"))
                    assertEquals(at, percent == 0, volume.getBoolean("muted"))
                    val target = CallVolume.target(Saved(percent.toFloat(), 0f, kept.getFloat("t", 0f), false, 0), boost, curve)
                    assertEquals(at, target, m)
                    val lowered = CallVolume.lowered(target, CallVolume.DEFAULT_PERCENT)
                    assertEquals(at, if (inCall) lowered else target, stream)
                    assertEquals(at, inCall && lowered != target, volume.lowering())
                    assertEquals(at, (stream * 100f / 15).roundToInt(), volume.musicPercent())
                    assertTrue(at, target >= last)
                    last = target
                }
                assertEquals(if (boost == 0) 15 else curve.nearest(-boost.toFloat()), m)
                if (inCall) end()
                assertEquals(100, get().percent())
            }
        }

        @Test fun noChangeOfTheMusicChangesEchoMuse() {
            setAndGet(60)
            val loud = voice
            fun same(what: String) {
                assertEquals(what, 60, get().percent())
                assertEquals(what, loud, voice)
            }
            phone(3)
            same("phone down")
            phone(15)
            same("phone up")
            phone(0)
            same("phone silent")
            mute(true)
            same("muted")
            mute(false)
            same("unmuted")
            starts(12)
            same("music starts")
            begin()
            same("call")
            phone(5)
            same("phone in the call")
            starts(0)
            same("music starts in the call")
            phone(12)
            end()
            same("end")
            restart()
            same("restart")
        }

        @Test fun aCallLowersTheMusicUntilItsEnd() {
            assertEquals(9, setAndGet(60).let { stream })
            otherVoice()
            begin() // Matches the voice.
            val volume = get()
            assertEquals(60, volume.percent())
            assertTrue(volume.lowering())
            assertEquals(13, volume.musicPercent())
            assertEquals(2, stream)
            end()
            assertEquals(9, stream)
            assertFalse(get().lowering())
            assertEquals(60, get().percent())
        }

        @Test fun aChangeNotSeenYetCountsAtTheStartAndTheEnd() {
            setAndGet(60)
            audio.setStreamVolume(music, 12, 0)
            begin()
            assertEquals(12, m)
            assertEquals(3, stream)
            audio.setStreamVolume(music, 6, 0)
            end()
            assertEquals(6, stream)
            // Rounding at the end is no change.
            begin()
            assertEquals(2, stream)
            audio.setStreamVolume(music, 3, 0)
            end()
            assertEquals(6, stream)
            assertEquals(60, get().percent())
        }

        @Test fun musicThatStartsInACallIsTheMusicOutsideIt() {
            setAndGet(60)
            begin()
            starts(3) // Rounding of the lowered music.
            assertEquals(3, stream)
            assertEquals(9, m)
            starts(12)
            assertEquals(3, stream)
            assertEquals(12, m)
            assertEquals(60, get().percent())
            starts(0)
            assertEquals(0, stream)
            assertTrue(kept.getBoolean("silent", false))
            assertEquals(60, get().percent())
            end()
            assertEquals(0, stream)
            phone(12)
            assertEquals(12, stream)
            assertEquals(12, setAndGet(60).let { stream })
        }

        @Test fun aChangeOnThePhoneOutsideACallStaysAndFollowsEchoMuse() {
            setAndGet(60)
            phone(12)
            assertEquals(12, stream)
            assertEquals(12, m)
            assertEquals(60, get().percent())
            assertEquals(12, setAndGet(60).let { stream })
            assertEquals(15, setAndGet(100).let { stream })
            assertEquals(12, setAndGet(60).let { stream })
            assertEquals(0, setAndGet(0).let { stream })
            assertEquals(12, setAndGet(60).let { stream })
            assertEquals(53, key(up = false))
            assertEquals(11, stream)
        }

        @Test fun theMusicAtTheMaximumOnThePhone() {
            setAndGet(60)
            phone(15)
            assertEquals(15, setAndGet(80).let { stream })
            assertEquals(15, setAndGet(60).let { stream })
            // 20% is 3 steps of the music.
            assertEquals(12, setAndGet(40).let { stream })
        }

        @Test fun silenceOnThePhoneAndBack() {
            setAndGet(60)
            phone(0)
            assertTrue(kept.getBoolean("silent", false))
            val volume = setAndGet(80)
            assertEquals(0, stream)
            assertEquals(80, volume.percent())
            assertFalse(volume.getBoolean("muted"))
            phone(12)
            assertFalse(kept.getBoolean("silent", true))
            assertEquals(12, setAndGet(80).let { stream })
            assertEquals(9, setAndGet(60).let { stream })
        }

        @Test fun aMutedMusicStreamAndBack() {
            setAndGet(60)
            phone(12)
            val loud = voice
            mute(true)
            val muted = get()
            assertFalse(muted.getBoolean("muted"))
            assertEquals(0, muted.musicPercent())
            assertEquals(loud, voice)
            assertTrue(kept.getBoolean("silent", false))
            mute(false)
            // The old step, and with it the old change.
            assertEquals(80, get().musicPercent())
            assertEquals(12, setAndGet(60).let { stream })
        }

        @Test fun aChangeOnThePhoneInACallIsTheMusicAfterIt() {
            setAndGet(60)
            begin()
            val loud = voice
            phone(3) // Rounding.
            assertEquals(3, stream)
            assertEquals(9, m)
            // A drag over many values.
            for (step in 4..12) {
                phone(step)
                assertEquals("$step", CallVolume.lowered(step, CallVolume.DEFAULT_PERCENT), stream)
                assertEquals("$step", step, m)
                val volume = get()
                assertEquals("$step", 60, volume.percent())
                assertTrue("$step", volume.lowering())
                assertEquals("$step", loud, voice)
            }
            end()
            assertEquals(12, stream)
            assertEquals(12, setAndGet(60).let { stream })
        }

        @Test fun theMaximumOnThePhoneInACall() {
            setAndGet(60)
            begin()
            phone(15)
            assertEquals(4, stream)
            end()
            assertEquals(15, stream)
            assertEquals(15, setAndGet(80).let { stream })
        }

        @Test fun silenceOnThePhoneInACallAndBack() {
            setAndGet(60)
            begin()
            phone(0)
            assertEquals(0, stream)
            assertEquals(0, m)
            assertFalse(get().getBoolean("muted"))
            phone(5)
            assertEquals(5, m)
            assertEquals(1, stream)
            end()
            assertEquals(5, stream)
        }

        @Test fun aPhoneThatKeepsSendingTheSameVolumeKeepsIt() {
            setAndGet(60)
            begin()
            starts(12)
            repeat(3) {
                phone(12)
                assertEquals(3, stream)
            }
            phone(12) // No lowerings are left.
            assertEquals(12, stream)
            val volume = get()
            assertEquals(60, volume.percent())
            assertEquals(80, volume.musicPercent())
            assertFalse(volume.lowering())
            assertEquals(12 to 12, prefs.getInt("level", -1) to prefs.getInt("lowered", -1))
            end()
            assertEquals(12, stream)
            assertEquals(60, get().percent())
        }

        @Test fun musicThatStartsOrAnotherVolumeCountsAgain() {
            setAndGet(60)
            begin()
            phone(12)
            repeat(3) { phone(12) }
            starts(12)
            repeat(3) { phone(12) }
            phone(11)
            phone(12)
            repeat(3) { phone(12) }
            assertEquals(3, stream)
            phone(12)
            assertEquals(12, stream)
        }

        @Test fun keysChangeEchoMuseInAndOutOfACall() {
            setAndGet(60)
            assertEquals(67, key(up = true))
            assertEquals(67, get().percent())
            assertEquals(10, stream)
            assertEquals(60, key(up = false))
            assertEquals(9, stream)
            begin()
            assertEquals(67, key(up = true))
            assertEquals(3, stream)
            assertTrue(get().lowering())
            end()
            assertEquals(10, stream)
            assertEquals(67, get().percent())
        }

        @Test fun keysAtEitherEndChangeNothing() {
            setAndGet(100)
            var before = everything()
            assertEquals(100, key(up = true))
            assertEquals(before, everything())
            setAndGet(0)
            before = everything()
            assertEquals(0, key(up = false))
            assertEquals(before, everything())
            // Up from silence, the music comes back.
            assertEquals(7, key(up = true))
            assertEquals(1, stream)
        }

        @Test fun theSetDifferenceChangesTheMusicAtOnce() {
            setAndGet(60)
            val loud = voice
            boost(12)
            // 12 dB below step 9 is 1.8 steps.
            assertEquals(7, stream)
            assertEquals(60, get().percent())
            assertEquals(loud, voice)
            val before = everything()
            boost(12)
            assertEquals(before, everything())
            begin()
            boost(20)
            assertEquals(6, m)
            assertEquals(2, stream)
            boost(0)
            assertEquals(9, m)
            assertEquals(2, stream)
            end()
            assertEquals(9, stream)
            assertEquals(60, get().percent())
            assertEquals(loud, voice)
            // The phone's change stays.
            phone(12)
            boost(12)
            assertEquals(10, stream)
        }

        @Test fun aRestartInACallRestoresTheMusic() {
            setAndGet(60)
            begin()
            otherVoice()
            restart() // Matches the voice.
            assertEquals(9, stream)
            assertFalse(get().lowering())
            assertEquals(60, get().percent())
            assertTrue(prefs.all.isEmpty())
            begin()
            audio.setStreamVolume(music, 3, 0) // Rounding.
            restart()
            assertEquals(9, stream)
            begin()
            audio.setStreamVolume(music, 6, 0) // The phone, while the app was away.
            restart()
            assertEquals(6, stream)
            assertEquals(60, get().percent())
        }

        @Test fun aChangeWhileTheAppWasAwayIsThePhones() {
            setAndGet(60)
            audio.setStreamVolume(music, 12, 0)
            restart()
            assertEquals(12, stream)
            assertEquals(12, m)
            assertEquals(60, get().percent())
            assertEquals(12, setAndGet(60).let { stream })
            // A restart without a change changes nothing.
            val before = everything()
            restart()
            assertEquals(before, everything())
        }

        @Test fun anUpgradeSoundsAsBefore() {
            assertEquals(30, upgrade(9, notice = 30))
            assertEquals(60, get().percent())
            assertEquals(9, stream)
            assertVoice(voiceAt(curve.db(9)))
            // Muse was 12 dB louder than the music: 1.8 steps.
            assertEquals(42, upgrade(9, boost = 12, notice = 30))
            assertEquals(72, get().percent())
            assertEquals(9, stream)
            assertVoice(voiceAt(curve.db(9) + 12))
            // Once only.
            assertEquals(30, CallVolume.recover(ctx, 30))
            assertEquals(72, get().percent())
            assertNull(upgrade(9, boost = 12))
            assertEquals(0, upgrade(9, boost = 12, notice = 0))
        }

        @Test fun anUpgradeDuringACall() {
            upgrade(2, ducked = Ducked(9, 2))
            assertEquals(9, stream)
            assertEquals(60, get().percent())
            assertFalse(get().lowering())
            upgrade(2, boost = 12, ducked = Ducked(9, 2))
            assertEquals(9, stream)
            assertEquals(72, get().percent())
        }

        @Test fun anUpgradeWithSilentMusic() {
            upgrade(0)
            val volume = get()
            assertEquals(0, volume.percent())
            assertTrue(volume.getBoolean("muted"))
            assertEquals(0f, CallVolume.voiceGain)
            assertEquals(7, key(up = true))
            assertEquals(1, stream)
        }

        @Test fun zeroSilencesEchoMuseAndTheMusic() {
            setAndGet(60)
            val loud = voice
            val silent = setAndGet(0)
            assertTrue(silent.getBoolean("muted"))
            assertEquals(1, closed)
            assertEquals(0, stream)
            assertEquals(0f, CallVolume.voiceGain)
            setAndGet(60)
            assertEquals(9, stream)
            assertEquals(loud, voice)
            begin()
            val inCall = setAndGet(0)
            assertTrue(inCall.getBoolean("muted"))
            assertFalse(inCall.lowering())
            assertFalse(setAndGet(40).getBoolean("muted"))
        }

        @Test fun aChangeOfTheVoiceAloneDoesNotMatchAgain() {
            setAndGet(60)
            val other = otherVoice()
            CallVolume.volumeChanged(ctx)
            assertEquals(other, audio.getStreamVolume(voiceCall))
        }

        @Test fun aNotificationHasItsVolumeOnTheScaleOfEchoMuse() {
            setAndGet(60)
            val loud = voice
            CallVolume.beginReading(ctx, 60)
            assertEquals(loud, voice)
            CallVolume.endReading(ctx)
            CallVolume.beginReading(ctx, 30)
            val reading = voice
            assertEquals(voiceAt(curve.dbAt(30f)), reading)
            phone(3)
            setAndGet(100)
            assertEquals(reading, voice)
            CallVolume.endReading(ctx)
            assertEquals(voiceAt(0f), voice)
            // A silent Echo Muse reads nothing aloud.
            setAndGet(0)
            CallVolume.beginReading(ctx, 30)
            assertEquals(0f, CallVolume.voiceGain)
        }

        @Test fun anIphoneCallKeepsItsVolumeAndItsEndMatches() {
            setAndGet(60)
            val loud = voice
            CallVolume.phoneBegins()
            val other = otherVoice() // The card of the call.
            CallVolume.volumeChanged(ctx)
            set(20)
            assertEquals(20, get().percent())
            audio.setStreamVolume(music, 5, 0)
            CallVolume.volumeChanged(ctx)
            CallVolume.beginReading(ctx, 30)
            assertEquals(other, audio.getStreamVolume(voiceCall))
            CallVolume.endReading(ctx)
            assertTrue(CallVolume.phoneEnds(ctx))
            after("end")
            assertNotEquals(loud, voice)
            set(60)
            CallVolume.phoneBegins()
            otherVoice()
            assertTrue(CallVolume.phoneEnds(ctx))
            assertEquals(loud, voice)
            // Without a call, or again after its end, nothing happens.
            assertFalse(CallVolume.phoneEnds(ctx))
        }

        @Test fun anIphoneCallStartsAtEchoMuseAndChangesOnlyItself() {
            setAndGet(60)
            val loud = voice
            otherVoice()
            CallVolume.phoneBegins()
            CallVolume.matchVoice(ctx)
            assertEquals(loud, voice)
            val before = prefsOfTheVolume()
            val stream = audio.getStreamVolume(music)
            val other = otherVoice() // A key, the card or the iPhone.
            CallVolume.volumeChanged(ctx)
            assertEquals(before, prefsOfTheVolume())
            assertEquals(stream, audio.getStreamVolume(music))
            CallVolume.changeBoost(ctx, 12)
            CallVolume.follow(ctx) // The sample sound of the settings.
            assertEquals(other, audio.getStreamVolume(voiceCall))
            assertEquals(60, get().percent())
            assertTrue(audio.getStreamVolume(music) < stream)
            CallVolume.phoneEnds(ctx)
            assertEquals(loud, voice)
        }

        private fun prefsOfTheVolume() = ctx.getSharedPreferences("volume", Context.MODE_PRIVATE).all.toString()

        @Test fun matchesLateAfterAnIphoneCallUnlessTheNextOneBegan() {
            setAndGet(60)
            val loud = voice
            CallVolume.phoneBegins()
            CallVolume.phoneEnds(ctx)
            otherVoice() // Android restores its own volume.
            CallVolume.follow(ctx)
            assertEquals(loud, voice)
            CallVolume.phoneBegins()
            val other = otherVoice()
            CallVolume.follow(ctx)
            assertEquals(other, audio.getStreamVolume(voiceCall))
        }

        @Test fun getVolumeChangesNothing() {
            setAndGet(60)
            begin()
            val before = everything()
            val first = get().toString()
            assertEquals(first, get().toString())
            assertEquals(before, everything())
            end()
            val outside = everything()
            get()
            assertEquals(outside, everything())
            assertEquals(0, closed)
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
