package jp.nuits.echomuse.service

import jp.nuits.echomuse.BuildConfig
import jp.nuits.muse.audio.AndroidSoundPlayer
import jp.nuits.muse.audio.SoundPlayer
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.LinkSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.Closeable

class DeviceControlsTest {
    private val commands = listOf("echo_muse.audio.set_volume", "echo_muse.display.set_brightness")

    private fun dummyCommands() = EchoMuseRuntime.buildDeviceCommands(
        session = LinkSession(
            noiseHost = "localhost",
            vmId = "vm",
            vmAuthToken = "token",
            device = EchoMuseRuntime.buildDeviceDescription("test"),
        ),
        ownerKey = "owner",
        player = object : SoundPlayer {
            override val state = SoundPlayer.State.IDLE
            override val interruptions = 0L
            override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int {
                beforeStart()
                return 0
            }
        },
    )

    private fun expectFailure(block: () -> Unit): CommandFailure {
        try {
            block()
        } catch (e: CommandFailure) {
            return e
        }
        fail("expected CommandFailure")
        throw AssertionError()
    }

    @Test fun registersExpectedCommandsAndGuide() {
        val description = EchoMuseRuntime.buildDeviceDescription("test")
        val guide = requireNotNull(description.guide)
        assertTrue(guide.toByteArray(Charsets.UTF_8).size in 1..4096)
        assertTrue(guide.contains("echo_muse.health"))
        assertTrue(guide.contains("sdk_version"))
        assertTrue(guide.contains("sound.play"))
        assertTrue(guide.contains("echo_muse.display.draw_file"))
        assertTrue(guide.contains("echo_muse.display.draw_url"))
        assertTrue(guide.contains("`echo_muse.auto_call.status` and `.set`"))
        assertTrue(guide.contains("`echo_muse.night_mode.status` and `.set`"))

        val names = dummyCommands().map { it.name }.toSet()
        // Muse has tools of its own with similar names. sound.play is made by the SDK.
        assertEquals(setOf("sound.play"), names.filterNot { it.startsWith("echo_muse.") }.toSet())
        assertTrue(guide.contains("the `echo_muse.` commands take priority"))
        assertEquals(
            setOf(
                "echo_muse.chat.create", "echo_muse.chat.list", "echo_muse.chat.switch", "echo_muse.chat.current", "echo_muse.display.react",
                "sound.play",
                "echo_muse.health",
                "echo_muse.display.card",
                "echo_muse.display.draw_file",
                "echo_muse.display.draw_url", "echo_muse.display.caption",
                "echo_muse.slide.show",
                "echo_muse.slide.guide", "echo_muse.slide.pin", "echo_muse.slide.update", "echo_muse.slide.list", "echo_muse.slide.read", "echo_muse.slide.extend_pin",
                "echo_muse.slide.unpin", "echo_muse.slide.open", "echo_muse.slide.image",
                "echo_muse.photo.pin", "echo_muse.photo.list", "echo_muse.photo.extend_pin", "echo_muse.photo.unpin", "echo_muse.photo.open",
                "echo_muse.disaster.show",
                "echo_muse.disaster.history",
                "echo_muse.weather.show",
                "echo_muse.news.show",
                "echo_muse.rain.show",
                "echo_muse.standby.add_motion",
                "echo_muse.standby.explain_card",
                "echo_muse.camera.capture",
                "echo_muse.camera.record",
                "echo_muse.sensors.read",
                "echo_muse.sensors.history",
                "echo_muse.device_status.show",
                "echo_muse.iphone.show",
                "echo_muse.iphone.read", "echo_muse.phone.report_number",
                "echo_muse.iphone.prepare_call",
                "echo_muse.notices.list",
                "echo_muse.notices.mark_read",
                "echo_muse.notices.later",
                "echo_muse.talk.hand_over",
                "echo_muse.talk.read",
                "echo_muse.auto_call.status",
                "echo_muse.auto_call.set", "echo_muse.auto_call.start", "echo_muse.call.end",
                "echo_muse.night_mode.status",
                "echo_muse.night_mode.set",
                "echo_muse.log.read",
                "echo_muse.audio.get_volume",
                "echo_muse.audio.set_volume",
                "echo_muse.display.set_brightness",
                "echo_muse.speaker.status",
                "echo_muse.speaker.set",
                "echo_muse.media.play",
                "echo_muse.media.pause",
                "echo_muse.media.next",
                "echo_muse.media.previous",
                "echo_muse.media.now_playing",
            ),
            names,
        )
        assertFalse("device.health" in names)
    }

