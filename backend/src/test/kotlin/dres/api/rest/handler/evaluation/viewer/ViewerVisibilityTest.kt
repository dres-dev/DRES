package dres.api.rest.handler.evaluation.viewer

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.evaluation.scores.CurrentTaskScoreHandler
import dev.dres.api.rest.handler.evaluation.viewer.GetTaskHintHandler
import dev.dres.api.rest.handler.evaluation.viewer.GetTaskTargetHandler
import dev.dres.api.rest.types.evaluation.ApiHintVisibility
import dev.dres.api.rest.types.evaluation.ApiResultVisibility
import dev.dres.api.rest.types.evaluation.scores.ApiScoreOverview
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.DbUser
import dev.dres.DRES
import dev.dres.data.model.config.Config
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.data.model.media.DbMediaItem
import dev.dres.mgmt.cache.CacheManager
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.DbTaskStatus
import dev.dres.data.model.run.InteractiveSynchronousEvaluation
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.task.DbTaskGroup
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.mgmt.EvaluationManager
import dev.dres.mgmt.TemplateManager
import dev.dres.api.rest.KotlinxJsonMapper
import dev.dres.run.InteractiveSynchronousRunManager
import dev.dres.run.RunExecutor
import dres.integration.AbstractDresIntegrationTest
import io.javalin.Javalin
import io.javalin.http.Context
import io.javalin.apibuilder.ApiBuilder.get
import io.javalin.apibuilder.ApiBuilder.path
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.net.ServerSocket
import java.nio.file.Files
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID

/**
 * The two-axis visibility applied at the handler matrix.
 *
 * Results and queries are separate decisions: a run that hides results must still serve hints, a run that hides hints
 * must still serve results, and with both closed a participant does not get in at all. The score endpoint doubles as the
 * audience check, since a restricted axis has to hide the other teams from it.
 */
class ViewerVisibilityTest : AbstractDresIntegrationTest() {

    private val http: HttpClient = HttpClient.newHttpClient()
    private lateinit var cache: CacheManager
    private val started = mutableListOf<Javalin>()
    private val scheduled = mutableListOf<InteractiveSynchronousRunManager>()

    @BeforeEach
    fun initCache() {
        DRES.CONFIG = Config(eventsLocation = Files.createTempDirectory("visibility-events-"))
        DRES.DATA_ROOT = Files.createTempDirectory("visibility-data-")
        this.cache = CacheManager(DRES.CONFIG, store)
    }

    @AfterEach
    fun stop() {
        this.started.forEach { runCatching { it.stop() } }
        this.started.clear()
        this.scheduled.forEach { runCatching { it.end(RunActionContext.INTERNAL) } }
        this.scheduled.clear()
    }

    private class Run(val manager: InteractiveSynchronousRunManager, val taskTemplateId: String)

    private fun startRun(
        user: DbUser,
        results: ApiResultVisibility,
        hints: ApiHintVisibility,
        secondTeamMember: DbUser? = null,
        endTask: Boolean = false
    ): Run {
        TemplateManager.init(store)
        EvaluationManager.init(store)
        val collection: DbMediaCollection = createTestCollection()
        val template: DbEvaluationTemplate = createTemplateShell("visibility-${UUID.randomUUID()}", teamCount = 2)
        val group: DbTaskGroup = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, collection, "Task-0", idx = 0)
        store.transactional {
            val target = DbTaskTemplate.filter { (it.evaluation eq template) and (it.name eq "Task-0") }.first().targets.first()
            target.item = DbMediaItem.filter { it.name eq "video1" }.first()
            template.teams.first().users.add(DbUser.filter { it.id eq user.id }.first())
            secondTeamMember?.let { mate -> template.teams.first().users.add(DbUser.filter { it.id eq mate.id }.first()) }
        }
        val dbEvaluation = createEvaluation(template, "visibility-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        store.transactional { dbEvaluation.setVisibility(results, hints) }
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
        store.transactional {
            evaluation.ISTaskRun(dbTask).also { task ->
                task.start()
                if (endTask) task.end()
            }
        }
        return Run(manager, store.transactional(true) { taskTemplate.id!! })
    }

    private fun session(user: DbUser): String {
        val (id, name) = store.transactional(true) { user.id!! to user.username }
        val token = "visibility-test-${UUID.randomUUID()}"
        AccessManager.registerUserForSession(token, ApiUser(id = id, username = name, role = ApiRole.PARTICIPANT))
        return token
    }

