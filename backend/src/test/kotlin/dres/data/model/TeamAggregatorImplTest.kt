package dres.data.model

import dev.dres.api.rest.types.template.team.ApiTeamAggregatorType
import dev.dres.data.model.template.team.TeamAggregatorImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Tests the aggregation rules of team groups.
 *
 * A group value is what a judge looks at instead of three separate team scores, so the rules matter: a team that has
 * not scored yet must count as zero (otherwise a group of three where one team scored 400 reports 400), and the mean
 * must divide by the group size rather than by the number of teams that happen to have a score.
 */
class TeamAggregatorImplTest {

    private val group = setOf("team-a", "team-b", "team-c")

    private fun aggregator(type: ApiTeamAggregatorType) = type.newInstance(this.group)

    @Test
    fun `sum adds up the group`() {
        assertEquals(90.0, this.aggregator(ApiTeamAggregatorType.SUM).aggregate(mapOf("team-a" to 40.0, "team-b" to 50.0)))
    }

    @Test
    fun `max and min treat a team without a score as zero`() {
        assertEquals(50.0, this.aggregator(ApiTeamAggregatorType.MAX).aggregate(mapOf("team-b" to 50.0)))
        assertEquals(0.0, this.aggregator(ApiTeamAggregatorType.MIN).aggregate(mapOf("team-b" to 50.0)))
    }

    @Test
    fun `mean divides by the group size, not by the teams that scored`() {
        assertEquals(30.0, this.aggregator(ApiTeamAggregatorType.MEAN).aggregate(mapOf("team-a" to 90.0)))
    }

    @Test
    fun `scores of teams outside the group are ignored`() {
        assertEquals(40.0, this.aggregator(ApiTeamAggregatorType.MAX).aggregate(mapOf("team-a" to 40.0, "stranger" to 900.0)))
    }

    @Test
    fun `last follows the most recent change`() {
        val aggregator = this.aggregator(ApiTeamAggregatorType.LAST)
        aggregator.aggregate(mapOf("team-a" to 10.0))
        aggregator.aggregate(mapOf("team-a" to 10.0, "team-b" to 20.0))
        assertEquals(20.0, aggregator.lastValue)
    }

    @Test
    fun `the first aggregate is recorded as the first history sample`() {
        val aggregator = this.aggregator(ApiTeamAggregatorType.MAX)
        aggregator.aggregate(emptyMap())
        assertEquals(listOf(0.0), aggregator.history().map { it.second })
    }

    @Test
    fun `history only records actual changes`() {
        val aggregator = this.aggregator(ApiTeamAggregatorType.MAX)
        aggregator.aggregate(mapOf("team-a" to 10.0))
        repeat(5) { aggregator.aggregate(mapOf("team-a" to 10.0)) }
        aggregator.aggregate(mapOf("team-a" to 20.0))

        assertEquals(listOf(10.0, 20.0), aggregator.history().map { it.second })
    }

    @Test
    fun `history stays bounded and can be limited`() {
        val aggregator = this.aggregator(ApiTeamAggregatorType.MAX)
        repeat(TeamAggregatorImpl.MAX_HISTORY + 10) { aggregator.aggregate(mapOf("team-a" to it.toDouble())) }

        assertEquals(TeamAggregatorImpl.MAX_HISTORY, aggregator.history().size)
        assertEquals(3, aggregator.history(3).size)
        assertEquals(TeamAggregatorImpl.MAX_HISTORY + 9.0, aggregator.history(1).single().second)
    }

    @Test
    fun `a group without members aggregates to zero instead of throwing`() {
        for (type in ApiTeamAggregatorType.entries) {
            assertEquals(0.0, type.newInstance(emptySet()).aggregate(mapOf("team-a" to 10.0)), "aggregator $type")
        }
    }

    @Test
    fun `a removed team no longer decides the last value`() {
        val aggregator = this.aggregator(ApiTeamAggregatorType.LAST)
        aggregator.aggregate(mapOf("team-a" to 10.0, "team-b" to 20.0))
        val shrunk = ApiTeamAggregatorType.LAST.newInstance(setOf("team-a"))
        shrunk.aggregate(mapOf("team-a" to 10.0, "team-b" to 20.0))
        assertTrue(shrunk.lastValue == 10.0)
    }
}
