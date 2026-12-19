package dev.dres.api.rest.types.evaluation

import dev.dres.data.model.run.ApiRunProperties
import dev.dres.run.InteractiveAsynchronousRunManager
import dev.dres.run.InteractiveSynchronousRunManager
import dev.dres.run.NonInteractiveRunManager
import dev.dres.run.RunManager
import kotlinx.serialization.Serializable

/**
 * Contains the basic and most importantly static information about a [RunManager].
 *
 * Since this information usually doesn't change in the course of a run, it allows for local caching and other optimizations.
 *
 * @author Ralph Gasser
 * @version 1.1.0
 */
@Serializable
data class ApiEvaluationInfo(
    val id: String,
    val name: String,
    val type: ApiEvaluationType,
    val status: ApiEvaluationStatus,
    val properties: ApiRunProperties,
    val templateId: String,
    val templateDescription: String?,
    val teams: List<ApiTeamInfo>,
    val teamGroups: List<ApiTeamGroupInfo>,
    val taskTemplates: List<ApiTaskTemplateInfo>,
) {
    /**
     * Builds the info for [manager].
     *
     * @param manager The run to describe.
     * @param audience The teams the caller may see, or null for all of them. Team groups keep only their visible
     *   members, which also drops groups without any.
     */
    constructor(manager: RunManager, audience: Set<String>? = null): this(
        manager.id,
        manager.name,
        when(manager) {
            is InteractiveSynchronousRunManager -> ApiEvaluationType.SYNCHRONOUS
            is InteractiveAsynchronousRunManager -> ApiEvaluationType.ASYNCHRONOUS
            is NonInteractiveRunManager -> ApiEvaluationType.NON_INTERACTIVE
            else -> throw IllegalStateException("Incompatible type of run manager.")
        },
        manager.status.toApi(),
        manager.runProperties,
        manager.template.id,
        manager.template.description,
        manager.template.teams.asSequence().filter { audience == null || it.teamId in audience }
            .map { team -> ApiTeamInfo(team) }.toList(),
        manager.template.teamGroups.mapNotNull { group ->
            val members = group.teams.map { it.teamId }.filter { audience == null || it in audience }
            if (audience != null && members.isEmpty()) {
                null
            } else {
                group.id?.let { id -> ApiTeamGroupInfo(id, group.name ?: id, group.aggregation, members) }
            }
        },
        manager.template.tasks.map { task -> ApiTaskTemplateInfo(task) }.toList()
    )
}
