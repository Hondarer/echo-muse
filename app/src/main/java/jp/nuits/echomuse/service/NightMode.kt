package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONObject

/** Lets Muse see and change the night mode (夜間モード) of the device, like the moon button on the standby screen. */
internal object NightMode {
    const val STATUS = "echo_muse.night_mode.status"
    const val SET = "echo_muse.night_mode.set"

    fun commands(allowed: () -> Unit, state: () -> EchoMuseUiState, set: (Boolean) -> Unit): List<Command> {
        return listOf(
            Command(
                name = STATUS,
                description = "Tell whether this Echo Show is in night mode (夜間モード): a dark standby screen with a large clock, and no chimes or calls by itself except for important reports on disasters. " +
                    "enabled is how it is now. automatic tells whether the user has set it to follow the light in the room: on when the room gets dark, off when it gets light. " +
                    "With in_call=true, the screen stays bright until the call ends.",
            ) { run(STATUS, allowed) { describe(state()) } },
            Command(
                name = SET,
                description = "Turn the night mode (夜間モード) of this Echo Show on or off, like the moon button on its standby screen. Only when the user asks for it. " +
                    "During a call it shows on the screen after the call. With automatic=true in the result, it holds until the light in the room changes. " +
                    "This does not change the automatic setting, which only the user can do in the settings of the device. Returns the same as $STATUS.",
                required = mapOf("enabled" to Parameter(JsonType.BOOLEAN, "true to turn night mode on, false to turn it off.")),
            ) { params ->
                run(SET, allowed) {
                    set(AutoCalls.enabled(params))
                    describe(state())
                }
            },
        )
    }

    fun run(command: String, allowed: () -> Unit, answer: () -> JSONObject): JSONObject = try {
        allowed()
        answer().also { CallDiagnostics.record(command, "ok") }
    } catch (e: CommandFailure) {
        CallDiagnostics.record(command, e.code)
        throw e
    }

    fun describe(st: EchoMuseUiState): JSONObject = JSONObject()
        .put("enabled", st.nightDimEnabled)
        .put("automatic", st.autoNightDim)
        .put("in_call", st.callPhase != CallPhase.IDLE)
}
