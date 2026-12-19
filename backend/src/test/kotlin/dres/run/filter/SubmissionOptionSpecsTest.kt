package dres.run.filter

import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.run.filter.SubmissionOptionSpecs
import dev.dres.run.filter.SubmissionRateFilter
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/**
 * Tests for the declared submission option parameters.
 *
 * Every option a template can tick needs a description and, if it consumes a budget, exactly one bounded integer
 * parameter. The API renders these declarations, so a missing or unbounded one becomes visible in the builder.
 */
class SubmissionOptionSpecsTest {

    @Test
    fun `every option is documented`() {
        assertEquals(ApiSubmissionOption.entries.toSet(), SubmissionOptionSpecs.all.map { it.option }.toSet())
    }

    @Test
    fun `every description is a full sentence`() {
        for (spec in SubmissionOptionSpecs.all) {
            assertTrue(spec.description.length > 15, "Description of ${spec.option} is too short: '${spec.description}'")
            assertTrue(spec.description.trim().endsWith("."), "Description of ${spec.option} does not end with a period.")
        }
    }

    @Test
    fun `only the budget consuming options declare a limit`() {
        val withParameters = SubmissionOptionSpecs.all.filter { it.parameters.isNotEmpty() }.map { it.option }.toSet()
        assertEquals(
            setOf(
                ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM,
                ApiSubmissionOption.LIMIT_WRONG_PER_TEAM,
                ApiSubmissionOption.LIMIT_TOTAL_PER_TEAM,
                ApiSubmissionOption.LIMIT_CORRECT_PER_MEMBER,
                ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM,
                ApiSubmissionOption.MINIMUM_TIME_GAP
            ),
            withParameters
        )
    }

    @Test
    fun `limits are bounded positive integers`() {
        for (option in ApiSubmissionOption.entries.filter { it.name.startsWith("LIMIT_") }) {
            val parameter = SubmissionOptionSpecs.of(option).parameters.single()
            assertEquals("limit", parameter.name)
            assertEquals("1", parameter.default)
            assertEquals(1, parameter.minimum)
            assertEquals(SubmissionOptionSpecs.MAXIMUM_LIMIT, parameter.maximum)
        }
    }

    @Test
    fun `the minimum time gap is a millisecond delay that may be zero`() {
        val parameter = SubmissionOptionSpecs.of(ApiSubmissionOption.MINIMUM_TIME_GAP).parameters.single()
        assertEquals("delay", parameter.name)
        assertEquals(0, parameter.minimum)
        assertEquals("milliseconds", parameter.unit)
        assertEquals(SubmissionRateFilter.PARAMETER_KEY_DELAY_DEFAULT.toString(), parameter.default)
    }

    @Test
    fun `the parameter key is the option name and the parameter name`() {
        assertEquals(
            "LIMIT_CORRECT_PER_ITEM_AND_TEAM.limit",
            SubmissionOptionSpecs.key(ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM, "limit")
        )
    }

    @Test
    fun `every option resolves to its own spec`() {
        for (option in ApiSubmissionOption.entries) {
            assertEquals(option, SubmissionOptionSpecs.of(option).option)
        }
    }

    @Test
    fun `an integer below the minimum is rejected`() {
        val parameter = SubmissionOptionSpecs.of(ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM).parameters.single()
        assertNull(parameter.validate("0"))
        assertNull(parameter.validate("-5"))
    }

    @Test
    fun `an integer above the maximum is rejected`() {
        val parameter = SubmissionOptionSpecs.of(ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM).parameters.single()
        assertNull(parameter.validate((SubmissionOptionSpecs.MAXIMUM_LIMIT + 1).toString()))
    }

    @Test
    fun `an integer within the range is accepted and trimmed`() {
        val parameter = SubmissionOptionSpecs.of(ApiSubmissionOption.LIMIT_TOTAL_PER_TEAM).parameters.single()
        assertEquals("7", parameter.validate(" 7 "))
    }

    @Test
    fun `a non-integer is rejected`() {
        val parameter = SubmissionOptionSpecs.of(ApiSubmissionOption.LIMIT_WRONG_PER_TEAM).parameters.single()
        assertNull(parameter.validate("many"))
        assertNull(parameter.validate("1.5"))
        assertNull(parameter.validate(""))
    }

    @Test
    fun `a zero delay is accepted`() {
        val parameter = SubmissionOptionSpecs.of(ApiSubmissionOption.MINIMUM_TIME_GAP).parameters.single()
        assertEquals("0", parameter.validate("0"))
    }
}
