package dev.dres.run

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.ViewerInfo
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiSubmission
import dev.dres.api.rest.types.evaluation.submission.ApiVerdictStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskTemplate
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.tasks.options.ApiTaskOption
import dev.dres.data.model.run.*
import dev.dres.data.model.run.interfaces.EvaluationId
import dev.dres.data.model.run.interfaces.TaskRun
import dev.dres.data.model.submissions.*
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.task.TaskTemplateId
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.data.model.template.task.options.DbTaskOption
import dev.dres.data.model.template.task.options.Defaults.VIEWER_TIMEOUT_DEFAULT
import dev.dres.run.exceptions.PerpetualTaskException
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.RunManager.Companion.MAXIMUM_RUN_LOOP_ERROR_COUNT
import dev.dres.run.RunManager.Companion.RUN_LOOP_ERROR_BACKOFF_MS
import dev.dres.run.audit.AuditLogSource
import dev.dres.run.audit.AuditLogger
import dev.dres.run.eventstream.EventStreamProcessor
import dev.dres.run.eventstream.TaskEndEvent
import dev.dres.run.eventstream.TaskPrepareEvent
import dev.dres.run.eventstream.ViewerUpdateEvent
import dev.dres.run.exceptions.IllegalRunStateException
import dev.dres.run.score.scoreboard.Scoreboard
import dev.dres.run.updatables.*
import dev.dres.run.validation.interfaces.JudgementValidator
import dev.dres.utilities.ReadyLatch
import jetbrains.exodus.database.*
import jetbrains.exodus.database.exceptions.DataIntegrityViolationException
import kotlinx.dnq.query.*
import kotlinx.dnq.util.findById
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write
import kotlin.math.max

/**
 * An implementation of [RunManager] aimed at distributed execution having a single DRES Server instance and multiple
 * viewers connected via WebSocket. Before starting a [DbTask], all viewer instances are synchronized.
 *
 * @version 3.0.0
 * @author Ralph Gasser
 */
class InteractiveSynchronousRunManager(
    override val evaluation: InteractiveSynchronousEvaluation,
    override val store: TransientEntityStore
) : InteractiveRunManager, TransientStoreSessionListener {


    companion object {
        /** The [Logger] instance used by [InteractiveSynchronousRunManager]. */
        private val LOGGER = LoggerFactory.getLogger(InteractiveSynchronousRunManager::class.java)
    }

    /** Generates and returns [ApiRunProperties] for this [InteractiveAsynchronousRunManager]. */
    override val runProperties: ApiRunProperties
        get() = ApiRunProperties(
            this.evaluation.participantCanView,

            false,
            this.evaluation.allowRepeatedTasks,
            this.evaluation.limitSubmissionPreviews,
            this.evaluation.resultVisibility,
            this.evaluation.hintVisibility,
            this.evaluation.limitViewersPerUser,
            this.evaluation.limitViewersPerTeam
        )

    /** [EvaluationId] of this [InteractiveSynchronousRunManager]. */
    override val id: EvaluationId
        get() = this.evaluation.id

    /** Name of this [InteractiveSynchronousRunManager]. */
    override val name: String
        get() = this.evaluation.name

    /** The [ApiEvaluationTemplate] executed by this [InteractiveSynchronousRunManager]. */
    override val template = this.evaluation.template

    /** The status of this [RunManager]. */
    @Volatile
    override var status: RunManagerStatus = if (this.evaluation.hasStarted) {
        RunManagerStatus.ACTIVE
    } else {
        RunManagerStatus.CREATED
    }
        private set

    /** Returns list [JudgementValidator]s associated with this [InteractiveSynchronousRunManager]. May be empty*/
    override val judgementValidators: List<JudgementValidator>
        get() = this.evaluation.taskRuns.mapNotNull { if (it.hasStarted && it.validator is JudgementValidator) it.validator else null }

    /** List of [Scoreboard]s for this [InteractiveSynchronousRunManager]. */
    override val scoreboards: List<Scoreboard>
        get() = this.evaluation.scoreboards

    /** Serializes submission filtering with persistence so concurrent requests cannot bypass team limits. */
    private val submissionLock = Any()

    /** Internal data structure that tracks all [WebSocketConnection]s and their ready state. */
    private val readyLatch = ReadyLatch<ViewerInfo>()
    private val viewerPresences = ConcurrentHashMap<ViewerInfo, ViewerPresence>()
    private val viewerStateLock = Any()

    /** List of [Updatable] held by this [InteractiveSynchronousRunManager]. */
    private val updatables = mutableListOf<Updatable>()

    /** A lock for state changes to this [InteractiveSynchronousRunManager]. */
    private val stateLock = ReentrantReadWriteLock()

    private fun checkContext(context: RunActionContext) {
        if (!context.isAdmin)
            throw IllegalAccessError("functionality of SynchronousInteractiveRunManager only available to administrators")
    }

    init {
        /* Loads optional updatable. */
        this.registerOptionalUpdatables()

        /* End ongoing tasks upon initialization (in case server crashed during task execution). */
        for (task in this.evaluation.taskRuns) {
            if (task.isRunning || task.status == ApiTaskStatus.RUNNING) {
                /* We exclude perpetual tasks here */
                if(task.duration != null){
                    task.end()
                }
            }
        }

        /** Trigger score updates and re-enqueue pending submissions for judgement (if any). */
        this.evaluation.taskRuns.forEach { task ->
            task.getDbSubmissions().forEach { sub ->
                sub.answerSets.filter { v -> v.status eq DbVerdictStatus.INDETERMINATE }.asSequence().forEach {
                    task.validator.validate(it)
                }
            }
        }
    }

    override fun start(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.CREATED)
        checkContext(context)

        /* Start the run. */
        this.evaluation.start()

//        /* Enqueue WS message for sending */
//        RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.COMPETITION_START))

        /* Log and update status. */
        LOGGER.info("SynchronousRunManager ${this.id} started")
        this.status = RunManagerStatus.ACTIVE
    }

    override fun end(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.CREATED, RunManagerStatus.ACTIVE /*RunManagerStatus.TASK_ENDED*/)
        checkContext(context)

        /* End the run. */
        this.evaluation.end()

        /* Update status. */
        this.status = RunManagerStatus.TERMINATED

