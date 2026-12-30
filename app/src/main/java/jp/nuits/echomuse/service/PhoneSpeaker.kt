package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONObject

/** Lets Muse see and change whether this device is a speaker for the music of the iPhone, like the button in the settings. */
internal object PhoneSpeaker {
    const val STATUS = "echo_muse.speaker.status"
    const val SET = "echo_muse.speaker.set"

    /** [set] waits until the connection has changed, or gives up. */
    fun commands(allowed: () -> Unit, state: () -> EchoMuseUiState, set: suspend (Boolean) -> Unit): List<Command> = listOf(
        Command(
            name = STATUS,
            description = "Tell whether this Echo Show is connected as a speaker (スピーカー) for the music of the user's iPhone. " +
                "phone_connected is the connection for calls and notifications, which stays without the speaker. speaker_connected is the one for music. " +
                "With available=false, the calls of the iPhone are not set up on this device, and `.set` does not work.",
        ) { run(STATUS, allowed) { describe(state()) } },
        Command(
            name = SET,
            description = "Connect this Echo Show as a speaker for the music of the user's iPhone, or disconnect it. Only when the user asks for it: " +
                "\"スピーカーをつないで\" means connected=true, \"スピーカーを切って\" means connected=false. " +
                "It does not start music; for \"音楽をかけて\" use echo_muse.media.play, which also connects. Disconnecting keeps calls and notifications, and usually pauses the music on the iPhone. " +
                "It takes up to 12 seconds. Returns the same as $STATUS, or speaker_unchanged if it did not work.",
            required = mapOf("connected" to Parameter(JsonType.BOOLEAN, "true to connect the speaker, false to disconnect it.")),
        ) { params ->
            run(SET, allowed) { change(wanted(params), state, set) }
        },
    )

    suspend fun run(command: String, allowed: () -> Unit, answer: suspend () -> JSONObject): JSONObject = try {
        allowed()
        answer().also { CallDiagnostics.record(command, "ok") }
    } catch (e: CommandFailure) {
        CallDiagnostics.record(command, e.code)
        throw e
    }

    suspend fun change(wanted: Boolean, state: () -> EchoMuseUiState, set: suspend (Boolean) -> Unit): JSONObject {
        check(state())
        set(wanted)
        if (state().phoneMusic != wanted) throw CommandFailure("speaker_unchanged", "The iPhone did not ${if (wanted) "connect" else "disconnect"} the speaker in time")
        return describe(state())
    }

    fun wanted(params: JSONObject) = params.opt("connected") as? Boolean
        ?: throw CommandFailure("invalid_params", "connected must be true or false")

    fun check(st: EchoMuseUiState) {
        if (st.phoneReach == null) throw CommandFailure("not_set_up", "The calls of the iPhone are not set up on this device")
        if (st.phoneMusic == null) throw CommandFailure("phone_not_connected", "No iPhone is connected over Bluetooth")
    }

    fun describe(st: EchoMuseUiState): JSONObject = JSONObject()
        .put("available", st.phoneReach != null)
        .put("phone_connected", st.phoneMusic != null)
        .put("speaker_connected", st.phoneMusic == true)
}
