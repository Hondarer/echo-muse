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
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

private const val DARK_LUX = 5f
private const val LIGHT_LUX = 15f

internal fun Context.lightSensor(): Sensor? =
    getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_LIGHT)

internal fun Context.ambientLux(): Flow<Float> = callbackFlow {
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
