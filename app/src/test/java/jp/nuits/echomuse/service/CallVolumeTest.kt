package jp.nuits.echomuse.service

import android.app.Application
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import jp.nuits.echomuse.service.CallVolume.Curve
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
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.time.Duration
import kotlin.math.roundToInt

/** The bytes from 7 before LIBRARY_VOLUME_AT in scripts/phone-calls-device.sh, with that one changed. */
private val AROUND = byteArrayOf(0x01, 0x02, 0x05, 0x0a, 0x0b, 0x0c, 0x09, 0x00, 0x01, 0x02, 0x05)

/** A Bluetooth library with [volume] at LIBRARY_VOLUME_AT, only that and the bytes around it. */
private fun library(file: File, volume: Int, size: Long = 4_144_776L, around: ByteArray = AROUND): File {
    RandomAccessFile(file, "rw").use {
        it.setLength(size)
        it.seek(638_968L)
        it.write(around.copyOf().also { bytes -> bytes[7] = volume.toByte() })
    }
    return file
}

class CallVolumeTest {
    /** Steps of the music that are far apart when quiet, as on a real device. */
    private val music = Curve(1, listOf(-60f, -52f, -45f, -39f, -34f, -29.5f, -25.5f, -22f, -18.5f, -15.5f, -12.5f, -9.5f, -6.5f, -3.5f, 0f))

    private fun at(v: Float, p: Float = 100f) = Saved(v, p, written = 9)

    private fun phoneStep(step: Int) = 100f * step / 15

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

    @Test fun theMusicIsTheSetDifferenceBelowEchoMuseAtThePhonesMaximum() {
        assertEquals(9, CallVolume.step(at(60f), 0f, music))
        // 12 dB below -18.5 is -30.5, nearest to -29.5.
        assertEquals(6, CallVolume.step(at(60f), 12f, music))
        assertEquals(0, CallVolume.step(at(0f), 0f, music))
        assertEquals(0, CallVolume.step(at(60f).copy(silent = true), 0f, music))
        // Never below the first step.
        assertEquals(1, CallVolume.step(at(7f), 20f, music))
        assertEquals(1, CallVolume.step(at(60f, p = 1f), 20f, music))
    }

    @Test fun theDifferenceAndThePhoneAddUpInDbAtEveryStep() {
        for (boost in listOf(0f, 12f, 20f)) for (v in listOf(7f, 33f, 60f, 100f)) for (step in 1..15) {
            val saved = at(v, phoneStep(step))
            val db = music.dbAt(v) + music.db(step) - music.db(15) - boost
            assertEquals("$boost $v $step", music.nearest(db), CallVolume.step(saved, boost, music))
            assertEquals("$boost $v $step", CallVolume.step(saved, boost, music), CallVolume.output(saved, boost, 25, music))
        }
        // At 100% on the phone, the music is the difference below Echo Muse.
        for (boost in listOf(0f, 12f, 20f)) assertEquals(music.nearest(music.dbAt(60f) - boost), CallVolume.step(at(60f), boost, music))
    }

    @Test fun aLevelIsItsSoundPressureInDb() {
        assertEquals(6.02f, CallVolume.levelDb(50), 0.005f)
        assertEquals(12.04f, CallVolume.levelDb(25), 0.005f)
        assertEquals(20f, CallVolume.levelDb(10), 0.0001f)
        assertEquals(0f, CallVolume.levelDb(100), 0f)
        assertEquals((-20 * kotlin.math.log10(0.35)).toFloat(), CallVolume.levelDb(35), 0f)
        // Quieter with each choice to the left.
        assertEquals(CallVolume.MUSIC_LEVELS.sorted(), CallVolume.MUSIC_LEVELS)
        assertEquals(CallVolume.MUSIC_LEVELS.map(CallVolume::levelDb).sortedDescending(), CallVolume.MUSIC_LEVELS.map(CallVolume::levelDb))
        assertEquals(100, CallVolume.DEFAULT_MUSIC_LEVEL)
    }

    @Test fun theDifferenceOfTheVersionsBeforeBecomesTheNearestLevel() {
        val nearest = listOf(100, 90, 80, 70, 60, 60, 50, 45, 40, 35, 30, 30, 25, 25, 20, 20, 15, 15, 15, 10, 10)
        assertEquals(nearest, (0..20).map { CallVolume.levelFor(it.toFloat()) })
        for (db in 0..20) {
            val level = CallVolume.levelFor(db.toFloat())
            val off = kotlin.math.abs(CallVolume.levelDb(level) - db)
            assertTrue("$db", CallVolume.MUSIC_LEVELS.all { kotlin.math.abs(CallVolume.levelDb(it) - db) >= off })
        }
    }

    @Test fun aLevelIsTheSameDbBelowAtEveryVolume() {
        for (level in CallVolume.MUSIC_LEVELS) for (v in listOf(7f, 33f, 60f, 100f)) for (p in listOf(20f, 60f, 100f)) {
            val below = CallVolume.musicDb(v, p, 0f, music) - CallVolume.musicDb(v, p, CallVolume.levelDb(level), music)
            assertEquals("$level $v $p", CallVolume.levelDb(level), below, 0.0001f)
        }
    }
    @Test fun theOutputDependsOnlyOnTheState() {
        val saved = at(60f, phoneStep(12))
        val m = CallVolume.step(saved, 12f, music)
        assertEquals(m, CallVolume.output(saved, 12f, 25, music))
        assertEquals(CallVolume.lowered(m, 25), CallVolume.output(saved.copy(inCall = true), 12f, 25, music))
        assertEquals(CallVolume.lowered(m, 60), CallVolume.output(saved.copy(inCall = true), 12f, 60, music))
        // The written step does not count.
        assertEquals(m, CallVolume.output(saved.copy(written = 3), 12f, 25, music))
    }

    @Test fun aStepNextToTheWrittenOneFarFromThePhonesIsAKey() {
        val saved = at(60f)
        assertFalse(CallVolume.fromPhone(saved, 10, max = 15))
        assertFalse(CallVolume.fromPhone(saved, 8, max = 15))
        assertTrue(CallVolume.fromPhone(saved, 11, max = 15))
        assertTrue(CallVolume.fromPhone(saved, 7, max = 15))
        // Near the phone's own step, it is the phone.
        assertTrue(CallVolume.fromPhone(saved.copy(written = 13), 14, max = 15))
        assertTrue(CallVolume.fromPhone(saved.copy(written = 13, p = phoneStep(13)), 12, max = 15))
        // 0 is silence, and after it the step that it left is no phone.
        assertFalse(CallVolume.fromPhone(saved, 0, max = 15))
        assertFalse(CallVolume.fromPhone(saved.copy(silent = true, before = 9, written = 0), 9, max = 15))
        assertTrue(CallVolume.fromPhone(saved.copy(silent = true, before = 9, written = 0), 1, max = 15))
    }

