package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatPicturesTest {
    private fun event(name: String, payload: String) =
        JSONObject().put("type", "event").put("event", name).put("payload", JSONObject(payload))

    private fun card(data: String, kind: String = "image") =
        event("delta.presentation", """{"message_id":"m1","kind":"$kind","data":$data}""")

    private fun find(event: JSONObject) = ChatPicture.inEvent(event).map { it.address to it.web }
    private fun text(text: String) = ChatPicture.inText("m1", text).map { it.address to it.web }

    @Test fun findsFilesInCards() {
        val path = "workspace/your_files/cat.png"
        for (data in listOf(
            """{"images":[{"mime":"image/png","path":"sandbox://$path"}]}""",
            """{"image":{"path":"sandbox:/$path","url":"https://example.com/x"}}""",
            """{"images":[{"mime":"image/png","url":"https://example.com/x","variants":{"large":{"path":"sandbox://$path"}}}]}""",
            """{"files":[{"path":"$path"}]}""",
        )) assertEquals(data, listOf(path to false), find(card(data)))
    }

    @Test fun findsEveryPictureOfACard() {
        assertEquals(
            listOf("workspace/a.png" to false, "workspace/b.png" to false),
            find(card("""{"images":[{"path":"sandbox://workspace/a.png"},{"path":"sandbox://workspace/b.png"}]}""")),
        )
        assertEquals(
            listOf("https://img.example.com/a" to true, "https://img.example.com/b" to true),
            find(card("""{"images":[{"url":"https://img.example.com/a"},"https://img.example.com/b"]}""")),
        )
    }

    @Test fun findsWebPicturesInCards() {
        val page = "https://example.com/news/1"
        val image = "https://img.example.com/a"
        assertEquals(listOf(page to true), find(card("""{"url":"$page","fallback_text":"$page"}""", "external_link")))
        assertEquals(listOf(image to true), find(card("""{"url":"$page","thumbnail_url":"$image"}""", "external_link")))
        assertEquals(listOf(image to true), find(card("""{"images":[{"mime":"image/png","url":"$image"}]}""")))
        val inMessage = event("delta.message_done", """{"message_id":"m1","presentations":[{"kind":"external_link","data":{"url":"$page"}}]}""")
        assertEquals(listOf(page to true), find(inMessage))
    }

    @Test fun ignoresOtherCardsAndUserMessages() {
        for (event in listOf(
            card("""{"videos":[{"mime":"video/mp4","path":"sandbox://workspace/a.mp4","image":"sandbox://workspace/a.png"}]}"""),
            card("""{"file":{"path":"sandbox://workspace/a.txt"}}""", "file"),
            card("""{"current_site":"https://example.com","image":"https://example.com/a.png"}""", "browser_task"),
            card("""{"url":"javascript:alert(1)"}""", "external_link"),
            event("message.user", """{"presentations":[{"kind":"external_link","data":{"url":"https://example.com"}}]}"""),
            event("message.assistant", """{"role":"user","images":[{"path":"sandbox://workspace/a.png"}]}"""),
            event("delta.text_append", """{"text":"![a](https://example.com/a.png)"}"""),
        )) assertEquals(event.toString(), emptyList<Any>(), find(event))
    }

    @Test fun findsPicturesInTheTextOfAReply() {
        val image = "https://img.example.com/topics/a.jpg?w=1200"
        assertEquals(listOf(image to true), text("Here it is.\n\n![title]($image)\n\nMore text."))
        assertEquals(listOf("https://img.example.com/x" to true), text("![title](https://img.example.com/x \"caption\")"))
        assertEquals(listOf(image to true), text("See [title]($image) in the text."))
        assertEquals(listOf("https://example.com/a_(b)" to true), text("Look:\n[title](https://example.com/a_(b))\nEnd"))
        assertEquals(listOf("https://example.com/news" to true), text("Look:\n\nhttps://example.com/news\n"))
        assertEquals(listOf("workspace/cat.jpg" to false), text("Here: ![cat](sandbox://workspace/cat.jpg)"))
        // A link within a sentence is a reference, not a card.
        assertEquals(emptyList<Any>(), text("According to [a page](https://example.com/news), yes."))
        assertEquals(
            "in the order of the text",
            listOf("https://img.example.com/1.png" to true, "a.png" to false, "https://img.example.com/2" to true, "https://img.example.com/3.jpg" to true),
            text("https://img.example.com/1.png\n![a](a.png)\n![b](https://img.example.com/2)\n[c](https://img.example.com/3.jpg)"),
        )
        // Pictures come before pages, and a long list is cut.
        assertEquals(image, text("https://example.com/1\nhttps://example.com/2\n![t]($image)\nhttps://example.com/3").first().first)
        assertEquals(1, text("https://example.com/1\n![t]($image)").size)
        assertEquals(8, text((1..9).joinToString("\n") { "https://example.com/$it" }).size)
    }

    @Test fun theSamePictureIsNewOnlyInAnotherMessage() {
        val inCard = ChatPicture.inEvent(card("""{"image":{"path":"sandbox://workspace/a.png"}}""")).single()
        val inText = ChatPicture.inText("assistant-msg-m1", "![a](sandbox://workspace/a.png)").single()
        assertEquals(inCard.key, inText.key)
        assertNotEquals(inCard.key, inCard.copy(messageId = "m2").key)
    }

    @Test fun diagnosticsNeverContainValues() {
        val event = event(
            "delta.presentation",
            """{"kind":"secret","display_text":"private","data":{"url":"https://example.com/private","Private Name":1,"list":[{"ok":true}]}}""",
        )
        assertEquals(
            listOf("card other {data:{key:number,list:[{ok:boolean}],url:https},display_text:text,kind:text}"),
            ChatPicture.shapes(event),
        )
        assertEquals(
            "text {markdown_image:1,image_address:1,link_line:1,link:2,vm_file:0}",
            ChatPicture.textShape("private ![private](https://example.com/private.png)\nhttps://example.com/private"),
        )
        assertNull(ChatPicture.textShape("no links"))
        assertEquals("chat.picture other", CallDiagnostics.message(ChatPictures.OPERATION, "https://example.com"))
    }

    @Test fun workOrLoadingKeepsTheCall() {
        val work = ChatWork()
        assertFalse(work.hold(false))
        assertTrue(work.hold(true))
    }

    @Test fun theChatCanHaveWordsForAPicture() {
        fun words(text: String) = ChatPicture.inText("m1", text).map { it.caption }
        assertEquals(listOf("夕暮れの湖"), words("![夕暮れの湖](https://img.example.com/a.jpg)"))
        assertEquals(listOf("猫"), words("Here: ![猫](sandbox://workspace/cat.jpg)"))
        assertEquals(listOf("ねこ"), words("Here: ![ねこ](workspace/cat.jpg)"))
        assertEquals(listOf("A page"), words("- [A page](https://example.com/1)"))
        assertEquals(listOf(""), words("https://img.example.com/a.jpg"))
        assertEquals("a file name says nothing", listOf(""), words("![a.jpg](https://img.example.com/a.jpg)"))
        fun inCard(data: String) = ChatPicture.inEvent(card(data)).map { it.caption }
        assertEquals(listOf("A cat"), inCard("""{"images":[{"path":"sandbox://workspace/a.png","alt":"A cat"}],"title":"Site"}"""))
        assertEquals(listOf("Site"), inCard("""{"images":[{"path":"sandbox://workspace/a.png"}],"title":"Site"}"""))
        assertEquals(listOf("", ""), inCard("""{"images":[{"path":"sandbox://workspace/a.png"},{"path":"sandbox://workspace/b.png"}],"title":"Site"}"""))
    }

    private class Screen(make: (ChatPicture) -> Drawable = { MusePicturesTest.Picture() }) {
        val shown = mutableListOf<String>()
        val byAddress = mutableMapOf<Drawable, String>()
        var turn = ChatPictures.Turn(1, true)
        @Volatile var command = false
        /** Pictures named slow wait for it. */
        var loading: CompletableDeferred<Unit>? = null
        /** Muse speaks after so many looks at the phase. */
        @Volatile var quietTicks = 1
        @Volatile var sounds = 0
        @Volatile var otherSound = false
        @Volatile var replacing = false
        @Volatile var now = 0L
        @Volatile var progress = ReplyProgress()
        @Volatile var current: Drawable? = null
        private fun place(next: Drawable): Boolean {
            current = next
            return shown.add(byAddress.getValue(next).substringAfterLast('/'))
        }
        val pictures = ChatPictures(
            threadId = null,
            load = { picture ->
                loading?.takeIf { "slow" in picture.address }?.await()
                if ("bad" in picture.address) throw CommandFailure("no_image", "none")
                ChatPictures.Loaded(make(picture).also { byAddress[it] = picture.address }, picture.address.removeSuffix("-copy").hashCode())
            },
            isNew = { true },
            turn = { turn },
            commandLoading = { command },
            phase = { if (quietTicks-- > 0) CallPhase.THINKING else CallPhase.SPEAKING },
            soundFirst = { otherSound },
            show = { place(it) },
            isShown = { it === current },
            swap = { old, next -> old === current && place(next) },
            progress = { progress },
            swapped = { sounds++ },
            replacing = { replacing = it },
            clock = { now },
        )
    }

    private fun link(name: String) = card("""{"url":"https://example.com/$name"}""", "external_link")

    @Test fun theUsableCardsOfAReplyFollowOneAnother() = runBlocking<Unit> {
        val screen = Screen()
        for (name in listOf("bad", "one", "one-copy", "two")) screen.pictures.feed(link(name))
        val job = launch { screen.pictures.run() }
        delay(300)
        assertEquals(listOf("one"), screen.shown)
        screen.progress = ReplyProgress(1, speaking = true, spokenMs = 5_000, leftMs = 5_000)
        screen.now = 5_000
        delay(300)
        assertEquals("the same picture is shown once", listOf("one", "two"), screen.shown)
        assertEquals("the second one has a sound, too", 1, screen.sounds)
        job.cancel()
    }

    @Test fun noPictureFollowsOneThatIsGone() = runBlocking<Unit> {
        val screen = Screen()
        for (name in listOf("one", "two")) screen.pictures.feed(link(name))
        val job = launch { screen.pictures.run() }
        delay(300)
        screen.current = null
        screen.now = 20_000
        delay(300)
        job.cancel()
        assertEquals(listOf("one"), screen.shown)
    }

    private class Photo(override var caption: String) : Drawable(), PhotoCard {
        override var album: List<PhotoCard> = listOf(this)
        override var touched = false
        override fun draw(canvas: android.graphics.Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: android.graphics.ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    @Test fun thePhotosChangeUntilTheUserTouchesOne() = runBlocking<Unit> {
        PhotoCards.buttons = true
        try {
            photosWithTouches()
        } finally {
            PhotoCards.buttons = false
        }
    }

    private suspend fun photosWithTouches() = coroutineScope {
        for (touch in listOf(false, true)) {
            val screen = Screen { Photo(it.caption) }
            for (name in listOf("one", "two", "three")) screen.pictures.feed(link(name))
            val job = launch { screen.pictures.run() }
            delay(300)
            val photos = screen.byAddress.entries.associate { it.value.substringAfterLast('/') to it.key }
            assertEquals(3, (photos["one"] as Photo).album.size)
            if (touch) {
                PhotoCards.touch(photos["one"])
                assertTrue(screen.pictures.choose(photos.getValue("two")))
                assertFalse("not one of them", screen.pictures.choose(MusePicturesTest.Picture()))
            }
            // The length of the reply is unknown, so each has 8 seconds.
            screen.now = 8_000
            screen.progress = ReplyProgress(1, speaking = true, spokenMs = 8_000)
            delay(300)
            assertEquals(listOf("one", "two"), screen.shown)
            screen.now = 16_000
            screen.progress = ReplyProgress(1, speaking = true, spokenMs = 16_000)
            delay(300)
            assertEquals(if (touch) listOf("one", "two") else listOf("one", "two", "three"), screen.shown)
            screen.current = null
            assertFalse("it is gone", screen.pictures.choose(photos.getValue("one")))
            job.cancel()
        }
    }

    /** Goes as a finger does. Returns what is there then, or null if nothing is on that side. */
    private fun Screen.swipe(onward: Boolean): String? {
        val from = current!!
        val to = pictures.beside(from, onward) ?: return null
        assertTrue(pictures.goBeside(from, to))
        return byAddress.getValue(current!!).substringAfterLast('/')
    }

    @Test fun theUserGoesThroughWhatMuseHasShown() = runBlocking<Unit> {
        val screen = Screen { Photo(it.caption) }
        val start = MusePicturesTest.Picture().also { screen.byAddress[it] = "start"; screen.current = it }
        screen.pictures.begin(start)
        for (name in listOf("one", "two", "three")) screen.pictures.feed(link(name))
        val job = launch { screen.pictures.run() }
        delay(300)
        assertEquals(listOf("one"), screen.shown)
        // Ahead to one that has not had its turn. It has its 8 seconds, and then the rest follows.
        screen.now = 5_000
        assertEquals("two", screen.swipe(onward = true))
        screen.now = 12_000
        delay(250)
        assertEquals(listOf("one", "two"), screen.shown)
        assertEquals("start", listOf(screen.swipe(false), screen.swipe(false)).last())
        assertNull(screen.swipe(false))
        screen.now = 19_000
        delay(250)
        assertEquals("the one that the user went to stays", start, screen.current)
        assertTrue(screen.pictures.unseen)
        screen.now = 20_000
        delay(250)
        assertEquals("only what is new follows", "three", screen.shown.last())
        assertNull(screen.swipe(true))
        // All have been seen, so nothing follows, and the silence counts after 8 seconds.
        screen.now = 40_000
        delay(250)
        assertFalse(screen.pictures.unseen)
        assertEquals("two", screen.swipe(false))
        delay(250)
        assertTrue(screen.pictures.unseen)
        screen.now = 48_000
        delay(250)
        assertFalse(screen.pictures.unseen)
        screen.now = 90_000
        delay(250)
        assertEquals("two", screen.shown.last())
        // A page that the user opened belongs to its card.
        screen.current = MusePicturesTest.Picture()
        assertEquals("three", screen.swipe(true))
        assertEquals("two", screen.swipe(false))
        // A new one of the next reply comes at once, also while the user looks at an earlier one.
        screen.now = 91_000
        screen.turn = ChatPictures.Turn(2, true)
        screen.quietTicks = 1
        screen.pictures.feed(link("four"))
        delay(300)
        assertEquals("four", screen.shown.last())
        assertEquals(listOf("three", "two", "one", "start", null), List(5) { screen.swipe(false) })
        assertEquals(listOf("one", "two", "three", "four", null), List(5) { screen.swipe(true) })
        // Something else has come while the finger was there.
        val from = screen.current!!
        val to = screen.pictures.beside(from, onward = false)!!
        screen.current = start
        assertFalse(screen.pictures.goBeside(from, to))
        job.cancel()
    }

    @Test fun museCanGiveTheWordsBeforeOrAfterThePictures() = runBlocking<Unit> {
        val screen = Screen { Photo(it.caption) }
        screen.pictures.caption(mapOf("https://example.com/one" to "First"))
        for (name in listOf("one", "two")) screen.pictures.feed(link(name))
        val job = launch { screen.pictures.run() }
        delay(300)
        assertEquals("only the one that is there", 1, screen.pictures.caption(mapOf("https://example.com/two" to "Second", "https://example.com/x" to "None")))
        assertEquals(listOf("First", "Second"), (screen.current as Photo).album.map { it.caption })
        job.cancel()
    }

    private fun files(vararg names: String) =
        card(names.joinToString(",", """{"images":[""", "]}") { """{"path":"sandbox://workspace/$it.png"}""" })

    /** Sends the picture of a command, feeds [event] and lets two shares of a reply pass. */
    private suspend fun afterCommand(event: JSONObject, commandTurn: Int = 1, revealed: Boolean = false): List<String> = coroutineScope {
        val screen = Screen()
        val command = MusePicturesTest.Picture()
        screen.byAddress[command] = "command"
        screen.turn = ChatPictures.Turn(commandTurn, true)
        screen.pictures.command(ChatPictures.Loaded(command, "workspace/a.png".hashCode()))
        val job = launch(start = if (revealed) CoroutineStart.DEFAULT else CoroutineStart.LAZY) { screen.pictures.run() }
        if (revealed) delay(300)
        screen.turn = ChatPictures.Turn(1, true)
        screen.pictures.feed(event)
        screen.quietTicks = 1
        job.start()
        delay(300)
        for (at in listOf(10_000L, 20_000L)) {
            screen.progress = ReplyProgress(1, true, at, 30_000 - at)
            screen.now = at
            delay(300)
        }
        job.cancel()
        screen.shown
    }

    @Test fun picturesPostedTogetherReplaceTheOneOfTheCommand() = runBlocking<Unit> {
        assertEquals(listOf("a.png", "b.png", "c.png"), afterCommand(files("a", "b", "c")))
        assertEquals(listOf("command", "a.png", "b.png", "c.png"), afterCommand(files("a", "b", "c"), revealed = true))
    }

    @Test fun aSinglePictureFollowsTheOneOfTheCommandUnlessItIsTheSame() = runBlocking<Unit> {
        for (revealed in listOf(true, false)) {
            assertEquals(listOf("command"), afterCommand(files("a"), revealed = revealed))
            assertEquals(listOf("command", "b.png"), afterCommand(files("b"), revealed = revealed))
        }
    }

    @Test fun aCommandPictureOfAnEarlierTurnIsReplaced() = runBlocking<Unit> {
        assertEquals(listOf("b.png"), afterCommand(files("b"), commandTurn = 0))
    }

    @Test fun anotherCardAlsoWaitsForMuseAndForTheOtherSound() = runBlocking<Unit> {
        val screen = Screen()
        screen.quietTicks = Int.MAX_VALUE
        screen.otherSound = true
        val opened = mutableListOf<String>()
        screen.pictures.openCard { opened += "first" }
        screen.pictures.openCard { opened += "second" }
        val job = launch { screen.pictures.run() }
        delay(300)
        assertEquals("Muse works", emptyList<String>(), opened)
        screen.quietTicks = 0
        delay(300)
        assertEquals("the Enter key sounds", emptyList<String>(), opened)
        screen.otherSound = false
        delay(300)
        assertEquals(listOf("second"), opened)
        screen.quietTicks = Int.MAX_VALUE
        screen.pictures.openCard { opened += "old" }
        screen.turn = ChatPictures.Turn(2, true)
        delay(300)
        job.cancel()
        assertEquals("the user has moved on", listOf("second"), opened)
    }

    @Test fun picturesWaitUntilMuseSpeaks() = runBlocking<Unit> {
        val screen = Screen()
        screen.quietTicks = Int.MAX_VALUE
        screen.pictures.feed(link("one"))
        val job = launch { screen.pictures.run() }
        delay(300)
        assertEquals(emptyList<String>(), screen.shown)
        assertEquals("the shown picture stays until then", true, screen.replacing)
        screen.quietTicks = 0
        delay(300)
        job.cancel()
        assertEquals(listOf("one"), screen.shown)
        assertEquals(false, screen.replacing)
    }

    /** Lets a picture arrive during the work and Muse speak while the sound for that is played. */
    private suspend fun duringOtherSound(meanwhile: suspend Screen.() -> Unit): Screen = coroutineScope {
        val screen = Screen()
        screen.otherSound = true
        screen.pictures.feed(link("one"))
        val job = launch { screen.pictures.run() }
        delay(300)
        assertEquals(emptyList<String>(), screen.shown)
        assertEquals("the shown picture stays until then", true, screen.replacing)
        screen.meanwhile()
        delay(300)
        job.cancel()
        screen
    }

    @Test fun aPictureAppearsAfterTheSoundThatEndsTheWork() = runBlocking<Unit> {
        assertEquals(listOf("one"), duringOtherSound { otherSound = false }.shown)
    }

    @Test fun anotherPictureThatArrivesDuringTheOtherSoundFollows() = runBlocking<Unit> {
        val screen = duringOtherSound {
            pictures.feed(link("two"))
            delay(200)
            otherSound = false
            delay(300)
            progress = ReplyProgress(1, true, 10_000, 5_000)
            now = 10_000
            delay(200)
            assertEquals(listOf("one", "two"), shown)
            // The next page waits as well.
            pictures.feed(link("three"))
            otherSound = true
            progress = ReplyProgress(1, true, 30_000, 0)
            now = 30_000
            delay(300)
            assertEquals(listOf("one", "two"), shown)
            otherSound = false
        }
        assertEquals(listOf("one", "two", "three"), screen.shown)
    }

    @Test fun moreWorkDuringTheOtherSoundKeepsThePictureForTheNextWords() = runBlocking<Unit> {
        val screen = duringOtherSound {
            quietTicks = Int.MAX_VALUE
            delay(300)
            otherSound = false
            delay(300)
            assertEquals(emptyList<String>(), shown)
            quietTicks = 0
        }
        assertEquals(listOf("one"), screen.shown)
    }

    @Test fun theNextTurnDuringTheOtherSoundDropsThePicture() = runBlocking<Unit> {
        val screen = duringOtherSound {
            turn = ChatPictures.Turn(2, true)
            delay(200)
            otherSound = false
        }
        assertEquals(emptyList<String>(), screen.shown)
        assertEquals(false, screen.replacing)
    }

    @Test fun picturesWaitForACommandAndLeaveWithTheirTurn() = runBlocking<Unit> {
        for (sameTurn in listOf(true, false)) {
            val screen = Screen()
            screen.command = true
            screen.pictures.feed(link("card"))
            val job = launch { screen.pictures.run() }
            delay(300)
            assertEquals(emptyList<String>(), screen.shown)
            if (!sameTurn) screen.turn = ChatPictures.Turn(2, true)
            screen.command = false
            delay(400)
            job.cancel()
            assertEquals(if (sameTurn) listOf("card") else emptyList(), screen.shown)
        }
    }

    @Test fun findsPicturesInAStreamedReply() = runBlocking<Unit> {
        val screen = Screen()
        screen.pictures.feed(event("delta.text_append", """{"message_id":"m1","text":"![t](https://img.example.com/a"}""").put("seq", 1))
        screen.pictures.feed(event("delta.text_append", """{"message_id":"m1","text":".jpg)"}""").put("seq", 2))
        screen.pictures.feed(event("delta.message_done", """{"message_id":"m1"}""").put("seq", 3))
        withTimeoutOrNull(300) { screen.pictures.run() }
        assertEquals(listOf("a.jpg"), screen.shown)
    }

    private val start = event("delta.message_start", """{"message_id":"m1"}""")
    private fun done(vararg names: String) = event(
        "delta.message_done",
        JSONObject().put("message_id", "m1").put("display_text", names.joinToString("\n") { "Next:\n[$it](https://img.example.com/$it.jpg)" }).toString(),
    )

    /** Lets Muse speak for the time of [count] pictures. */
    private suspend fun Screen.speak(count: Int) {
        for (i in 1 until count) {
            progress = ReplyProgress(1, true, i * 10_000L, (count - i) * 10_000L)
            now += 10_000
            delay(300)
        }
    }

    @Test fun aCardThatArrivesBeforeTheTextAboveItIsShownAfterThePicturesOfTheText() = runBlocking<Unit> {
        for (id in listOf("m1", "c1")) {
            val screen = Screen()
            screen.pictures.feed(start)
            screen.pictures.feed(event("delta.presentation", """{"message_id":"$id","kind":"image","image_path":"last.png"}"""))
            val job = launch { screen.pictures.run() }
            delay(300)
            assertEquals("the text is not finished", emptyList<String>(), screen.shown)
            screen.pictures.feed(done("one", "two"))
            delay(300)
            screen.speak(3)
            job.cancel()
            assertEquals(id, listOf("one.jpg", "two.jpg", "last.png"), screen.shown)
        }
    }

    @Test fun aPictureWaitsForSlowOnesBeforeItOnlyForAWhile() = runBlocking<Unit> {
        for (late in listOf(true, false)) {
            val screen = Screen()
            screen.loading = CompletableDeferred()
            screen.pictures.feed(start)
            screen.pictures.feed(files("last"))
            screen.pictures.feed(done("slow", "two"))
            val job = launch { screen.pictures.run() }
            delay(300)
            assertEquals(emptyList<String>(), screen.shown)
            if (late) screen.now = 5_000
            delay(300)
            screen.progress = ReplyProgress(1, true, 0)
            screen.loading?.complete(Unit)
            delay(300)
            screen.speak(3)
            job.cancel()
            assertEquals((if (late) listOf("last.png") else emptyList()) + listOf("slow.jpg", "two.jpg", "last.png"), screen.shown)
        }
    }

    @Test fun thePictureOfACommandTakesItsPlaceInTheChat() = runBlocking<Unit> {
        val screen = Screen()
        val command = MusePicturesTest.Picture()
        screen.byAddress[command] = "command"
        screen.pictures.command(ChatPictures.Loaded(command, "workspace/last.png".hashCode()))
        screen.pictures.feed(start)
        screen.pictures.feed(files("last"))
        screen.pictures.feed(done("one", "two"))
        val job = launch { screen.pictures.run() }
        delay(300)
        screen.speak(3)
        job.cancel()
        assertEquals(listOf("one.jpg", "two.jpg", "command"), screen.shown)
    }
}
