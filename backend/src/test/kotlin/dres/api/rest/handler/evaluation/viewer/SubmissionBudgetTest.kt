package dres.api.rest.handler.evaluation.viewer

import dev.dres.DRES
import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.KotlinxJsonMapper
import dev.dres.api.rest.handler.evaluation.viewer.GetCurrentTaskHandler
import dev.dres.api.rest.types.evaluation.ApiTaskTemplateInfo
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.config.Config
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.DbTaskStatus
import dev.dres.data.model.run.InteractiveSynchronousEvaluation
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.task.DbTaskGroup
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.task.options.DbConfiguredOption
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.data.model.template.team.DbTeam
import dev.dres.mgmt.EvaluationManager
import dev.dres.mgmt.TemplateManager
import dev.dres.run.InteractiveSynchronousRunManager
import dev.dres.run.RunExecutor
import dres.integration.AbstractDresIntegrationTest
import io.javalin.Javalin
import io.javalin.apibuilder.ApiBuilder.get
import io.javalin.apibuilder.ApiBuilder.path
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import kotlinx.dnq.query.filter
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.util.UUID

/**
 * Tests that the current task reports how much of each configured submission limit the team already spent.
 *
 * A participant used to learn about a limit only from the rejection, which is late to change strategy. Every number
 * reported here is the same number the filter compares against.
 */
class SubmissionBudgetTest : AbstractDresIntegrationTest() {

    private val http: HttpClient = HttpClient.newHttpClient()
    private val started = mutableListOf<Javalin>()
    private val scheduled = mutableListOf<InteractiveSynchronousRunManager>()

    /** A started run with one running task. */
    private class Run(val manager: InteractiveSynchronousRunManager, val dbTask: DbTask, val task: InteractiveSynchronousEvaluation.ISTaskRun, val team: DbTeam)

    @BeforeEach
    fun prepare() {
        DRES.CONFIG = Config(eventsLocation = Files.createTempDirectory("dres-budget-events-"))
        DRES.AUDIT_LOG_ROOT = Files.createTempDirectory("dres-budget-audit-")
    }

    @AfterEach
    fun stopServers() {
        this.started.forEach { runCatching { it.stop() } }
        this.started.clear()
        this.scheduled.forEach { manager -> runCatching { manager.end(RunActionContext.INTERNAL) } }
        this.scheduled.clear()
    }

    /** Enables the given limit options on the task type of [group]. */
    private fun enableLimits(group: DbTaskGroup, limits: Map<ApiSubmissionOption, Int>) {
        store.transactional {
            for ((apiOption, limit) in limits) {
                val option = DbSubmissionOption.filter { it.description eq apiOption.name }.first()
                group.type.submission.add(option)
                group.type.configurations.add(DbConfiguredOption.new {
                    this.key = "${option.description}.limit"
                    this.value = limit.toString()
                })
            }
        }
    }

    /** Builds a started run whose task is RUNNING and whose single team is [user]'s. */
    private fun startRun(user: DbUser, limits: Map<ApiSubmissionOption, Int> = emptyMap()): Run {
        TemplateManager.init(store)
        EvaluationManager.init(store)
        val collection: DbMediaCollection = createTestCollection()
        val template = createTemplateShell("budget-${UUID.randomUUID()}", teamCount = 1)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, collection, "Task-0", idx = 0)
        store.transactional { template.teams.first().users.add(DbUser.filter { it.id eq user.id }.first()) }
        enableLimits(group, limits)
        val dbEvaluation = createEvaluation(template, "budget-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        store.transactional { dbEvaluation.participantCanView = true }
        val evaluation = store.transactional(true) { InteractiveSynchronousEvaluation(store, dbEvaluation) }
        val manager = store.transactional(true) { InteractiveSynchronousRunManager(evaluation, store) }
        RunExecutor.schedule(manager)
        manager.start(RunActionContext.INTERNAL)
        this.scheduled += manager
        val taskTemplate = store.transactional(true) {
            DbTaskTemplate.filter { it.id eq evaluation.getCurrentTaskTemplate().id!! }.first()
        }
        val dbTask = store.transactional {
            DbTask.new {
                status = DbTaskStatus.CREATED
                this.evaluation = evaluation.dbEvaluation
                this.template = taskTemplate
            }
        }
        val task = store.transactional { evaluation.ISTaskRun(dbTask).also { it.start() } }
        val team = store.transactional(true) { evaluation.dbEvaluation.template.teams.first() }
        return Run(manager, dbTask, task, team)
    }

