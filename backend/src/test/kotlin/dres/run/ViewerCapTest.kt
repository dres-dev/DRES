package dres.run

import dev.dres.DRES
import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.ViewerInfo
import dev.dres.api.rest.types.evaluation.ApiHintVisibility
import dev.dres.api.rest.types.evaluation.ApiResultVisibility
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.config.Config
import dev.dres.data.model.run.InteractiveSynchronousEvaluation
import dev.dres.data.model.run.RunActionContext
import dev.dres.mgmt.EvaluationManager
import dev.dres.mgmt.TemplateManager
import dev.dres.run.InteractiveSynchronousRunManager
import dev.dres.run.RunExecutor
import dev.dres.run.eventstream.EventStreamProcessor
import dres.integration.AbstractDresIntegrationTest
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import io.javalin.Javalin
import io.javalin.apibuilder.ApiBuilder.path
import io.javalin.apibuilder.ApiBuilder.ws
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.BeforeAll
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.WebSocket
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CompletionStage
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The viewer cap: one user may hold a fixed number of observer connections, a team a fixed number of connections in
 * total.
 *
 * The count is of live connections, so closing one has to free a slot again; otherwise a reload would lock a viewer out
 * of its own run.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ViewerCapTest : AbstractDresIntegrationTest() {

    companion object {
        @BeforeAll
        @JvmStatic
        fun initGlobals() {
            DRES.CONFIG = Config(eventsLocation = Files.createTempDirectory("cap-events-"))
            DRES.AUDIT_LOG_ROOT = Files.createTempDirectory("cap-audit-")
            EventStreamProcessor.init()
        }
    }

    private class Listener : WebSocket.Listener {
        val received = LinkedBlockingQueue<String>()
        override fun onOpen(webSocket: WebSocket) = webSocket.request(1)
        override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            received.add(data.toString())
            webSocket.request(1)
            return null
        }
    }

    private val http: HttpClient = HttpClient.newHttpClient()
    private val started = mutableListOf<Javalin>()
    private val scheduled = mutableListOf<InteractiveSynchronousRunManager>()

    @AfterEach
    fun stop() {
        this.started.forEach { runCatching { it.stop() } }
        this.started.clear()
        this.scheduled.forEach { runCatching { it.end(RunActionContext.INTERNAL) } }
        this.scheduled.clear()
    }

    private fun startServer(): Int {
        val port = ServerSocket(0).use { it.localPort }
        this.started += Javalin.create { config ->
            config.routes.apiBuilder { path("api") { ws("ws/run", RunExecutor::accept) } }
            config.routes.before { ctx ->
                ctx.cookie(AccessManager.SESSION_COOKIE_NAME)?.let { ctx.attribute("session", it) }
            }
        }.start(port)
        return port
    }

    private fun startRun(perUser: Int, perTeam: Int, teamMembers: List<DbUser>): String {
        TemplateManager.init(store)
        EvaluationManager.init(store)
        val collection = createTestCollection()
        val template = createTemplateShell("cap-${UUID.randomUUID()}", teamCount = 1)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, collection, "Task-0", idx = 0)
        store.transactional {
            teamMembers.forEach { member ->
                template.teams.first().users.add(DbUser.filter { it.id eq member.id }.first())
            }
        }
        val dbEvaluation = createEvaluation(template, "cap-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        store.transactional {
            dbEvaluation.setVisibility(ApiResultVisibility.ALL, ApiHintVisibility.ALL)
            dbEvaluation.setViewerLimits(perUser, perTeam)
        }
        val evaluation = store.transactional(true) { InteractiveSynchronousEvaluation(store, dbEvaluation) }
        val manager = store.transactional(true) { InteractiveSynchronousRunManager(evaluation, store) }
        RunExecutor.schedule(manager)
        manager.start(RunActionContext.INTERNAL)
        this.scheduled += manager
        return store.transactional(true) { manager.id }
    }

    private fun session(role: ApiRole): String {
        val user = createTestUser()
        val (id, name) = store.transactional(true) { user.id!! to user.username }
        val token = "cap-test-${UUID.randomUUID()}"
        AccessManager.registerUserForSession(token, ApiUser(id = id, username = name, role = role))
        return token
    }

    private fun connect(port: Int, token: String): Pair<WebSocket, Listener> {
        val listener = Listener()
        val socket = this.http.newWebSocketBuilder()
            .header("Cookie", "${AccessManager.SESSION_COOKIE_NAME}=$token")
            .buildAsync(URI("ws://localhost:$port/api/ws/run"), listener)
            .get(10, TimeUnit.SECONDS)
        return socket to listener
    }

    private fun register(socket: WebSocket, evaluationId: String) {
        socket.sendText("""{"evaluationId":"$evaluationId","type":"REGISTER"}""", true).get(10, TimeUnit.SECONDS)
    }

    /** Waits for the answer to a REGISTER and returns the full answer. */
    private fun answer(listener: Listener): String {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            val message = listener.received.poll(deadline - System.currentTimeMillis(), TimeUnit.MILLISECONDS) ?: break
            if (message.contains("ERROR") || message.contains("REGISTERED")) return message
        }
        return "<no answer>"
    }

    private fun refused(listener: Listener): Boolean = this.answer(listener).contains("ERROR")

    private fun sessionFor(user: DbUser): String {
        val (id, name) = store.transactional(true) { user.id!! to user.username }
        val token = "cap-test-${UUID.randomUUID()}"
        AccessManager.registerUserForSession(token, ApiUser(id = id, username = name, role = ApiRole.PARTICIPANT))
        return token
    }

    @Test
    fun `a second connection of the same user is refused`() {
        val user = createTestUser()
        val token = sessionFor(user)
        val evaluationId = startRun(perUser = 1, perTeam = 0, teamMembers = listOf(user))
        val port = startServer()

        val (first, firstListener) = connect(port, token)
        try {
            register(first, evaluationId)
            assertFalse(refused(firstListener), "the first connection must be accepted")

            val (second, secondListener) = connect(port, token)
            try {
                register(second, evaluationId)
                assertTrue(refused(secondListener), "the second connection must be refused")
            } finally {
                runCatching { second.abort() }
            }

            /* Closing the first frees the slot again, so a reload is not locked out. */
            first.abort()
            Thread.sleep(500)
            val (third, thirdListener) = connect(port, token)
            try {
                register(third, evaluationId)
                assertFalse(refused(thirdListener), "a closed connection must free its slot")
            } finally {
                runCatching { third.abort() }
            }
        } finally {
            runCatching { first.abort() }
        }
    }

    @Test
    fun `a second member of the same team is refused by the team limit`() {
        val first = createTestUser()
        val second = createTestUser()
        val evaluationId = startRun(perUser = 0, perTeam = 1, teamMembers = listOf(first, second))
        val port = startServer()

        val firstToken = sessionFor(first)
        val (socket, listener) = connect(port, firstToken)
        try {
            register(socket, evaluationId)
            assertFalse(refused(listener), "the first team member must be accepted")

            val secondToken = sessionFor(second)
            val (other, otherListener) = connect(port, secondToken)
            try {
                register(other, evaluationId)
                assertTrue(refused(otherListener), "the second connection of the team must be refused")
            } finally {
                runCatching { other.abort() }
            }
        } finally {
            runCatching { socket.abort() }
        }
    }

    @Test
    fun `an admin is not counted`() {
        val evaluationId = startRun(perUser = 1, perTeam = 0, teamMembers = emptyList())
        val port = startServer()
        val adminToken = session(ApiRole.ADMIN)

        val (first, firstListener) = connect(port, adminToken)
        val (second, secondListener) = connect(port, adminToken)
        try {
            register(first, evaluationId)
            assertFalse(refused(firstListener), "an admin must be accepted")
            register(second, evaluationId)
            assertFalse(refused(secondListener), "a second admin connection must also be accepted")
        } finally {
            runCatching { first.abort() }
            runCatching { second.abort() }
        }
    }
}
