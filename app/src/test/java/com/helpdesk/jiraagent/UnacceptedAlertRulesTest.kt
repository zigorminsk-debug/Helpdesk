package com.helpdesk.jiraagent

import com.google.gson.Gson
import com.helpdesk.jiraagent.domain.UnacceptedAlertRules as Rules
import com.helpdesk.jiraagent.domain.UnacceptedAlertState
import com.helpdesk.jiraagent.model.HelpdeskTicket
import org.junit.Assert.*
import org.junit.Test

class UnacceptedAlertRulesTest {
    private fun ticket(key: String = "A-1") = HelpdeskTicket(id=key, key=key, summary="test", description="", issueType="", isSubtask=false,
        customerRequestType=null, hasCustomerPortalInfo=false, status="Новая", statusCategoryKey="new", priority="", projectKey="A", projectName="", reporterName="", reporterLoginOrEmail="", assigneeName=null,
        createdIso="", createdEpochMillis=60_000, updatedIso="", labels=emptyList(), phoneNumbers=emptyList(), comments=emptyList(), webUrl="", isClientTicket=true)

    @Test fun thresholdAndRepeatAreIndependentAndSurviveSerialization() {
        val t = ticket()
        val empty = UnacceptedAlertState()
        assertFalse(Rules.due(t, empty, 15, 30, 15*60_000L))
        assertTrue(Rules.due(t, empty, 15, 30, 16*60_000L))
        val recorded = Rules.record(empty, listOf("a-1"), 16*60_000L)
        val restored = Gson().fromJson(Gson().toJson(recorded), UnacceptedAlertState::class.java)
        assertFalse(Rules.due(t, restored, 15, 30, 17*60_000L))
        assertFalse(Rules.allowNew(t, restored, true, 30, 17*60_000L))
        assertFalse(Rules.allowNew(t, restored, false, 30, 50*60_000L))
        assertTrue(Rules.allowNew(t, restored, true, 30, 46*60_000L))
        assertFalse(Rules.due(t, restored, 15, 30, 45*60_000L))
        assertTrue(Rules.due(t, restored, 15, 30, 46*60_000L))
        assertTrue(Rules.due(t, restored, 15, 5, 21*60_000L))
        assertFalse(Rules.due(t, restored, 15, 5, 15*60_000L))
    }
    @Test fun pauseIsPerTicketAndNotClearedByPartialPollOrAssignment() {
        val a = ticket(); val b = ticket("A-2")
        var state = Rules.pause(UnacceptedAlertState(), "a-1")
        state = Gson().fromJson(Gson().toJson(state), UnacceptedAlertState::class.java)
        assertFalse(Rules.due(a, state, 5, 5, 24*60*60_000L))
        assertTrue(Rules.due(b, state, 5, 5, 24*60*60_000L))
        state = Rules.observe(state, listOf(b))
        assertTrue("A-1" in state.pausedKeys)
        state = Rules.observe(state, listOf(a.copy(assigneeName="Engineer")))
        assertTrue("A-1" in state.pausedKeys)
        state = Rules.observe(state, listOf(a.copy(status="В работе", statusCategoryKey="indeterminate")))
        assertFalse("A-1" in state.pausedKeys)
        assertFalse(Rules.due(a.copy(status="В работе", statusCategoryKey="indeterminate"), state, 5, 5, 24*60*60_000L))
        assertTrue(Rules.due(a, state, 5, 5, 24*60*60_000L))
    }
    @Test fun neverRemindsAssignedOrClosedOrWithoutCreationDate() {
        val t = ticket(); val state = UnacceptedAlertState()
        assertFalse(Rules.due(t.copy(assigneeName="a"), state, 5, 5, 600_000))
        assertFalse(Rules.due(t.copy(status="Закрыта", statusCategoryKey="done"), state, 5, 5, 600_000))
        assertFalse(Rules.due(t.copy(createdEpochMillis=0), state, 5, 5, 600_000))
    }
}