    @Test fun slideCommandsFitAndUseThePublishedGuide() {
        val tools = dummyCommands().associateBy { it.name }
        val field = jp.nuits.muse.protocol.Command::class.java.getDeclaredField("description").apply { isAccessible = true }
        fun description(name: String) = field.get(tools.getValue(name)) as String
        assertTrue(description(Slides.SHOW).toByteArray().size <= 300)
        assertTrue(description(Slides.GUIDE).contains("before the first slide"))
        for (name in KeptSlides.COMMANDS) {
            assertTrue(name, description(name).toByteArray().size <= 300)
            assertEquals("$name ok", CallDiagnostics.message(name, "ok"))
        }
        val guide = java.io.File("../docs/slides.md").readText().replace("\r\n", "\n")
            .substringAfter("```text\n").substringBefore("\n```")
        assertEquals(guide, Slides.TEXT)
        val explain = description(CallCard.COMMAND)
        for (word in listOf("さっきのカード", "last_slide", "before_call")) assertTrue(word in explain)
        for (name in listOf(Slides.SHOW, Slides.GUIDE)) {
            assertTrue(name in EchoMuseRuntime.buildDeviceDescription("test").guide!!)
            assertEquals("$name ok", CallDiagnostics.message(name, "ok"))
            assertEquals("$name other", CallDiagnostics.message(name, "private text"))
        }
        for (reason in listOf("no_call", "invalid_slide")) assertEquals("echo_muse.slide.show $reason", CallDiagnostics.message(Slides.SHOW, reason))
    }

