package dev.dres.run

import dev.dres.api.rest.types.ViewerInfo
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.data.model.run.*
import dev.dres.data.model.admin.UserId
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.EvaluationRun
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.run.interfaces.TaskRun
import dev.dres.data.model.submissions.*
import dev.dres.data.model.template.task.TaskTemplateId
import dev.dres.run.score.scoreboard.Scoreboard
import dev.dres.run.validation.interfaces.JudgementValidator
import jetbrains.exodus.database.TransientEntityStore

/**
 * A managing class for concrete executions of [DbEvaluationTemplate], i.e. [InteractiveSynchronousEvaluation]s.
 *
 * @see InteractiveSynchronousEvaluation
 *
 * @author Ralph Gasser
 * @version 2.0.0
 */
interface RunManager : Runnable {

    companion object {
        /** The maximum number of errors that may occur in a run loop befor aborting execution. */
        const val MAXIMUM_RUN_LOOP_ERROR_COUNT = 5

        /**
         * Pause per consecutive run-loop error, multiplied by the error count.
         *
         * A failing iteration used to be retried immediately, which burned the whole error budget within
         * milliseconds: a run died before anyone could see the log line that explained why.
         */
        const val RUN_LOOP_ERROR_BACKOFF_MS = 1_000L
    }


    /** Unique, public [EvaluationId] for this [RunManager]. */
    val id: EvaluationId

    /** A name for identifying this [RunManager]. */
    val name: String

    /** The [DbEvaluation] instance that backs this [RunManager]. */
    val evaluation: EvaluationRun

    /** The [EvaluationTemplate] that is executed / run by this [RunManager]. */
    val template: ApiEvaluationTemplate

    /** List of [Scoreboard]s for this [RunManager]. */
    val scoreboards: List<Scoreboard>

    /** Current [RunManagerStatus] of the [RunManager]. */
    val status: RunManagerStatus

    /** [JudgementValidator]s for all tasks that use them */
    val judgementValidators: List<JudgementValidator>

    /** [JudgementValidator]s for all tasks that use them */
    val runProperties: ApiRunProperties

    /** The [TransientEntityStore] that backs this [InteractiveRunManager]. */
    val store: TransientEntityStore

    /**
     * Starts this [RunManager] moving [RunManager.status] from [RunManagerStatus.CREATED] to
     * [RunManagerStatus.ACTIVE]. A [RunManager] can refuse to start.
     *
     * As all state affecting methods, this method throws an [IllegalStateException] if invocation
     * does not match the current state.
     *
     * @param context The [RunActionContext] for this invocation.
     * @throws IllegalStateException If [RunManager] was not in status [RunManagerStatus.CREATED]
     */
    fun start(context: RunActionContext)

    /**
     * Ends this [RunManager] moving [RunManager.status] from [RunManagerStatus.ACTIVE] to
     * [RunManagerStatus.TERMINATED]. A [RunManager] can refuse to terminate.
     *
     * As all state affecting methods, this method throws an [IllegalStateException] if invocation
     * does not match the current state.
     *
     * @param context The [RunActionContext] for this invocation.
     * @throws IllegalStateException If [RunManager] was not in status [RunManagerStatus.ACTIVE]
     */
    fun end(context: RunActionContext)

    /**
     * Updates the [ApiRunProperties] for this [RunManager].
     *
     * @param properties The new [ApiRunProperties]
     */
    fun updateProperties(properties: ApiRunProperties)

    /**
     * Returns the number of [DbTask]s held by this [RunManager].
     *
     * @param context The [RunActionContext] for this invocation.
     * @return The number of [DbTask]s held by this [RunManager]
     */
    fun taskCount(context: RunActionContext): Int

    /**
     * Returns a list of all [TaskRun]s that took or are taking place in the scope of this [RunManager].
     *
     * @param context The [RunActionContext] for this invocation.
     * @return List of [TaskRun] that took place (are taking place).
     */
    fun tasks(context: RunActionContext): List<TaskRun>

    /**
     * Invoked by an external caller to post a new [ApiSubmission] for the [TaskRun] that is currently being
     * executed by this [InteractiveRunManager]. [ApiSubmission]s usually cause updates to the internal state and/or
     * the [Scoreboard] of this [InteractiveRunManager].
     *
     * This method will not throw an exception and instead returns false if a [ApiSubmission] was
     * ignored for whatever reason (usually a state mismatch). It is up to the caller to re-invoke
     * this method again.
     *
     * @param context: The [RunActionContext]
     * @param submission The [ApiClientSubmission] to be posted.
     *
     * @throws IllegalStateException If [InteractiveRunManager] was not in status [RunManagerStatus.RUNNING_TASK].
     */
    fun postSubmission(context: RunActionContext, submission: ApiClientSubmission) : ApiSubmission

    /**
     * Returns a list of viewer [ViewerInfo]s for this [RunManager] alongside with their respective state.
     *
     * @return List of viewer [ViewerInfo]s for this [RunManager].
     */
    fun viewers(): Map<ViewerInfo,Boolean>

    /** Atomically captured READY state and WebSocket liveness for the admin viewer list. */
    fun viewerSnapshot(): Map<ViewerInfo, ViewerStatus>

    /** Current WebSocket liveness, separate from the task READY state. */
    fun viewerPresence(): Map<ViewerInfo, ViewerPresence>

    /** Looks up one viewer's liveness without copying the full presence map. */
    fun viewerPresence(viewerInfo: ViewerInfo): ViewerPresence?

    /** Updates connection state for a viewer that is authorized to observe this run. */
    fun viewerConnectionChanged(viewerInfo: ViewerInfo, connected: Boolean, lastSeen: Long = System.currentTimeMillis())

    /** Refreshes last-seen time without publishing an admin viewer-list update. */
    fun viewerConnectionHeartbeat(viewerInfo: ViewerInfo)

    /** Records the latency in milliseconds a viewer reported on its own ping, for the admin viewer list. */
    fun viewerLatency(viewerInfo: ViewerInfo, latencyMs: Long)

    /** Marks whether a viewer is currently refused a slot by the viewer cap, for the admin viewer list. */
    fun viewerLimited(viewerInfo: ViewerInfo, limited: Boolean)

    /** Removes offline viewer records older than the supplied timestamp. */
    fun cleanupViewerPresence(offlineBefore: Long)

    /** Tracks a viewer identified by the HTTP readiness lifecycle if its WebSocket is not registered yet. */
    fun recordViewerActivity(viewerInfo: ViewerInfo, ready: Boolean, connected: Boolean = false)

    fun viewerPreparing(taskTemplateId: TaskTemplateId, rac: RunActionContext, viewerInfo: ViewerInfo)

    fun viewerReady(taskTemplateId: TaskTemplateId, rac: RunActionContext, viewerInfo: ViewerInfo)


    /**
     * Triggers a re-scoring of submissions. Used by Judgement validation mechanism.
     */
    fun reScore(taskId: TaskId)

    /**
     * Returns the teams the given user is a member of.
     *
     * Asynchronous runs keep one current task per team, so callers that need a single team (viewer state, score
     * information) use this instead of guessing from a [RunActionContext], which carries no team.
     *
     * @param userId The [UserId] to resolve teams for.
     * @return [List] of matching [dev.dres.api.rest.types.template.team.ApiTeam]
     */
    fun teamsOf(userId: UserId): List<dev.dres.api.rest.types.template.team.ApiTeam> =
        this.template.teams.filter { team -> team.users.any { user -> user.id == userId } }
}