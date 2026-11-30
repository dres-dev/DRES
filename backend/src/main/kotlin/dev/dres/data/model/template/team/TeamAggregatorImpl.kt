package dev.dres.data.model.template.team

/**
 * Implementation of different [DbTeamAggregator]s.
 *
 * Aggregators are created per task run and are deliberately stateful: apart from the latest value they keep a
 * timestamped history of every distinct value, which backs the team group time series.
 *
 * @author Luca Rossetto
 * @version 1.1.0
 */
sealed class TeamAggregatorImpl constructor(protected val teamIds: Set<TeamId>) {

    /** The most recently aggregated value. */
    var lastValue: Double = 0.0
        private set

    /** Timestamped history of all distinct values, oldest first. */
    private val samples = mutableListOf<Pair<Long, Double>>()

    /**
     * Returns a snapshot of the value history as pairs of timestamp and value, oldest first.
     *
     * @param limit The maximum number of entries to return, counted from the most recent one.
     * @return [List] of timestamp / value pairs
     */
    @Synchronized
    fun history(limit: Int = MAX_HISTORY): List<Pair<Long, Double>> =
        if (limit >= this.samples.size) this.samples.toList() else this.samples.takeLast(limit).toList()

    internal abstract fun computeAggregation(teamScores: Map<TeamId, Double>): Double

    /**
     * Aggregates the given scores of the teams in this group.
     *
     * Teams without a score count as zero, so that a group value does not silently ignore members that have not
     * scored (or not started) yet.
     *
     * @param teamScores Map of [TeamId] to score.
     * @return The aggregated value.
     */
    @Synchronized
    fun aggregate(teamScores: Map<TeamId, Double>): Double {
        val groupScores = this.teamIds.map { it to (teamScores[it] ?: 0.0) }.toMap()
        val value = computeAggregation(groupScores)
        if (this.samples.isEmpty() || value != this.lastValue) {
            this.lastValue = value
            this.samples.add(System.currentTimeMillis() to value)
            if (this.samples.size > MAX_HISTORY) {
                this.samples.subList(0, this.samples.size - MAX_HISTORY).clear()
            }
        }
        return value
    }

    class Max(teamIds: Set<TeamId>) : TeamAggregatorImpl(teamIds) {
        override fun computeAggregation(teamScores: Map<TeamId, Double>): Double =
            teamScores.map { it.value }.maxOrNull() ?: 0.0
    }

    class Min(teamIds: Set<TeamId>) : TeamAggregatorImpl(teamIds) {
        override fun computeAggregation(teamScores: Map<TeamId, Double>): Double =
            teamScores.map { it.value }.minOrNull() ?: 0.0
    }

    class Sum(teamIds: Set<TeamId>) : TeamAggregatorImpl(teamIds) {
        override fun computeAggregation(teamScores: Map<TeamId, Double>): Double =
            teamScores.map { it.value }.sum()
    }

    class Mean(teamIds: Set<TeamId>) : TeamAggregatorImpl(teamIds) {
        override fun computeAggregation(teamScores: Map<TeamId, Double>): Double =
            if (teamScores.isEmpty()) 0.0 else teamScores.map { it.value }.sum() / teamScores.size
    }

    class Last(teamIds: Set<TeamId>) : TeamAggregatorImpl(teamIds) {
        private val lastScores = mutableListOf<Pair<TeamId, Double>>()
        override fun computeAggregation(teamScores: Map<TeamId, Double>): Double {
            /* Teams that left the group again must not keep their position in the ordering. */
            lastScores.removeIf { p -> p.first !in teamScores.keys }
            teamScores.forEach {
                if (lastScores.find { p -> p.first == it.key }?.second != it.value) {
                    lastScores.removeIf { p -> p.first == it.key }
                    lastScores.add(it.key to it.value)
                }
            }
            return lastScores.lastOrNull()?.second ?: 0.0
        }
    }

    companion object {
        /** Maximum number of samples kept per aggregator. */
        const val MAX_HISTORY = 5000
    }
}
