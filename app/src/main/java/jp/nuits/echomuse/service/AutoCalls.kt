package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject

/** Lets Muse see and change whether the device starts calls by itself, for new messages, news flashes and reports on disasters. */
internal object AutoCalls {
    const val STATUS = "echo_muse.auto_call.status"
    const val SET = "echo_muse.auto_call.set"

    /** [quiet] tells whether the room has been quiet. */
    fun commands(allowed: () -> Unit, state: () -> EchoMuseUiState, quiet: () -> Boolean, lastCall: () -> JSONObject? = { null }, set: (Boolean) -> Unit): List<Command> {
        fun answer(command: String, change: () -> Unit = {}): JSONObject = try {
            allowed()
            change()
            describe(state(), quiet()).put("last_call", lastCall() ?: JSONObject.NULL).also { CallDiagnostics.record(command, "ok") }
        } catch (e: CommandFailure) {
            CallDiagnostics.record(command, e.code)
            throw e
        }
        return listOf(
            Command(
                name = STATUS,
                description = "Tell whether this Echo Show starts calls by itself (自動会話) for new messages from you (notices), news flashes (news), earthquakes and other reports on disasters. " +
                    "enabled is the switch of the user. can_call tells whether a call would start as things are, and blocked_by what prevents it. " +
                    "last_call is the latest call you started with ${MuseCalls.START}, and how it ended. " +
                    "With in_call=true, they tell how it is after the call. For why an earlier message started no call, use ${DeviceLog.COMMAND}. " +
                    "night_mode still lets the most severe reports, and earthquakes from the intensity that the user has set for the night, start a call. Earthquake early warnings (緊急地震速報) always show and sound.",
            ) { answer(STATUS) },
            Command(
                name = SET,
                description = "Turn on or off that this Echo Show starts calls by itself (自動会話) for notices, news flashes and reports on disasters, like the speech bubble button on its standby screen. " +
                    "Only when the user asks for it. When off, notices, news and reports still appear with their sound, notifications of the iPhone are not read aloud, " +
                    "and earthquake early warnings (緊急地震速報) stay as they are. Returns the same as $STATUS.",
                required = mapOf("enabled" to Parameter(JsonType.BOOLEAN, "true to let the device start calls by itself, false to stop that.")),
            ) { params ->
                answer(SET) { set(enabled(params)) }
            },
        )
    }

    fun enabled(params: JSONObject) = params.opt("enabled") as? Boolean
        ?: throw CommandFailure("invalid_params", "enabled must be true or false")

    fun describe(st: EchoMuseUiState, quiet: Boolean): JSONObject {
        val inCall = st.callPhase != CallPhase.IDLE
        val noRegion = listOfNotNull("no_region_set".takeIf { st.weather.region == null })
        fun entry(blocked: List<String>) = JSONObject().put("can_call", blocked.isEmpty()).put("blocked_by", JSONArray(blocked))
        return JSONObject().put("enabled", st.autoCalls).put("in_call", inCall)
            .put("notices", entry(noticeBlocks(st, quiet))).put("news", entry(noticeBlocks(st, quiet)))
            .put("earthquakes", entry(noticeBlocks(st, quiet) + noRegion)).put("disasters", entry(general(st) + noRegion))
    }

    private fun general(st: EchoMuseUiState) = listOfNotNull(
        "turned_off".takeIf { !st.autoCalls },
        "night_mode".takeIf { st.nightDimEnabled },
        "wake_word_setup".takeIf { st.wakeTuning },
    )

    /** Tells when the button may show that a new notice starts a call. Only what has held for [HOLD_MS] counts, so that it does not flicker. */
    class Steady {
        private var since: Long? = null

        fun update(ready: Boolean, nowMs: Long): Boolean {
            if (!ready) since = null else if (since == null) since = nowMs
            return since?.let { nowMs - it >= HOLD_MS } == true
        }
    }

    const val CHECK_MS = 1_000L
    const val HOLD_MS = 3_000L

    /** Whether a notification of the iPhone may be read aloud: when a notice would start a call, so also only while the user lets the device start them. */
    fun mayRead(st: EchoMuseUiState, quiet: Boolean) = noticeBlocks(st, quiet).isEmpty()

    /** Whether the user lets the device read notifications of the iPhone aloud at all. Only then may their text leave it. */
    fun readsAloud(st: EchoMuseUiState) = st.readsIphone && st.autoCalls && st.noticeRatio != 0

    /** What keeps a new notice, news flash or earthquake from starting a call. */
    fun noticeBlocks(st: EchoMuseUiState, quiet: Boolean) = general(st) + listOfNotNull(
        "music_playing".takeIf { st.music?.playing == true },
        "phone_call".takeIf { st.phone != null },
        "report_on_screen".takeIf { st.alertPanel != null || st.earlyWarning != null },
        "camera_in_use".takeIf { st.callPhase == CallPhase.IDLE && st.callCamera != null },
        "microphone_muted".takeIf { st.hardwareMicMuted },
        // During a call the device does not listen for this.
        "room_not_quiet_for_${st.quietSeconds}_seconds".takeIf { st.callPhase == CallPhase.IDLE && !st.hardwareMicMuted && !quiet },
    )
}

/** Whether a notice that arrived now would start a call, for the button on the standby screen. The few reports that start one in night mode do not count. */
internal val EchoMuseUiState.startsCallNow: Boolean
    get() = autoCallReady && mayStartCall()

/** All but the sound in the room. */
internal fun EchoMuseUiState.mayStartCall() = mayCallForNotice() && callPhase == CallPhase.IDLE && hasMicPermission && !hardwareMicMuted && suspendedVmId == null
