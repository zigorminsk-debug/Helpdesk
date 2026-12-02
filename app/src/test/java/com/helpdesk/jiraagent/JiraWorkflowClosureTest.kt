package com.helpdesk.jiraagent

import com.google.gson.JsonParser
import com.helpdesk.jiraagent.data.JiraApiClient
import com.helpdesk.jiraagent.data.JiraApiException
import com.helpdesk.jiraagent.data.TicketWorkflowAction
import com.helpdesk.jiraagent.model.AppSettings
import com.helpdesk.jiraagent.model.FilterSettings
import com.helpdesk.jiraagent.model.JiraServerType
import com.helpdesk.jiraagent.model.TicketStage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class JiraWorkflowClosureTest {
    private fun transition(id: String, name: String, status: String, category: String) =
        """{"id":"$id","name":"$name","to":{"name":"$status","statusCategory":{"key":"$category"}}} """
    private val intermediate = transition("1", "Выполнить проверку", "Выполняется", "indeterminate")
    private val complete = transition("2", "Завершить", "Закрыта", "done")
    private val custom = transition("3", "Архив", "Архив", "done")


    private class Fixture(
        val transitions: String,
        val afterCategory: String = "done",
        val postCode: Int = 204,
        val dropPost: Boolean = false,
        val failRefresh: Boolean = false
    ) : AutoCloseable {
        private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val requests = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val port get() = server.localPort
        val worker = thread(isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    socket.use { client ->
                        client.soTimeout = 5000
                        val input = client.getInputStream()
                        fun line(): String {
                            val bytes = java.io.ByteArrayOutputStream()
                            while (true) { val c = input.read(); if (c < 0 || c == 10) break; if (c != 13) bytes.write(c) }
                            return bytes.toString("UTF-8")
                        }
                        val first = line()
                        var length = 0
                        while (true) {
                            val header = line()
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", true)) length = header.substringAfter(':').trim().toInt()
                        }
                        val body = ByteArray(length)
                        var offset = 0
                        while (offset < length) { val n = input.read(body, offset, length - offset); if (n < 0) break; offset += n }
                        requests.add(first to String(body, Charsets.UTF_8))
                        if (dropPost && first.startsWith("POST")) return@use
                        val (code, response) = when {
                            first.startsWith("GET") && first.contains("/transitions?") -> 200 to """{"transitions":[$transitions]}"""
                            first.startsWith("POST") && first.contains("/transitions") -> postCode to if (postCode == 204) "" else """{"errors":{"resolution":"Required field"}}"""
                            failRefresh -> 503 to "{}"
                            else -> 200 to issueFor(afterCategory)
                        }
                        val data = response.toByteArray(Charsets.UTF_8)
                        client.getOutputStream().apply {
                            write("HTTP/1.1 $code Test\r\nContent-Type: application/json\r\nContent-Length: ${data.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(data); flush()
                        }
                    }
                }
            }
        }
        private fun issueFor(category: String) = """{"id":"1","key":"CSL-1","fields":{"summary":"test","status":{"name":"${if (category == "done") "Закрыта" else "Выполняется"}","statusCategory":{"key":"$category"}}}}"""
        fun settings(type: JiraServerType = JiraServerType.SERVER_DC) = AppSettings(serverUrl = "http://127.0.0.1:$port", usernameOrEmail = "test", passwordOrToken = "test", serverType = type)
        override fun close() { running.set(false); server.close(); worker.join(1000) }
    }

    @Test fun closesOnlyIntoDoneAndIncludesCommentInSameRequest() = runBlocking {
        Fixture("$intermediate,$complete").use { s ->
            val result = JiraApiClient().performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, "Исправлено", settings = s.settings(), filterSettings = FilterSettings()).getOrThrow()
            assertEquals("done", result.updatedTicket!!.statusCategoryKey)
            val posts = s.requests.filter { it.first.startsWith("POST") }
            assertEquals(1, posts.size)
            val body = JsonParser.parseString(posts.single().second).asJsonObject
            assertEquals("2", body.getAsJsonObject("transition").get("id").asString)
            assertEquals("Исправлено", body.getAsJsonObject("update").getAsJsonArray("comment")[0].asJsonObject.getAsJsonObject("add").get("body").asString)
        }
    }

    @Test fun cloudUsesAdfCommentInTransition() = runBlocking {
        Fixture(complete).use { s ->
            JiraApiClient().performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, "Fixed", settings = s.settings(JiraServerType.CLOUD), filterSettings = FilterSettings()).getOrThrow()
            val post = s.requests.single { it.first.startsWith("POST") }
            assertTrue(post.first.contains("/rest/api/3/"))
            val body = JsonParser.parseString(post.second).asJsonObject.getAsJsonObject("update").getAsJsonArray("comment")[0].asJsonObject.getAsJsonObject("add").getAsJsonObject("body")
            assertEquals("doc", body.get("type").asString)
            assertEquals("Fixed", body.getAsJsonArray("content")[0].asJsonObject.getAsJsonArray("content")[0].asJsonObject.get("text").asString)
        }
    }

    @Test fun intermediateOnlyOrExplicitIntermediateNeverExecutesOrPostsComment() = runBlocking {
        Fixture(intermediate).use { s ->
            val client = JiraApiClient()
            val diagnostic = client.performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, "test", settings = s.settings(), filterSettings = FilterSettings()).getOrThrow()
            assertTrue(diagnostic.needsManualTransitionChoice)
            assertTrue(diagnostic.diagnosticOnly)
            assertEquals(listOf("1"), diagnostic.availableTransitions.map { it.id })
            assertTrue(client.performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, "test", "1", s.settings(), FilterSettings()).isFailure)
            assertTrue(s.requests.none { it.first.startsWith("POST") })
        }
        assertEquals(TicketStage.IN_PROGRESS, TicketStage.fromJiraStatus("Ожидание закрытия", "indeterminate"))
    }

    @Test fun diagnosticsShowMissingCategoryAndRequiredFieldsWithoutExecuting() = runBlocking {
        val unknown = """{"id":"42","name":"Закрыть","to":{"id":"99","name":"Завершено"},"fields":{"resolution":{"required":true,"name":"Решение"}}} """
        Fixture(unknown, afterCategory = "indeterminate").use { s ->
            val result = JiraApiClient().performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, "секретный текст", settings = s.settings(), filterSettings = FilterSettings()).getOrThrow()
            assertTrue(result.diagnosticOnly)
            assertTrue(result.statusMessage.contains("не указала категорию"))
            val tr = result.availableTransitions.single()
            assertEquals("99", tr.toStatusId)
            assertEquals(listOf("Решение"), tr.requiredFieldNames)
            assertTrue(s.requests.none { it.first.startsWith("POST") })
        }
        Fixture("", afterCategory = "indeterminate").use { s ->
            val result = JiraApiClient().performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, settings = s.settings(), filterSettings = FilterSettings()).getOrThrow()
            assertTrue(result.diagnosticOnly)
            assertTrue(result.availableTransitions.isEmpty())
            assertTrue(s.requests.none { it.first.startsWith("POST") })
        }
    }

    @Test fun postponeIsNotScheduledWhenOnlyIntermediateTransitionsAreAvailable() = runBlocking {
        Fixture(intermediate, afterCategory = "indeterminate").use { s ->
            val result = JiraApiClient().postponeAndCloseTicket("CSL-1", null, 1800000000000L, "завтра", settings = s.settings(), filterSettings = FilterSettings()).getOrThrow()
            assertTrue(result.diagnosticOnly)
            assertTrue(result.needsManualTransitionChoice)
            assertNull(result.postponedTicket)
            assertTrue(s.requests.none { it.first.startsWith("POST") })
        }
    }

    @Test fun manualChoiceDoesNotSendCommentUntilChosen() = runBlocking {
        val other = transition("4", "Архив 2", "Архив 2", "done")
        Fixture("$intermediate,$custom,$other").use { s ->
            val client = JiraApiClient()
            val prompt = client.performWorkflowAction("CSL-1", TicketWorkflowAction.REJECT, "Причина", settings = s.settings(), filterSettings = FilterSettings()).getOrThrow()
            assertTrue(prompt.needsManualTransitionChoice)
            assertEquals(listOf("3", "4"), prompt.availableTransitions.map { it.id })
            assertTrue(s.requests.none { it.first.startsWith("POST") })
            client.performWorkflowAction("CSL-1", TicketWorkflowAction.REJECT, "Причина", "3", s.settings(), FilterSettings()).getOrThrow()
            assertEquals(1, s.requests.count { it.first.startsWith("POST") })
        }
    }

    @Test fun staleStatusLostResponseOrRefreshFailureNeverReportsSuccessOrQueuesRetry() = runBlocking {
        for (s in listOf(Fixture(complete, afterCategory = "indeterminate"), Fixture(complete, dropPost = true), Fixture(complete, failRefresh = true))) {
            s.use {
                val result = JiraApiClient().performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, settings = s.settings(), filterSettings = FilterSettings())
                val e = result.exceptionOrNull() as JiraApiException
                assertTrue(e.message!!.contains("неизвестен"))
                assertFalse(e.isNetworkError)
                assertEquals(1, s.requests.count { it.first.startsWith("POST") })
            }
        }
    }

    @Test fun jiraValidationFailureIsReportedWithoutClaimingClosure() = runBlocking {
        Fixture(complete, postCode = 400).use { s ->
            val error = JiraApiClient().performWorkflowAction("CSL-1", TicketWorkflowAction.COMPLETE, settings = s.settings(), filterSettings = FilterSettings()).exceptionOrNull()
            assertTrue(error!!.message!!.contains("resolution"))
            assertEquals(1, s.requests.count { it.first.startsWith("POST") })
        }
    }
}
