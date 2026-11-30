package dev.dres.api.rest.handler.evaluation.scores

import dev.dres.api.rest.types.evaluation.scores.ApiScore
import dev.dres.api.rest.types.evaluation.scores.ApiTeamGroupHistory
import dev.dres.api.rest.types.evaluation.scores.ApiTeamGroupHistoryPoint
import dev.dres.api.rest.types.evaluation.scores.ApiTeamGroupValue
import dev.dres.api.rest.types.evaluation.ApiTaskStatus
import dev.dres.data.model.run.RunActionContext
import dev.dres.data.model.run.interfaces.TaskRun
import dev.dres.data.model.template.team.TeamId
import dev.dres.run.RunManager
import dev.dres.run.eventstream.EventStreamProcessor
import dev.dres.run.eventstream.ScoreUpdateEvent

/**
 * Shared handling of team group values.
 *
 * Team group values are computed on read: the per-task [dev.dres.data.model.template.team.TeamAggregatorImpl]s are
 * stateful (they record a history for the time series), so they must be refreshed with the full score map on every
 * read instead of only when a submission arrives.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
internal object TeamGroupScores {

    /**
     * Returns the [TaskRun] the team group values are reported for, or null if the run has no such task.
     *
     * The context is deliberately not used: an asynchronous run has one current task *per team*, so resolving the
     * caller's team would hide every other team from the aggregate (and fail outright for judges, viewers and admins,
     * which are not members of any team).
     *
     * @param manager The [RunManager] to get the current task for.
     * @return [TaskRun] or null
     */
    fun currentTask(manager: RunManager): TaskRun? {
        val tasks = manager.tasks(RunActionContext.INTERNAL)
        return tasks.lastOrNull { it.status == ApiTaskStatus.RUNNING }
            ?: tasks.lastOrNull { it.status == ApiTaskStatus.ENDED }
    }

    /**
     * Returns the score of every team that is currently working on the run.
     *
     * In an asynchronous run several teams work on their own task at the same time; a team with several running tasks
     * keeps its best one.
     *
     * @param manager The [RunManager] to collect the scores of.
     * @param task The [TaskRun] that was selected by [currentTask].
     * @return Map of [TeamId] to score
     */
    private fun scores(manager: RunManager, task: TaskRun): Map<TeamId, Double> {
        val running = manager.tasks(RunActionContext.INTERNAL).filter { it.status == ApiTaskStatus.RUNNING }
        if (running.isEmpty()) return task.scorer.scoreMap()
        val scores = mutableMapOf<TeamId, Double>()
        running.forEach { run ->
            run.scorer.scoreMap().forEach { (teamId, score) ->
                scores[teamId] = maxOf(scores[teamId] ?: Double.NEGATIVE_INFINITY, score)
            }
        }
        return scores
    }

    /**
     * Refreshes all team group values of the given [TaskRun] and returns them.
     *
     * Changed groups are published as [ScoreUpdateEvent]s so that the values also reach the time series and the
     * connected viewers. The group id is used in place of a team id, and the group name in place of a scoreboard
     * name, so that a series can be addressed through the regular score series endpoint.
     *
     * @param manager The [RunManager] the [TaskRun] belongs to.
     * @param task The [TaskRun] to refresh.
     * @param audience The teams the caller may see, or null for all of them.
     * @return List of [ApiTeamGroupValue], one per group of the run's template that has a visible team
     */
    fun refresh(manager: RunManager, task: TaskRun, audience: Set<TeamId>? = null): List<ApiTeamGroupValue> {
        val allScores = this.scores(manager, task)
        /* A restricted audience must not contribute to the value, so it is applied before aggregating. */
        val teamScores = if (audience == null) allScores else allScores.filterKeys { it in audience }
        val changed = task.updateTeamAggregation(teamScores)
        val groups = manager.template.teamGroups
        changed.forEach { groupId ->
            val group = groups.find { it.id == groupId } ?: return@forEach
            val value = task.teamGroupAggregators[groupId]?.lastValue ?: return@forEach
            EventStreamProcessor.event(ScoreUpdateEvent(manager.id, group.name ?: groupId, mapOf(groupId to value)))
        }
        return groups.map { group ->
            val id = group.id ?: ""
            val aggregation = group.aggregation
            ApiTeamGroupValue(
                id = id,
                name = group.name ?: id,
                aggregation = aggregation,
                value = task.teamGroupAggregators[id]?.lastValue ?: 0.0,
                teams = group.teams.filter { audience == null || it.teamId in audience }
                    .map { ApiScore(it.teamId, teamScores[it.teamId] ?: 0.0) }
            )
        }.filter { audience == null || it.teams.isNotEmpty() }
    }

    /**
     * Returns the value history of a single team group of the given [TaskRun].
     *
     * @param manager The [RunManager] the [TaskRun] belongs to.
     * @param task The [TaskRun] to read the history of.
     * @param name The name of the team group.
     * @param audience The teams the caller may see, or null for all of them.
     * @return [ApiTeamGroupHistory] or null if the run has no group with that name
     */
    fun history(manager: RunManager, task: TaskRun, name: String, audience: Set<TeamId>? = null): ApiTeamGroupHistory? {
        this.refresh(manager, task, audience)
        val group = manager.template.teamGroups.find { it.name == name } ?: return null
        val id = group.id ?: return null
        val aggregator = task.teamGroupAggregators[id] ?: return null
        return ApiTeamGroupHistory(
            id = id,
            name = group.name ?: id,
            aggregation = group.aggregation,
            sequence = aggregator.history().map { ApiTeamGroupHistoryPoint(it.first, it.second) }
        )
    }
}
