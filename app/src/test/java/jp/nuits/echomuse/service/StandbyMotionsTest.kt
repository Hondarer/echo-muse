package jp.nuits.echomuse.service

import jp.nuits.echomuse.service.Motion.Kind.ASLEEP
import jp.nuits.echomuse.service.Motion.Kind.AWAKE
import jp.nuits.echomuse.service.Motion.Kind.MUSIC
import jp.nuits.echomuse.service.Motion.Kind.ON_PHONE
import jp.nuits.echomuse.service.Motion.Kind.PHOTO
import jp.nuits.echomuse.service.Motion.Kind.RINGING
import jp.nuits.echomuse.service.Motion.Kind.VIDEO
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
    private val CAMERA = setOf(PHOTO, VIDEO)
    private val empty = MotionSet("owner", look, "thread")

    private fun clip(at: Long) = Motion(
        MotionSet.newFile(folder.root, UUID.randomUUID().toString()).apply { writeText("x") }, at)

    @Test fun oneClipOfEachKindIsMadeAtFirstAndThenOneADay() {
        var set = empty
        repeat(MotionSet.INITIAL) {
            assertTrue(set.due(noon + it, zone))
            set = set.requested("a", noon + it)
            assertFalse("One at a time", set.due(noon + it, zone))
            set = set.accepted(clip(noon + it).copy(kind = set.pending!!.kind))
        }
        assertEquals(setOf(AWAKE, ASLEEP, MUSIC), set.clips.map { it.kind }.toSet())
        assertFalse(set.due(noon + 11 * hour, zone))
        assertTrue("The next day starts at midnight", set.due(noon + 12 * hour, zone))
        assertFalse("A clock that was set back", set.due(noon - 24 * hour, zone))
    }

    @Test fun oneClipInFourIsAsleepAndOneHasMusic() {
        var set = empty
        repeat(MotionSet.MAX + 7) {
            set = set.requested("a", noon)
            set = set.accepted(clip(noon + it).copy(kind = set.pending!!.kind))
            if (it == 7) assertEquals(listOf(AWAKE, ASLEEP, MUSIC, AWAKE, AWAKE, ASLEEP, MUSIC, AWAKE), set.clips.map { clip -> clip.kind })
        }
        assertEquals(MotionSet.MAX / 4, set.clips.count { it.kind == ASLEEP })
        assertEquals(MotionSet.MAX / 4, set.clips.count { it.kind == MUSIC })
        val old = empty.accepted(clip(noon)).accepted(clip(noon + 1))
        assertEquals("A failed one is asked for again", ASLEEP, old.requested("a", noon).failed(noon).nextKind)
        assertEquals(MUSIC, old.accepted(clip(noon + 2).copy(kind = ASLEEP)).nextKind)
    }

    private fun made(set: MotionSet, at: Long, useful: Set<Motion.Kind> = CAMERA) = set.nextKind(useful).let { kind ->
        set.requested("a", at, kind = kind).accepted(clip(at).copy(kind = kind, scene = MotionSet.version(kind)))
    }

    @Test fun theCameraGetsOneClipForPhotosAndOneForVideos() {
        var set = empty
        repeat(MotionSet.INITIAL) { set = made(set, noon + it) }
        assertTrue(set.shots.isEmpty())
        assertFalse("Not while the camera is off", set.due(noon + hour, zone))
        for (kind in listOf(PHOTO, VIDEO)) {
            assertTrue(set.due(noon + hour, zone, useful = CAMERA))
            assertEquals(kind, set.nextKind(useful = CAMERA))
            assertEquals(AWAKE, set.nextKind(useful = emptySet()))
            set = made(set, noon + hour)
        }
        assertFalse(set.due(noon + hour, zone, useful = CAMERA))
        val shots = set.shots
        // The daily clips replace each other, but never these.
        repeat(MotionSet.MAX + 5) { set = made(set, noon + 2 * hour + it) }
        assertEquals(shots, set.shots)
        assertEquals(MotionSet.MAX, set.clips.size)
        assertTrue(set.clips.none { it.kind.camera })
        val again = clip(noon).copy(kind = PHOTO)
        assertEquals(setOf(shots[1], again), set.accepted(again).shots.toSet())
    }

    @Test fun theClipsForTheCameraStayAsLongAsTheLook() {
        val set = empty.accepted(clip(noon)).accepted(clip(noon + 1).copy(kind = PHOTO)).requested("a", noon, kind = VIDEO).failed(noon, inVain = true)
        set.save(folder.root)
        MotionSet.clean(folder.root, set.clips + set.shots)
        assertEquals(set, MotionSet.load(folder.root, "owner", look, false))
        assertTrue(set.shots.single().file.exists())
        assertNull(MotionSet.load(folder.root, "owner", MotionSet.Look("new", "8"), false))
        assertTrue(MotionSet.load(folder.root, "owner", look, true)!!.shots.isEmpty())
    }

    @Test fun aKindThatMuseCannotMakeIsGivenUp() {
        var set = empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) })
        fun ask() = set.requested("a", noon, kind = PHOTO)
        // Without a connection, Muse has not tried.
        repeat(5) { set = ask().failed(noon) }
        assertEquals(PHOTO, set.nextKind(useful = CAMERA))
        repeat(MotionSet.MAX_TRIES) { set = ask().let { asked -> (0..MotionSet.MAX_CORRECTIONS).fold(asked) { it, _ -> it.rejected(noon) } } }
        assertEquals(VIDEO, set.nextKind(useful = CAMERA))
        assertTrue(set.accepted(clip(noon).copy(kind = PHOTO)).tries.isEmpty())
    }

    @Test fun newDirectionsReplaceTheClipsForTheCamera() {
        val old = listOf(PHOTO, VIDEO).map { clip(noon).copy(kind = it) }
        val set = empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) }, shots = old)
        assertTrue(set.due(noon, zone, useful = CAMERA))
        val next = made(set, noon + 1)
        assertEquals("The old one stays until the new one is there", VIDEO, next.nextKind(useful = CAMERA))
        assertEquals(old[1], next.shots.single { it.kind == VIDEO })
        val done = made(next, noon + 2)
        assertTrue(done.shots.none { it in old })
        assertFalse(done.due(noon + 2, zone, useful = CAMERA))
    }

    @Test fun theUserCanHaveOneClipForTheCameraMadeAnew() {
        val old = listOf(PHOTO, VIDEO).map { clip(noon).copy(kind = it, scene = MotionSet.version(it)) }
        val rest = empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) }, shots = old)
        assertFalse(rest.due(noon, zone, useful = CAMERA))
        val set = rest.failed(noon).remake(VIDEO)
        assertTrue("At once", set.due(noon, zone, useful = CAMERA))
        assertEquals(VIDEO, set.nextKind(useful = CAMERA))
        assertEquals(old, set.shots)
        set.save(folder.root)
        assertEquals(set, MotionSet.load(folder.root, "owner", look, false))
        val done = made(set, noon + 1)
        assertEquals(old[0], done.shots.single { it.kind == PHOTO })
        assertFalse(old[1] in done.shots)
        assertFalse(done.due(noon + 1, zone, useful = CAMERA))
        // One press is one request when Muse does not deliver, and then the button can be pressed again.
        val failing = set.requested("a", noon, kind = VIDEO).missed(noon)
        assertTrue(failing.remakes.isEmpty())
        assertEquals(VIDEO, failing.remake(VIDEO).nextKind(useful = CAMERA))
    }

    @Test fun aDeletedClipIsMadeOnlyWhenTheUserAsks() {
        val all = CAMERA + RINGING + ON_PHONE
        var set = empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) })
        repeat(4) { set = made(set, noon, all) }
        assertEquals(all, set.shots.map { it.kind }.toSet())
        assertFalse(set.due(noon, zone, all))
        val gone = set.remove(RINGING)
        assertEquals(all - RINGING, gone.shots.map { it.kind }.toSet())
        assertFalse(gone.due(noon, zone, all))
        gone.save(folder.root)
        assertEquals(gone, MotionSet.load(folder.root, "owner", look, false))
        assertEquals("Also on another background", setOf(RINGING), MotionSet.load(folder.root, "owner", look, true)!!.removed)
        assertEquals("And for another avatar", setOf(RINGING), MotionSet.restart(folder.root, "owner", MotionSet.Look("new", "8"), "new", false).removed)
        assertTrue(MotionSet.restart(folder.root, "other", look, "new", false).removed.isEmpty())
        val wanted = gone.remake(RINGING)
        assertEquals(RINGING, wanted.nextKind(all))
        val back = made(wanted, noon + 1, all)
        assertTrue(back.removed.isEmpty())
        assertFalse(back.due(noon + 1, zone, all))
        // One that Muse is making comes, but one that took too long does not come back by itself.
        val making = set.requested("b", noon + 1, kind = RINGING).remove(RINGING)
        assertNotNull(making.request("b"))
        assertTrue(making.accepted(clip(noon + 2).copy(kind = RINGING), "b").removed.isEmpty())
        assertNull(set.requested("b", noon + 1, kind = RINGING).missed(noon + 2).remove(RINGING).request("b"))
    }

    /** Counts what the device sends in a year in which Muse makes no clip. */
    @Test fun aLimitOfMuseDoesNotLeadToManyRequests() {
        val all = CAMERA + RINGING + ON_PHONE
        val year = 365 * 24
        for (first in listOf(empty, empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) }))) {
            var set = first
            val sent = mutableListOf<Int>()
            for (at in 0..year) {
                val now = noon + at * hour
                // The app restarts each hour, and the background changes now and then.
                set.save(folder.root)
                set = MotionSet.load(folder.root, "owner", look, black = at / 50 % 2 == 1)!!
                if (set.overdue(now)) set = set.missed(now)
                if (set.due(now, zone, all)) {
                    sent += at
                    set = set.requested("r$at", now, kind = set.nextKind(all))
                }
            }
            assertEquals("$sent", 2, sent.size)
            assertTrue(sent[1] - sent[0] >= 7 * 24)
            assertEquals(MotionSet.STOPPED, set.pausedUntilMs)
            val late = noon + year * hour
            // The user can ask for one, and only that one is sent.
            val asked = set.remake(PHOTO).remake(VIDEO)
            assertTrue(asked.due(late, zone, all))
            assertFalse(asked.requested("x", late, kind = asked.nextKind(all)).missed(late).due(late + 30 * 24 * hour, zone, all))
            val back = asked.requested("x", late, kind = PHOTO).accepted(clip(late).copy(kind = PHOTO), "x")
            assertEquals(0L, back.pausedUntilMs)
            assertTrue(set.resumed().due(late, zone, all))
        }
    }

    @Test fun aClipFromBeforeTheLimitIsTakenAndTheBreakGoesOn() {
        val told = empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) }).requested("a", noon, kind = RINGING).missed(noon + 1, limited = true)
        assertNotNull(told.request("a"))
        val taken = told.accepted(clip(noon + 2).copy(kind = RINGING), "a")
        assertEquals(RINGING, taken.shots.single().kind)
        assertFalse(taken.due(noon + 24 * hour, zone, setOf(RINGING, ON_PHONE)))
        // One that was asked for after that shows that the limit is over.
        assertEquals(0L, taken.requested("b", noon + hour, kind = PHOTO).accepted(clip(noon + 2 * hour).copy(kind = PHOTO), "b").pausedUntilMs)
    }

    @Test fun museIsAskedOnceADayWhetherTheLimitIsOver() {
        val day = 24 * hour
        val told = empty.requested("a", noon).missed(noon, limited = true)
        assertFalse(told.questionDue(noon + day - 1))
        assertTrue(told.questionDue(noon + day))
        val asked = told.asked("q", noon + day)
        asked.save(folder.root)
        assertEquals(asked, MotionSet.load(folder.root, "owner", look, false))
        assertFalse("No answer", asked.questionDue(noon + day + 23 * hour))
        assertTrue("Paid for more", asked.answered(noon + day, ready = true).due(noon + day, zone))
        val still = asked.answered(noon + day, ready = false, untilMs = noon + 3 * day)
        assertFalse(still.due(noon + 3 * day - 1, zone))
        assertTrue(still.due(noon + 3 * day, zone))
        assertEquals("A wrong date", noon + 15 * day, asked.answered(noon + day, ready = false, untilMs = noon + 400 * day).pausedUntilMs)
        val stopped = empty.requested("a", noon).missed(noon).requested("b", noon).missed(noon)
        assertFalse(stopped.questionDue(noon + 30 * day))
    }

    /** As on the first device: a clip was refused by the old check, and Muse is at its limit. */
    @Test fun aClipThatMuseHasMadeComesFirstAndTheLimitHolds() {
        val all = CAMERA + RINGING + ON_PHONE
        val shots = listOf(PHOTO, VIDEO).map { clip(noon).copy(kind = it, scene = "2") }
        empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) }, shots = shots, tries = mapOf(RINGING to 1), failures = 1, retryAtMs = noon + hour).save(folder.root)
        val file = File(folder.root, "motions.json")
        file.writeText(org.json.JSONObject(file.readText()).apply { remove("misses"); remove("flaws") }.toString())
        val now = noon + 2 * hour
        var set = MotionSet.load(folder.root, "owner", look, false)!!.resumed()
        assertTrue(set.due(now, zone, all))
        assertEquals(RINGING, set.nextKind(all))
        val asked = set.requested("a", now, kind = RINGING, scene = "1")
        assertFalse("Only once", asked.missed(now).due(now + 24 * hour, zone, all))
        set = asked.accepted(clip(now).copy(kind = RINGING, scene = "1"), "a")
        assertFalse("Muse is still at its limit", set.due(now, zone, all))
        assertTrue("So a question comes before any other clip", set.questionDue(now))
        assertEquals("The present clip plays on", shots[1], set.shots.single { it.kind == VIDEO })
        set = set.asked("q", now).answered(now, ready = true)
        assertEquals("What is not there comes before a new version", ON_PHONE, set.nextKind(all))
        set = made(set, now, all)
        assertEquals(VIDEO, set.nextKind(all))
        assertFalse(made(set, now, all).due(now, zone, all))
    }

    @Test fun changingTheBackgroundDoesNotAskAtOnceAgain() {
        val set = empty.requested("a", noon).withBackground(true).withBackground(false)
        assertFalse(set.due(noon + hour - 1, zone))
        assertTrue(set.due(noon + hour, zone))
    }

    @Test fun anOlderRecordOfMissingClipsStartsABreak() {
        val set = empty.copy(clips = List(MotionSet.INITIAL) { clip(noon) }, late = listOf(MotionSet.Request("a", noon, kind = RINGING)), tries = mapOf(RINGING to 1))
        set.save(folder.root)
        val file = File(folder.root, "motions.json")
        file.writeText(org.json.JSONObject(file.readText()).apply { remove("misses") }.toString())
        assertFalse(MotionSet.load(folder.root, "owner", look, false)!!.due(noon + 24 * hour, zone, setOf(RINGING)))
    }

    @Test fun aClipThatTookTooLongIsStillTaken() {
        val sent = empty.requested("a", noon, kind = PHOTO)
        assertFalse(sent.overdue(noon + 2 * hour))
        assertTrue(sent.overdue(noon + 4 * hour))
        var set = sent.missed(noon + 4 * hour)
        assertNull(set.pending)
        assertEquals(1, set.misses)
        set.save(folder.root)
        assertEquals(set, MotionSet.load(folder.root, "owner", look, false))
        val photo = clip(noon + 5 * hour).copy(kind = PHOTO)
        // The next request for the same clip is done, too.
        val both = set.requested("b", noon + 5 * hour - 1, kind = PHOTO).accepted(photo, "a")
        assertEquals(listOf(photo), both.shots)
        assertNull(both.pending)
        assertNull(both.request("a"))
        assertNull(both.request("b"))
        // Another request goes on.
        val other = set.requested("c", noon + 5 * hour, kind = AWAKE).accepted(photo, "a")
        assertEquals("c", other.pending?.id)
        // The second request brought it first.
        assertNull(set.requested("b", noon + 4 * hour, kind = PHOTO).accepted(photo, "b").request("a"))
        // Muse may correct this one, too.
        repeat(MotionSet.MAX_CORRECTIONS) { set = set.rejected(noon, "a") }
        assertNotNull(set.request("a"))
        assertNull(set.rejected(noon, "a").request("a"))
    }

    @Test fun musicComesBeforeSleep() {
        val awake = clip(noon)
        val sleeping = clip(noon + 1).copy(kind = ASLEEP)
        val music = clip(noon + 2).copy(kind = MUSIC)
        val all = listOf(awake, sleeping, music)
        assertEquals(AWAKE, Motion.wanted(all, playing = false, paused = false, rested = false))
        assertEquals(ASLEEP, Motion.wanted(all, playing = false, paused = false, rested = true))
        assertEquals(MUSIC, Motion.wanted(all, playing = true, paused = false, rested = false))
        assertEquals(MUSIC, Motion.wanted(all, playing = true, paused = false, rested = true))
        assertEquals("Paused, but still on the screen", AWAKE, Motion.wanted(all, playing = false, paused = true, rested = true))
        assertEquals("No sleep while music plays", AWAKE, Motion.wanted(all - music, playing = true, paused = false, rested = true))
        assertEquals(AWAKE, Motion.wanted(listOf(awake, music), playing = false, paused = false, rested = true))
    }

    @Test fun onlyClipsOfOneKindTakeTurns() {
        val awake = clip(noon)
        val sleeping = List(2) { clip(noon + 1 + it).copy(kind = ASLEEP) }
        val music = clip(noon + 3).copy(kind = MUSIC)
        val all = sleeping + awake + music
        repeat(50) {
            assertEquals(awake, Motion.next(all, null, AWAKE))
            assertNull(Motion.next(all, awake, AWAKE))
            assertTrue(Motion.next(all, sleeping[0], AWAKE) in listOf(null, awake))
            assertEquals(sleeping[1], Motion.next(all, sleeping[0], ASLEEP))
            assertEquals(ASLEEP, Motion.next(all, awake, ASLEEP)!!.kind)
            assertEquals("The only one stays", music, Motion.next(all, music, MUSIC))
        }
        assertNull(Motion.next(emptyList(), null, AWAKE))
    }

    @Test fun clipsSavedBeforeThereWasMusicKeepTheirKind() {
        val clips = listOf(clip(noon), clip(noon + 1))
        empty.copy(clips = clips).save(folder.root)
        val file = File(folder.root, "motions.json")
        val data = org.json.JSONObject(file.readText())
        data.getJSONArray("clips").getJSONObject(0).remove("kind")
        data.getJSONArray("clips").getJSONObject(1).apply { remove("kind") }.put("asleep", true)
        file.writeText(data.toString())
        assertEquals(listOf(AWAKE, ASLEEP), MotionSet.load(folder.root, "owner", look, false)!!.clips.map { it.kind })
    }

    /** The lists as they are in the app. */
    private fun ideas(folder: String, name: String) = File("src/main/res/$folder/strings.xml").readText()
        .substringAfter("name=\"motion_$name\">").substringBefore("</string-array>")
        .let { Regex("<item>(.*)</item>").findAll(it).map { row -> row.groupValues[1] }.toList() }

    private fun scenes(folder: String) = MotionScenes(ideas(folder, "gestures"), ideas(folder, "postures"),
        ideas(folder, "props"), ideas(folder, "moods"), ideas(folder, "sleeping"), ideas(folder, "bedding"),
        ideas(folder, "music_gestures"), ideas(folder, "music_props"),
        ideas(folder, "earwear"), ideas(folder, "earwear_colors"))

    @Test fun anIdeaMayComeFromTheUser() {
        assertNull(MotionScenes.custom(null, " ", "", "any"))
        assertEquals(MotionScenes.Scene("", "jumping", null, null), MotionScenes.custom(" jumping ", null, null, "any"))
        assertEquals(MotionScenes.Scene("", "any", "a hat", "proud"), MotionScenes.custom(null, "a hat", "proud", "any"))
        assertEquals(MUSIC, empty.requested("a", noon, kind = MUSIC).pending!!.kind)
    }

    @Test fun mostClipsWithMusicShowHeadphones() {
        val scenes = scenes("values")
        val random = kotlin.random.Random(1)
        val worn = List(2000) { scenes.roll(MUSIC, emptySet(), random).earwear }
        assertTrue(worn.count { it != null } in 1500..1700)
        assertTrue(worn.filterNotNull().toSet().size > 50)
        for (kind in listOf(AWAKE, ASLEEP)) assertTrue(List(200) { scenes.roll(kind, emptySet(), random) }.all { it.earwear == null })
        val pose = MotionScenes.Scene("", "jumping")
        val own = pose.copy(prop = "a guitar")
        assertTrue(List(2000) { scenes.complete(MUSIC, pose, random) }.count { it.earwear != null } in 1500..1700)
        repeat(200) { assertEquals(own, scenes.complete(MUSIC, own, random)) }
        assertEquals(pose, scenes.complete(AWAKE, pose, random))
    }

    @Test fun keptClipsDoNotRepeatAnIdea() {
        val scenes = scenes("values-ja")
        repeat(20) {
            var set = empty
            repeat(2 * MotionSet.MAX) {
                val scene = scenes.roll(set.nextKind, set.clips.map { clip -> clip.scene }.toSet())
                assertEquals(set.nextKind == ASLEEP, scene.key.startsWith("sleep:"))
                assertEquals(set.nextKind == MUSIC, scene.key.startsWith("music"))
                set = set.requested("a", noon, scene.key)
                set = set.accepted(clip(noon + it).copy(kind = set.pending!!.kind, scene = set.pending!!.scene))
                assertEquals(set.clips.size, set.clips.map { clip -> clip.scene }.toSet().size)
            }
        }
        val used = ideas("values-ja", "sleeping").indices.map { "sleep:$it" }.toSet()
        assertTrue("All are taken", scenes.roll(ASLEEP, used).key in used)
    }

    @Test fun ideasAreTheSameInBothLanguagesAndNameNoCharacter() {
        for (name in listOf("gestures", "postures", "props", "moods", "sleeping", "bedding", "music_gestures", "music_props", "earwear", "earwear_colors")) {
            assertTrue(ideas("values", name).isNotEmpty())
            assertEquals(name, ideas("values", name).size, ideas("values-ja", name).size)
            assertTrue((ideas("values-ja", name) + ideas("values", name)).none { "もふこ" in it || "mofuko" in it.lowercase() })
        }
    }

    @Test fun theMarkForSleepIsSaved() {
        val set = empty.accepted(clip(noon)).accepted(clip(noon + 1).copy(kind = ASLEEP, scene = "sleep:3"))
            .copy(pending = MotionSet.Request("a", noon, 0, MUSIC, "music:4"))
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
        set = set.requested("b", noon).failed(noon)
        assertFalse(set.due(noon + 2 * hour - 1, zone))
        assertTrue(set.due(noon + 2 * hour, zone))
        set = set.requested("c", noon).failed(noon)
        assertFalse("A break after the third one", set.due(noon + MotionSet.WEEK_MS - 1, zone))
        assertTrue(set.due(noon + MotionSet.WEEK_MS, zone))
        assertEquals(0, set.accepted(clip(noon)).failures)
    }

    @Test fun resultsAreListedInTheDiagnostics() {
        for (event in listOf("requested", "ok", "rejected", "not_sent", "not_delivered", "storage_low", "limit", "limit_asked", "limit_over", "limit_unknown", "rejected_loop")) {
            assertEquals("echo_muse.standby.add_motion $event", CallDiagnostics.message(StandbyMotions.COMMAND, event))
        }
    }

    @Test fun museMayCorrectAClip() {
        var set = empty.requested("a", noon, kind = RINGING)
        repeat(MotionSet.MAX_CORRECTIONS) {
            set = set.rejected(noon, flaw = "too long")
            assertEquals("a", set.pending?.id)
        }
        set = set.rejected(noon, flaw = "too long")
        assertNull(set.pending)
        assertFalse(set.due(noon, zone))
        assertEquals("too long", set.flaws[RINGING])
        set.save(folder.root)
        assertEquals(set, MotionSet.load(folder.root, "owner", look, false))
        assertNotNull("A corrected one may come later", set.request("a"))
        assertTrue(set.accepted(clip(noon).copy(kind = RINGING), "a").flaws.isEmpty())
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
        // The wait after the failure goes on.
        val black = MotionSet.load(folder.root, "owner", look, true)!!
        assertEquals(MotionSet("owner", look, "thread", true, failures = 1, retryAtMs = noon + hour), black)
        assertTrue(black.due(noon + hour, zone))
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

    @Test fun clipsForTheCameraHaveTheirOwnLength() {
        fun problem(kind: Motion.Kind, ms: Long) = MotionCheck.videoProblem(MotionCheck.Video("video/avc", 720, 720, ms), kind)
        assertNull(problem(PHOTO, 8_000))
        assertNotNull("Too short for the countdown and the photo", problem(PHOTO, 5_000))
        assertNull(problem(VIDEO, 10_000))
        assertNotNull(problem(VIDEO, 8_000))
        assertNotNull(problem(VIDEO, 20_000))
        val still = character()
        assertTrue("A gap below", MotionCheck.frameProblem(listOf(still, still), kind = PHOTO)!!.text.contains("bottom edge"))
        val closeUp = character(scale = 1.8f, dy = 60)
        assertNull("They do not repeat", MotionCheck.frameProblem(listOf(closeUp, character(scale = 1.8f, dy = 80)), kind = PHOTO))
        assertNotNull(MotionCheck.frameProblem(listOf(closeUp, still), kind = PHOTO))
        assertNotNull(MotionCheck.frameProblem(listOf(character(dx = 100)), kind = PHOTO))
    }

    @Test fun clipsForThePhoneRepeatAndReachTheBottom() {
        val closeUp = character(scale = 1.8f, dy = 60)
        for (kind in listOf(RINGING, ON_PHONE)) {
            assertNull(MotionCheck.frameProblem(listOf(closeUp, closeUp), kind = kind))
            assertTrue(MotionCheck.frameProblem(listOf(closeUp, character(scale = 1.8f, dy = 130)), kind = kind)!!.text.contains("last frame"))
            assertTrue(MotionCheck.frameProblem(listOf(character(), character()), kind = kind)!!.text.contains("bottom edge"))
        }
    }

    @Test fun framesNeedAWhiteBackgroundAndALoop() {
        val still = character()
        assertNull(MotionCheck.frameProblem(listOf(still, character(dy = 12), still)))
        assertTrue(MotionCheck.frameProblem(listOf(still, character(background = 0xFFF4F4F4.toInt()), still))!!.text.contains("white"))
        assertTrue("Cut off at the side", MotionCheck.frameProblem(listOf(still, character(dx = 100), still))!!.text.contains("sides"))
        val closeUp = character(scale = 1.8f, dy = 60)
        assertNull("Cut off at the bottom", MotionCheck.frameProblem(listOf(closeUp, closeUp)))
        assertTrue(MotionCheck.frameProblem(listOf(still, still, character(dy = 30)))!!.text.contains("last frame"))
    }

    @Test fun aBlackBackgroundIsCheckedInsteadOfAWhiteOne() {
        val still = character(background = 0xFF020202.toInt())
        assertNull(MotionCheck.frameProblem(listOf(still, still), black = true))
        assertTrue(MotionCheck.frameProblem(listOf(character(), character()), black = true)!!.text.contains("#000000"))
        assertTrue(MotionCheck.frameProblem(listOf(still, still))!!.text.contains("#FFFFFF"))
        assertTrue(MotionCheck.frameProblem(listOf(character(dx = 100, background = 0xFF000000.toInt())), black = true)!!.text.contains("sides"))
    }
}
