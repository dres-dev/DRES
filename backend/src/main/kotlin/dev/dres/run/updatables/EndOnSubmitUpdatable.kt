package dev.dres.run.updatables

import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.api.rest.types.template.tasks.ApiTaskType
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.run.interfaces.TaskRun
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.data.model.template.task.options.Parameters
import dev.dres.run.InteractiveRunManager
import dev.dres.run.RunManagerStatus
import dev.dres.run.filter.SubmissionLimits
import dev.dres.run.filter.SubmissionOptionSpecs

/**
 * An [Updatable] that takes care of ending a task once every team has used up one of its submission limits.
 *
 * Which limits end a task is declared here: the ones that are consumed by submitting. Supplemental limits
 * ([DbSubmissionOption.LIMIT_CORRECT_PER_MEMBER]) keep a task open, because one member running out does not mean the
 * team is done.
 *
 * @author Luca Rossetto
 * @author Ralph Gasser
 * @version 2.0.0
 */
class EndOnSubmitUpdatable(private val manager: InteractiveRunManager) : Updatable {

    /** The [EndOnSubmitUpdatable] always belongs to the [Phase.MAIN]. */
    override val phase: Phase = Phase.MAIN

    /**
     * Determines if the current task should be aborted based on how much of each limit the teams have used up.
     *
     * @param runStatus The [RunManagerStatus] to check.
     * @param taskStatus The [ApiTaskStatus] to check. Can be null!
     * @param context The [RunActionContext] used to invoke this [Updatable].
     */
    override fun update(runStatus: RunManagerStatus, taskStatus: ApiTaskStatus?, context: RunActionContext) {
        if (runStatus == RunManagerStatus.ACTIVE && taskStatus == ApiTaskStatus.RUNNING) {
            val currentTask = this.manager.currentTask(context) ?: return
            val taskType = this.manager.template.taskTypes.firstOrNull { it.name == currentTask.template.taskType } ?: return
            val limits = ENDING_LIMITS.filter { option -> option.toApi() in taskType.submissionOptions }
            if (limits.isEmpty()) {
                return
            }

            /*
             * A perpetual task (null duration) has no deadline that would ever end it, so reaching a limit is the
             * only way it can finish. A timed task is only ended while it still has time left, so that a task which
             * is about to time out anyway is not aborted concurrently.
             */
            val timeLeft = this.manager.timeLeft(context)
            if (timeLeft != null && timeLeft <= 0) {
                return
            }

            if (limits.any { this.isExhausted(it, currentTask, taskType) }) {
                this.manager.abortTask(context)
            }
        }
    }

    /**
     * Returns true if every team has used up the given [option].
     *
     * @param option The [DbSubmissionOption] to check.
     * @param task The running [TaskRun].
     * @param taskType The [ApiTaskType] holding the configuration.
     * @return True if no team has room left.
     */
    private fun isExhausted(option: DbSubmissionOption, task: TaskRun, taskType: ApiTaskType): Boolean {
        val limit = limitOf(option, taskType)
        val templateId = task.template.templateId
        return this.manager.template.teams.all { team ->
            val used = if (option == DbSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM) {
                SubmissionLimits.correctItemNameCounts(templateId, team.teamId).values.maxOrNull() ?: 0
            } else {
                SubmissionLimits.used(option, templateId, team.teamId)
            }
            used >= limit
        }
    }

    /**
     * Reads the configured limit of the given [option], falling back to its declared default.
     *
     * @param option The [DbSubmissionOption] to read the limit for.
     * @param taskType The [ApiTaskType] holding the configuration.
     * @return [Int]
     */
    private fun limitOf(option: DbSubmissionOption, taskType: ApiTaskType): Int {
        val spec = SubmissionOptionSpecs.of(option.toApi())
        val parameter = spec.parameters.first()
        return Parameters.value(taskType.configuration, SubmissionOptionSpecs.key(option.toApi(), parameter.name))
            ?.trim()?.toIntOrNull() ?: parameter.default.toIntOrNull() ?: 1
    }

    /**
     * Returns true, if the [EndOnSubmitUpdatable] should be updated given the [RunManagerStatus] and the [ApiTaskStatus].
     *
     * @param runStatus The [RunManagerStatus] to check.
     * @param taskStatus The [ApiTaskStatus] to check. Can be null!
     * @return True if update is required, which is while a task is running.
     */
    override fun shouldBeUpdated(runStatus: RunManagerStatus, taskStatus: ApiTaskStatus?): Boolean =
        (runStatus == RunManagerStatus.ACTIVE && taskStatus == ApiTaskStatus.RUNNING)

    companion object {
        /** The limits that end a task once every team used them up. */
        val ENDING_LIMITS: List<DbSubmissionOption> get() = listOf(
            DbSubmissionOption.LIMIT_CORRECT_PER_TEAM,
            DbSubmissionOption.LIMIT_TOTAL_PER_TEAM,
            DbSubmissionOption.LIMIT_WRONG_PER_TEAM,
            DbSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM
        )

        /** [ENDING_LIMITS] as API constants, for comparison against an [ApiTaskType]. */
        val ENDING_OPTIONS: List<ApiSubmissionOption> get() = ENDING_LIMITS.map { it.toApi() }
    }
}
