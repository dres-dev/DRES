package dev.dres.api.rest.types.evaluation

import dev.dres.api.rest.types.template.team.ApiTeamAggregatorType
import dev.dres.data.model.template.team.TeamGroupId
import dev.dres.data.model.template.team.TeamId
import kotlinx.serialization.Serializable

/**
 * Basic and most importantly static information about a team group.
 *
 * Only the team ids are carried, not whole [dev.dres.api.rest.types.template.team.ApiTeam]s: a viewer already has the
 * teams from [ApiEvaluationInfo.teams], and the user lists of a team are of no interest to it.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
@Serializable
data class ApiTeamGroupInfo(
    val id: TeamGroupId,
    val name: String,
    val aggregation: ApiTeamAggregatorType,
    val teams: List<TeamId>
)
