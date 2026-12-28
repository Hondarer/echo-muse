package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingApprovalsTest {
    private var now = 0L
    private val approvals = PendingApprovals { now }

    private fun status(code: String, chat: String? = null, session: String = "s") = approvals.feed(chat, JSONObject()
        .put("event", "agent.status").put("payload", JSONObject().put("activity_code", code).put("session_id", session)))

    private fun snapshot(vararg ids: String) = approvals.feed(null, JSONObject("""{"event":"approvals.snapshot",
        "payload":{"pending_approvals":[${ids.joinToString { """{"approval_id":"$it"}""" }}]}}"""))

    @Test fun theSameApprovalIsToldOnceAnHour() {
        assertFalse(approvals.due(null))
        status("needs_approval")
        assertTrue(approvals.due(null))
        approvals.told(null)
        for (code in listOf("needs_approval", "working", "needs_approval")) status(code)
        assertFalse(approvals.due(null))
        now += 60 * 60_000L
        assertTrue(approvals.due(null))
    }

    @Test fun aNewApprovalIsToldAtOnce() {
        status("needs_approval")
        approvals.told(null)
        status("idle")
        assertFalse(approvals.due(null))
        status("needs_approval")
        assertTrue(approvals.due(null))

        snapshot("a")
        approvals.told(null)
        snapshot("a")
        assertFalse(approvals.due(null))
        snapshot("a", "b")
        assertTrue(approvals.due(null))
        snapshot()
        assertFalse(approvals.due(null))
    }

    @Test fun chatsAreKeptApart() {
        status("needs_approval", chat = "c", session = "other")
        assertFalse(approvals.due("c"))
        status("needs_approval", chat = "c", session = "c")
        assertTrue(approvals.due("c"))
        assertFalse(approvals.due(null))
        approvals.clear()
        assertFalse(approvals.due("c"))
    }
}
