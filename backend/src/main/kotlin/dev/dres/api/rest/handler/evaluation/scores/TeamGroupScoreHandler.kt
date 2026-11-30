package dev.dres.api.rest.handler.evaluation.scores

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.eligibleManagerForId
import dev.dres.utilities.extensions.evaluationId
import dev.dres.api.rest.types.evaluation.scores.ApiTeamGroupValue
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.run.InteractiveRunManager
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 * Returns the current aggregated value of every team group of the running task.
 *
 * Values are computed on read, so a grouped scoreboard keeps up with submissions without an updatable having to
 * remember to refresh it.
 */
class TeamGroupScoreHandler : AbstractScoreHandler(), GetRestHandler<List<ApiTeamGroupValue>> {
    override val route = "score/evaluation/{evaluationId}/teamGroup/list"

    @OpenApi(
        summary = "Returns team group aggregated values of the current task.",
        path = "/api/v2/score/evaluation/{evaluationId}/teamGroup/list",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Evaluation Scores"],
        pathParams = [
            OpenApiParam("evaluationId", String::class, "The evaluation ID.", required = true),
        ],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiTeamGroupValue>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiTeamGroupValue> {
        val manager = ctx.eligibleManagerForId<InteractiveRunManager>()
        if (!AccessManager.canSeeResults(ctx, manager.runProperties)) {
            throw ErrorStatusException(403, "Access denied.", ctx)
        }
        val task = TeamGroupScores.currentTask(manager)
            ?: throw ErrorStatusException(404, "No active task in evaluation ${ctx.evaluationId()}.", ctx)
        return TeamGroupScores.refresh(manager, task, AccessManager.audienceOf(ctx, manager))
    }
}
