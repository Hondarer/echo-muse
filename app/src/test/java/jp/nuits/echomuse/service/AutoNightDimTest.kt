package jp.nuits.echomuse.service

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoNightDimTest {
    /** Each reading is followed by a pause in milliseconds. The waits are 200 ms for dark and 100 ms for light. */
    private fun changes(vararg readings: Pair<Float, Long>) = runBlocking {
        flow {
            readings.forEach { (lux, pause) ->
                emit(lux)
                delay(pause)
            }
        }.nightDimChanges(darkMs = 200, lightMs = 100).toList()
    }

    @Test
    fun switchesAfterTheRoomStaysDarkOrLight() {
        assertEquals(listOf(false, true, false), changes(43f to 300L, 0f to 500L, 43f to 300L))
    }

    @Test
    fun ignoresBriefShadowsAndFlashes() {
        assertEquals(listOf(false), changes(43f to 300L, 0f to 20L, 43f to 300L))
        assertEquals(listOf(true), changes(0f to 500L, 43f to 10L, 0f to 500L))
    }

    @Test
    fun changingReadingsDoNotRestartTheWait() {
        assertEquals(listOf(true), changes(0f to 80L, 1f to 80L, 2f to 80L, 3f to 80L, 10f to 0L))
    }

    @Test
    fun levelsBetweenTheLimitsKeepTheMode() {
        assertEquals(emptyList<Boolean>(), changes(10f to 400L))
        assertEquals(listOf(true), changes(5f to 500L, 14f to 300L, 5f to 500L))
    }

    private fun lux(first: Long, last: Float?) = runBlocking {
        flow {
            delay(first)
            emit(43f)
            delay(200)
        }.orLast(waitMs = 100) { last }.toList()
    }

    @Test
    fun aSilentSensorStillHasItsLastValue() {
        assertEquals(listOf(0f, 43f), lux(first = 300, last = 0f))
        assertEquals(listOf(43f), lux(first = 0, last = 0f))
        assertEquals(listOf(43f), lux(first = 300, last = null))
    }
}
