package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.PhoneNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Lets the notifications of the iPhone have the screen and the voice one after the other, so that both always tell the same.
 * [tell] returns when the next one may come. Of many at once, only the latest [WAITING] wait.
 */
internal class NoticeTurns(private val scope: CoroutineScope, private val tell: suspend (PhoneNotice) -> Unit) {
    private val waiting = Channel<PhoneNotice>(WAITING, BufferOverflow.DROP_OLDEST)
    private var loop: Job? = null
    @Volatile private var turn: Job? = null

    @Synchronized
    fun add(notice: PhoneNotice) {
        waiting.trySend(notice)
        if (loop?.isActive == true) return
        loop = scope.launch {
            for (next in waiting) {
                val job = scope.launch(start = CoroutineStart.LAZY) { tell(next) }
                turn = job
                job.join()
                turn = null
            }
        }
    }

    /** Ends the turn of the present one, also in the middle of a word. The next one follows. */
    fun close() {
        turn?.cancel()
    }

    companion object {
        const val WAITING = 10
    }
}