    private fun session(user: DbUser): String {
        val (id, name) = store.transactional(true) { user.id!! to user.username }
        val token = "budget-test-${UUID.randomUUID()}"
        AccessManager.registerUserForSession(token, ApiUser(id = id, username = name, role = ApiRole.PARTICIPANT))
        return token
    }

    private fun startServer(): Int {
        val port = ServerSocket(0).use { it.localPort }
        val handler = GetCurrentTaskHandler(store)
        this.started += Javalin.create { config ->
            config.routes.apiBuilder {
                path("api") {
                    path("v2") {
                        path(handler.route) { get(handler::get, *handler.permittedRoles.toTypedArray()) }
                    }
                }
            }
            config.routes.before { ctx ->
                ctx.cookie(AccessManager.SESSION_COOKIE_NAME)?.let { ctx.attribute("session", it) }
                ctx.queryParam("session")?.let { ctx.attribute("session", it) }
            }
            config.routes.exception(ErrorStatusException::class.java) { e, ctx ->
                ctx.status(e.statusCode).json(e.errorStatus)
            }
            config.routes.exception(Exception::class.java) { e, ctx ->
                ctx.status(500).json(dev.dres.api.rest.types.status.ErrorStatus(e.stackTraceToString()))
            }
        }.start(port)
        return port
    }

    private fun fetch(port: Int, evaluationId: String, token: String): HttpResponse<String> =
        this.http.send(
            HttpRequest.newBuilder(URI.create("http://localhost:$port/api/v2/evaluation/$evaluationId/task"))
                .header("Cookie", "${AccessManager.SESSION_COOKIE_NAME}=$token")
                .GET().build(),
            HttpResponse.BodyHandlers.ofString()
        )

    @Test
    fun `reports the limits the task type configures`() {
        val user = createTestUser()
        val run = startRun(user, mapOf(ApiSubmissionOption.LIMIT_TOTAL_PER_TEAM to 5, ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM to 1))
        val token = session(user)
        val port = startServer()

        val response = fetch(port, store.transactional(true) { run.manager.id }, token)
        assertEquals(200, response.statusCode(), response.body())
        val info = KotlinxJsonMapper.fromJsonString<ApiTaskTemplateInfo>(response.body(), ApiTaskTemplateInfo::class.java)
        assertEquals(2, info.submissionBudget.size)
        assertTrue(info.submissionBudget.all { it.used == 0 }, response.body())
        assertEquals(setOf(5, 1), info.submissionBudget.map { it.limit }.toSet())
    }

    @Test
    fun `counts what the team already used`() {
        val user = createTestUser()
        val run = startRun(user, mapOf(ApiSubmissionOption.LIMIT_TOTAL_PER_TEAM to 5))
        createSubmission(run.dbTask, run.team, user, "WRONG")
        createSubmission(run.dbTask, run.team, user, "WRONG")
        val token = session(user)
        val port = startServer()

        val response = fetch(port, store.transactional(true) { run.manager.id }, token)
        assertEquals(200, response.statusCode(), response.body())
        val info = KotlinxJsonMapper.fromJsonString<ApiTaskTemplateInfo>(response.body(), ApiTaskTemplateInfo::class.java)
        val budget = info.submissionBudget.single()
        assertEquals(2, budget.used)
        assertEquals(3, budget.limit - budget.used)
    }

    @Test
    fun `omits limits that are not configured`() {
        val user = createTestUser()
        val run = startRun(user, mapOf(ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM to 1))
        val token = session(user)
        val port = startServer()

        val response = fetch(port, store.transactional(true) { run.manager.id }, token)
        assertEquals(200, response.statusCode(), response.body())
        val info = KotlinxJsonMapper.fromJsonString<ApiTaskTemplateInfo>(response.body(), ApiTaskTemplateInfo::class.java)
        assertEquals(listOf(dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM), info.submissionBudget.map { it.option })
    }

    @Test
    fun `reports no budget when nothing is limited`() {
        val user = createTestUser()
        val run = startRun(user)
        val token = session(user)
        val port = startServer()

        val response = fetch(port, store.transactional(true) { run.manager.id }, token)
        assertEquals(200, response.statusCode(), response.body())
        val info = KotlinxJsonMapper.fromJsonString<ApiTaskTemplateInfo>(response.body(), ApiTaskTemplateInfo::class.java)
        assertTrue(info.submissionBudget.isEmpty(), response.body())
    }

    @Test
    fun `rejects a user outside every team`() {
        val user = createTestUser()
        val run = startRun(user)
        val outsider = createTestUser()
        val token = session(outsider)
        val port = startServer()

        assertEquals(401, fetch(port, store.transactional(true) { run.manager.id }, token).statusCode())
    }
}