    @Test fun guidePrefersBluetoothMusicOverSpotify() {
        val guide = requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide)
        assertTrue(guide.contains("prefer these commands over Spotify"))
        // The names and messages are longer in Japanese, and the server accepts 4096 bytes.
        assertTrue("${guide.toByteArray().size} bytes", guide.toByteArray().size <= 3_900)
    }

    @Test fun goingOnWithATalkIsNotAChangeOfTheChat() {
        val guide = requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide)
        assertTrue(guide.contains("call `echo_muse.talk.hand_over`, not `echo_muse.chat.switch`"))
        val undo = ContinuedTalks.undoSwitch("Living Room")
        for (hint in listOf(ContinuedTalks.NOT_A_SWITCH, undo)) assertTrue(hint, "call echo_muse.talk.hand_over with topic" in hint)
        assertTrue(undo, "switch back to \"Living Room\"" in undo)
    }

    @Test fun guideKeepsWeatherOutOfNotes() {
        val description = EchoMuseRuntime.buildDeviceDescription("test")
        assertTrue(requireNotNull(description.guide).contains("Leave out weather, which is already shown there"))
    }

    @Test fun guideAsksForANoteWithoutBeingAsked() {
        val guide = requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide)
        assertTrue(guide.contains("In every call, write there unasked what is worth remembering"))
    }

    @Test fun guidePrefersDisasterReportsOverTheWeb() {
        val description = EchoMuseRuntime.buildDeviceDescription("test")
        assertTrue(requireNotNull(description.guide).contains("always call `echo_muse.disaster.show` first"))
    }

    @Test fun guideExplainsVoiceDestinationsAndCreationConsent() {
        val guide = requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide)
        assertTrue(guide.contains("voice and video calls in side chats"))
        for (command in listOf("echo_muse.chat.list", "echo_muse.chat.current", "echo_muse.chat.create", "echo_muse.chat.switch")) {
            assertTrue(guide.contains(command))
        }
        assertTrue(guide.contains(ChatTargets.FIRST_MESSAGE))
        assertTrue(guide.contains("confirmed=true"))
        assertTrue(guide.contains("select=false"))
        assertTrue(guide.contains("end the call"))
    }

    @Test fun rejectsUnpairedMediaAccess() {
        for (name in listOf("echo_muse.media.play", "echo_muse.media.pause", "echo_muse.media.next", "echo_muse.media.previous", "echo_muse.media.now_playing")) {
            val failure = expectFailure { EchoMuseRuntime.executeDeviceCommand(name, JSONObject()) }
            assertEquals("unpaired", failure.code)
        }
    }

    @Test fun rejectsInvalidInputsAndUnpairedChanges() {
        for (name in commands) {
            for (value in listOf(null, JSONObject.NULL, "50", true, -1, 0.5, 101)) {
                val failure = expectFailure {
                    EchoMuseRuntime.executeDeviceCommand(name, JSONObject().put("percent", value))
                }
                assertEquals("invalid_params", failure.code)
                assertEquals("percent must be an integer from 0 to 100", failure.message)
            }
            for (value in listOf(0, 50, 100)) {
                val failure = expectFailure {
                    EchoMuseRuntime.executeDeviceCommand(name, JSONObject().put("percent", value))
                }
                assertEquals("unpaired", failure.code)
            }
        }
    }

    @Test fun rejectsLegacyDeviceHealthCommandName() {
        val failure = expectFailure { EchoMuseRuntime.executeDeviceCommand("device.health", JSONObject()) }
        assertEquals("unsupported", failure.code)
    }

    @Test fun healthReportsValidSdkVersionTag() {
        val health = EchoMuseRuntime.executeDeviceCommand("echo_muse.health", JSONObject())
        val sdkVersion = health.getString("sdk_version")
        assertEquals(BuildConfig.MUSE_GADGET_SDK_VERSION, sdkVersion)
        assertTrue("Expected v-prefixed SemVer tag, got $sdkVersion", Regex("^v\\d+\\.\\d+\\.\\d+$").matches(sdkVersion))
        assertTrue(health.has("uptime_seconds"))
        assertTrue(health.has("jvm_used_mb"))
        assertTrue(health.has("wake_word_enabled"))
        assertTrue(health.has("wake_listening_active"))
        assertTrue(health.has("hardware_mic_muted"))
    }

    @Test fun roundsToNearestDeviceStep() {
        assertEquals(0, EchoMuseRuntime.levelForPercent(0, 15))
        assertEquals(5, EchoMuseRuntime.levelForPercent(30, 15))
        assertEquals(15, EchoMuseRuntime.levelForPercent(100, 15))
        assertEquals(128, EchoMuseRuntime.levelForPercent(50, 255))
        assertEquals(255, EchoMuseRuntime.levelForPercent(100, 255))
    }

    @Test fun getVolumeIsRejectedWithoutPairing() {
        val handler = DeviceCommandHandler(MutableStateFlow(EchoMuseUiState()), { null }, { null }, {})
        for (owner in listOf(null, "other")) {
            val failure = expectFailure { handler.executeDeviceCommand("echo_muse.audio.get_volume", JSONObject(), owner) }
            assertEquals("unpaired", failure.code)
        }
        assertEquals("unpaired", expectFailure { EchoMuseRuntime.executeDeviceCommand("echo_muse.audio.get_volume", JSONObject()) }.code)
        assertEquals("echo_muse.audio.get_volume ok", CallDiagnostics.message("echo_muse.audio.get_volume", "ok"))
    }

    @Test fun relativeVolumeChangesReadTheVolumeFirst() {
        val tools = dummyCommands().associateBy { it.name }
        val field = jp.nuits.muse.protocol.Command::class.java.getDeclaredField("description").apply { isAccessible = true }
        fun description(name: String) = field.get(tools.getValue(name)) as String
        assertTrue(description("echo_muse.audio.set_volume").contains("read echo_muse.audio.get_volume first"))
        assertTrue(description("echo_muse.audio.get_volume").contains("music_percent is that sound now"))
        // Both tell the volume of Echo Muse, which a phone does not change, and that the sound over Bluetooth follows it.
        for (name in listOf("echo_muse.audio.get_volume", "echo_muse.audio.set_volume")) {
            assertTrue(name, description(name).contains("Echo Muse's own sounds in percent"))
            assertTrue(name, description(name).contains("the same in and out of a call"))
            assertTrue(name, description(name).contains("A phone changes only its own sound"))
            assertTrue(name, description(name).contains("The phone's sound over Bluetooth, mostly music, follows it"))
        }
        assertTrue(requireNotNull(EchoMuseRuntime.buildDeviceDescription("test").guide).contains("`echo_muse.audio.set_volume` (`.get_volume` first)"))
    }

    @Test fun whereThePhoneLowersItsSoundTheVolumeSaysThatOnlyThere() {
        val field = jp.nuits.muse.protocol.Command::class.java.getDeclaredField("description").apply { isAccessible = true }
        fun descriptions() = dummyCommands().filter { it.name.startsWith("echo_muse.audio.") }.map { field.get(it) as String }
        val note = "music_percent does not include that. To make only the phone's sound quieter, lower it on the phone."
        val before = descriptions()
        assertEquals(2, before.size)
        assertTrue(before.none { it.contains(note) })
        try {
            CallVolume.phoneLowers = true
            val lowering = descriptions()
            assertTrue(lowering.all { it.contains(note) })
            assertEquals(before, lowering.map { it.replace(" The phone lowers its sound itself before sending it, and $note", "") })
        } finally {
            CallVolume.phoneLowers = false
        }
    }

    @Test fun theWakeWordPausesForASoundOnlyIfTheUserWantsIt() {
        val sounding = object : SoundPlayer {
            override val state = SoundPlayer.State.BUSY
            override val interruptions = 0L
            override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit) = 1
        }
        val factory = EchoMuseRuntime.soundPlayerFactory
        EchoMuseRuntime.closeSoundPlayer()
        EchoMuseRuntime.soundPlayerFactory = { sounding }
        try {
            assertFalse(EchoMuseUiState().wakePausesForSounds)
            assertFalse(EchoMuseUiState().holdsMicInReply)
            EchoMuseRuntime.attachStoreForTest(null, initialState = EchoMuseUiState())
            runBlocking { EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(1), 1_000) {} }
            assertFalse(EchoMuseRuntime.wakePaused(5_000, 5_040))
            EchoMuseRuntime.attachStoreForTest(null, initialState = EchoMuseUiState(wakePausesForSounds = true))
            runBlocking { EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(1), 1_000) {} }
            assertTrue(EchoMuseRuntime.wakePaused(5_000, 5_040))
        } finally {
            EchoMuseRuntime.closeSoundPlayer()
            EchoMuseRuntime.soundPlayerFactory = factory
            EchoMuseRuntime.attachStoreForTest(null, initialState = EchoMuseUiState())
        }
    }

    @Test fun runtimeSoundPlayerRecoversAfterClose() {
        class FakeSoundPlayer : SoundPlayer, Closeable {
            override var state: SoundPlayer.State = SoundPlayer.State.IDLE
            var playCalls: Int = 0
            var closeCalls: Int = 0

            override val interruptions get() = closeCalls.toLong()
            override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int {
                check(state != SoundPlayer.State.CLOSED) { "closed player should not be reused" }
                beforeStart()
                playCalls += 1
                return mp3.size
            }

            override fun close() {
                closeCalls += 1
                state = SoundPlayer.State.CLOSED
            }
        }

        val created = mutableListOf<FakeSoundPlayer>()
        EchoMuseRuntime.closeSoundPlayer()
        EchoMuseRuntime.soundPlayerFactory = { FakeSoundPlayer().also { created += it } }
        try {
            assertEquals(SoundPlayer.State.IDLE, EchoMuseRuntime.runtimeSoundPlayer.state)

            val generation = EchoMuseRuntime.runtimeSoundPlayer.interruptions
            var started = false
            assertEquals(3, runBlocking {
                EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(1, 2, 3), 5_000) { started = true }
            })
            assertTrue(started)
            assertEquals(1, created.size)
            assertEquals(1, created[0].playCalls)

            created[0].state = SoundPlayer.State.BUSY
            assertEquals(SoundPlayer.State.BUSY, EchoMuseRuntime.runtimeSoundPlayer.state)

            EchoMuseRuntime.closeSoundPlayer()
            assertEquals(generation + 1, EchoMuseRuntime.runtimeSoundPlayer.interruptions)
            assertEquals(1, created[0].closeCalls)
            assertEquals(SoundPlayer.State.CLOSED, created[0].state)
            assertEquals(SoundPlayer.State.IDLE, EchoMuseRuntime.runtimeSoundPlayer.state)

            val failure = expectFailure {
                runBlocking {
                    EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(1), 3_000) {
                        if (generation != EchoMuseRuntime.runtimeSoundPlayer.interruptions)
                            throw CommandFailure("interrupted", "The call interrupted the download")
                    }
                }
            }
            assertEquals("interrupted", failure.code)
            assertEquals(0, created[1].playCalls)
            assertEquals(2, runBlocking { EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(4, 5), 3_000) {} })
            assertEquals(2, created.size)
            assertEquals(1, created[1].playCalls)

            created[1].state = SoundPlayer.State.CLOSED
            assertEquals(SoundPlayer.State.IDLE, EchoMuseRuntime.runtimeSoundPlayer.state)

            assertEquals(1, runBlocking { EchoMuseRuntime.runtimeSoundPlayer.play(byteArrayOf(6), 1_000) {} })
            assertEquals(3, created.size)
            assertEquals(1, created[2].playCalls)
        } finally {
            EchoMuseRuntime.closeSoundPlayer()
            EchoMuseRuntime.soundPlayerFactory = ::AndroidSoundPlayer
        }
    }
}
