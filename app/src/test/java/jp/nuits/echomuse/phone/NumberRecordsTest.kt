package jp.nuits.echomuse.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class NumberRecordsTest {
    @get:Rule val folder = TemporaryFolder()
    private val day = NumberFinding.DAY_MS
    /** Not a cipher, only something that is not the plain text. */
    private object Flip : Sealer {
        override fun seal(data: ByteArray) = ByteArray(data.size) { (data[it].toInt() xor 0x55).toByte() }
        override fun open(sealed: ByteArray) = seal(sealed)
    }
    private fun file() = File(folder.root, "numbers")
    private fun records() = NumberRecords(::file, Flip)
    private val police = NumberFinding(1, "愛知県警察本部", true, 1, "報告", listOf("https://www.pref.aichi.jp/police/"))

    @Test fun theyAreThereAfterARestartAndNotInPlainText() {
        val first = records()
        val thread = first.thread()
        first.add("0529511611", police, 5)
        assertEquals(NumberRecord("0529511611", police, 5), records().get("0529511611"))
        assertEquals(thread, records().thread())
        assertFalse(file().readText().contains("0529511611"))
    }

    @Test fun onlyADifferentFindingMovesTheLastOneToThePast() {
        val records = records()
        records.add("a", police, 1)
        records.add("a", police.copy(checkedMs = 2), 2)
        assertEquals(emptyList<NumberFinding>(), records.get("a")!!.past)
        repeat(8) { records.add("a", NumberFinding(10L + it, "会社 $it"), 10L + it) }
        assertEquals(listOf("会社 6", "会社 5", "会社 4", "会社 3", "会社 2"), records.get("a")!!.past.map { it.organization })
    }

    @Test fun theyEndAYearAfterTheLastCall() {
        val records = records()
        records.add("a", police, 0)
        records.add("b", police, 0)
        records.called("b", 300 * day)
        records.add("c", police, 366 * day)
        assertNull(records.get("a"))
        assertEquals(300 * day, records.get("b")!!.calledMs)
    }

    @Test fun theOldestGoWhenThereAreTooMany() {
        val records = NumberRecords({ null }, Flip)
        repeat(502) { records.add("$it", NumberFinding(0), it.toLong()) }
        assertEquals(500, records.count())
        assertNull(records.get("1"))
    }

    @Test fun clearingLeavesNothingAndStartsAnotherChat() {
        val records = records()
        val thread = records.thread()
        records.add("a", police, 1)
        assertTrue(records.clear())
        assertFalse(file().exists())
        assertEquals(0, records().count())
        assertNotEquals(thread, records.thread())
    }

    @Test fun aFileThatCannotBeReadIsReplaced() {
        file().writeText("broken")
        val records = records()
        assertEquals(0, records.count())
        records.add("a", police, 1)
        assertEquals(police, records().get("a")!!.finding)
    }

    @Test fun howLongAFindingCounts() {
        assertTrue(police.fresh(89 * day))
        assertFalse(police.fresh(91 * day))
        assertFalse(police.copy(reports = 2).fresh(31 * day))
        assertTrue(NumberFinding(0).fresh(6 * day))
        assertFalse(NumberFinding(0).fresh(7 * day))
        assertFalse("A clock that was set back", NumberFinding(5).fresh(4))
    }
}
