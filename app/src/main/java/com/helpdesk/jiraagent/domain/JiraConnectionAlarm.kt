package com.helpdesk.jiraagent.domain

import com.helpdesk.jiraagent.data.JiraApiException
import java.io.IOException
import kotlinx.coroutines.launch
import javax.net.ssl.SSLException

/** The alert describes this client’s access to Jira, not proof of a server-wide outage. */
enum class JiraConnectionObservation { UNREACHABLE, REACHABLE, UNKNOWN }
enum class JiraConnectionAlarmChange { STARTED, RECOVERED, NONE }

object JiraConnectionAlarm {
    const val BANNER = "ВНИМАНИЕ! HELP DESK НЕДОСТУПЕН! Срочно примите меры по восстановлению связи."
    const val SPEECH = "Этеншен! Хелп деск недоступен! Срочно примите меры по восстановлению."

    fun classify(error: Throwable): JiraConnectionObservation = when {
        error is JiraApiException && error.isNetworkError -> JiraConnectionObservation.UNREACHABLE
        error is JiraApiException && (error.httpCode == 408 || (error.httpCode ?: 0) in 500..599) -> JiraConnectionObservation.UNREACHABLE
        error is JiraApiException && error.httpCode != null -> JiraConnectionObservation.REACHABLE
        error is SSLException -> JiraConnectionObservation.UNKNOWN
        error is IOException -> JiraConnectionObservation.UNREACHABLE
        else -> JiraConnectionObservation.UNKNOWN
    }
}

/** Transitions only once per incident; an inconclusive result must not clear an active alarm. */
class JiraConnectionAlarmTracker {
    private var unavailable = false
    @Synchronized fun observe(observation: JiraConnectionObservation): JiraConnectionAlarmChange = when (observation) {
        JiraConnectionObservation.UNREACHABLE -> if (!unavailable) {
            unavailable = true
            JiraConnectionAlarmChange.STARTED
        } else JiraConnectionAlarmChange.NONE
        JiraConnectionObservation.REACHABLE -> if (unavailable) {
            unavailable = false
            JiraConnectionAlarmChange.RECOVERED
        } else JiraConnectionAlarmChange.NONE
        JiraConnectionObservation.UNKNOWN -> JiraConnectionAlarmChange.NONE
    }
    @Synchronized fun isUnavailable(): Boolean = unavailable
    @Synchronized fun reset() { unavailable = false }
}

/**
 * A failed request is only a suspicion. Wait, then make an independent read-only probe.
 * A generation guards against probes that return after recovery, a network handoff or reset.
 */
class JiraConnectionAlarmDebouncer<T : Any>(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val probe: suspend (T) -> JiraConnectionObservation,
    private val onChange: (JiraConnectionAlarmChange) -> Unit,
    private val graceMillis: Long = 15_000L
) {
    private val lock = Any()
    private val tracker = JiraConnectionAlarmTracker()
    private var generation = 0L
    private var pending: T? = null
    private var job: kotlinx.coroutines.Job? = null

    fun observe(target: T, observation: JiraConnectionObservation) = synchronized(lock) {
        when (observation) {
            JiraConnectionObservation.UNREACHABLE -> if (!tracker.isUnavailable() && job == null) schedule(target)
            JiraConnectionObservation.REACHABLE -> {
                cancelPending()
                val change = tracker.observe(observation)
                if (change != JiraConnectionAlarmChange.NONE) onChange(change)
            }
            JiraConnectionObservation.UNKNOWN -> cancelPending() // Unknown cannot confirm or clear an incident.
        }
    }

    fun networkChanged() = synchronized(lock) {
        val target = pending ?: return@synchronized
        cancelPending()
        schedule(target)
    }

    fun reset() = synchronized(lock) {
        cancelPending()
        tracker.reset()
    }

    private fun cancelPending() {
        generation++
        job?.cancel()
        job = null
        pending = null
    }

    private fun schedule(target: T) {
        val token = ++generation
        pending = target
        job = scope.launch {
            kotlinx.coroutines.delay(graceMillis)
            val result = try { probe(target) } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { JiraConnectionObservation.UNKNOWN }
            synchronized(lock) {
                if (token != generation) return@synchronized
                job = null
                pending = null
                val change = tracker.observe(result)
                if (change != JiraConnectionAlarmChange.NONE) onChange(change)
            }
        }
    }
}

/** Only observations using the currently configured Jira identity can affect the alarm. */
fun sameJiraConnection(a: com.helpdesk.jiraagent.model.AppSettings, b: com.helpdesk.jiraagent.model.AppSettings): Boolean =
    a.serverUrl.trim() == b.serverUrl.trim() && a.usernameOrEmail.trim() == b.usernameOrEmail.trim() &&
        a.passwordOrToken == b.passwordOrToken && a.authType == b.authType &&
        a.serverType == b.serverType && a.trustSelfSignedSsl == b.trustSelfSignedSsl
