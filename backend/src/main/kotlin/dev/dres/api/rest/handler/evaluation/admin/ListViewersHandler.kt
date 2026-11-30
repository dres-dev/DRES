package dev.dres.api.rest.handler.evaluation.admin

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.utilities.extensions.evaluationId
import dev.dres.api.rest.types.evaluation.ApiViewerInfo
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.status.ErrorStatusException
import dev.dres.mgmt.admin.UserManager
import io.javalin.http.Context
import io.javalin.openapi.*

/**
 *
 * @author Ralph Gasser
 * @version 1.0
 */
class ListViewersHandler : AbstractEvaluationAdminHandler(), GetRestHandler<List<ApiViewerInfo>> {
    override val route: String = "evaluation/admin/{evaluationId}/viewer/list"

    @OpenApi(
        summary = "Lists all registered viewers for a evaluation. This is a method for admins.",
        path = "/api/v2/evaluation/admin/{evaluationId}/viewer/list",
        operationId = OpenApiOperation.AUTO_GENERATE,
        methods = [HttpMethod.GET],
        pathParams = [OpenApiParam(
            "evaluationId",
            String::class,
            "The evaluation ID.",
            required = true,
            allowEmptyValue = false
        )],
        tags = ["Evaluation Administrator"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiViewerInfo>::class)]),
            OpenApiResponse("400", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("404", [OpenApiContent(ErrorStatus::class)])
        ]
    )
    override fun doGet(ctx: Context): List<ApiViewerInfo> {
        val evaluationId = ctx.evaluationId()
        val evaluation = getManager(evaluationId) ?: throw ErrorStatusException(404, "Run $evaluationId not found", ctx)

        val viewers = evaluation.viewerSnapshot()
        val userIds = AccessManager.userIdsForSessions(viewers.keys.map { it.sessionToken }.distinct())
        val users = UserManager.getAll(userIds.values.toSet())
        return viewers.map { (viewer, status) ->
            val live = status.presence
            ApiViewerInfo(
                viewer.sessionToken,
                userIds[viewer.sessionToken]?.let { users[it]?.username } ?: "UNKNOWN",
                viewer.host,
                status.ready,
                live?.connected ?: false,
                live?.lastSeen,
                live?.readyDelay,
                live?.latencyMs,
                live?.limited ?: false
            )
        }

    }
}
