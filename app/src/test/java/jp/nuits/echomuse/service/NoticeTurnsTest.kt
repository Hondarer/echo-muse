package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.PhoneNotice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class NoticeTurnsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val told = mutableListOf<Int>()
    private val ended = mutableListOf<Int>()
    private var end = CompletableDeferred<Unit>()
    private val turns = NoticeTurns(scope) {
        told += it.uid
        try {
            CompletableDeferred<Unit>().also { mine -> end = mine }.await()
        } finally {
            ended += it.uid
        }
    }

    private fun add(uid: Int) = turns.add(PhoneNotice(uid, "Chat", "Aoi", "Hi"))

    @After fun stop() = scope.cancel()

    @Test fun oneThatComesDuringAnotherWaitsForItsTurn() {
        add(1); add(2)
        assertEquals(listOf(1), told)
        end.complete(Unit)
        assertEquals(listOf(1, 2), told)
        assertEquals(listOf(1), ended)
        end.complete(Unit)
        add(3)
        assertEquals(listOf(1, 2, 3), told)
    }

    @Test fun closingGoesOnToTheNext() {
        turns.close()
        add(1); add(2)
        turns.close()
        assertEquals(listOf(1), ended)
        assertEquals(listOf(1, 2), told)
        turns.close()
        add(3)
        assertEquals(listOf(1, 2, 3), told)
    }

    @Test fun onlyTheLatestWait() {
        (1..13).forEach(::add)
        repeat(11) { end.complete(Unit) }
        assertEquals(listOf(1) + (4..13), told)
    }
}