//        /* Enqueue WS message for sending */
//        RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.COMPETITION_END))

        LOGGER.info("SynchronousRunManager ${this.id} terminated")
    }

    /**
     * Updates the [ApiRunProperties] for the [InteractiveSynchronousEvaluation] backing this [InteractiveSynchronousRunManager].
     *
     * @param properties The set of new [ApiRunProperties]
     */
    override fun updateProperties(properties: ApiRunProperties) {
        store.transactional {
            this.evaluation.allowRepeatedTasks = properties.allowRepeatedTasks
            this.evaluation.limitSubmissionPreviews = properties.limitSubmissionPreviews
            this.evaluation.setVisibility(properties.results, properties.hints)
            this.evaluation.setViewerLimits(properties.limitViewersPerUser, properties.limitViewersPerTeam)
        }
    }

    /**
     * Returns the [DbTaskTemplate] this [InteractiveAsynchronousRunManager] is currently pointing to.
     *
     * Requires an active database transaction.
     *
     * @return [DbTaskTemplate]
     */
    override fun currentTaskTemplate(context: RunActionContext): ApiTaskTemplate {
        checkStatus(RunManagerStatus.CREATED, RunManagerStatus.ACTIVE)
        return this.evaluation.getCurrentTaskTemplate()
    }

    override fun previous(context: RunActionContext): Boolean = this.stateLock.write {
        checkContext(context)
        val newIndex = this.evaluation.templateIndex - 1
        return try {
            this.goTo(context, newIndex)
            true
        } catch (e: IndexOutOfBoundsException) {
            false
        }
    }

    override fun next(context: RunActionContext): Boolean = this.stateLock.write {
        checkContext(context)
        val newIndex = this.evaluation.templateIndex + 1
        return try {
            this.goTo(context, newIndex)
            true
        } catch (e: IndexOutOfBoundsException) {
            false
        }
    }

    override fun goTo(context: RunActionContext, index: Int) = this.stateLock.write {
        checkStatus(RunManagerStatus.ACTIVE)
        assureNoRunningTask()
        if (index >= 0 && index < this.template.tasks.size) {
            /* Update active task. */
            this.evaluation.goTo(index)

            /* Reset task readiness without dropping connected viewer presence. */
            val viewerReadinessChanged = synchronized(this.viewerStateLock) {
                this.readyLatch.clear()
                var changed = false
                this.viewerPresences.replaceAll { _, presence ->
                    if (presence.ready) changed = true
                    presence.copy(ready = false)
                }
                changed
            }
            if (viewerReadinessChanged) EventStreamProcessor.event(ViewerUpdateEvent(this.id))

            LOGGER.info("SynchronousRunManager ${this.id} set to task $index")
        } else {
            throw IndexOutOfBoundsException("Index $index is out of bounds for the number of available tasks.")
        }
    }

    override fun startTask(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.ACTIVE)
        assureNoRunningTask()
        checkContext(context)

        val currentTaskTemplate = this.currentTaskTemplate(context)
        if (!this.evaluation.allowRepeatedTasks && this.evaluation.taskRuns.any { it.template.id == currentTaskTemplate.id }) {
            throw IllegalStateException("Task '${currentTaskTemplate.name}' has already been used.")
        }

        val dbTask = this.store.transactional {
            val dbTaskTemplate = DbTaskTemplate.filter { it.id eq currentTaskTemplate.id!! }.first()

            /* Persist before creating the task run because the run needs a task ID. */
            DbTask.new {
                status = DbTaskStatus.CREATED
                evaluation = this@InteractiveSynchronousRunManager.evaluation.dbEvaluation
                template = dbTaskTemplate
            }
        }
        val dbTaskId = this.store.transactional(true) { dbTask.id }
        val previousReadyState = this.readyLatch.state()
        val previousPresences = synchronized(this.viewerStateLock) { HashMap(this.viewerPresences) }

        try {
            this.store.transactional {
                val taskRun = this.evaluation.ISTaskRun(dbTask)
                /* Reset before PREPARING reaches viewers, so their readiness reports are not lost. */
                this.readyLatch.reset(VIEWER_TIMEOUT_DEFAULT)
                synchronized(this.viewerStateLock) {
                    this.viewerPresences.replaceAll { _, presence -> presence.copy(ready = false) }
                }
                taskRun.prepare()
            }
        } catch (e: Exception) {
            LOGGER.error("Could not start task with template ${currentTaskTemplate.id} in evaluation ${this.id}: ${e.message}", e)
            this.evaluation.taskRuns.removeIf { it.taskId == dbTaskId }
            this.readyLatch.clear()
            previousReadyState.forEach { (viewer, ready) ->
                this.readyLatch.register(viewer)
                if (ready) this.readyLatch.setReady(viewer)
            }
            synchronized(this.viewerStateLock) {
                this.viewerPresences.clear()
                this.viewerPresences.putAll(previousPresences)
            }
            this.store.transactional {
                DbTask.filter { it.id eq dbTaskId }.firstOrNull()?.delete()
            }
            throw e
        }


        EventStreamProcessor.event(TaskPrepareEvent(this.id, dbTaskId, currentTaskTemplate))
        EventStreamProcessor.event(ViewerUpdateEvent(this.id))
        LOGGER.info("SynchronousRunManager ${this.id} started task ${this.evaluation.currentTaskRun?.taskId} with task template ${this.evaluation.getCurrentTaskTemplate().id}.")

        this.evaluation.currentTaskRun!!.taskId
    }

    override fun abortTask(context: RunActionContext) = this.stateLock.write {
        checkStatus(RunManagerStatus.ACTIVE)
        assertTaskPreparingOrRunning()
        checkContext(context)

        this.store.transactional {
            /* End TaskRun and persist. */
            this.currentTask(context)?.end()
        }

//        /* Enqueue WS message for sending */
//        RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.TASK_END, this.currentTask(context)?.taskId))
        LOGGER.info("SynchronousRunManager ${this.id} aborted task ${this.evaluation.currentTaskRun?.taskId} with task template ${this.evaluation.getCurrentTaskTemplate().id}.")
    }

    /** List of [DbTask] for this [InteractiveSynchronousRunManager]. */
    override fun tasks(context: RunActionContext): List<AbstractInteractiveTask> = this.evaluation.taskRuns

    /**
     * Returns the currently active [DbTask]s or null, if no such task is active.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @return [DbTask] or null
     */
    override fun currentTask(context: RunActionContext) =
        when (this.evaluation.currentTaskRun?.status) {
            ApiTaskStatus.PREPARING,
            ApiTaskStatus.RUNNING,
            ApiTaskStatus.ENDED -> this.evaluation.currentTaskRun

            else -> null
        }


    /**
     * Returns [DbTask]s for a specific task [EvaluationId]. May be empty.
     *
     * @param taskId The [EvaluationId] of the [TaskRun].
     */
    override fun taskForId(context: RunActionContext, taskId: EvaluationId) =
        this.evaluation.taskRuns.find { it.taskId == taskId }

    /**
     * List of all [DbSubmission]s for this [InteractiveAsynchronousRunManager], irrespective of the [DbTask] it belongs to.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @return List of [DbSubmission]s.
     */
    override fun allSubmissions(context: RunActionContext): List<DbSubmission> =
        this.evaluation.taskRuns.flatMap { it.getDbSubmissions() }


    /**
     * Returns the [DbSubmission]s for all currently active [DbTask]s or an empty [List], if no such task is active.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @return List of [DbSubmission]s for the currently active [DbTask]
     */
    override fun currentSubmissions(context: RunActionContext): List<DbSubmission> =
        this.currentTask(context)?.getDbSubmissions()?.toList() ?: emptyList()


    /**
     * Returns the number of [DbTask]s held by this [RunManager].
     *
     * @return The number of [DbTask]s held by this [RunManager]
     */
    override fun taskCount(context: RunActionContext): Int = this.evaluation.taskRuns.size

    /**
     * Adjusts the duration of the current [DbTask] by the specified amount. Amount can be either positive or negative.
     *
     * @param s The number of seconds to adjust the duration by.
     * @return Time remaining until the task will end in milliseconds
     *
     * @throws IllegalArgumentException If the specified correction cannot be applied.
     * @throws PerpetualTaskException If the current task runs perpetually and therefore has no duration.
     * @throws IllegalStateException If [RunManager] was not in wrong [RunManagerStatus].
     */
    override fun adjustDuration(context: RunActionContext, s: Int): Long = this.stateLock.write {
        checkContext(context)

        /* Obtain task and perform sanity check. */
        val task = this.currentTask(context)
            ?: throw IllegalStateException("SynchronizedRunManager is in status ${this.status} but has no active TaskRun. This is a serious error!")
        check(task.isRunning) { "Task run '${this.name}.${task.position}' is currently not running. This is a programmer's error!" }
        if (task.duration == null) {
            throw PerpetualTaskException("The task '${task.template.name}' (${task.taskId}) runs perpetually and has no duration to adjust.")
        }

        /* Adjust duration. */
        val newDuration = task.duration!! + s
        if ((newDuration * 1000L - (System.currentTimeMillis() - task.started!!)) < 0) {
            throw IllegalArgumentException("New duration $s can not be applied because too much time has already elapsed.")
        }
        task.duration = newDuration
        return (task.duration!! * 1000L - (System.currentTimeMillis() - task.started!!))
    }

    /**
     * Returns the time in milliseconds that is left until the end of the current [DbTask].
     * Only works if the [RunManager] is in right [RunManagerStatus]. If no task is running,
     * this method returns -1L. If the task is to run perpetually, NULL is returned.
     *
     * @return Time remaining until the task will end or -1, if no task is running. NULL if the task runs perpetually.
     */
    override fun timeLeft(context: RunActionContext): Long? {
        /*
         * The task-run check must come first: `currentTaskRun?.duration == null` is also true when
         * there is no task run at all, which used to report "perpetual" (null) instead of the
         * documented -1L for "nothing is running".
         */
        val currentTaskRun = this.evaluation.currentTaskRun ?: return -1L
        if (currentTaskRun.duration == null) {
            return null
        }
        return if (currentTaskRun.status == ApiTaskStatus.RUNNING) {
            max(
                0L,
                currentTaskRun.duration!! * 1000L - (System.currentTimeMillis() - currentTaskRun.started!!) + InteractiveRunManager.COUNTDOWN_DURATION
            )
        } else {
            -1L
        }
    }

    /**
     * Returns the time in milliseconds that has elapsed since the start of the current [DbTask].
     * Only works if the [RunManager] is in wrong [RunManagerStatus]. If no task is running, this method returns -1L.
     *
     * @return Time remaining until the task will end or -1, if no task is running.
     */
    override fun timeElapsed(context: RunActionContext): Long {
        return if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.RUNNING) {
            val currentTaskRun = this.currentTask(context)
                ?: throw IllegalStateException("SynchronizedRunManager is in status ${this.status} but has no active TaskRun. This is a serious error!")
            System.currentTimeMillis() - (currentTaskRun.started!! + InteractiveRunManager.COUNTDOWN_DURATION)
        } else {
            -1L
        }
    }

    /**
     * Lists  all WebsSocket session IDs for viewer instances currently registered to this [InteractiveSynchronousRunManager].
     *
     * @return Map of session ID to ready state.
     */
    override fun viewers(): HashMap<ViewerInfo, Boolean> = synchronized(this.viewerStateLock) { this.readyLatch.state() }

    override fun viewerSnapshot(): Map<ViewerInfo, ViewerStatus> = synchronized(this.viewerStateLock) {
        val ready = this.readyLatch.state()
        (ready.keys + this.viewerPresences.keys).associateWith { viewer ->
            ViewerStatus(ready[viewer] ?: this.viewerPresences[viewer]?.ready ?: false, this.viewerPresences[viewer])
        }
    }

    override fun viewerPresence(): Map<ViewerInfo, ViewerPresence> = synchronized(this.viewerStateLock) { HashMap(this.viewerPresences) }

    override fun viewerPresence(viewerInfo: ViewerInfo): ViewerPresence? = synchronized(this.viewerStateLock) { this.viewerPresences[viewerInfo] }

    override fun viewerConnectionChanged(viewerInfo: ViewerInfo, connected: Boolean, lastSeen: Long) {
        val changed = synchronized(this.viewerStateLock) {
            val previous = this.viewerPresences[viewerInfo]
            if (previous != null && lastSeen < previous.lastSeen) return@synchronized false
            val ready = this.readyLatch.state()[viewerInfo] ?: previous?.ready ?: false
            this.viewerPresences[viewerInfo] = ViewerPresence(
                host = viewerInfo.host,
                ready = ready,
                connected = connected,
                lastSeen = lastSeen,
                prepared = previous?.prepared ?: lastSeen,
                readyDelay = previous?.readyDelay ?: if (ready) 0L else null,
                latencyMs = previous?.latencyMs,
                limited = previous?.limited ?: false
            )
            previous?.connected != connected
        }
        if (changed) EventStreamProcessor.event(ViewerUpdateEvent(this.id))
    }

    override fun viewerLimited(viewerInfo: ViewerInfo, limited: Boolean) {
        synchronized(this.viewerStateLock) {
            val presence = this.viewerPresences[viewerInfo] ?: return
            this.viewerPresences[viewerInfo] = presence.copy(limited = limited)
        }
    }

    override fun viewerLatency(viewerInfo: ViewerInfo, latencyMs: Long) {
        synchronized(this.viewerStateLock) {
            val presence = this.viewerPresences[viewerInfo] ?: return
            this.viewerPresences[viewerInfo] = presence.copy(latencyMs = latencyMs.coerceAtLeast(0L))
        }
    }

    override fun viewerConnectionHeartbeat(viewerInfo: ViewerInfo) {
        synchronized(this.viewerStateLock) {
            val previous = this.viewerPresences[viewerInfo] ?: return
            this.viewerPresences[viewerInfo] = previous.copy(lastSeen = System.currentTimeMillis())
        }
    }

    override fun cleanupViewerPresence(offlineBefore: Long) {
        synchronized(this.viewerStateLock) {
            this.viewerPresences.entries.removeIf { (viewer, presence) ->
                if (!presence.connected && presence.lastSeen < offlineBefore) {
                    this.readyLatch.unregister(viewer)
                    true
                } else false
            }
            /* Readiness-only rows have no timestamp and cannot still be live without a presence record. */
            (this.readyLatch.state().keys - this.viewerPresences.keys).forEach(this.readyLatch::unregister)
        }
    }

    override fun recordViewerActivity(viewerInfo: ViewerInfo, ready: Boolean, connected: Boolean) {
        val changed = synchronized(this.viewerStateLock) {
            val current = this.viewerPresences[viewerInfo]
            this.viewerPresences[viewerInfo] = ViewerPresence(viewerInfo.host, ready, connected, System.currentTimeMillis())
            current == null || current.connected != connected || current.ready != ready || current.host != viewerInfo.host
        }
        if (changed) EventStreamProcessor.event(ViewerUpdateEvent(this.id))
    }

    /**
     * Can be used to manually override the READY state of a viewer. Can be used in case a viewer hangs in the PREPARING_TASK phase.
     *
     * @param viewerId The ID of the viewer's WebSocket session.
     */
    override fun overrideReadyState(context: RunActionContext, viewerId: String): Boolean {
        checkStatus(RunManagerStatus.ACTIVE)
        assertTaskPreparingOrRunning()
        checkContext(context)

        return try {
            val viewer = synchronized(this.viewerStateLock) { this.readyLatch.state().keys.find { it.sessionToken == viewerId } }
            if (viewer != null) {
                val changed = synchronized(this.viewerStateLock) {
                    this.readyLatch.setReady(viewer)
                    val presence = this.viewerPresences[viewer]
                    if (presence != null && !presence.ready) {
                        this.viewerPresences[viewer] = presence.copy(ready = true)
                        true
                    } else false
                }
                if (changed) EventStreamProcessor.event(ViewerUpdateEvent(this.id))
                true
            } else {
                false
            }
        } catch (e: IllegalArgumentException) {
            false
        }
    }

