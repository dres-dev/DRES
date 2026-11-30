package dev.dres.api.rest.types.evaluation.scores

import dev.dres.data.model.template.team.TeamGroupId
import dev.dres.api.rest.types.template.team.ApiTeamAggregatorType
import kotlinx.serialization.Serializable

/**
 * A single sample of a team group value.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
@Serializable
data class ApiTeamGroupHistoryPoint(val timestamp: Long, val value: Double)

/**
 * The value history of a team group over the course of the current task.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
@Serializable
data class ApiTeamGroupHistory(
    val id: TeamGroupId,
    val name: String,
    val aggregation: ApiTeamAggregatorType,
    val sequence: List<ApiTeamGroupHistoryPoint> = emptyList()
)
