package dres.api.rest.handler.evaluation.scores

import dev.dres.DRES
import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.evaluation.scores.ListScoreboardsHandler
import dev.dres.api.rest.handler.evaluation.scores.ListScoreSeriesHandler
import dev.dres.api.rest.handler.evaluation.scores.TeamGroupHistoryHandler
import dev.dres.api.rest.handler.evaluation.scores.TeamGroupScoreHandler
import dev.dres.api.rest.handler.evaluation.scores.TeamGroupScores
import dev.dres.api.rest.handler.evaluation.viewer.GetEvaluationInfoHandler
import dev.dres.api.rest.types.evaluation.ApiEvaluationInfo
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.config.Config
import dev.dres.data.model.media.DbMediaCollection
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.DbTaskStatus
import dev.dres.data.model.run.InteractiveSynchronousEvaluation
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.task.DbTaskGroup
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.team.DbTeam
import dev.dres.data.model.template.team.DbTeamAggregator
import dev.dres.data.model.template.team.DbTeamGroup
import dev.dres.mgmt.EvaluationManager
import dev.dres.mgmt.TemplateManager
import dev.dres.run.InteractiveSynchronousRunManager
import dev.dres.run.RunExecutor
import dres.integration.AbstractDresIntegrationTest
import io.javalin.Javalin
import io.javalin.apibuilder.ApiBuilder.get
import io.javalin.apibuilder.ApiBuilder.path
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
 * Tests the team group values and their history.
 *
 * Team groups were aggregated but never refreshed, so every group permanently reported zero. These tests pin what an
 * actual value depends on: that it is recomputed from the submissions on read, that a team without a score counts as
 * zero, that the history endpoint records changes, and that the values are reachable from the viewer-facing payloads
 * a widget needs.
 */
class TeamGroupScoreTest : AbstractDresIntegrationTest() {

    private val http: HttpClient = HttpClient.newHttpClient()
    private val started = mutableListOf<Javalin>()
    private val scheduled = mutableListOf<InteractiveSynchronousRunManager>()
    private lateinit var groupName: String

    /** A started run with one running task, a team group covering the first teams and the task's [DbTask]. */
    private class Run(
        val manager: InteractiveSynchronousRunManager,
        val task: InteractiveSynchronousEvaluation.ISTaskRun,
        val dbTask: DbTask,
        val teams: List<DbTeam>
    )

    @BeforeEach
    fun prepare() {
        DRES.CONFIG = Config(eventsLocation = Files.createTempDirectory("dres-teams-events-"))
        DRES.AUDIT_LOG_ROOT = Files.createTempDirectory("dres-teams-audit-")
        this.groupName = "Group-${UUID.randomUUID()}"
    }

    @AfterEach
    fun cleanupServers() {
        this.started.forEach { runCatching { it.stop() } }
        this.started.clear()
        this.scheduled.forEach { manager -> runCatching { manager.end(RunActionContext.INTERNAL) } }
        this.scheduled.clear()
    }

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private fun addViewer(template: DbEvaluationTemplate, user: DbUser) = store.transactional {
        template.viewers.add(DbUser.filter { it.id eq user.id }.first())
    }

    private fun session(user: DbUser, role: ApiRole): String {
        val (id, name) = store.transactional(true) { user.id!! to user.username }
        val token = "teams-test-${UUID.randomUUID()}"
        AccessManager.registerUserForSession(token, ApiUser(id = id, username = name, role = role))
        return token
    }

    /**
     * Builds a started sync run whose single task is already RUNNING, with a team group covering the first
     * [groupSize] teams.
     *
     * [viewer] is attached to the template before the run snapshots it, because a run manager keeps its own copy.
     */
    private fun startRun(
        aggregation: String = "MAX",
        groupSize: Int = 2,
        viewer: DbUser? = null,
        configure: (DbEvaluationTemplate) -> Unit = {}
    ): Run {
        TemplateManager.init(store)
        EvaluationManager.init(store)
        val collection: DbMediaCollection = createTestCollection()
        val template = createTemplateShell("teams-${UUID.randomUUID()}", teamCount = 2)
        val taskGroup: DbTaskGroup = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, taskGroup, collection, "Task-0", idx = 0)
        val memberIds = store.transactional(true) { template.teams.asSequence().map { it.id }.toList() }
        store.transactional {
            val aggregator = DbTeamAggregator.filter { it.description eq aggregation }.first()
            val created = DbTeamGroup.new {
                name = this@TeamGroupScoreTest.groupName
                defaultAggregator = aggregator
            }
            /* `evaluation` is a read-only xdParent, so the group is attached through the parent link. */
            template.teamGroups.add(created)
            memberIds.take(groupSize).forEach { id ->
                created.teams.add(DbTeam.filter { it.id eq id }.first())
            }
        }
        viewer?.let { this.addViewer(template, it) }
        configure(template)
        val dbEvaluation = createEvaluation(template, "teams-run-${UUID.randomUUID()}", "INTERACTIVE_SYNCHRONOUS")
        val evaluation = store.transactional(true) { InteractiveSynchronousEvaluation(store, dbEvaluation) }
        val manager = store.transactional(true) { InteractiveSynchronousRunManager(evaluation, store) }
        RunExecutor.schedule(manager)
        manager.start(RunActionContext.INTERNAL)
        this.scheduled += manager

