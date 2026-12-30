package jp.nuits.echomuse.service

import android.content.Context
import jp.nuits.muse.protocol.Command
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.math.log10
import kotlin.math.roundToInt

/** Lets Muse read how bright and how loud it is around the device. The answer has levels only, never sound. */
internal object RoomSensors {
    const val COMMAND = "echo_muse.sensors.read"

    /** Longer than [ambientLux] waits for the sensor before it takes the last value. */
    private const val LUX_MS = 3_000L

    /** In the answers, because Muse went on to say ルクス as in its earlier words although the descriptions of the commands say not to. */
    const val LIGHT_UNIT = "Brightness is a level from 0 to 100 without a unit. Say \"レベル\" and the number. Never say \"ルクス\" (lux), even if you did before: that was wrong."

    /** The value of the sensor that counts as level 100, about daylight at a window. */
    private const val BRIGHTEST = 10_000.0

    /**
     * The value of the sensor as a level from 0 to 100. It follows the logarithm, as the eye does,
     * so that a lamp in the evening and the light of the day both show: 0 is 0, 1 is 8, 43 is 41 and 500 is 67.
     */
    fun level(lux: Double): Double = (100 * log10(1 + lux.coerceAtLeast(0.0)) / log10(1 + BRIGHTEST)).coerceAtMost(100.0)

    fun command(
        allowed: () -> Unit,
        /** Null if the sensor is missing or does not answer. */
        lux: suspend () -> Float?,
        /** Null while the device has not listened. */
        sound: () -> RoomNoise.Reading?,
        /** Null if the device cannot tell whether the slider covers the lens. */
        cover: suspend () -> Boolean?,
        state: () -> EchoMuseUiState,
    ) = Command(
        name = COMMAND,
        description = "Read the light sensor (明るさ) of this Echo Show, how loud it is around it (周囲の音量), whether its microphone is turned off (マイクのオフ, ミュート) and whether the slider covers its camera (カメラのカバー), in a call or from the chat. " +
            "Use it when the user asks for example \"is it dark at home?\", \"部屋の電気ついてる?\", \"うちは今静か?\", \"マイク切れてない?\" or \"カメラのカバー閉じてる?\". " +
            "light.level is the present brightness from 0 (dark) to 100 (bright daylight), about 40 with a lamp on. Call it a level (レベル), NOT lux or percent. " +
            "sound covers the last sound.seconds seconds, at most ${RoomNoise.WINDOW_MS / 1_000}: median is the usual level and max the loudest moment. " +
            "The levels are those of the microphone, NOT decibels: ${RoomNoise.LOUD_RMS} and above counts as noise such as speech. " +
            "loud_seconds is how long there was noise, noises how many times, and quiet whether there was almost none. " +
            "Without a value, `reason` tells why: in_call, because the device does not measure the room during a call. " +
            "microphone.off true means that someone turned off the microphone with the button on top of the device: it hears no wake word and no voice until someone there presses the button again. " +
            "camera.cover is closed or open, and unknown if the device cannot tell. This does not use the camera. camera.on and camera.without_call are the settings. " +
            "Tell the user in plain words what it means, and mark conclusions, such as whether someone is at home, as guesses. " +
            "No sound is recorded or sent. For how it changed over time, use ${RoomHistory.COMMAND}.",
    ) {
        allowed()
        describe(lux(), sound(), state(), cover())
    }

    suspend fun lux(context: Context): Float? {
        context.lightSensor() ?: return null
        return withTimeoutOrNull(LUX_MS) { context.ambientLux().firstOrNull() }
    }

    fun describe(lux: Float?, sound: RoomNoise.Reading?, st: EchoMuseUiState, coverClosed: Boolean? = null): JSONObject {
        val light = JSONObject().put("available", lux != null)
        if (lux != null) light.put("level", level(lux.toDouble()).roundToInt()).put("unit", LIGHT_UNIT) else light.put("reason", "no_answer")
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
        val microphone = JSONObject().put("available", st.hasMicPermission)
        if (st.hasMicPermission) microphone.put("off", st.hardwareMicMuted) else microphone.put("reason", "no_microphone_permission")
        val camera = JSONObject().put("on", st.cameraEnabled).put("without_call", st.cameraEnabled && st.remoteCameraEnabled)
            .put("cover", when (coverClosed) { true -> "closed"; false -> "open"; null -> "unknown" })
        return JSONObject().put("light", light).put("sound", room).put("microphone", microphone).put("camera", camera).put("night_mode", st.nightDimEnabled)
    }
}
