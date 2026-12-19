package dev.dres.api.rest.types.evaluation.scores

import dev.dres.data.model.template.team.TeamGroupId
import dev.dres.api.rest.types.template.team.ApiTeamAggregatorType
import kotlinx.serialization.Serializable

/**
 * A container class to track the aggregated value of a team group.
 *
 * The individual team scores are included so that a viewer can show what a group value is made of instead of a
 * single, unexplained number.
 *
 * @author Ralph Gasser
 * @version 1.1.0
 */
@Serializable
data class ApiTeamGroupValue(
    val id: TeamGroupId,
    val name: String,
    val aggregation: ApiTeamAggregatorType,
    val value: Double,
    val teams: List<ApiScore> = emptyList()
)
