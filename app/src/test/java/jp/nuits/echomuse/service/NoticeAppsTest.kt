package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticeAppsTest {
    private var saved: String? = null
    private fun apps() = NoticeApps({ saved }, { saved = it })
    private fun NoticeApps.ids() = all().map { it.id }

    @Test fun learnsTheAppsAndKeepsTheChoices() {
        val apps = apps()
        apps.arrived("line", "LINE")
        apps.arrived("mail", "")
        assertEquals(listOf("mail", "line", NoticeApps.MUSE), apps.ids())
        assertEquals(NoticeChoice.READ, apps.choice("line"))
        apps.choose("line", NoticeChoice.SHOW)
        apps.arrived("line", "")
        apps.arrived("mail", "Mail")
        assertEquals(apps.all(), apps().all())
        assertEquals(listOf(NoticeApp("mail", "Mail", NoticeChoice.READ), NoticeApp("line", "LINE", NoticeChoice.SHOW)), apps().all().take(2))
    }

    @Test fun ignoresMuseUntilTheUserWantsIt() {
        val apps = apps()
        assertEquals(NoticeChoice.IGNORE, apps.choice(NoticeApps.MUSE))
        apps.choose(NoticeApps.MUSE, NoticeChoice.READ)
        assertEquals(NoticeChoice.READ, apps().choice(NoticeApps.MUSE))
        apps.arrived(NoticeApps.MUSE, "Muse")
        assertEquals(1, apps.all().size)
    }

    @Test fun clearingBringsBackTheFirstChoices() {
        val apps = apps()
        apps.arrived("line", "LINE")
        apps.choose("line", NoticeChoice.IGNORE)
        apps.choose(NoticeApps.MUSE, NoticeChoice.SHOW)
        apps.clear()
        assertEquals(listOf(NoticeApps.MUSE), apps().ids())
        assertEquals(NoticeChoice.READ, apps().choice("line"))
        assertEquals(NoticeChoice.IGNORE, apps().choice(NoticeApps.MUSE))
    }

    @Test fun forgetsThoseWithoutAChoiceFirst() {
        val apps = apps()
        apps.arrived("chosen", "Chosen")
        apps.choose("chosen", NoticeChoice.IGNORE)
        repeat(150) { apps.arrived("app$it", "App") }
        assertEquals(NoticeApps.MAX, apps.all().size)
        assertEquals(NoticeChoice.IGNORE, apps.choice("chosen"))
        assertEquals("app149", apps.ids().first())
    }

    @Test fun survivesDamageAndKeepsNamesOutOfTheLog() {
        saved = "{broken"
        val apps = apps()
        assertEquals(1, apps.all().size)
        apps.arrived("line", "LINE")
        apps.arrived("", "Nothing")
        assertFalse("LINE" in apps.all().toString() + apps.report())
        assertTrue(apps.report().endsWith("1 read, 0 show, 1 ignore"))
    }
}
