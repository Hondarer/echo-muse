package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.Switch
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.CardSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardPickerTest {
    private fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } }.orEmpty())

    @Test fun hasOneSwitchForEveryCard() {
        val chosen = mutableListOf<Pair<CardKind, Boolean>>()
        val picker = CardPicker(RuntimeEnvironment.getApplication()) { kind, on -> chosen += kind to on }
        picker.show(setOf(CardKind.SUMMARY, CardKind.QUAKE))
        picker.open()
        picker.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY))
        picker.layout(0, 0, 960, 1400)
        val bitmap = Bitmap.createBitmap(960, 1400, Bitmap.Config.ARGB_8888)
        picker.draw(Canvas(bitmap))
        System.getenv("DEVICE_OUT")?.let { out -> File(out, "picker.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val switches = all(picker).filterIsInstance<Switch>()
        assertEquals(CardKind.entries.size, switches.size)
        assertEquals(listOf(CardKind.SUMMARY, CardKind.QUAKE), CardKind.entries.filterIndexed { i, _ -> switches[i].isChecked })
        switches[CardKind.WEATHER.ordinal].performClick()
        switches[CardKind.QUAKE.ordinal].performClick()
        assertEquals(listOf(CardKind.WEATHER to true, CardKind.QUAKE to false), chosen)
    }

    @Test fun keepsTheChoiceOfTheCards() {
        val saved = RuntimeEnvironment.getApplication().getSharedPreferences("cards_test", 0)
        val start = CardSettings.load(saved).kinds
        assertTrue(CardKind.QUAKE in start && CardKind.ROOM in start)
        assertFalse(CardKind.MEMORY in start || CardKind.OUTLOOK in start || CardKind.IPHONE_MESSAGES in start)
        CardSettings(kinds = start + CardKind.MEMORY - CardKind.NEWS).save(saved)
        assertEquals(start + CardKind.MEMORY - CardKind.NEWS, CardSettings.load(saved).kinds)
        // An earlier version had one choice for all hazards.
        saved.edit().clear().putStringSet("cards_off", setOf("hazards", "weather")).commit()
        val before = CardSettings.load(saved)
        assertEquals(setOf(CardKind.PINNED, CardKind.SUMMARY, CardKind.RAIN, CardKind.DEVICE, CardKind.ROOM, CardKind.IPHONE, CardKind.NEWS), before.kinds)
        before.copy(kinds = before.kinds + CardKind.TSUNAMI).save(saved)
        assertEquals(before.kinds + CardKind.TSUNAMI, CardSettings.load(saved).kinds)
    }
}
