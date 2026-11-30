package dev.dres.api.rest.handler.evaluation.scores

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.evaluationId
import dev.dres.api.rest.types.evaluation.scores.ApiTeamGroupHistory
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.run.InteractiveRunManager
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 * Returns the value history of a single team group over the course of the current task.
 *
 * The history is sampled whenever the group value is read or changes, which is also what keeps it up to date while
 * a score history page is open.
 */
class TeamGroupHistoryHandler : AbstractScoreHandler(), GetRestHandler<ApiTeamGroupHistory> {
    override val route = "score/evaluation/{evaluationId}/teamGroup/history/{group}"

    @OpenApi(
        summary = "Returns the value history of a team group of the current task.",
        path = "/api/v2/score/evaluation/{evaluationId}/teamGroup/history/{group}",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation Scores"],
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true),
            OpenApiParam("group", String::class, "Name of the team group.", required = true),
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(ApiTeamGroupHistory::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): ApiTeamGroupHistory {
        val group = ctx.pathParamMap()["group"]
            ?: throw ErrorStatusException(400, "Parameter 'group' is missing.", ctx)
        val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
        if (!AccessManager.canSeeResults(ctx, manager.runProperties)) {
            throw ErrorStatusException(403, "Access denied.", ctx)
        }
        val task = TeamGroupScores.currentTask(manager)
            ?: throw ErrorStatusException(404, "No active task in evaluation ${ctx.evaluationId()}.", ctx)
        return TeamGroupScores.history(manager, task, group, AccessManager.audienceOf(ctx, manager))
            ?: throw ErrorStatusException(404, "Evaluation ${ctx.evaluationId()} has no team group '$group'.", ctx)
    }
}