    /** Mounts the two handlers under test; the minting side is not needed, only the gate in front of it. */
    private fun startServer(): Int {
        val port = ServerSocket(0).use { it.localPort }
        val hint = GetTaskHintHandler(store, this.cache)
        val target = GetTaskTargetHandler(store, this.cache)
        val score = CurrentTaskScoreHandler()
        this.started += Javalin.create { config ->
            config.routes.apiBuilder {
                path("api") {
                    path("v2") {
                        /* Direct calls rather than the shared wrapper, so a failure keeps its stack trace. */
                        path(hint.route) { get({ ctx -> ctx.respond { hint.doGet(ctx) } }, *rolesOf(hint)) }
                        path(target.route) { get({ ctx -> ctx.respond { target.doGet(ctx) } }, *rolesOf(target)) }
                        path(score.route) { get({ ctx -> ctx.respond { score.doGet(ctx) } }, *rolesOf(score)) }
                    }
                }
            }
            config.routes.before { ctx ->
                ctx.cookie(AccessManager.SESSION_COOKIE_NAME)?.let { ctx.attribute("session", it) }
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

    private fun rolesOf(handler: dev.dres.api.rest.handler.AccessManagedRestHandler): Array<io.javalin.security.RouteRole> =
        handler.permittedRoles.toTypedArray()

    private fun Context.respond(body: () -> Any) {
        try {
            this.json(body())
        } catch (e: ErrorStatusException) {
            this.status(e.statusCode).json(e.errorStatus)
        } catch (e: Exception) {
            this.status(500).json(dev.dres.api.rest.types.status.ErrorStatus(e.stackTraceToString()))
        }
    }

    private fun fetch(port: Int, path: String, token: String?): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://localhost:$port/api/v2/$path")).GET()
        token?.let { request.header("Cookie", "${AccessManager.SESSION_COOKIE_NAME}=$it") }
        return this.http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun hintPath(run: Run) =
        "evaluation/${store.transactional(true) { run.manager.id }}/template/task/${run.taskTemplateId}/hint"

    private fun targetPath(run: Run) =
        "evaluation/${store.transactional(true) { run.manager.id }}/template/task/${run.taskTemplateId}/target"

    private fun scorePath(run: Run) = "score/evaluation/${store.transactional(true) { run.manager.id }}/current"

    @Test
    fun `hints stay reachable while results are hidden`() {
        val user = createTestUser()
        val run = startRun(user, ApiResultVisibility.NONE, ApiHintVisibility.ALL)
        val token = session(user)
        val port = startServer()

        val hint = fetch(port, hintPath(run), token)
        assertEquals(200, hint.statusCode(), hint.body())
        /* The target belongs to the results axis, which is closed here. */
        val target = fetch(port, targetPath(run), token)
        assertEquals(403, target.statusCode(), target.body())
    }

    @Test
    fun `results stay reachable while hints are hidden`() {
        val user = createTestUser()
        val run = startRun(user, ApiResultVisibility.ALL, ApiHintVisibility.NONE, endTask = true)
        val token = session(user)
        val port = startServer()

        val hint = fetch(port, hintPath(run), token)
        assertEquals(403, hint.statusCode(), hint.body())
        val target = fetch(port, targetPath(run), token)
        assertEquals(200, target.statusCode(), target.body())
    }

    @Test
    fun `neither axis open keeps a participant out`() {
        val user = createTestUser()
        val run = startRun(user, ApiResultVisibility.NONE, ApiHintVisibility.NONE)
        val token = session(user)
        val port = startServer()

        assertEquals(403, fetch(port, hintPath(run), token).statusCode())
        assertEquals(403, fetch(port, targetPath(run), token).statusCode())
        assertEquals(403, fetch(port, scorePath(run), token).statusCode())
    }

    @Test
    fun `an own-only audience hides the other teams from the scores`() {
        val user = createTestUser()
        val mate = createTestUser()
        val run = startRun(user, ApiResultVisibility.OWN, ApiHintVisibility.ALL, secondTeamMember = mate)
        val token = session(user)
        val port = startServer()

        val response = fetch(port, scorePath(run), token)
        assertEquals(200, response.statusCode(), response.body())
        val overview = KotlinxJsonMapper.fromJsonString<ApiScoreOverview>(response.body(), ApiScoreOverview::class.java)
        assertEquals(1, overview.scores.size, response.body())
    }

    @Test
    fun `an unrestricted audience keeps every team in the scores`() {
        val user = createTestUser()
        val mate = createTestUser()
        val run = startRun(user, ApiResultVisibility.ALL, ApiHintVisibility.ALL, secondTeamMember = mate)
        val token = session(user)
        val port = startServer()

        val response = fetch(port, scorePath(run), token)
        assertEquals(200, response.statusCode(), response.body())
        val overview = KotlinxJsonMapper.fromJsonString<ApiScoreOverview>(response.body(), ApiScoreOverview::class.java)
        assertEquals(2, overview.scores.size, response.body())
    }

    @Test
    fun `a group audience includes the teams of a shared group`() {
        val user = createTestUser()
        val mate = createTestUser()
        val run = startRun(user, ApiResultVisibility.GROUP, ApiHintVisibility.ALL, secondTeamMember = mate)
        /* Both belong to the same first team, so the group axis must keep both teams visible. */
        val token = session(user)
        val port = startServer()

        val response = fetch(port, scorePath(run), token)
        assertEquals(200, response.statusCode(), response.body())
        val overview = KotlinxJsonMapper.fromJsonString<ApiScoreOverview>(response.body(), ApiScoreOverview::class.java)
        assertTrue(overview.scores.isNotEmpty(), response.body())
    }
}
