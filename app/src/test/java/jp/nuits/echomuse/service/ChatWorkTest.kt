package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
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

    /** An approval stayed open during a whole call and kept it from ending. */
    @Test fun anOpenApprovalDoesNotKeepTheCall() {
        val work = ChatWork()
        work.feed(event("task.status", """{"task_id":"t","status":"running"}"""))
        work.feed(event("agent.status", """{"activity_code":"needs_approval"}"""))
        assertFalse(work.hold(false))
        assertFalse(work.working)
        assertTrue(work.hold(true))
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        assertTrue(work.hold(false))
        work.feed(event("agent.status", """{"activity_code":"idle"}"""))
        assertTrue(work.hold(false))
    }

    @Test fun onlyTheAgentCountsAsWorking() {
        val work = ChatWork()
        work.feed(event("task.status", """{"task_id":"t","status":"running"}"""))
        assertFalse(work.working)
        for ((activity, working) in listOf("responding" to true, "making_something" to true, "online" to false)) {
            work.feed(event("agent.status", """{"activity_code":"$activity"}"""))
            assertEquals(activity, working, work.working)
        }
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        work.reset()
        assertFalse(work.working)
    }

    @Test fun holdingTheCallHasATotalLimit() {
        val work = ChatWork()
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        repeat((ChatWork.MAX_HOLD_MS / ChatWork.TICK_MS).toInt()) { assertTrue(work.hold(false)) }
        assertTrue(work.exhausted)
        assertFalse(work.working)
        work.feed(event("agent.status", """{"activity_code":"idle"}"""))
        work.feed(event("agent.status", """{"activity_code":"working"}"""))
        assertFalse(work.hold(false))
    }
}
