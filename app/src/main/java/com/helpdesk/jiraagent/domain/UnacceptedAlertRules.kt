package com.helpdesk.jiraagent.domain

import com.helpdesk.jiraagent.model.HelpdeskTicket
import com.helpdesk.jiraagent.model.TicketStage
import java.util.Locale

data class UnacceptedAlertState(
    val lastAlertByKey: Map<String, Long> = emptyMap(),
    val pausedKeys: Set<String> = emptySet()
)

/** Pure local policy; a missing issue in a partial poll does not prove a status change. */
object UnacceptedAlertRules {
    fun key(raw: String): String = raw.trim().uppercase(Locale.ROOT)
    fun pause(state: UnacceptedAlertState, ticketKey: String): UnacceptedAlertState =
        state.copy(pausedKeys = state.pausedKeys + key(ticketKey))
    fun observe(state: UnacceptedAlertState, tickets: List<HelpdeskTicket>): UnacceptedAlertState {
        val changed = tickets.filter { it.stage != TicketStage.NEW }.map { key(it.key) }.toSet()
        return state.copy(pausedKeys = state.pausedKeys - changed, lastAlertByKey = state.lastAlertByKey - changed)
    }
    fun record(state: UnacceptedAlertState, keys: Collection<String>, now: Long): UnacceptedAlertState =
        state.copy(lastAlertByKey = state.lastAlertByKey + keys.associate { key(it) to now })
    fun allowNew(ticket: HelpdeskTicket, state: UnacceptedAlertState, repeatEnabled: Boolean, repeatMin: Int, now: Long): Boolean {
        val k = key(ticket.key)
        if (k in state.pausedKeys) return false
        val last = state.lastAlertByKey[k] ?: return true
        return repeatEnabled && now >= last && now - last >= repeatMin.coerceIn(5, 240) * 60_000L
    }
    fun due(ticket: HelpdeskTicket, state: UnacceptedAlertState, thresholdMin: Int, repeatMin: Int, now: Long): Boolean {
        if (!AutomaticTicketAlertPolicy.eligibleUnassigned(ticket) || ticket.createdEpochMillis <= 0) return false
        val k = key(ticket.key)
        if (k in state.pausedKeys || now - ticket.createdEpochMillis < thresholdMin.coerceIn(5, 240) * 60_000L) return false
        val last = state.lastAlertByKey[k] ?: return true
        return now >= last && now - last >= repeatMin.coerceIn(5, 240) * 60_000L
    }
}
