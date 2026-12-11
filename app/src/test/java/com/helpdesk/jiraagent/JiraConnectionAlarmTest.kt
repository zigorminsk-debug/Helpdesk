package com.helpdesk.jiraagent

import com.helpdesk.jiraagent.data.JiraApiException
import com.helpdesk.jiraagent.data.JiraApiClient
import com.helpdesk.jiraagent.model.AppSettings
import com.helpdesk.jiraagent.model.FilterSettings
import com.helpdesk.jiraagent.model.JiraServerType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import java.util.concurrent.atomic.AtomicInteger
import java.net.ServerSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import com.helpdesk.jiraagent.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

class JiraConnectionAlarmTest {
    @Test fun classifiesTransportServerAndAuthorizationSeparately() {
        assertEquals(JiraConnectionObservation.UNREACHABLE, JiraConnectionAlarm.classify(JiraApiException("network", isNetworkError = true)))
        assertEquals(JiraConnectionObservation.UNREACHABLE, JiraConnectionAlarm.classify(SocketTimeoutException()))
        assertEquals(JiraConnectionObservation.UNREACHABLE, JiraConnectionAlarm.classify(JiraApiException("unavailable", 503)))
        assertEquals(JiraConnectionObservation.REACHABLE, JiraConnectionAlarm.classify(JiraApiException("login", 401)))
        assertEquals(JiraConnectionObservation.REACHABLE, JiraConnectionAlarm.classify(JiraApiException("jql", 400)))
        assertEquals(JiraConnectionObservation.UNKNOWN, JiraConnectionAlarm.classify(SSLException("certificate")))
    }
    @Test fun incidentSignalsOnceAndClearsOnlyWhenReachable() {
        val tracker = JiraConnectionAlarmTracker()
        assertEquals(JiraConnectionAlarmChange.STARTED, tracker.observe(JiraConnectionObservation.UNREACHABLE))
        assertEquals(JiraConnectionAlarmChange.NONE, tracker.observe(JiraConnectionObservation.UNREACHABLE))
        assertEquals(JiraConnectionAlarmChange.NONE, tracker.observe(JiraConnectionObservation.UNKNOWN))
        assertTrue(tracker.isUnavailable())
        assertEquals(JiraConnectionAlarmChange.RECOVERED, tracker.observe(JiraConnectionObservation.REACHABLE))
        assertFalse(tracker.isUnavailable())
        assertEquals(JiraConnectionAlarmChange.STARTED, tracker.observe(JiraConnectionObservation.UNREACHABLE))
        tracker.reset()
        assertFalse(tracker.isUnavailable())
    }
    @Test fun shortOutageIsCancelledAndSustainedFailureIsConfirmedOnce() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val probes = AtomicInteger()
            val changes = Channel<JiraConnectionAlarmChange>(Channel.UNLIMITED)
            val gate = JiraConnectionAlarmDebouncer<String>(scope, { probes.incrementAndGet(); JiraConnectionObservation.UNREACHABLE }, { changes.trySend(it) }, 90)
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            delay(20)
            gate.observe("jira", JiraConnectionObservation.REACHABLE)
            delay(130)
            assertEquals(0, probes.get())
            assertTrue(changes.tryReceive().isFailure)
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            assertEquals(JiraConnectionAlarmChange.STARTED, withTimeout(2000) { changes.receive() })
            assertEquals(1, probes.get())
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            delay(130)
            assertEquals(1, probes.get())
            gate.observe("jira", JiraConnectionObservation.REACHABLE)
            assertEquals(JiraConnectionAlarmChange.RECOVERED, withTimeout(2000) { changes.receive() })
        } finally { scope.cancel() }
    }

    @Test fun networkHandoffRestartsGraceAndSuccessfulProbeSuppressesAlarm() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val probes = Channel<Unit>(Channel.UNLIMITED)
            val changes = Channel<JiraConnectionAlarmChange>(Channel.UNLIMITED)
            val gate = JiraConnectionAlarmDebouncer<String>(scope, { probes.trySend(Unit); JiraConnectionObservation.REACHABLE }, { changes.trySend(it) }, 200)
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            delay(80)
            gate.networkChanged()
            delay(130)
            assertTrue(probes.tryReceive().isFailure)
            withTimeout(2000) { probes.receive() }
            assertTrue(changes.tryReceive().isFailure)
        } finally { scope.cancel() }
    }

    @Test fun staleProbeCannotAlarmAfterRecoveryOrReset() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val started = CompletableDeferred<Unit>()
            val unblock = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            val changes = Channel<JiraConnectionAlarmChange>(Channel.UNLIMITED)
            val gate = JiraConnectionAlarmDebouncer<String>(scope, {
                started.complete(Unit)
                withContext(NonCancellable) { unblock.await() }
                done.complete(Unit)
                JiraConnectionObservation.UNREACHABLE
            }, { changes.trySend(it) }, 5)
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            withTimeout(2000) { started.await() }
            gate.observe("jira", JiraConnectionObservation.REACHABLE)
            gate.reset()
            unblock.complete(Unit)
            withTimeout(2000) { done.await() }
            delay(50)
            assertTrue(changes.tryReceive().isFailure)
        } finally { scope.cancel() }
    }

    @Test fun inconclusiveConfirmationNeverDeclaresFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val changes = Channel<JiraConnectionAlarmChange>(Channel.UNLIMITED)
            val probe = CompletableDeferred<Unit>()
            val gate = JiraConnectionAlarmDebouncer<String>(scope, { probe.complete(Unit); JiraConnectionObservation.UNKNOWN }, { changes.trySend(it) }, 5)
            gate.observe("jira", JiraConnectionObservation.UNREACHABLE)
            withTimeout(2000) { probe.await() }
            delay(25)
            assertTrue(changes.tryReceive().isFailure)
        } finally { scope.cancel() }
    }

    @Test fun actualTicketPollDistinguishesServiceFailureAndAuthorization() = runBlocking {
        for ((code, expected) in listOf(503 to JiraConnectionObservation.UNREACHABLE, 401 to JiraConnectionObservation.REACHABLE)) {
            ServerSocket(0, 16, InetAddress.getByName("127.0.0.1")).use { server ->
                val running = AtomicBoolean(true)
                val worker = thread(isDaemon = true) {
                    while (running.get()) {
                        val socket = runCatching { server.accept() }.getOrNull() ?: break
                        socket.use { client ->
                            val input = client.getInputStream().bufferedReader()
                            while (!input.readLine().isNullOrEmpty()) { }
                            val body = "{}"
                            val response = "HTTP/1.1 $code Test\r\nContent-Length: ${body.length}\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n$body"
                            client.getOutputStream().apply { write(response.toByteArray()); flush() }
                        }
                    }
                }
                try {
                    val settings = AppSettings(serverUrl = "http://127.0.0.1:${server.localPort}", usernameOrEmail = "test", passwordOrToken = "test", serverType = JiraServerType.SERVER_DC)
                    val api = JiraApiClient()
                    val probeFailure = api.probeJiraReachability(settings).exceptionOrNull()
                    assertTrue(probeFailure != null)
                    assertEquals(expected, JiraConnectionAlarm.classify(probeFailure!!))
                    val failure = api.fetchRecentTickets(settings, FilterSettings(customJqlCondition = "ORDER BY created DESC")).exceptionOrNull()
                    assertTrue("Expected poll failure for HTTP $code", failure != null)
                    assertEquals(expected, JiraConnectionAlarm.classify(failure!!))
                } finally {
                    running.set(false)
                    server.close()
                    worker.join(1000)
                }
            }
        }
    }
}
