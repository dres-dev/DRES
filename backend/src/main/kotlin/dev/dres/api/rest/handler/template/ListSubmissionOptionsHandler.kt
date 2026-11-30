package dev.dres.api.rest.handler.template

import dev.dres.api.rest.handler.AccessManagedRestHandler
import dev.dres.api.rest.handler.GetRestHandler
import dev.dres.api.rest.types.status.ErrorStatus
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOptionSpec
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.run.filter.SubmissionOptionSpecs
import io.javalin.http.Context
import io.javalin.openapi.*
import io.javalin.security.RouteRole

/**
 * A [GetRestHandler] that describes the available submission options and the parameters they accept.
 *
 * Clients use this to render configuration controls for a task type, instead of asking the user to type parameter
 * keys and values from memory. The registry behind it is also what the template validation checks against.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
class ListSubmissionOptionsHandler : AccessManagedRestHandler, GetRestHandler<List<ApiSubmissionOptionSpec>> {
    override val route: String = "template/submission-options/list"
    override val apiVersion: String = "v2"

    /** Only template editors need to know about the options. */
    override val permittedRoles: Set<RouteRole> = setOf(ApiRole.ADMIN)

    @OpenApi(
        summary = "Lists the submission options and the parameters each of them accepts.",
        path = "/api/v2/template/submission-options/list",
        operationId = OpenApiOperation.AUTO_GENERATE,
        tags = ["Template"],
        responses = [
            OpenApiResponse("200", [OpenApiContent(Array<ApiSubmissionOptionSpec>::class)]),
            OpenApiResponse("401", [OpenApiContent(ErrorStatus::class)]),
            OpenApiResponse("403", [OpenApiContent(ErrorStatus::class)])
        ],
        methods = [HttpMethod.GET]
    )
    override fun doGet(ctx: Context): List<ApiSubmissionOptionSpec> = SubmissionOptionSpecs.all
}
