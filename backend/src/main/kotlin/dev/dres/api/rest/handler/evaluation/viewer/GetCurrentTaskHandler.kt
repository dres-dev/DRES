package dev.dres.api.rest.handler.evaluation.viewer

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.evaluationId
import dev.dres.utilities.extensions.isParticipant
import dev.dres.api.rest.types.evaluation.ApiSubmissionBudget
import dev.dres.api.rest.types.evaluation.ApiTaskTemplateInfo
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.data.model.admin.UserId
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.run.RunActionContext.Companion.runActionContext
import dev.dres.data.model.template.task.DbTaskTemplate
import dev.dres.data.model.template.task.TaskTemplateId
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.data.model.template.task.options.Parameters
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.InteractiveRunManager
import dev.dres.run.filter.SubmissionLimits
import dev.dres.run.filter.SubmissionOptionSpecs
import io.javalin.http.Context
import jetbrains.exodus.database.TransientEntityStore
import io.javalin.openapi.*
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.singleOrNull

/**
 * A [AbstractEvaluationViewerHandler] that returns the currently active [DbTaskTemplate].
 *
 * If a [DbTask] is being executed, the method returns the [DbTaskTemplate] for that [DbTask].
 * Otherwise, the selected [DbTaskTemplate] is returned (active task vs. task template navigation).
 *
 * Next to the template, the response reports how much of each configured submission limit the requesting team
 * already used, so a participant need not find out about a limit from a rejection.
 *
 * Only eligible for [InteractiveRunManager]s.
 *
 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 2.1.0
 */
class GetCurrentTaskHandler(private val store: TransientEntityStore) : AbstractEvaluationViewerHandler(), GetRestHandler<ApiTaskTemplateInfo> {

    override val route = "evaluation/{evaluationId}/task"

    @OpenApi(
        summary = "Returns the information for the currently active task template (i.e., the one that is currently selected).",
        path = "/api/v2/evaluation/{evaluationId}/task",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation"],
        pathParams = [OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true)],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiTaskTemplateInfo::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiTaskTemplateInfo {
        val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
        if (!AccessManager.canObserveRunState(ctx, manager.runProperties)) {
            throw ErrorStatusException(403, "Access denied.", ctx)
        }
        val rac = ctx.runActionContext()

        /* Resolve team, template and budget in one transaction, so the reported budget matches the task. */
        return this.store.transactional(true) {
            val teamId = manager.teamsOf(rac.userId).firstOrNull()?.teamId
                ?: throw ErrorStatusException(401, "You are not part of a team in this run.", ctx)
            val task = manager.currentTaskTemplate(rac).let { it.id }.let { id ->
                DbTaskTemplate.filter { it.id eq id }.singleOrNull()
                    ?: throw IllegalStateException("The task template $id does not exist in the database.")
            }
            ApiTaskTemplateInfo(
                templateId = task.templateId,
                name = task.name,
                comment = task.comment,
                taskGroup = task.taskGroup.name,
                taskType = task.taskGroup.type.name,
                duration = task.duration,
                submissionBudget = budget(task, task.templateId, teamId, rac.userId)
            )
        }
    }

    /**
     * Reports how much of each configured limit the team already used.
     *
     * Only limits that are actually enabled for the task type, and only those that are consumed by submitting, are
     * listed; text and temporal shape checks have no budget.
     *
     * @param task The task template the budget belongs to.
     * @param templateId The id of the task template the budget belongs to.
     * @param teamId The team of the requesting user.
     * @param userId The requesting user.
     * @return [List] of [ApiSubmissionBudget]
     */
    private fun budget(
        task: DbTaskTemplate,
        templateId: TaskTemplateId,
        teamId: TeamId,
        userId: UserId
    ): List<ApiSubmissionBudget> {
        val configuration = task.taskGroup.type.configurations.asSequence().associate { it.key to it.value }
        val limited = limitedOptions()
        return task.taskGroup.type.submission.asSequence().filter { option -> option in limited }.mapNotNull { option ->
            val spec = SubmissionOptionSpecs.ofOrNull(option.toApi()) ?: return@mapNotNull null
            val parameter = spec.parameters.firstOrNull() ?: return@mapNotNull null
            val limit = Parameters.value(configuration, SubmissionOptionSpecs.key(option.toApi(), parameter.name))
                ?.trim()?.toIntOrNull() ?: parameter.default.toIntOrNull() ?: return@mapNotNull null
            if (limit <= 0) {
                return@mapNotNull null
            }
            ApiSubmissionBudget(option.toApi(), SubmissionLimits.used(option, templateId, teamId, userId), limit)
        }.toList()
    }

    companion object {
        /**
         * The options that consume a budget.
         *
         * Read through a getter, because the [DbSubmissionOption] constants resolve an entity and therefore need an
         * ongoing transaction; a companion field would be initialised whenever the class is first loaded.
         */
        private fun limitedOptions(): Set<DbSubmissionOption> = setOf(
            DbSubmissionOption.LIMIT_CORRECT_PER_TEAM,
            DbSubmissionOption.LIMIT_WRONG_PER_TEAM,
            DbSubmissionOption.LIMIT_TOTAL_PER_TEAM,
            DbSubmissionOption.LIMIT_CORRECT_PER_MEMBER,
            DbSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM
        )
    }
}
