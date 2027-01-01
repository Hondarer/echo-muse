package jp.nuits.echomuse.ui

import android.app.Application
import android.view.View
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneNotice
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.Motion
import jp.nuits.echomuse.service.MuseNotice
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "ja-w960dp-h480dp-land-mdpi")
class SleepingAtNightTest {
    /** Only its views, because Robolectric cannot unlock the screen as [MainActivity.onCreate] does. */
    private val activity = Robolectric.buildActivity(MainActivity::class.java).get().also {
        MainActivity::class.java.getDeclaredMethod("buildLayout").apply { isAccessible = true }.invoke(it)
    }
    private val render = MainActivity::class.java.getDeclaredMethod("renderState", EchoMuseUiState::class.java).apply { isAccessible = true }
    private val asleep = Motion(File("asleep.mp4"), 0, Motion.Kind.ASLEEP)
    private val awake = Motion(File("awake.mp4"), 0, Motion.Kind.AWAKE)
    private val day = EchoMuseUiState(hasSdkToken = true, isPaired = true, museName = "もふこ", starting = false, standbyMotions = listOf(asleep, awake))
    private val night = day.copy(nightDimEnabled = true)

    private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun lower(st: EchoMuseUiState, motion: Motion?): Int {
        field("motion").set(activity, motion)
        render.invoke(activity, st)
        return (field("standbyLower").get(activity) as View).visibility
    }

    @Test fun theLowerRowIsHiddenOnlyWhileTheAvatarSleepsAtNight() {
        assertEquals(View.VISIBLE, lower(day, asleep))
        assertEquals(View.VISIBLE, lower(night, awake))
        assertEquals(View.VISIBLE, lower(night, null))
        assertEquals(View.INVISIBLE, lower(night, asleep))
        assertEquals("The night ends", View.VISIBLE, lower(day, asleep))
    }

    @Test fun aNoticeOfMuseWaitsUntilTheAvatarWakes() {
        val told = night.copy(notices = listOf(MuseNotice("1", "a", LocalDateTime.of(2027, 1, 1, 23, 0))))
        val card = field("noticeCard").get(activity) as View
        assertEquals(View.INVISIBLE, lower(told, asleep))
        assertEquals("It wakes up", View.VISIBLE, lower(told, awake))
        assertEquals(View.VISIBLE, card.visibility)
    }

    @Test fun theRingOfANoticeIsGrayWhileTheAvatarSleepsAtNight() {
        val told = night.copy(notices = listOf(MuseNotice("1", "a", LocalDateTime.of(2027, 1, 1, 23, 0))))
        val ring = field("noticeRing").get(activity) as MuseRingView
        fun color(st: EchoMuseUiState, motion: Motion): Int {
            lower(st, motion)
            assertEquals(View.VISIBLE, ring.visibility)
            return ring.noticeColor
        }
        assertEquals(MuseRingView.GRAY, color(told, asleep))
        assertEquals("It wakes up", MuseRingView.COUNTDOWN, color(told, awake))
        assertEquals(MuseRingView.GRAY, color(told, asleep))
        assertEquals("The night ends", MuseRingView.COUNTDOWN, color(told.copy(nightDimEnabled = false), asleep))
    }

    @Test fun aCallWithTheHandsFreeShowsItsCard() {
        val call = night.copy(phone = PhoneCall(PhoneCall.Stage.RINGING, "0312345678"))
        lower(call, asleep)
        assertEquals(View.VISIBLE, (field("standbyDeck").get(activity) as View).visibility)
    }

    @Test fun onlyACallOfTheIphoneShowsWhileTheAvatarSleeps() {
        val notice = PhoneNotice(1, "Chat", "Aoi", "Hi")
        assertEquals(View.INVISIBLE, lower(night.copy(iphoneNotice = notice), asleep))
        assertEquals(View.VISIBLE, lower(night.copy(iphoneNotice = notice.copy(ringing = true)), asleep))
    }
}
