package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatWorkTest {
    private fun event(name: String, payload: String) =
        JSONObject().put("type", "event").put("event", name).put("payload", JSONObject(payload))

    @Test fun workKeepsTheCallOnlyWhileMuseIsWorking() {
        val work = ChatWork()
        assertFalse(work.hold(false))
        work.feed(event("agent.status", """{"activity_code":"generating"}"""))
        assertTrue(work.hold(false))
        for (activity in listOf("listening", "idle", "")) {
            work.feed(event("agent.status", """{"activity_code":"$activity"}"""))
            assertFalse(activity, work.hold(false))
        }
        work.feed(event("task.status", """{"task_id":"t","status":"running"}"""))
        assertTrue(work.hold(false))
        work.feed(event("task.status", """{"task_id":"t","status":"completed"}"""))
        assertFalse(work.hold(false))
    }

    @Test fun holdingTheCallHasATotalLimit() {
        val work = ChatWork()
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        repeat((ChatWork.MAX_HOLD_MS / ChatWork.TICK_MS).toInt()) { assertTrue(work.hold(false)) }
        assertTrue(work.exhausted)
        work.feed(event("agent.status", """{"activity_code":"idle"}"""))
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        assertFalse(work.hold(false))
    }
}
