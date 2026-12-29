package jp.nuits.echomuse.service

import android.content.Context
import jp.nuits.muse.protocol.Command
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.math.roundToInt

/** Lets Muse read how bright and how loud it is around the device. The answer has levels only, never sound. */
internal object RoomSensors {
    const val COMMAND = "echo_muse.sensors.read"

    /** Longer than [ambientLux] waits for the sensor before it takes the last value. */
    private const val LUX_MS = 3_000L

    fun command(
        allowed: () -> Unit,
        /** Null if the sensor is missing or does not answer. */
        lux: suspend () -> Float?,
        /** Null while the device has not listened. */
        sound: () -> RoomNoise.Reading?,
        state: () -> EchoMuseUiState,
    ) = Command(
        name = COMMAND,
        description = "Read the light sensor (明るさ) of this Echo Show and how loud it is around it (周囲の音量), in a call or from the chat. " +
            "Use it when the user asks for example \"is it dark at home?\", \"部屋の電気ついてる?\" or \"うちは今静か?\". " +
            "light.level is the present value of the light sensor as it is, about 0 in the dark and higher the brighter it is. It has no known unit: call it a level (レベル), NOT lux. " +
            "sound covers the last sound.seconds seconds, at most ${RoomNoise.WINDOW_MS / 1_000}: median is the usual level and max the loudest moment. " +
            "The levels are those of the microphone, NOT decibels: ${RoomNoise.LOUD_RMS} and above counts as noise such as speech. " +
            "loud_seconds is how long there was noise, noises how many times, and quiet whether there was almost none. " +
            "Without a value, `reason` tells why: in_call, because the device does not measure the room during a call. " +
            "Tell the user in plain words what it means, and mark conclusions, such as whether someone is at home, as guesses. " +
            "No sound is recorded or sent. For how it changed over time, use ${RoomHistory.COMMAND}.",
    ) {
        allowed()
        describe(lux(), sound(), state())
    }

    suspend fun lux(context: Context): Float? {
        context.lightSensor() ?: return null
        return withTimeoutOrNull(LUX_MS) { context.ambientLux().firstOrNull() }
    }

    fun describe(lux: Float?, sound: RoomNoise.Reading?, st: EchoMuseUiState): JSONObject {
        val light = JSONObject().put("available", lux != null)
        if (lux != null) light.put("level", (lux * 10).roundToInt() / 10.0) else light.put("reason", "no_answer")
        val inCall = st.callPhase != CallPhase.IDLE
        val room = JSONObject().put("available", sound != null && !inCall)
        if (sound == null || inCall) room.put(
            "reason",
            when {
                inCall -> "in_call"
                st.hardwareMicMuted -> "microphone_muted"
                !st.hasMicPermission -> "no_microphone_permission"
                else -> "not_heard_yet"
            },
        ) else room.put("seconds", sound.seconds).put("quiet", sound.quiet).put("median", sound.median).put("max", sound.max)
            .put("noise_level", RoomNoise.LOUD_RMS).put("loud_seconds", sound.loudMs / 100 / 10.0).put("noises", sound.noisesMs.size)
        return JSONObject().put("light", light).put("sound", room).put("night_mode", st.nightDimEnabled)
    }
}
