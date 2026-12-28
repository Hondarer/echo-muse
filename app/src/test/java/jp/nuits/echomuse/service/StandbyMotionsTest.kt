package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

class StandbyMotionsTest {
    @get:Rule val folder = TemporaryFolder()
    private val zone = ZoneId.of("Asia/Tokyo")
    private val hour = 3_600_000L
    private val noon = ZonedDateTime.of(2026, 12, 28, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val look = MotionSet.Look("clip", "7")
    private val empty = MotionSet("owner", look, "thread")

    private fun clip(at: Long) = Motion(
        MotionSet.newFile(folder.root, UUID.randomUUID().toString()).apply { writeText("x") }, at)

    @Test fun twoClipsAreMadeAtFirstAndThenOneADay() {
        assertTrue(empty.due(noon, zone))
        val asked = empty.requested("a", noon)
        assertFalse("One at a time", asked.due(noon, zone))
        val one = asked.accepted(clip(noon))
        assertTrue(one.due(noon, zone))
        val two = one.requested("b", noon).accepted(clip(noon + 1))
        assertFalse(two.due(noon + 11 * hour, zone))
        assertTrue("The next day starts at midnight", two.due(noon + 12 * hour, zone))
        assertFalse("A clock that was set back", two.due(noon - 24 * hour, zone))
    }

    @Test fun oneClipInFourIsAsleep() {
        var set = empty
        repeat(MotionSet.MAX + 7) {
            set = set.requested("a", noon)
            set = set.accepted(clip(noon + it).copy(asleep = set.pending!!.asleep))
            if (it == 7) assertEquals(listOf(1, 5), set.clips.indices.filter { i -> set.clips[i].asleep })
        }
        assertEquals(5, set.clips.count { it.asleep })
        val old = empty.accepted(clip(noon)).accepted(clip(noon + 1))
        assertTrue("Clips from before count as awake", old.requested("a", noon).pending!!.asleep)
        assertTrue("A failed one is asked for again", old.requested("a", noon).failed(noon).sleepIsNext)
    }

    @Test fun sleepingClipsAreShownOnlyWhileAsleep() {
        val awake = clip(noon)
        val sleeping = List(2) { clip(noon + 1 + it).copy(asleep = true) }
        val all = sleeping + awake
        repeat(50) {
            assertEquals(awake, Motion.next(all, null, false))
            assertNull(Motion.next(all, awake, false))
            assertFalse(Motion.next(all, sleeping[0], false)?.asleep == true)
            assertEquals(sleeping[1], Motion.next(all, sleeping[0], true))
            assertTrue(Motion.next(all, awake, true)!!.asleep)
        }
        assertEquals("The only one stays", sleeping[0], Motion.next(sleeping.take(1), sleeping[0], true))
        assertEquals("None yet", awake, Motion.next(listOf(awake), null, true))
        assertNull(Motion.next(emptyList(), null, false))
    }

    /** The lists as they are in the app. */
    private fun ideas(folder: String, name: String) = File("src/main/res/$folder/strings.xml").readText()
        .substringAfter("name=\"motion_$name\">").substringBefore("</string-array>")
        .let { Regex("<item>(.*)</item>").findAll(it).map { row -> row.groupValues[1] }.toList() }

    private fun scenes(folder: String) = MotionScenes(ideas(folder, "gestures"), ideas(folder, "postures"),
        ideas(folder, "props"), ideas(folder, "moods"), ideas(folder, "sleeping"), ideas(folder, "bedding"))

    @Test fun keptClipsDoNotRepeatAnIdea() {
        val scenes = scenes("values-ja")
        repeat(20) {
            var set = empty
            repeat(2 * MotionSet.MAX) {
                val scene = scenes.roll(set.sleepIsNext, set.clips.map { clip -> clip.scene }.toSet())
                assertEquals(set.sleepIsNext, scene.key.startsWith("sleep:"))
                set = set.requested("a", noon, scene.key)
                set = set.accepted(clip(noon + it).copy(asleep = set.pending!!.asleep, scene = set.pending!!.scene))
                assertEquals(set.clips.size, set.clips.map { clip -> clip.scene }.toSet().size)
            }
        }
        val used = ideas("values-ja", "sleeping").indices.map { "sleep:$it" }.toSet()
        assertTrue("All are taken", scenes.roll(true, used).key in used)
    }

    @Test fun ideasAreTheSameInBothLanguagesAndNameNoCharacter() {
        for (name in listOf("gestures", "postures", "props", "moods", "sleeping", "bedding")) {
            assertTrue(ideas("values", name).isNotEmpty())
            assertEquals(name, ideas("values", name).size, ideas("values-ja", name).size)
            assertTrue((ideas("values-ja", name) + ideas("values", name)).none { "もふこ" in it || "mofuko" in it.lowercase() })
        }
    }

    @Test fun theMarkForSleepIsSaved() {
        val set = empty.accepted(clip(noon)).accepted(clip(noon + 1).copy(asleep = true, scene = "sleep:3"))
            .copy(pending = MotionSet.Request("a", noon, 0, true, "sleep:4"))
        set.save(folder.root)
        assertEquals(set, MotionSet.load(folder.root, "owner", look, false))
    }

    @Test fun theOldestClipIsReplacedAtTheLimit() {
        var set = empty
        repeat(MotionSet.MAX + 1) { set = set.accepted(clip(noon + it)) }
        assertEquals(MotionSet.MAX, set.clips.size)
        assertEquals(noon + 1, set.clips.first().addedMs)
        assertEquals(noon + MotionSet.MAX, set.clips.last().addedMs)
    }

    @Test fun failuresWaitLongerEachTime() {
        var set = empty.requested("a", noon)
        assertFalse(set.overdue(noon + 44 * 60_000))
        assertTrue(set.overdue(noon + 46 * 60_000))
        set = set.failed(noon)
        assertFalse(set.due(noon + hour - 1, zone))
        assertTrue(set.due(noon + hour, zone))
        repeat(10) { set = set.requested("b", noon).failed(noon) }
        assertFalse(set.due(noon + 23 * hour, zone))
        assertTrue(set.due(noon + 24 * hour, zone))
        assertEquals(0, set.accepted(clip(noon)).failures)
    }

    @Test fun resultsAreListedInTheDiagnostics() {
        for (event in listOf("requested", "ok", "rejected", "not_sent", "not_delivered", "storage_low")) {
            assertEquals("echo_muse.standby.add_motion $event", CallDiagnostics.message(StandbyMotions.COMMAND, event))
        }
    }

    @Test fun museMayCorrectAClipOnce() {
        val once = empty.requested("a", noon).rejected(noon)
        assertEquals("a", once.pending?.id)
        val twice = once.rejected(noon)
        assertNull(twice.pending)
        assertFalse(twice.due(noon, zone))
    }

    @Test fun savedSetIsReadOnlyForTheSameOwnerAndLook() {
        val set = empty.accepted(clip(noon)).requested("a", noon).rejected(noon)
        val stray = File(folder.root, "motion-stray.mp4").apply { writeText("x") }
        set.save(folder.root)
        MotionSet.clean(folder.root, set.clips)
        assertFalse(stray.exists())
        assertEquals(set, MotionSet.load(folder.root, "owner", look, false))
        assertNull(MotionSet.load(folder.root, "other", look, false))
        assertNull(MotionSet.load(folder.root, "owner", MotionSet.Look("new", "8"), false))
        // The same avatar on another background, and a change that did not touch its look.
        for (same in listOf(MotionSet.Look("new", "7"), MotionSet.Look("clip", "8"))) {
            assertEquals(set.copy(look = same), MotionSet.load(folder.root, "owner", same, false))
        }
        assertNull(MotionSet.load(folder.root, "owner", MotionSet.Look("new", ""), false))
        set.clips.single().file.delete()
        assertEquals(0, MotionSet.load(folder.root, "owner", look, false)?.clips?.size)
    }

    @Test fun anotherBackgroundStartsAgainInTheSameChat() {
        val set = empty.accepted(clip(noon)).accepted(clip(noon + 1)).requested("a", noon).failed(noon)
        set.save(folder.root)
        val black = MotionSet.load(folder.root, "owner", look, true)!!
        assertEquals(MotionSet("owner", look, "thread", true), black)
        assertTrue(black.due(noon + 2, zone))
        MotionSet.clean(folder.root, black.clips)
        assertTrue(set.clips.none { it.file.exists() })
        val made = black.accepted(clip(noon))
        made.save(folder.root)
        assertEquals(made, MotionSet.load(folder.root, "owner", look, true))
    }

    // A round head with two eyes and a smaller body below, on white.
    private fun character(scale: Float = 1f, dx: Int = 0, dy: Int = 0, background: Int = 0xFFFFFFFF.toInt()): MotionCheck.Frame {
        val size = 256
        fun inside(x: Float, y: Float, cx: Int, cy: Int, r: Int) = (x - cx) * (x - cx) + (y - cy) * (y - cy) < r * r
        return MotionCheck.Frame(IntArray(size * size) {
            val x = (it % size - 128 - dx) / scale + 128
            val y = (it / size - 128 - dy) / scale + 128
            when {
                inside(x, y, 108, 90, 8) || inside(x, y, 148, 90, 8) -> 0xFF101010.toInt()
                inside(x, y, 128, 95, 50) || inside(x, y, 128, 170, 38) -> 0xFFEBDED4.toInt()
                else -> background
            }
        }, size)
    }

    @Test fun onlySquareH264ClipsOfAFewSecondsAreTaken() {
        assertNull(MotionCheck.videoProblem(MotionCheck.Video("video/avc", 720, 720, 10_000)))
        assertNotNull(MotionCheck.videoProblem(MotionCheck.Video("video/hevc", 720, 720, 10_000)))
        assertNotNull(MotionCheck.videoProblem(MotionCheck.Video("video/avc", 1280, 720, 10_000)))
        assertNotNull(MotionCheck.videoProblem(MotionCheck.Video("video/avc", 720, 720, 60_000)))
    }

    @Test fun framesNeedAWhiteBackgroundAndALoop() {
        val still = character()
        assertNull(MotionCheck.frameProblem(listOf(still, character(dy = 12), still)))
        assertTrue(MotionCheck.frameProblem(listOf(still, character(background = 0xFFF4F4F4.toInt()), still))!!.contains("white"))
        assertTrue("Cut off at the side", MotionCheck.frameProblem(listOf(still, character(dx = 100), still))!!.contains("sides"))
        val closeUp = character(scale = 1.8f, dy = 60)
        assertNull("Cut off at the bottom", MotionCheck.frameProblem(listOf(closeUp, closeUp)))
        assertTrue(MotionCheck.frameProblem(listOf(still, still, character(dy = 30)))!!.contains("last frame"))
    }

    @Test fun aBlackBackgroundIsCheckedInsteadOfAWhiteOne() {
        val still = character(background = 0xFF020202.toInt())
        assertNull(MotionCheck.frameProblem(listOf(still, still), black = true))
        assertTrue(MotionCheck.frameProblem(listOf(character(), character()), black = true)!!.contains("#000000"))
        assertTrue(MotionCheck.frameProblem(listOf(still, still))!!.contains("#FFFFFF"))
        assertTrue(MotionCheck.frameProblem(listOf(character(dx = 100, background = 0xFF000000.toInt())), black = true)!!.contains("sides"))
    }
}