        /* Two-phase task creation, mirroring InteractiveSynchronousRunManager.startTask(). */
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
        /* The run keeps a copy of the template, so the teams of the copy are the ones that score. */
        val teams = store.transactional(true) { evaluation.dbEvaluation.template.teams.asSequence().toList() }
        return Run(manager, task, dbTask, teams)
    }

    private fun correctSubmission(run: Run, teamIndex: Int) {
        createSubmission(run.dbTask, run.teams[teamIndex], createTestUser(), "CORRECT")
        /* Scorers cache their result; on a submit, production code invalidates them the same way. */
        run.task.scorer.invalidate()
    }

    private fun startServer(): Int {
        val port = ServerSocket(0).use { it.localPort }
        val list = TeamGroupScoreHandler()
        val history = TeamGroupHistoryHandler()
        val boards = ListScoreboardsHandler()
        val series = ListScoreSeriesHandler()
        /* The series handler collects from the event stream, which therefore has to be running. */
        dev.dres.run.eventstream.EventStreamProcessor.init()
        val info = GetEvaluationInfoHandler()
        val app = Javalin.create { config ->
            config.routes.apiBuilder {
                path("api") {
                    path("v2") {
                        path(list.route) { get(list::get, *list.permittedRoles.toTypedArray()) }
                        path(history.route) { get(history::get, *history.permittedRoles.toTypedArray()) }
                        path(boards.route) { get(boards::get, *boards.permittedRoles.toTypedArray()) }
                        path(series.route) { get(series::get, *series.permittedRoles.toTypedArray()) }
                        path(info.route) { get(info::get, *info.permittedRoles.toTypedArray()) }
                    }
                }
            }
            config.routes.before { ctx ->
                ctx.cookie(AccessManager.SESSION_COOKIE_NAME)?.let { ctx.attribute("session", it) }
                ctx.queryParam("session")?.let { ctx.attribute("session", it) }
            }
            config.routes.exception(dev.dres.api.rest.types.status.ErrorStatusException::class.java) { e, ctx ->
                ctx.status(e.statusCode).json(e.errorStatus)
            }
        }.start(port)
        this.started += app
        return port
    }

    private fun get(port: Int, path: String, session: String?): HttpResponse<String> {
        val builder = HttpRequest.newBuilder(URI("http://localhost:$port$path"))
        if (session != null) builder.header("Cookie", "${AccessManager.SESSION_COOKIE_NAME}=$session")
        return this.http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
    }

    // ── Values ────────────────────────────────────────────────────────────────

    @Test
    fun `a group value reflects the submissions of its teams`() {
        val run = this.startRun(aggregation = "MAX")
        this.correctSubmission(run, teamIndex = 0)

        val values = TeamGroupScores.refresh(run.manager, run.task)

        val value = values.single()
        assertEquals(this.groupName, value.name)
        assertTrue(value.value > 0.0, "A correct submission must produce a group value above zero, was ${value.value}")
        assertEquals(2, value.teams.size)
    }

    /** The defect that made the endpoint useless: values were only ever zero because nothing recomputed them. */
    @Test
    fun `a group value is zero before any submission and non-zero afterwards`() {
        val run = this.startRun(aggregation = "SUM")

        assertEquals(0.0, TeamGroupScores.refresh(run.manager, run.task).single().value)
        this.correctSubmission(run, teamIndex = 1)
        assertTrue(TeamGroupScores.refresh(run.manager, run.task).single().value > 0.0)
    }

    @Test
    fun `a sum equals the sum of the group's team scores`() {
        val run = this.startRun(aggregation = "SUM")
        this.correctSubmission(run, teamIndex = 0)
        this.correctSubmission(run, teamIndex = 1)

        val value = TeamGroupScores.refresh(run.manager, run.task).single()

        assertEquals(value.teams.sumOf { it.score }, value.value)
    }

    @Test
    fun `the group value is reported with its member teams`() {
        val run = this.startRun()
        this.correctSubmission(run, teamIndex = 0)

        val teams = TeamGroupScores.refresh(run.manager, run.task).single().teams
        val expected = store.transactional(true) { run.teams.map { it.id } }

        assertEquals(expected, teams.map { it.teamId })
        assertTrue(teams.first().score > 0.0, "The scoring team must be identifiable in the payload")
        assertEquals(0.0, teams.last().score)
    }

    // ── History ───────────────────────────────────────────────────────────────

    @Test
    fun `the history records the value once per change`() {
        val run = this.startRun(aggregation = "SUM")
        TeamGroupScores.refresh(run.manager, run.task)
        this.correctSubmission(run, teamIndex = 0)
        TeamGroupScores.refresh(run.manager, run.task)
        TeamGroupScores.refresh(run.manager, run.task)
        this.correctSubmission(run, teamIndex = 1)
        TeamGroupScores.refresh(run.manager, run.task)

        val history = TeamGroupScores.history(run.manager, run.task, this.groupName)

        assertNotNull(history)
        /* One sample for the initial zero, one per actual change, and no duplicates for repeated reads. */
        assertEquals(3, history!!.sequence.size)
        assertTrue(history.sequence.zipWithNext().all { (a, b) -> a.value != b.value })
        assertTrue(history.sequence.map { it.timestamp }.zipWithNext().all { (a, b) -> a <= b })
    }

    // ── HTTP ──────────────────────────────────────────────────────────────────

    @Test
    fun `the list endpoint serves the value to a viewer`() {
        val viewer = createTestUser()
        val run = this.startRun(viewer = viewer)
        this.correctSubmission(run, teamIndex = 0)
        val port = this.startServer()

        val response = this.get(port, "/api/v2/score/evaluation/${run.manager.id}/teamGroup/list", this.session(viewer, ApiRole.VIEWER))

        assertEquals(200, response.statusCode())
        assertTrue(response.body().contains(this.groupName))
    }

    @Test
    fun `the history endpoint serves the series to a viewer`() {
        val viewer = createTestUser()
        val run = this.startRun(viewer = viewer)
        this.correctSubmission(run, teamIndex = 0)
        val port = this.startServer()

        val response = this.get(port, "/api/v2/score/evaluation/${run.manager.id}/teamGroup/history/${this.groupName}", this.session(viewer, ApiRole.VIEWER))

        assertEquals(200, response.statusCode())
        assertTrue(response.body().contains("\"sequence\""))
    }

    @Test
    fun `the group is addressable through the score series endpoint`() {
        val viewer = createTestUser()
        val run = this.startRun(viewer = viewer)
        this.correctSubmission(run, teamIndex = 0)
        val port = this.startServer()
        val session = this.session(viewer, ApiRole.VIEWER)

        /* Reading the series must also refresh the values, otherwise the series only fills while someone looks. */
        this.get(port, "/api/v2/score/evaluation/${run.manager.id}/teamGroup/list", session)
        val response = this.get(port, "/api/v2/score/evaluation/${run.manager.id}/series/${this.groupName}", session)

        assertEquals(200, response.statusCode())
        assertTrue(response.body().contains(this.groupName))
        assertTrue(response.body().contains("\"points\""))
    }

    @Test
    fun `an unknown group is reported as missing`() {
        val viewer = createTestUser()
        val run = this.startRun(viewer = viewer)
        val port = this.startServer()

        val response = this.get(port, "/api/v2/score/evaluation/${run.manager.id}/teamGroup/history/nope", this.session(viewer, ApiRole.VIEWER))

        assertEquals(404, response.statusCode())
    }

    @Test
    fun `a viewer that may not observe the run is denied`() {
        val outsider = createTestUser()
        val run = this.startRun()
        val port = this.startServer()

        val response = this.get(port, "/api/v2/score/evaluation/${run.manager.id}/teamGroup/list", this.session(outsider, ApiRole.VIEWER))

        assertEquals(401, response.statusCode())
    }

    @Test
    fun `the scoreboard list names the group as an addressable series`() {
        val viewer = createTestUser()
        val run = this.startRun(viewer = viewer)
        val port = this.startServer()

        val response = this.get(port, "/api/v2/score/evaluation/${run.manager.id}/scoreboard/list", this.session(viewer, ApiRole.VIEWER))

        assertEquals(200, response.statusCode())
        assertTrue(response.body().contains(this.groupName))
    }

    @Test
    fun `the evaluation info names the member teams of a group`() {
        val viewer = createTestUser()
        val run = this.startRun(viewer = viewer)
        val port = this.startServer()

        val response = this.get(port, "/api/v2/evaluation/${run.manager.id}/info", this.session(viewer, ApiRole.VIEWER))

        assertEquals(200, response.statusCode())
        assertTrue(response.body().contains(this.groupName))
        val info = ApiEvaluationInfo(run.manager)
        assertEquals(store.transactional(true) { run.teams.map { it.id } }, info.teamGroups.single().teams)
    }

    // ── Task scoping ──────────────────────────────────────────────────────────

    @Test
    fun `an ended task keeps reporting its final value`() {
        val run = this.startRun()
        this.correctSubmission(run, teamIndex = 0)
        val before = TeamGroupScores.refresh(run.manager, run.task).single().value
        store.transactional { run.task.end() }
        assertEquals(ApiTaskStatus.ENDED, run.task.status)

        val values = TeamGroupScores.refresh(run.manager, TeamGroupScores.currentTask(run.manager)!!)

        assertEquals(before, values.single().value)
        assertNotEquals(0.0, values.single().value)
    }
}