//    /**
//     * Processes WebSocket [ClientMessage] received by the [RunExecutor].
//     *
//     * @param connection The [WebSocketConnection] through which the message was received.
//     * @param message The [ClientMessage] received.
//     */
//    override fun wsMessageReceived(
//        connection: WebSocketConnection,
//        message: ClientMessage
//    ): Boolean =
//        this.stateLock.read {
//            when (message.type) {
//                ClientMessageType.ACK -> {
//                    this.store.transactional(true) {
//                        if (this.evaluation.currentTask?.status == DbTaskStatus.PREPARING) {
//                            this.readyLatch.setReady(connection)
//                        }
//                    }
//                }
//                ClientMessageType.REGISTER -> this.readyLatch.register(connection)
//                ClientMessageType.UNREGISTER -> this.readyLatch.unregister(connection)
//                ClientMessageType.PING -> {
//                } //handled in [RunExecutor]
//            }
//            return true
//        }

    override fun viewerPreparing(taskTemplateId: TaskTemplateId, rac: RunActionContext, viewerInfo: ViewerInfo) {
        val currentTemplateId = this.evaluation.getCurrentTaskTemplate().id
        if (taskTemplateId != currentTemplateId) return

        val changed = synchronized(this.viewerStateLock) {
            val ready = this.readyLatch.state()[viewerInfo]
            if (ready != true) {
                if (ready == null) this.readyLatch.register(viewerInfo)
                val now = System.currentTimeMillis()
                this.viewerPresences[viewerInfo] = ViewerPresence(
                    host = viewerInfo.host,
                    ready = false,
                    connected = this.viewerPresences[viewerInfo]?.connected ?: false,
                    lastSeen = now,
                    prepared = now
                )
                true
            } else false
        }
        /*
         * The state change and the presence row are written under the lock so that a concurrent cleanup
         * cannot observe half of it; the event is published after it is released so dispatch never waits
         * for this manager.
         */
        if (changed) EventStreamProcessor.event(ViewerUpdateEvent(this.id))
    }

    override fun viewerReady(taskTemplateId: TaskTemplateId, rac: RunActionContext, viewerInfo: ViewerInfo) {
        val currentTemplateId = this.evaluation.getCurrentTaskTemplate().id
        if (taskTemplateId != currentTemplateId) return

        /* Since the viewer can send READY early, do not require the task to already be preparing. */
        val changed = synchronized(this.viewerStateLock) {
            val previousPresence = this.viewerPresences[viewerInfo]
            if (this.readyLatch.state()[viewerInfo] == true && previousPresence != null) {
                false
            } else {
                this.readyLatch.register(viewerInfo) // Register previously untracked viewers.
                this.readyLatch.setReady(viewerInfo)
                val now = System.currentTimeMillis()
                this.viewerPresences[viewerInfo] = ViewerPresence(
                    host = viewerInfo.host,
                    ready = true,
                    connected = previousPresence?.connected ?: false,
                    lastSeen = now,
                    prepared = previousPresence?.prepared ?: now,
                    /* Only a viewer that was actually told about the task can be late for it. */
                    readyDelay = previousPresence?.prepared?.let { prepared -> (now - prepared).coerceAtLeast(0L) }
                )
                true
            }
        }
        /* See viewerPreparing: state and presence together under the lock, the event outside of it. */
        if (changed) EventStreamProcessor.event(ViewerUpdateEvent(this.id))
    }

    /**
     * Processes incoming [ApiSubmission]s. If a [DbTask] is running then that [ApiSubmission] will usually
     * be associated with that [DbTask].
     *
     * This method will not throw an exception and instead return false if a [ApiSubmission] was
     * ignored for whatever reason (usually a state mismatch). It is up to the caller to re-invoke
     * this method again.
     *
     * @param context The [RunActionContext] used for the invocation.
     * @param submission [ApiSubmission] that should be registered.
     */
    override fun postSubmission(context: RunActionContext, submission: ApiClientSubmission) : ApiSubmission = synchronized(this.submissionLock) {

        /* Phase 1: Basic lookups required for validation (read-only). */
        val (task, transformedSubmission) = this.store.transactional(true) {
            val task =
                this.currentTask(context) ?: throw IllegalStateException("Could not find ongoing task in run manager.")
            check(task.isRunning) { "Task run '${this.name}.${task.position}' is currently not running." }

            /* Update submission with contextual information. */
            submission.userId = context.userId
            submission.teamId = context.teamId()
            submission.answerSets.forEach {
                it.taskId = task.taskId /* All answers are explicitly associated with the running task. */
            }

            /* Apply transformer(s) to submission. */
            val transformedSubmission = task.transformer.transform(submission)


            /* Run submission through all the filters. */
            task.filter.acceptOrThrow(transformedSubmission)
            task to transformedSubmission
        }

        /* Phase 2: Create DbSubmission, apply transformers and validate it. */
        return this.store.transactional {
            /* Convert submission to database representation. */
            val db = transformedSubmission.toNewDb()

            /* Check if there are answers left after transformation */
            if (db.answerSets.isEmpty) {
                throw IllegalStateException("Submission contains no valid answer sets.")
            }

            /* Apply validators to each answer set. */
            db.answerSets.asSequence().forEach {
                task.validator.validate(it)
            }

            db.toApi()
        }
    }

    /**
     * Processes incoming [DbSubmission]s. If a [DbTask] is running then that [DbSubmission] will usually
     * be associated with that [DbTask].
     *
     * @param context The [RunActionContext] used for the invocation.
     * @param submissionId The [EvaluationId] of the [DbSubmission] to update.
     * @return True on success, false otherwise.
     */
    override fun updateSubmission(
        context: RunActionContext,
        submissionId: SubmissionId,
        submissionStatus: ApiVerdictStatus
    ): Boolean = this.store.transactional {
            val answerSet = DbAnswerSet.filter { it.submission.submissionId eq submissionId }.singleOrNull()
                ?: throw IllegalArgumentException("Could not find submission with ID ${submissionId}.")

            /* Actual update - currently, only status update is allowed */
            val newStatus = submissionStatus.toDb()
            if (answerSet.status != newStatus) {
                answerSet.status = newStatus
                true
            } else {
                false
            }
    }



    /**
     *
     */
    override fun reScore(taskId: TaskId) {
        val task = evaluation.taskRuns.find { it.taskId == taskId }
        task?.scorer?.invalidate()
    }

    /**
     * Method that orchestrates the internal progression of the [InteractiveSynchronousEvaluation].
     *
     * Implements the main run-loop.
     */
    override fun run() {
        /* Preparation . */
        this.stateLock.read {
            this.store.transactional {
                this.updatables.sortBy { it.phase } /* Sort list of by [Phase] in ascending order. */
                AccessManager.registerRunManager(this) /* Register the run manager with the access manager. */
            }
        }

        /** Add this InteractiveSynchronousRunManager as a listener for changes to the data store. */
        this.store.addListener(this)

        /* Initialize error counter. */
        var errorCounter = 0

        /* Start [InteractiveSynchronousRunManager]; main run-loop. */
        while (this.status != RunManagerStatus.TERMINATED) {
            try {
                /* Obtain lock on current state. */
                this.stateLock.write {
                    this.store.transactional {
                        /* 1) Invoke all relevant [Updatable]s. */
                        this.invokeUpdatables()

                        /* 2) Process internal state updates (if necessary). */
                        this.internalStateUpdate()
                    }
                }

                /* 3) Yield to other threads. */
                Thread.sleep(500)

                /* 4) Reset error counter and yield to other threads. */
                errorCounter = 0
            } catch (ie: InterruptedException) {
                LOGGER.info("Interrupted SynchronousRunManager, exiting")
                /* Restore the flag so the executor sees the shutdown instead of a normal completion. */
                Thread.currentThread().interrupt()
                return
            } catch (e: Throwable) {
                LOGGER.error(
                    "Uncaught exception in run loop for competition run ${this.id}. Loop will continue to work but this error should be handled!",
                    e
                )
                errorCounter++
                LOGGER.error("This is the $errorCounter. in a row, will terminate loop after $MAXIMUM_RUN_LOOP_ERROR_COUNT errors")

                if (errorCounter >= MAXIMUM_RUN_LOOP_ERROR_COUNT) {
                    LOGGER.error("Reached maximum consecutive error count, terminating loop")
                    break //terminate loop
                }
                /*
                 * The loop used to retry immediately, so a persistent fault spun through the whole error
                 * budget in milliseconds and the run died within a frame or two. Backing off keeps the
                 * run alive long enough for the fault to be noticed and fixed while it is still running.
                 * An interrupt here means shutdown, which must not be swallowed by the catch-all.
                 */
                try {
                    Thread.sleep(RUN_LOOP_ERROR_BACKOFF_MS * errorCounter)
                } catch (ie: InterruptedException) {
                    LOGGER.info("Interrupted SynchronousRunManager while backing off, exiting")
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }

        /* Remove this InteractiveSynchronousRunManager as a listener for changes to the data store. */
        this.store.removeListener(this)

        /* Finalization. */
        this.stateLock.read {
            this.store.transactional {
                this.invokeUpdatables() /* Invoke [Updatable]s one last time. */
                AccessManager.deregisterRunManager(this) /* De-register this run manager with the access manager. */
            }
        }

        LOGGER.info("SynchronousRunManager ${this.id} reached end of run logic.")
    }

    /**
     * Invokes all [Updatable]s registered with this [InteractiveSynchronousRunManager].
     */
    private fun invokeUpdatables() {
        val runStatus = this.status
        val taskStatus = this.evaluation.currentTaskRun?.status
        this.updatables.forEach {
            if (it.shouldBeUpdated(runStatus, taskStatus)) {
                it.update(runStatus, taskStatus)
            }
        }
    }

    /**
     * This is an internal method that facilitates internal state updates to this [InteractiveSynchronousRunManager],
     * i.e., status updates that are not triggered by an outside interaction.
     */
    private fun internalStateUpdate() {
        /** Case 1: Facilitates internal transition from RunManagerStatus.PREPARING_TASK to RunManagerStatus.RUNNING_TASK. */
        if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.PREPARING && this.readyLatch.allReadyOrTimedOut()) {
            /*
             * A timeout starts the task even though viewers never reported ready, which looks exactly like
             * a normal start from the outside. Name the viewers that were waited for, so a slow or broken
             * viewer can be told apart from a fast start.
             */
            val pending = this.readyLatch.notReady()
            if (pending.isNotEmpty()) {
                LOGGER.warn(
                    "Starting task in run {} after the viewer timeout with {} viewer(s) not ready: {}",
                    this.id,
                    pending.size,
                    pending.joinToString { it.sessionToken }
                )
            }
            this.stateLock.write {
                this.evaluation.currentTaskRun!!.start()
                val task = this.evaluation.currentTaskRun!!
                val taskTemplate = this.evaluation.getCurrentTaskTemplate()
                AuditLogger.taskStart(this.id, task.taskId, taskTemplate, AuditLogSource.INTERNAL, null)
            }

//            /* Enqueue WS message for sending */
//            RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.TASK_START, this.evaluation.currentTask?.taskId))
        }

        /** Case 2: Facilitates internal transition from RunManagerStatus.RUNNING_TASK to RunManagerStatus.TASK_ENDED due to timeout, if possible */
        if (this.evaluation.currentTaskRun?.status == ApiTaskStatus.RUNNING && this.evaluation.currentTaskRun!!.duration != null) {
            this.stateLock.write {
                val task = this.evaluation.currentTaskRun!!
                val timeLeft = max(
                    0L,
                    task.duration!! * 1000L - (System.currentTimeMillis() - task.started!!) + InteractiveRunManager.COUNTDOWN_DURATION
                )
                if (timeLeft <= 0) {
                    task.end()
                    /* AuditLogger.taskEnd already emits the TaskEndEvent, so ending it here used to broadcast twice. */
                    AuditLogger.taskEnd(this.id, task.taskId, AuditLogSource.INTERNAL, null)
                }
            }
        }
    }

    /**
     * Applies the [DbTaskOption.PROLONG_ON_SUBMISSION] option and the [DbSubmissionOption] limits that end a task.
     */
    private fun registerOptionalUpdatables() {
        /* Determine if any task should be prolonged upon submission. */
        val prolongOnSubmit =
            this.template.taskTypes.flatMap { it.taskOptions }.contains(ApiTaskOption.PROLONG_ON_SUBMISSION)
        if (prolongOnSubmit) {
            this.updatables.add(ProlongOnSubmitUpdatable(this))
        }

        /* Determine if any task should be ended once a submission limit per team is used up. */
        val endOnSubmit = this.template.taskTypes.flatMap { it.submissionOptions }
            .any { it in EndOnSubmitUpdatable.ENDING_OPTIONS }
        if (endOnSubmit) {
            this.updatables.add(EndOnSubmitUpdatable(this))
        }
    }

    /**
     * Checks if the [InteractiveSynchronousRunManager] is in one of the given [RunManagerStatus] and throws an exception, if not.
     *
     * @param status List of expected [RunManagerStatus].
     */
    private fun checkStatus(vararg status: RunManagerStatus) {
        if (this.status !in status) throw IllegalRunStateException(this.status)
    }

    /**
     * Internal assertion method that makes sure that a task is either preparing or running.
     *
     * @throws IllegalArgumentException If task is neither preparing nor running.
     */
    private fun assertTaskPreparingOrRunning() {
        val status = this.evaluation.currentTaskRun?.status
        if (status != ApiTaskStatus.RUNNING && status != ApiTaskStatus.PREPARING) throw IllegalStateException("Task is neither preparing nor running.")
    }

    /**
     * Internal assertion method that makes sure that no task is running.
     *
     * @throws IllegalArgumentException If task is neither preparing nor running.
     */
    private fun assureNoRunningTask() {
        /* A task that is still preparing (waiting for viewers) counts as running; switching away from it would leave it dangling. */
        if (this.evaluation.taskRuns.any { it.status == ApiTaskStatus.RUNNING || it.status == ApiTaskStatus.PREPARING }) throw IllegalStateException("Task is already running!")
    }

    /**
     * Convenience method: Tries to find a matching [TeamId] in the context of this [InteractiveSynchronousRunManager]
     * for the user associated with the current [RunActionContext].
     *
     * @return [TeamId]
     */
    private fun RunActionContext.teamId(): TeamId {
        val userId = this.userId
        return this@InteractiveSynchronousRunManager.template.teams.singleOrNull { t -> t.users.any { it.id == userId } }?.teamId
            ?: throw IllegalArgumentException("Could not find matching team for user, which is required for interaction with this run manager.")
    }

    /**
     * [TransientStoreSessionListener] implementation: Currently has no effect.
     */
    override fun afterConstraintsFail(
        session: TransientStoreSession,
        exceptions: Set<DataIntegrityViolationException>
    ) {
        /* No op. */
    }

    /**
     * [TransientStoreSessionListener] implementation: Currently has no effect.
     *
     * @param session The [TransientStoreSession] that triggered the invocation.
     * @param changedEntities The [TransientEntityChange]s for the transaction.
     */
    override fun beforeFlushBeforeConstraints(
        session: TransientStoreSession,
        changedEntities: Set<TransientEntityChange>
    ) {
        /* No op. */
    }

    /**
     * [TransientStoreSessionListener] implementation: Reacts to changes to the [DbAnswerSet] entity and invalidates [Scoreboard]s and [Scorer]s if necessary.
     *
     * @param session The [TransientStoreSession] that triggered the invocation.
     * @param changedEntities The [TransientEntityChange]s for the transaction.
     */
    override fun flushed(session: TransientStoreSession, changedEntities: Set<TransientEntityChange>) {
        if (!session.isReadonly) {
            for (c in changedEntities) {
                if (c.transientEntity.persistentEntity.type == "DbAnswerSet") {
                    val xdId = c.transientEntity.persistentEntity.id.toString()
                    val task = DbAnswerSet.findById(xdId).task
                    if (this.evaluation.id == task.evaluation.id) {
                        val t = this.taskForId(RunActionContext.INTERNAL, task.id)
                        if (t != null) {
                            t.scorer.invalidate()
                            this.scoreboards.forEach { it.invalidate() }
//                            RunExecutor.broadcastWsMessage(ServerMessage(this.id, ServerMessageType.TASK_UPDATED, task.id))
                        }
                    }
                }
            }
        }
    }
}
