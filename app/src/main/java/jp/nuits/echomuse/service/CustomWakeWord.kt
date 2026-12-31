package jp.nuits.echomuse.service

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Runs a streaming ONNX model exported by `livekit-wakeword train` (format livekit-wakeword-v2).
 * Each 80 ms step takes 16 kHz audio plus the state tensors returned by the previous step.
 * Used from the audio thread only.
 */
internal class CustomWakeWordDetector(model: ByteArray) : WakeEngine {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val stateNames: List<String>
    private val initial = mutableMapOf<String, OnnxTensor>()

    /** State after two seconds of silence, which is where every stream starts in training. */
    private var warm: OrtSession.Result? = null
    private var state: OrtSession.Result? = null

    private val resampler = Resampler24kTo16k()
    private val chunk: FloatBuffer =
        ByteBuffer.allocateDirect(STEP_SAMPLES * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var threshold = WakeWord.CUSTOM_LEVELS.default / 100f
    private var peak = 0f

    /** Score of the latest completed step. Capture frames are shorter than a step. */
    private var score = 0f

    init {
        session = OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            // The upstream clients disable KleidiAI because it returned wrong results on arm64.
            options.addConfigEntry("mlas.disable_kleidiai", "1")
            env.createSession(model, options)
        }
        try {
            check("chunk" in session.inputNames) { "Not a streaming wake-word model" }
            stateNames = session.outputNames.drop(1).map { it.removeSuffix("_out") }
            for ((name, node) in session.inputInfo) {
                if (name != "chunk") initial[name] = zeros(node.info as TensorInfo)
            }
            repeat(WARMUP_STEPS) {
                chunk.clear()
                while (chunk.hasRemaining()) chunk.put(0f)
                step()
            }
            warm = state
            reset()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    override fun feed24k(pcm: ShortArray, frames: Int): Boolean {
        var hit = false
        resampler.feed(pcm, frames) { sample ->
            chunk.put(sample)
            if (!chunk.hasRemaining()) {
                score = step()
                peak = maxOf(peak, score)
                hit = hit || score >= threshold
            }
        }
        return hit
    }

    override fun takeScore(): Float = score

    override fun takePeakScore(): Float = peak.also { peak = 0f }

    override fun resetWithThreshold(value: Float) {
        changeThreshold(value)
        reset()
    }

    override fun changeThreshold(value: Float) {
        require(value > 0f && value < 1f)
        threshold = value
    }

    override fun resetWindow(value: Float) {
        changeThreshold(value)
        score = 0f
        peak = 0f
    }

    override fun reset() {
        if (state !== warm) state?.close()
        state = warm
        chunk.clear()
        resampler.reset()
        score = 0f
        peak = 0f
    }

    private fun step(): Float {
        chunk.rewind()
        val previous = state
        val inputs = HashMap<String, OnnxTensor>(initial)
        if (previous != null) {
            stateNames.forEachIndexed { i, name -> inputs[name] = previous[i + 1] as OnnxTensor }
        }
        val next = OnnxTensor.createTensor(env, chunk, longArrayOf(1, STEP_SAMPLES.toLong())).use {
            inputs["chunk"] = it
            session.run(inputs)
        }
        if (previous !== warm) previous?.close()
        state = next
        chunk.clear()
        return (next[0] as OnnxTensor).floatBuffer.get(0)
    }

    private fun zeros(info: TensorInfo): OnnxTensor {
        val count = info.shape.fold(1L) { total, size -> total * size }.toInt()
        val bytes = ByteBuffer.allocateDirect(count * info.type.size).order(ByteOrder.nativeOrder())
        return when (info.type) {
            OnnxJavaType.INT64 -> OnnxTensor.createTensor(env, bytes.asLongBuffer(), info.shape)
            OnnxJavaType.FLOAT -> OnnxTensor.createTensor(env, bytes.asFloatBuffer(), info.shape)
            else -> error("Unsupported wake-word state type ${info.type}")
        }
    }

    override fun close() {
        if (state !== warm) state?.close()
        warm?.close()
        state = null
        warm = null
        initial.values.forEach { it.close() }
        initial.clear()
        session.close()
    }

    private companion object {
        const val STEP_SAMPLES = 1280
        const val WARMUP_STEPS = 25
    }
}

/** Streaming 24 kHz to 16 kHz conversion with the same Kaiser-windowed filter as the model's own clients. */
internal class Resampler24kTo16k {
    private val taps: Int
    private val phases: Array<FloatArray>
    private val history: FloatArray
    private var newest = 0
    private var phase = 0

    init {
        val nyquist = 0.5 / DOWN
        val width = 0.1 * nyquist
        val beta = 0.1102 * (ATTENUATION_DB - 8.7)
        val wanted = ceil((ATTENUATION_DB - 7.95) / (2.285 * 2 * PI * width)).toInt() or 1
        taps = (wanted + UP - 1) / UP
        val length = taps * UP
        val cutoff = nyquist - width / 2
        val filter = DoubleArray(length) { i ->
            val t = i - (length - 1) / 2.0
            val x = 2 * cutoff * t
            val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)
            val r = 2.0 * i / (length - 1) - 1
            2 * cutoff * sinc * bessel(beta * sqrt(maxOf(0.0, 1 - r * r))) / bessel(beta)
        }
        val gain = UP / filter.sum()
        phases = Array(UP) { p -> FloatArray(taps) { k -> (filter[k * UP + p] * gain).toFloat() } }
        history = FloatArray(taps)
    }

    fun reset() {
        history.fill(0f)
        newest = 0
        phase = 0
    }

    fun feed(pcm: ShortArray, frames: Int, emit: (Float) -> Unit) {
        for (n in 0 until frames) {
            newest = if (newest == 0) taps - 1 else newest - 1
            history[newest] = pcm[n] / 32768f
            while (phase < UP) {
                val weights = phases[phase]
                var sum = 0f
                var at = newest
                for (weight in weights) {
                    sum += weight * history[at]
                    if (++at == taps) at = 0
                }
                emit(sum)
                phase += DOWN
            }
            phase -= UP
        }
    }

    private companion object {
        const val UP = 2
        const val DOWN = 3
        const val ATTENUATION_DB = 90.0

        /** Zeroth-order modified Bessel function of the first kind. */
        fun bessel(x: Double): Double {
            var term = 1.0
            var sum = 1.0
            var k = 1
            while (term > sum * 1e-14) {
                term *= (x / (2 * k)) * (x / (2 * k))
                sum += term
                k++
            }
            return sum
        }
    }
}
