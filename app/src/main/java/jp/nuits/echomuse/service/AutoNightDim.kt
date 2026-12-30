package jp.nuits.echomuse.service

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch

internal const val DARK_LUX = 5f
internal const val LIGHT_LUX = 15f

internal fun Context.lightSensor(): Sensor? =
    getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_LIGHT)

/**
 * The sensor of the Echo Show reports only changes, also right after the app has started, so nothing comes while a room stays dark.
 * Silence then means that the last value still holds, which is why it outlives the app.
 */
internal object LastLux {
    private const val KEY = "last_lux"
    @Volatile var value: Float? = null
    private var saved: Float? = null

    fun load(context: Context) {
        val stored = preferences(context).getFloat(KEY, -1f).takeIf { it >= 0f }
        saved = stored
        if (value == null) value = stored
    }

    /** Call now and then, because the light can change several times a second. */
    fun save(context: Context) {
        val now = value ?: return
        if (now == saved) return
        saved = now
        preferences(context).edit().putFloat(KEY, now).apply()
    }

    private fun preferences(context: Context) = context.getSharedPreferences("display", Context.MODE_PRIVATE)
}

/** Emits [last] if nothing arrives for [waitMs]. */
internal fun Flow<Float>.orLast(waitMs: Long = 2_000L, last: () -> Float?): Flow<Float> = channelFlow {
    val silence = launch {
        delay(waitMs)
        last()?.let { send(it) }
    }
    collect {
        silence.cancel()
        send(it)
    }
}

/** The present light, and every change of it. */
internal fun Context.ambientLux(): Flow<Float> = sensorLux().onEach { LastLux.value = it }.orLast { LastLux.value }

private fun Context.sensorLux(): Flow<Float> = callbackFlow {
    val manager = getSystemService(SensorManager::class.java)
    val listener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            trySend(event.values[0])
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
    }
    lightSensor()?.let { manager.registerListener(listener, it, SensorManager.SENSOR_DELAY_NORMAL) }
    awaitClose { manager?.unregisterListener(listener) }
}.conflate()

/**
 * Emits true once the room stays dark and false once it stays light. The sensor reports only changes,
 * so the wait runs on a timer. Levels between the two limits keep the current mode, and a repeated
 * result is not emitted, so a manual switch holds until the room changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Float>.nightDimChanges(darkMs: Long = 10_000L, lightMs: Long = 3_000L): Flow<Boolean> =
    map { lux -> if (lux <= DARK_LUX) true else if (lux >= LIGHT_LUX) false else null }
        .distinctUntilChanged()
        .transformLatest { dark ->
            if (dark != null) {
                delay(if (dark) darkMs else lightMs)
                emit(dark)
            }
        }
        .distinctUntilChanged()