    @Test fun aKeyMovesTheMusicByOneStep() {
        for (boost in listOf(0f, 12f)) for (inCall in listOf(false, true)) {
            var saved = at(60f, phoneStep(12)).copy(inCall = inCall)
            val m = CallVolume.step(saved, boost, music)
            saved = saved.copy(written = CallVolume.output(saved, boost, 50, music))
            val down = CallVolume.foreign(saved, saved.written - 1, zeroSent = false, boost, music)
            assertEquals("$boost $inCall", m - 1, CallVolume.step(down, boost, music))
            assertEquals(music.db(m - 1), CallVolume.musicDb(60f, down.p, boost, music), 0.001f)
            val up = CallVolume.foreign(saved, saved.written + 1, zeroSent = false, boost, music)
            assertEquals("$boost $inCall", m + 1, CallVolume.step(up, boost, music))
        }
        // The phone is at its maximum.
        val top = at(60f)
        assertEquals(100f, CallVolume.foreign(top, 10, zeroSent = false, 0f, music).p, 0f)
        // A silent Echo Muse keeps the phone's volume.
        val silent = Saved(0f, 50f, written = 0)
        assertEquals(silent, CallVolume.foreign(silent, 1, zeroSent = false, 0f, music))
    }

    @Test fun zeroIsAMuteUnlessThePhoneSentIt() {
        val saved = at(60f)
        assertEquals(saved.copy(silent = true, before = 9), CallVolume.foreign(saved, 0, zeroSent = false, 0f, music))
        assertEquals(saved.copy(silent = true, before = -1), CallVolume.foreign(saved, 0, zeroSent = true, 0f, music))
        // A key down from the first step.
        val low = saved.copy(written = 1)
        assertEquals(low.copy(silent = true, before = 1), CallVolume.foreign(low, 0, zeroSent = true, 0f, music))
        // Unmuted at the step it left, the phone's volume stays. Another step is the phone's.
        val muted = saved.copy(silent = true, before = 9, written = 0)
        assertEquals(muted.copy(silent = false), CallVolume.foreign(muted, 9, zeroSent = false, 0f, music))
        assertEquals(muted.copy(silent = false, p = phoneStep(4)), CallVolume.foreign(muted, 4, zeroSent = false, 0f, music))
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

    @Test fun theLastVersionSoundsAsBefore() {
        for (boost in listOf(0f, 12f, 20f)) for (v in listOf(33f, 60f, 100f)) for (m in 1..15) {
            val saved = CallVolume.migrated(v, 0f, silent = false, m, boost, music)
            assertEquals(Saved(v, saved.p, silent = false, before = -1, written = m), saved)
            val now = CallVolume.step(saved, boost, music)
            // The music is never louder than Echo Muse less the difference.
            if (saved.p < 100f) assertEquals("$boost $v $m", m, now) else assertTrue("$boost $v $m", now <= m)
        }
        // A silent music keeps what the phone changed.
        val silent = CallVolume.migrated(60f, -12.5f, silent = true, 0, 12f, music)
        assertEquals(Saved(60f, music.percentOf(-12.5f), silent = true, before = -1, written = 0), silent)
        assertEquals(100f, CallVolume.migrated(60f, 3f, silent = true, 0, 12f, music).p, 0f)
    }

    @Test fun anUpgradeSoundsAsBefore() {
        for (step in 1..15) {
            assertEquals(Saved(100f * step / 15, 100f, written = step), CallVolume.upgraded(step, 0f, music))
            for (boost in listOf(12f, 20f)) {
                val saved = CallVolume.upgraded(step, boost, music)
                // Muse is as loud as it was, the music and the boost, unless that is above the maximum.
                if (saved.v < 100f) {
                    assertEquals("$step $boost", music.db(step) + boost, music.dbAt(saved.v), 0.001f)
                    assertEquals("$step $boost", 100f, saved.p, 0.01f)
                    assertEquals("$step $boost", step, CallVolume.step(saved, boost, music))
                } else assertTrue(music.db(step) + boost >= 0f)
            }
        }
        assertEquals(Saved(0f, written = 0), CallVolume.upgraded(0, 12f, music))
    }

    @Test fun anOwnNotificationVolumeSoundsAsBeforeAfterAnUpgrade() {
        for (percent in 7..100) assertEquals("$percent", percent, CallVolume.upgradedNotice(percent, 0f, music))
        assertEquals(0, CallVolume.upgradedNotice(0, 12f, music))
        assertEquals(-1, CallVolume.upgradedNotice(-1, 12f, music))
        for (percent in 1..100) {
            val now = CallVolume.upgradedNotice(percent, 12f, music)
            if (now < 100) assertEquals("$percent", music.dbAt(percent.toFloat()) + 12, music.dbAt(now.toFloat()), 1f)
        }
        assertEquals(100, CallVolume.upgradedNotice(90, 12f, music))
    }

    @Test fun anOwnNotificationVolumeBecomesAShareOfEchoMuse() {
        assertEquals(50, CallVolume.noticeRatio(30, 60f, null))
        assertEquals(100, CallVolume.noticeRatio(60, 60f, 20f))
        // Rounded to 10, half up.
        assertEquals(50, CallVolume.noticeRatio(32, 60f, null))
        assertEquals(60, CallVolume.noticeRatio(33, 60f, null))
        assertEquals(50, CallVolume.noticeRatio(45, 90f, null))
        assertEquals(60, CallVolume.noticeRatio(42, 72f, null))
        // Within 10 to 200.
        assertEquals(10, CallVolume.noticeRatio(1, 60f, null))
        assertEquals(10, CallVolume.noticeRatio(1, 100f, null))
        assertEquals(200, CallVolume.noticeRatio(100, 30f, null))
        assertEquals(200, CallVolume.noticeRatio(100, 50f, null))
        assertEquals(190, CallVolume.noticeRatio(95, 50f, null))
        // 0 stays, and none is as loud as Echo Muse.
        assertEquals(0, CallVolume.noticeRatio(0, 60f, null))
        assertEquals(0, CallVolume.noticeRatio(0, 0f, null))
        assertEquals(100, CallVolume.noticeRatio(-1, 60f, null))
        assertEquals(100, CallVolume.noticeRatio(null, 60f, null))
        // A silent Echo Muse counts as its last volume, or else as 100.
        assertEquals(80, CallVolume.noticeRatio(30, 0f, 40f))
        assertEquals(30, CallVolume.noticeRatio(30, 0f, null))
        assertEquals(30, CallVolume.noticeRatio(30, 0f, 0f))
        // The last volume counts only while silent.
        assertEquals(50, CallVolume.noticeRatio(30, 60f, 40f))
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

    @Test fun tellsWhetherThePhoneLowersTheMusicByTheLibrary() {
        val dir = Files.createTempDirectory("library").toFile()
        try {
            fun changed(file: File) = CallVolume.libraryChanged(file)
            assertTrue(changed(library(File(dir, "changed"), 0x00)))
            assertFalse(changed(library(File(dir, "original"), 0x0d)))
            for (other in listOf(0x01, 0x0c, 0x0e, 0xff)) assertFalse("$other", changed(library(File(dir, "other $other"), other)))
            for (size in listOf(4_144_775L, 4_144_777L, 8_000_000L)) assertFalse("$size", changed(library(File(dir, "size $size"), 0x00, size)))
            for (at in AROUND.indices - 7) {
                val around = AROUND.copyOf().also { it[at] = (it[at] + 1).toByte() }
                assertFalse("$at", changed(library(File(dir, "around $at"), 0x00, around = around)))
            }
            // Shorter than the bytes, missing, or no file.
            assertFalse(changed(library(File(dir, "short"), 0x00).also { RandomAccessFile(it, "rw").use { f -> f.setLength(638_970L) } }))
            assertFalse(changed(File(dir, "missing")))
            assertFalse(changed(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * The volume against the real CallVolume and the AudioManager of Robolectric. Music has 15 steps, and both
     * streams have 100 dB over their range, so that dB add up like steps.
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
            upgrade(9)
        }

        @After fun tearDown() {
            CallVolume.phoneLowers = false
            CallVolume.phoneEnds(ctx)
            CallVolume.endReading(ctx)
            CallVolume.end(ctx)
            dir.deleteRecursively()
        }

        private fun clear(step: Int, boost: Float) {
            CallVolume.changePercent(ctx, CallVolume.DEFAULT_PERCENT)
            CallVolume.end(ctx)
            prefs.edit().clear().commit()
            kept.edit().clear().commit()
            call.edit().clear().commit()
            shadowOf(audio).setIsStreamMute(music, false)
            audio.setStreamVolume(music, step, 0)
            CallVolume.voiceBoost = boost
        }

        /** An own notification volume as the versions before kept it, or none. */
        private fun keepNotice(notice: Int?) {
            if (notice != null) call.edit().putInt("notice_volume", notice).commit()
        }

        /**
         * The first start after an upgrade from a version before the volume of Echo Muse, with the music at [step].
         * Returns the share that the notification volume became.
         */
        private fun upgrade(step: Int, boost: Float = 0f, notice: Int? = null, level: Int? = null, lowered: Int? = null): Int? {
            clear(step, boost)
            if (level != null) prefs.edit().putInt("level", level).putInt("lowered", lowered ?: level).commit()
            keepNotice(notice)
            return CallVolume.recover(ctx, call).also { after("upgrade") }
        }

        /**
         * The first start after the version that kept what the phone changed as t, with the music at [step]. [lastV] is
         * the last volume above 0 that it kept. Returns the share that the notification volume became.
         */
        private fun fromLastVersion(
            v: Float, t: Float, m: Int, silent: Boolean = false, boost: Float = 0f, level: Int? = null, lowered: Int? = null, step: Int = lowered ?: m,
            lastV: Float? = v, notice: Int? = null,
        ): Int? {
            clear(step, boost)
            kept.edit().putFloat("v", v).putFloat("t", t).putBoolean("silent", silent).putInt("m", m).commit()
            if (lastV != null) kept.edit().putFloat("last_v", lastV).commit()
            if (level != null) prefs.edit().putInt("level", level).putInt("lowered", lowered ?: level).commit()
            keepNotice(notice)
            return CallVolume.recover(ctx, call).also {
                assertFalse(kept.contains("last_v"))
                after("from the last version")
            }
        }

        /** A new start of the app, which knows only what was saved. */
        private fun restart(): Int? = CallVolume.recover(ctx, call).also { after("restart") }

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

        private fun level(percent: Int) {
            CallVolume.changeMusicLevel(ctx, call, percent)
            after("level $percent")
        }

        private fun percentage(percent: Int) {
            CallVolume.changePercent(ctx, percent)
            after("percentage $percent")
        }

        /**
         * The phone asks for [step]. As in LineageOS 18.1, the Bluetooth stack does nothing when the music has that
         * step already, index 0 also mutes, and Android announces the index.
         */
        private fun phone(step: Int) {
            if (stream == step) return
            move(step)
            after("phone $step")
        }

        /** A volume key that Android handles outside the app's screen. Down from the first step mutes. */
        private fun androidKey(up: Boolean) {
            val next = (stream + if (up) 1 else -1).coerceIn(0, 15)
            if (next == stream) return
            move(next)
            after("android key $up")
        }

        private fun move(step: Int) {
            shadowOf(audio).setIsStreamMute(music, step == 0)
            audio.setStreamVolume(music, step, 0)
            CallVolume.volumeChanged(ctx, zeroSent = step == 0)
        }

        /** A mute keeps the index. Android announces only the mute. */
        private fun mute(on: Boolean) {
            shadowOf(audio).setIsStreamMute(music, on)
            CallVolume.volumeChanged(ctx)
            after("mute $on")
        }

        private fun pass(ms: Long) {
            idle(ms)
            after("$ms ms")
        }

        /** Time passes, and Android announces nothing. */
        private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

        /** Android announces the music at the step that it has, as a change of another stream does. */
        private fun announced() {
            CallVolume.volumeChanged(ctx)
            after("announced")
        }

        /** The step of the music, 0 while muted. */
        private val stream get() = if (audio.isStreamMute(music)) 0 else audio.getStreamVolume(music)
        private val prefs get() = ctx.getSharedPreferences("call_volume", Context.MODE_PRIVATE)
        private val kept get() = ctx.getSharedPreferences("volume", Context.MODE_PRIVATE)
        private val call get() = ctx.getSharedPreferences("call", Context.MODE_PRIVATE)
        private val p get() = kept.getFloat("p", -1f)
        private fun JSONObject.percent() = getInt("percent")
        private fun JSONObject.musicPercent() = getInt("music_percent")
        private fun JSONObject.lowering() = getBoolean("call_lowering_music")

        private fun saved() = Saved(
            kept.getFloat("v", -1f), kept.getFloat("p", -1f), kept.getBoolean("silent", false), kept.getInt("before", -2),
            kept.getInt("written", -2), kept.getBoolean("in_call", false),
        )

        /** The step that the state gives. */
        private fun computed() =
            CallVolume.output(saved(), CallVolume.voiceBoost, CallVolume.musicPercent, curve)

        private fun phoneStep(step: Int) = 100f * step / 15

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
         * After every change: the broadcast of an own write changes nothing, so there is no loop. The step written is
         * the one read back. Matching the voice again changes nothing either.
         */
        private fun after(what: String) {
            val before = everything()
            CallVolume.volumeChanged(ctx)
            assertEquals(what, before, everything())
            assertEquals(what, stream, kept.getInt("written", -1))
            val now = voice
            CallVolume.matchVoice(ctx)
            assertEquals(what, now, voice)
        }

        /** The phone sends [step] until the music stays there. */
        private fun hold(step: Int) {
            phone(step)
            val ours = stream
            assertNotEquals(step, ours)
            repeat(CallVolume.MAX_REPEATS) {
                phone(step)
                assertEquals(ours, stream)
            }
            phone(step)
            assertEquals(step, stream)
        }

        @Test fun getTellsTheVolumeThatWasSetForEveryPercent() {
            for (boost in listOf(0f, 12f, 20f)) for (inCall in listOf(false, true)) {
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
                    val m = CallVolume.step(saved(), boost, curve)
                    val lowered = CallVolume.lowered(m, CallVolume.DEFAULT_PERCENT)
                    assertEquals(at, if (inCall) lowered else m, stream)
                    assertEquals(at, inCall && lowered != m, volume.lowering())
                    assertEquals(at, (stream * 100f / 15).roundToInt(), volume.musicPercent())
                    assertTrue(at, m >= last)
                    last = m
                }
                assertEquals(100f, p, 0f)
                assertEquals(curve.nearest(-boost), last)
                if (inCall) end()
                assertEquals(100, get().percent())
            }
        }

        @Test fun theMusicDoesNotDependOnTheOrderOfChanges() {
            val changes = listOf<Pair<String, () -> Unit>>(
                "volume" to { setAndGet(80) }, "phone" to { phone(14) }, "level" to { level(25) }, "call" to { begin() },
                "percentage" to { percentage(50) },
            )
            fun orders(left: List<Int>): List<List<Int>> =
                if (left.isEmpty()) listOf(emptyList()) else left.flatMap { first -> orders(left - first).map { listOf(first) + it } }
            for (order in orders(changes.indices.toList())) {
                val at = order.joinToString { changes[it].first }
                upgrade(9)
                for (index in order) changes[index].second()
                assertEquals(at, Saved(80f, phoneStep(14), written = 5, inCall = true), saved().copy(p = phoneStep(14)))
                assertEquals(at, phoneStep(14), p, 0.001f)
                // 12 + 14 - 15 steps, and 1.8 steps less, lowered to one half.
                assertEquals(at, 5, stream)
                end()
                assertEquals(at, 9, stream)
            }
        }

        @Test fun theDifferenceAppliesAtEveryStepOfThePhone() {
            for (boost in listOf(0f, 12f, 20f)) for (v in listOf(60, 100)) {
                upgrade(9, boost)
                setAndGet(v)
                for (step in 1..15) {
                    phone(step)
                    val at = "$boost dB, $v%, phone $step"
                    assertEquals(at, phoneStep(step), p, 0.001f)
                    assertEquals(at, curve.nearest(curve.dbAt(v.toFloat()) + curve.db(step) - curve.db(15) - boost), stream)
                }
                // At the phone's 100%, the music is the difference below Echo Muse.
                assertEquals(curve.nearest(curve.dbAt(v.toFloat()) - boost), stream)
                for (other in listOf(100, 25, 10)) {
                    level(other)
                    assertEquals(curve.nearest(curve.dbAt(v.toFloat()) - CallVolume.levelDb(other)), stream)
                }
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
            androidKey(up = false)
            same("key")
            phone(0)
            same("phone silent")
            mute(true)
            same("muted")
            mute(false)
            same("unmuted")
            phone(12)
            begin()
            same("call")
            phone(5)
            androidKey(up = true)
            same("phone in the call")
            hold(12)
            same("held")
            percentage(60)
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

        @Test fun thePercentageOfACallAppliesAtOnce() {
            setAndGet(60)
            percentage(50)
            assertEquals(9, stream)
            begin()
            assertEquals(5, stream)
            percentage(100)
            assertEquals(9, stream)
            assertFalse(get().lowering())
            percentage(0)
            assertEquals(0, stream)
            assertTrue(get().lowering())
            end()
            assertEquals(9, stream)
        }

        @Test fun aChangeNotSeenYetCountsAtTheStartAndTheEnd() {
            setAndGet(60)
            audio.setStreamVolume(music, 12, 0)
            begin()
            assertEquals(phoneStep(12), p, 0.001f)
            assertEquals(2, stream) // 6, lowered.
            audio.setStreamVolume(music, 14, 0)
            end()
            assertEquals(8, stream)
            assertEquals(60, get().percent())
        }

        @Test fun aChangeOnThePhoneOutsideACallStaysAndFollowsEchoMuse() {
            setAndGet(60)
            phone(12)
            // 9 + 12 - 15 steps.
            assertEquals(6, stream)
            assertEquals(phoneStep(12), p, 0.001f)
            assertEquals(60, get().percent())
            assertEquals(12, setAndGet(100).let { stream })
            assertEquals(6, setAndGet(60).let { stream })
            assertEquals(0, setAndGet(0).let { stream })
            assertEquals(6, setAndGet(60).let { stream })
            assertEquals(53, key(up = false))
            assertEquals(5, stream)
        }

        @Test fun aChangeOnThePhoneInACall() {
            setAndGet(100)
            begin()
            phone(12)
            assertEquals(3, stream)
            assertTrue(get().lowering())
            phone(6)
            assertEquals(2, stream) // 1.5
            assertEquals(phoneStep(6), p, 0.001f)
            end()
            assertEquals(6, stream)
            assertEquals(100, get().percent())
        }

        @Test fun aFastSliderEndsEveryStepAtTheComputedMusic() {
            for (inCall in listOf(false, true)) for (v in listOf(60, 100)) for (boost in listOf(0f, 12f)) {
                upgrade(9, boost)
                setAndGet(v)
                if (inCall) begin()
                // From the phone's own step, as a slider moves.
                for (step in (14 downTo 1) + (2..15)) {
                    val at = "call $inCall, $v%, $boost dB, phone $step"
                    val before = p
                    val seen = stream != step
                    phone(step)
                    // The phone's step is the music's already: the Bluetooth stack sends nothing.
                    assertEquals(at, if (seen) phoneStep(step) else before, p, 0.001f)
                    assertEquals(at, computed(), stream)
                }
            }
        }

        @Test fun theSameStepAgainKeepsItAfterTheLimit() {
            for (inCall in listOf(false, true)) {
                upgrade(9)
                setAndGet(60)
                if (inCall) begin()
                hold(12)
                val volume = get()
                assertEquals(60, volume.percent())
                assertEquals(80, volume.musicPercent())
                assertFalse(volume.lowering())
                // Another step is written over again.
                phone(11)
                assertEquals(computed(), stream)
                hold(12)
                // The end of the call writes it over again. Without one, it stays until the next change.
                if (inCall) end()
                assertEquals(if (inCall) computed() else 12, stream)
                pass(CallVolume.REPEAT_MS)
                assertEquals(if (inCall) computed() else 12, stream)
                // Seen again later, the same step counts anew.
                idle(1)
                announced()
                assertEquals(computed(), stream)
                hold(12)
                assertEquals(60, get().percent())
            }
        }

        @Test fun theSameStepAfterFiveSecondsCountsAnew() {
            setAndGet(60)
            repeat(2 * CallVolume.MAX_REPEATS) {
                phone(12)
                assertEquals(6, stream)
                pass(CallVolume.REPEAT_MS + 1)
            }
            // Within the time, it counts.
            repeat(CallVolume.MAX_REPEATS + 1) {
                phone(12)
                pass(CallVolume.REPEAT_MS)
            }
            phone(12)
            assertEquals(12, stream)
        }

        @Test fun differentStepsNeverCount() {
            setAndGet(60)
            repeat(5 * CallVolume.MAX_REPEATS) {
                phone(12)
                assertEquals(6, stream)
                phone(13)
                assertEquals(7, stream)
            }
        }

        @Test fun theLimitCountsAnewAfterAnyOtherChange() {
            val changes = listOf<Pair<String, () -> Unit>>(
                "volume" to { setAndGet(50) }, "level" to { level(25) }, "percentage" to { percentage(50) },
                "key" to { key(up = true) }, "call begins" to { begin() }, "call ends" to { end() },
            )
            for ((what, change) in changes) {
                upgrade(9)
                setAndGet(60)
                if (what == "call ends") begin()
                hold(12)
                change()
                assertEquals(what, computed(), stream)
                hold(12)
            }
        }

        @Test fun aKeyOutsideTheScreenMovesTheMusicByOneStep() {
            setAndGet(60)
            // The phone is at its maximum, so the music cannot get louder.
            androidKey(up = true)
            assertEquals(9, stream)
            assertEquals(100f, p, 0f)
            for (step in 8 downTo 1) {
                androidKey(up = false)
                assertEquals(step, stream)
                assertEquals(phoneStep(step + 6), p, 0.01f)
            }
            // Down from the first step mutes, and up comes back there.
            androidKey(up = false)
            assertEquals(0, stream)
            assertTrue(kept.getBoolean("silent", false))
            androidKey(up = true)
            assertEquals(1, stream)
            assertFalse(kept.getBoolean("silent", true))
            androidKey(up = true)
            assertEquals(2, stream)
            assertEquals(60, get().percent())
        }

        @Test fun aKeyOutsideTheScreenInACallMovesTheMusicOutsideIt() {
            setAndGet(60)
            phone(13)
            assertEquals(7, stream)
            begin()
            assertEquals(2, stream)
            androidKey(up = true)
            assertEquals(phoneStep(14), p, 0.01f)
            assertEquals(2, stream)
            androidKey(up = true)
            androidKey(up = true)
            assertEquals(100f, p, 0f)
            androidKey(up = false)
            assertEquals(phoneStep(14), p, 0.01f)
            end()
            assertEquals(8, stream)
        }

        @Test fun aKeyOutsideTheScreenNextToThePhonesStepIsThePhone() {
            setAndGet(100)
            assertEquals(15, stream)
            androidKey(up = true)
            assertEquals(15, stream)
            androidKey(up = false)
            assertEquals(14, stream)
            assertEquals(phoneStep(14), p, 0.001f)
        }

        @Test fun aKeyOutsideTheScreenWithASilentEchoMuse() {
            setAndGet(60)
            phone(12)
            setAndGet(0)
            androidKey(up = true)
            assertEquals(0, stream)
            assertEquals(phoneStep(12), p, 0.001f)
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
            // Nothing writes 0 over the mute, which would lose the step that it keeps.
            setAndGet(80)
            begin()
            end()
            assertEquals(6, audio.getStreamVolume(music))
            mute(false)
            // The phone's volume stays: 12 + 12 - 15 steps.
            assertEquals(9, stream)
            assertEquals(phoneStep(12), p, 0.001f)
            assertEquals(6, setAndGet(60).let { stream })
        }

        @Test fun thePhoneToZeroAndBack() {
            setAndGet(60)
            phone(0)
            assertEquals(0, stream)
            assertTrue(kept.getBoolean("silent", false))
            assertEquals(-1, kept.getInt("before", 0))
            assertEquals(100f, p, 0f)
            val volume = setAndGet(80)
            assertEquals(0, stream)
            assertEquals(80, volume.percent())
            assertFalse(volume.getBoolean("muted"))
            // The step that was written before is the phone's too.
            setAndGet(60)
            phone(9)
            assertFalse(kept.getBoolean("silent", true))
            assertEquals(60f, p, 0.001f)
            assertEquals(3, stream)
        }

        @Test fun thePhoneToZeroAndBackInACall() {
            setAndGet(60)
            begin()
            phone(0)
            assertEquals(0, stream)
            phone(12)
            assertEquals(2, stream)
            end()
            assertEquals(6, stream)
        }

        @Test fun thePhoneAtTheStepOfTheMusicIsNotSeen() {
            setAndGet(60)
            // A known limit: the Bluetooth stack does nothing, so the phone's volume stays.
            phone(9)
            assertEquals(100f, p, 0f)
            assertEquals(9, stream)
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
            level(25)
            // 12.04 dB below step 9 is 1.8 steps.
            assertEquals(7, stream)
            assertEquals(60, get().percent())
            assertEquals(loud, voice)
            val before = everything()
            level(25)
            assertEquals(before, everything())
            begin()
            level(10)
            assertEquals(2, stream)
            level(100)
            assertEquals(2, stream)
            end()
            assertEquals(9, stream)
            assertEquals(60, get().percent())
            assertEquals(loud, voice)
            // The phone's volume stays.
            phone(12)
            level(25)
            assertEquals(4, stream)
        }

        @Test fun aLevelIsTheSameDbBelowAtEveryStepOfThePhone() {
            for (percent in listOf(10, 25, 50, 90)) for (v in listOf(40, 60, 100)) {
                upgrade(9)
                setAndGet(v)
                level(percent)
                var seen = 0
                for (step in listOf(15, 4, 12, 7, 1)) {
                    // The same step sends nothing, and one step away is a key, see fromPhone.
                    if (kotlin.math.abs(stream - step) <= 1) continue
                    seen++
                    phone(step)
                    val at = "$percent%, $v%, phone $step"
                    assertEquals(at, phoneStep(step), p, 0.001f)
                    assertEquals(at, curve.nearest(curve.dbAt(v.toFloat()) + curve.db(step) - curve.db(15) - CallVolume.levelDb(percent)), stream)
                }
                assertTrue("$percent% $v%", seen >= 3)
                assertEquals(v, get().percent())
            }
        }

        /** The version before, with the music [old] dB quieter, the volume at [v] and the phone at [step]. */
        private fun versionBefore(old: Int, v: Int, step: Int) {
            upgrade(9, old.toFloat())
            setAndGet(v)
            phone(step)
            call.edit().clear().putInt("voice_boost", old).commit()
        }

        private fun start(): Pair<Int, Int?> = CallVolume.start(ctx, call).also { after("start") }

        @Test fun theDifferenceOfTheVersionsBeforeBecomesTheNearestLevelOnce() {
            for (old in 0..20) {
                versionBefore(old, 60, 12)
                val before = saved()
                assertEquals("$old", curve.nearest(curve.dbAt(60f) + curve.db(12) - curve.db(15) - old), stream)
                val (level, ratio) = start()
                val at = "$old dB, $level%"
                assertEquals(at, CallVolume.levelFor(old.toFloat()), level)
                assertNull(at, ratio)
                assertEquals(at, mapOf("music_level" to level), call.all)
                assertEquals(at, CallVolume.levelDb(level), CallVolume.voiceBoost, 0f)
                // The volume and the phone's stay. Only the music moves.
                assertEquals(at, before.copy(written = stream), saved())
                assertEquals(at, 60, get().percent())
                assertEquals(at, curve.nearest(curve.dbAt(60f) + curve.db(12) - curve.db(15) - CallVolume.levelDb(level)), stream)
                // Never twice, also if the old difference comes back.
                val after = everything()
                call.edit().putInt("voice_boost", 20).commit()
                assertEquals(at, level to null, start())
                assertEquals(at, after, everything())
                assertEquals(at, level, call.getInt("music_level", -1))
            }
        }

        @Test fun anUpgradeTakesTheOldDifferenceExactlyBeforeTheLevel() {
            for (old in listOf(0, 7, 13, 20)) {
                clear(9, old.toFloat())
                keepNotice(30)
                val ratio = restart()
                val exact = saved()
                clear(9, 0f)
                keepNotice(30)
                call.edit().putInt("voice_boost", old).commit()
                val (level, started) = start()
                val at = "$old dB"
                assertEquals(at, ratio, started)
                assertEquals(at, exact.copy(written = stream), saved())
                assertEquals(at, curve.nearest(curve.dbAt(exact.v) + curve.dbAt(exact.p) - curve.db(15) - CallVolume.levelDb(level)), stream)
                assertEquals(at, mapOf("notice_ratio" to ratio, "music_level" to level), call.all)
            }
        }

        @Test fun aStopBeforeTheLevelIsKeptConvertsTheSameAgain() {
            versionBefore(13, 60, 12)
            val before = saved()
            // The app stopped after the volume recovered with 13 dB, before it kept the level.
            CallVolume.voiceBoost = 13f
            restart()
            assertEquals(mapOf("voice_boost" to 13), call.all)
            assertEquals(25, start().first)
            assertEquals(before.copy(written = stream), saved())
            assertEquals(curve.nearest(curve.dbAt(60f) + curve.db(12) - curve.db(15) - CallVolume.levelDb(25)), stream)
        }

        @Test fun aKeptLevelIsTakenAsItIs() {
            upgrade(9)
            setAndGet(60)
            call.edit().putInt("music_level", 50).commit()
            assertEquals(50 to null, start())
            assertEquals(CallVolume.levelDb(50), CallVolume.voiceBoost, 0f)
            assertEquals(curve.nearest(curve.dbAt(60f) - CallVolume.levelDb(50)), stream)
            // None, or one that is no choice, is 100.
            call.edit().putInt("music_level", 33).commit()
            assertEquals(100 to null, start())
            call.edit().clear().commit()
            assertEquals(100 to null, start())
            assertEquals(9, stream)
            assertEquals(mapOf("music_level" to 100), call.all)
        }
        @Test fun aRestartInACallWritesTheMusicWithoutIt() {
            setAndGet(60)
            begin()
            otherVoice()
            restart() // Matches the voice.
            assertEquals(9, stream)
            assertFalse(get().lowering())
            assertFalse(kept.getBoolean("in_call", true))
            assertEquals(60, get().percent())
            // The phone, while the app was away.
            begin()
            audio.setStreamVolume(music, 12, 0)
            restart()
            assertEquals(6, stream)
            // A key, while the app was away, moves the music outside the call.
            phone(13)
            begin()
            assertEquals(2, stream)
            audio.setStreamVolume(music, 3, 0)
            restart()
            assertEquals(8, stream)
            assertEquals(60, get().percent())
        }

        @Test fun aChangeWhileTheAppWasAwayCounts() {
            setAndGet(60)
            audio.setStreamVolume(music, 12, 0)
            restart()
            assertEquals(6, stream)
            assertEquals(phoneStep(12), p, 0.001f)
            assertEquals(60, get().percent())
            // A restart without a change changes nothing.
            val before = everything()
            restart()
            assertEquals(before, everything())
        }

        @Test fun theLastVersionSoundsAsBefore() {
            fromLastVersion(60f, t = -20f, m = 6)
            assertEquals(6, stream)
            assertEquals(60, get().percent())
            assertEquals(phoneStep(12), p, 0.001f)
            assertEquals(setOf("v", "p", "silent", "before", "written", "in_call"), kept.all.keys)
            assertTrue(prefs.all.isEmpty())
            fromLastVersion(72f, t = -20f, m = 6, boost = 12f)
            assertEquals(6, stream)
            assertEquals(72, get().percent())
            assertEquals(80f, p, 0.01f)
            // Once only.
            restart()
            assertEquals(6, stream)
            for (m in 1..15) {
                fromLastVersion(60f, t = 0f, m = m)
                // The music is never louder than Echo Muse.
                assertEquals("$m", if (m <= 9) m else 9, stream)
            }
        }

        @Test fun theLastVersionWithSilentMusic() {
            fromLastVersion(60f, t = -20f, m = 0, silent = true)
            assertEquals(0, stream)
            assertTrue(kept.getBoolean("silent", false))
            assertEquals(-1, kept.getInt("before", 0))
            assertEquals(phoneStep(12), p, 0.01f)
            phone(14)
            assertEquals(8, stream)
        }

        @Test fun theLastVersionInACall() {
            fromLastVersion(60f, t = 0f, m = 9, level = 9, lowered = 2)
            assertEquals(9, stream)
            assertFalse(get().lowering())
            assertTrue(prefs.all.isEmpty())
            assertFalse(kept.getBoolean("in_call", true))
            // The phone changed it during the call, while the app was away.
            fromLastVersion(60f, t = 0f, m = 9, level = 9, lowered = 2, step = 12)
            assertEquals(6, stream)
            assertEquals(phoneStep(12), p, 0.001f)
        }

        @Test fun anUpgradeSoundsAsBefore() {
            // 30% of the volume at 60%.
            assertEquals(50, upgrade(9, notice = 30))
            assertEquals(60, get().percent())
            assertEquals(100f, p, 0f)
            assertEquals(9, stream)
            assertVoice(voiceAt(curve.db(9)))
            // Muse was 12 dB louder than the music: 1.8 steps. The notice was 42%, of 72%.
            assertEquals(60, upgrade(9, boost = 12f, notice = 30))
            assertEquals(72, get().percent())
            assertEquals(9, stream)
            assertVoice(voiceAt(curve.db(9) + 12))
            // Once only.
            assertNull(restart())
            assertEquals(72, get().percent())
            assertNull(upgrade(9, boost = 12f))
            assertEquals(0, upgrade(9, boost = 12f, notice = 0))
            // Above the maximum, the music becomes quieter.
            upgrade(14, boost = 20f)
            assertEquals(100, get().percent())
            assertEquals(12, stream)
        }

        @Test fun anOwnNotificationVolumeBecomesAShareOnce() {
            assertEquals(50, fromLastVersion(60f, t = 0f, m = 9, notice = 30))
            assertEquals(mapOf("notice_ratio" to 50), call.all)
            // Never again, also if the old volume came back.
            assertNull(restart())
            call.edit().putInt("notice_volume", 90).commit()
            assertNull(restart())
            assertEquals(50, call.getInt("notice_ratio", -1))
            // Rounded to 10, and within 10 to 200.
            assertEquals(60, fromLastVersion(60f, t = 0f, m = 9, notice = 33))
            assertEquals(10, fromLastVersion(60f, t = 0f, m = 9, notice = 1))
            assertEquals(200, fromLastVersion(40f, t = 0f, m = 6, notice = 100))
            assertEquals(0, fromLastVersion(60f, t = 0f, m = 9, notice = 0))
            assertEquals(100, fromLastVersion(60f, t = 0f, m = 9, notice = -1))
            assertEquals(mapOf("notice_ratio" to 100), call.all)
            // Without an own volume, there is nothing to turn.
            assertNull(fromLastVersion(60f, t = 0f, m = 9))
            assertTrue(call.all.isEmpty())
        }

        @Test fun aSilentEchoMuseTurnsTheNotificationVolumeWithItsLastVolume() {
            assertEquals(80, fromLastVersion(0f, t = 0f, m = 0, lastV = 40f, notice = 30))
            assertEquals(0, get().percent())
            assertEquals(30, fromLastVersion(0f, t = 0f, m = 0, lastV = null, notice = 30))
            // This version keeps no last volume.
            setAndGet(0)
            call.edit().putInt("notice_volume", 45).commit()
            call.edit().remove("notice_ratio").commit()
            assertEquals(50, restart())
        }

        @Test fun anUpgradeDuringACall() {
            upgrade(2, level = 9, lowered = 2)
            assertEquals(9, stream)
            assertEquals(60, get().percent())
            assertFalse(get().lowering())
            upgrade(2, boost = 12f, level = 9, lowered = 2)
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

        @Test fun aNotificationIsAShareOfEchoMuse() {
            // At 100%, as loud as Echo Muse.
            for (percent in 0..100 step 5) {
                setAndGet(percent)
                val loud = voice
                CallVolume.beginReading(ctx, 100)
                assertEquals("$percent", loud, voice)
                CallVolume.endReading(ctx)
            }
            setAndGet(60)
            CallVolume.beginReading(ctx, 50)
            assertVoice(voiceAt(curve.dbAt(30f)))
            CallVolume.endReading(ctx)
            assertVoice(voiceAt(curve.dbAt(60f)))
            // A volume changed before the reading.
            setAndGet(40)
            CallVolume.beginReading(ctx, 150)
            assertVoice(voiceAt(curve.dbAt(60f)))
            CallVolume.endReading(ctx)
            // At most 100%.
            setAndGet(80)
            CallVolume.beginReading(ctx, 200)
            assertVoice(voiceAt(curve.dbAt(100f)))
            CallVolume.endReading(ctx)
            assertVoice(voiceAt(curve.dbAt(80f)))
            // 0% reads nothing aloud.
            CallVolume.beginReading(ctx, 0)
            assertEquals(0f, CallVolume.voiceGain)
            CallVolume.endReading(ctx)
            assertVoice(voiceAt(curve.dbAt(80f)))
        }

        @Test fun aChangeOfTheVolumeAppliesDuringAReading() {
            setAndGet(60)
            CallVolume.beginReading(ctx, 50)
            val reading = voice
            assertVoice(voiceAt(curve.dbAt(30f)))
            // The music does not count.
            phone(3)
            assertEquals(reading, voice)
            setAndGet(100)
            assertVoice(voiceAt(curve.dbAt(50f)))
            assertEquals(93, key(up = false))
            assertVoice(voiceAt(curve.dbAt(CallVolume.keyed(100f, 15, up = false) * 50 / 100f)))
            // A silent Echo Muse reads nothing aloud, and then as loud as the new volume.
            setAndGet(0)
            assertEquals(0f, CallVolume.voiceGain)
            setAndGet(40)
            assertVoice(voiceAt(curve.dbAt(20f)))
            CallVolume.endReading(ctx)
            assertVoice(voiceAt(curve.dbAt(40f)))
            // Silent from the start.
            setAndGet(0)
            CallVolume.beginReading(ctx, 150)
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
            CallVolume.changeMusicLevel(ctx, call, 25)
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

        /** A start with the Bluetooth library changed by scripts/phone-calls-device.sh or as it was. */
        private fun lowers(on: Boolean) {
            CallVolume.start(ctx, call, library(File(dir, "libbluetooth.so"), if (on) 0x00 else 0x0d))
            assertEquals(on, CallVolume.phoneLowers)
            after("start")
        }

        /** Android's slider, or keys faster than the app: the music moves to [step] at once. */
        private fun slider(step: Int) {
            move(step)
            after("slider $step")
        }

        private val silent get() = kept.getBoolean("silent", false)

        @Test fun whereThePhoneLowersTheMusicItsVolumeIs100() {
            setAndGet(60)
            phone(12)
            assertEquals(6, stream)
            lowers(true)
            assertEquals(100f, p, 0f)
            assertEquals(9, stream)
            assertEquals(60, get().percent())
            // Far from the written step, it is still the Echo: six key steps down.
            slider(3)
            assertEquals(100f, p, 0f)
            assertEquals(20, get().percent())
            assertEquals(3, stream)
            restart()
            assertEquals(100f, p, 0f)
            assertEquals(3, stream)
        }

        @Test fun backToTheLibraryAsItWasThePhoneCountsAgainFrom100() {
            setAndGet(60)
            phone(12)
            lowers(true)
            assertTrue(kept.getBoolean("phone_lowers", false))
            androidKey(up = false)
            assertEquals(53, get().percent())
            lowers(false)
            assertFalse(kept.contains("phone_lowers"))
            assertEquals(setOf("v", "p", "silent", "before", "written", "in_call"), kept.all.keys)
            assertEquals(100f, p, 0f)
            assertEquals(8, stream)
            assertEquals(53, get().percent())
            phone(12)
            assertEquals(phoneStep(12), p, 0.001f)
            assertEquals(53, get().percent())
            // A key outside the screen is the phone's again.
            androidKey(up = false)
            assertEquals(53, get().percent())
            assertTrue(p < phoneStep(12))
        }

        @Test fun whereThePhoneLowersTheMusicAZeroThatItSentEnds() {
            setAndGet(60)
            phone(0)
            assertTrue(silent)
            // After the restart for the library, the stream is not muted.
            shadowOf(audio).setIsStreamMute(music, false)
            lowers(true)
            assertFalse(silent)
            assertEquals(100f, p, 0f)
            assertEquals(9, stream)
        }

        @Test fun theFirstStartWhereThePhoneLowersTheMusicTakesNoStepOfThePhone() {
            setAndGet(60)
            // The phone, just before the library changed.
            audio.setStreamVolume(music, 12, 0)
            lowers(true)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
            assertEquals(100f, p, 0f)
            // Later, a key while the app was away counts.
            audio.setStreamVolume(music, 10, 0)
            restart()
            assertEquals(67, get().percent())
            assertEquals(10, stream)
            // Also a mute at the first start.
            lowers(false)
            shadowOf(audio).setIsStreamMute(music, true)
            lowers(true)
            assertTrue(silent)
            assertEquals(67, get().percent())
            shadowOf(audio).setIsStreamMute(music, false)
            announced()
            assertFalse(silent)
            assertEquals(10, stream)
        }

        @Test fun whereThePhoneLowersTheMusicAKeyOutsideTheScreenIsAsInFront() {
            lowers(true)
            setAndGet(60)
            level(25)
            // 1.8 steps below 9.
            assertEquals(7, stream)
            androidKey(up = true)
            assertEquals(CallVolume.keyed(60f, 15, up = true), saved().v, 0f)
            assertEquals(67, get().percent())
            assertEquals(8, stream)
            assertVoice(voiceAt(curve.dbAt(saved().v)))
            androidKey(up = false)
            androidKey(up = false)
            assertEquals(53, get().percent())
            assertEquals(6, stream)
            assertVoice(voiceAt(curve.dbAt(saved().v)))
            assertEquals(100f, p, 0f)
            // The same as the keys in front.
            val outside = everything()
            setAndGet(60)
            level(25)
            key(up = true)
            key(up = false)
            key(up = false)
            assertEquals(outside, everything())
        }

        @Test fun whereThePhoneLowersTheMusicAKeyOutsideTheScreenAtTheEnds() {
            lowers(true)
            setAndGet(100)
            level(25)
            assertEquals(13, stream)
            // Up at 100%: nothing changes, and the music comes back.
            androidKey(up = true)
            assertEquals(13, stream)
            assertEquals(100, get().percent())
            // Next to the step of the phone at 100%, it is a key too.
            level(100)
            assertEquals(15, stream)
            androidKey(up = false)
            assertEquals(93, get().percent())
            assertEquals(14, stream)
            assertEquals(100f, p, 0f)
            // From 0, up comes back. Down at 0 sends nothing.
            setAndGet(0)
            androidKey(up = false)
            assertEquals(0, get().percent())
            androidKey(up = true)
            assertEquals(7, get().percent())
            assertEquals(1, stream)
            // Down from the first step silences Echo Muse as in front, and up comes back.
            androidKey(up = false)
            assertEquals(0, stream)
            assertFalse(silent)
            assertEquals(0, get().percent())
            assertTrue(get().getBoolean("muted"))
            androidKey(up = true)
            assertEquals(1, stream)
            assertEquals(7, get().percent())
        }

        @Test fun whereThePhoneLowersTheMusicTheSameStepAgainNeverStays() {
            lowers(true)
            setAndGet(100)
            level(25)
            repeat(CallVolume.MAX_REPEATS + 2) {
                slider(14)
                assertEquals(13, stream)
            }
            assertEquals(100, get().percent())
            assertEquals(100f, p, 0f)
        }

        @Test fun whereThePhoneLowersTheMusicAKeyOutsideTheScreenInACallWithMuse() {
            lowers(true)
            setAndGet(60)
            begin()
            assertEquals(2, stream)
            androidKey(up = true)
            assertEquals(67, get().percent())
            assertEquals(3, stream) // 2.5
            assertTrue(get().lowering())
            androidKey(up = true)
            assertEquals(73, get().percent())
            assertEquals(3, stream) // 2.75
            androidKey(up = false)
            assertEquals(67, get().percent())
            end()
            assertEquals(10, stream)
            assertEquals(100f, p, 0f)
            // Where the call lowers the music to its first step, down is still a key and not a mute.
            setAndGet(20)
            begin()
            assertEquals(1, stream)
            androidKey(up = false)
            assertEquals(13, get().percent())
            assertFalse(silent)
        }

        @Test fun whereThePhoneLowersTheMusicAKeyInAnIphoneCallIsTheCalls() {
            lowers(true)
            setAndGet(60)
            val loud = voice
            CallVolume.phoneBegins()
            androidKey(up = true)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
            slider(3)
            assertEquals(60, get().percent())
            assertEquals(9, stream)
            assertTrue(CallVolume.phoneEnds(ctx))
            assertEquals(loud, voice)
            androidKey(up = true)
            assertEquals(67, get().percent())
        }

        @Test fun whereThePhoneLowersTheMusicOwnWritesAreNeverKeys() {
            lowers(true)
            setAndGet(60)
            // Several writes close together, and their broadcasts late.
            for (percent in listOf(80, 20, 60)) set(percent)
            repeat(3) { announced() }
            assertEquals(60, get().percent())
            assertEquals(9, stream)
            // A key whose broadcast comes after an own write counts once.
            audio.setStreamVolume(music, 10, 0)
            level(50)
            assertEquals(67, get().percent())
            repeat(3) { announced() }
            assertEquals(67, get().percent())
            // Two keys before the first broadcast count twice, and the second broadcast nothing.
            audio.setStreamVolume(music, stream - 1, 0)
            audio.setStreamVolume(music, stream - 1, 0)
            announced()
            announced()
            assertEquals(53, get().percent())
            assertEquals(100f, p, 0f)
        }

        @Test fun whereThePhoneLowersTheMusicAMuteSilencesOnlyTheMusic() {
            lowers(true)
            setAndGet(60)
            val loud = voice
            mute(true)
            assertTrue(silent)
            assertEquals(60, get().percent())
            assertFalse(get().getBoolean("muted"))
            assertEquals(loud, voice)
            // Nothing writes 0 over the mute.
            setAndGet(80)
            assertEquals(9, audio.getStreamVolume(music))
            mute(false)
            assertFalse(silent)
            assertEquals(12, stream)
            assertEquals(80, get().percent())
            assertEquals(100f, p, 0f)
        }

        @Test fun withTheLibraryAsItWasAKeyOutsideTheScreenIsThePhonesAsBefore() {
            lowers(false)
            setAndGet(60)
            androidKey(up = false)
            assertEquals(60, get().percent())
            assertEquals(8, stream)
            assertEquals(phoneStep(14), p, 0.01f)
        }
    }
}
