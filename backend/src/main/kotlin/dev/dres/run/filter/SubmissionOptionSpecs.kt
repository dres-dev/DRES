package dev.dres.run.filter

import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOptionSpec
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionParameterSpec
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionParameterType

/**
 * The single source of truth for submission options and their parameters.
 *
 * Every option a filter supports is declared here together with the parameters it reads, so that the API, the
 * template validation and the builder UI all work from the same description instead of duplicating keys and
 * defaults. The filters keep their own constants for lookups; this registry only describes them.
 *
 * Configuration keys are always `<option>.<parameter name>`, e.g. `LIMIT_CORRECT_PER_TEAM.limit`.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
object SubmissionOptionSpecs {

    /** Highest accepted value for a submission limit. */
    const val MAXIMUM_LIMIT = 9999

    /** All option specifications, in declaration order. */
    val all: List<ApiSubmissionOptionSpec> = listOf(
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.NO_DUPLICATES,
            description = "Rejects a submission that repeats an answer set the team already submitted for the task."
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM,
            description = "Caps the number of correct answer sets a team may produce for the task. Ends the task once every team reached the limit.",
            parameters = listOf(limit("Number of correct answer sets the team may produce."))
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.LIMIT_WRONG_PER_TEAM,
            description = "Caps the number of wrong answer sets a team may produce for the task.",
            parameters = listOf(limit("Number of wrong answer sets the team may produce."))
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.LIMIT_TOTAL_PER_TEAM,
            description = "Caps the number of answer sets a team may produce for the task, correct or not.",
            parameters = listOf(limit("Number of answer sets the team may produce, correct or not."))
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.LIMIT_CORRECT_PER_MEMBER,
            description = "Caps the number of correct answer sets a single team member may produce for the task.",
            parameters = listOf(limit("Number of correct answer sets a team member may produce."))
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM,
            description = "Caps the number of correct answer sets a team may produce on the same media item. Intended for ad-hoc search on a segment basis: once a team found an item, further segments of that item are rejected, while other items stay available.",
            parameters = listOf(limit("Number of correct answer sets the team may produce on one media item."))
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.MINIMUM_TIME_GAP,
            description = "Rejects a submission if the same member submitted less than the configured delay ago.",
            parameters = listOf(
                ApiSubmissionParameterSpec(
                    name = "delay",
                    label = "Delay",
                    description = "Time that has to pass between two submissions of the same member.",
                    type = ApiSubmissionParameterType.INTEGER,
                    default = SubmissionRateFilter.PARAMETER_KEY_DELAY_DEFAULT.toString(),
                    minimum = 0,
                    maximum = 600_000,
                    unit = "milliseconds"
                )
            )
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.TEMPORAL_SUBMISSION,
            description = "Requires temporal answers and rejects them unless a start and an end timestamp are given."
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.TEXTUAL_SUBMISSION,
            description = "Requires textual answers."
        ),
        ApiSubmissionOptionSpec(
            option = ApiSubmissionOption.ITEM_SUBMISSION,
            description = "Requires answers that name a media item."
        )
    )

    /** Specifications by option, for cheap lookup. */
    private val byOption: Map<ApiSubmissionOption, ApiSubmissionOptionSpec> = this.all.associateBy { it.option }

    /**
     * Returns the specification of the given [option].
     *
     * @param option The option to describe.
     * @return [ApiSubmissionOptionSpec]
     */
    fun of(option: ApiSubmissionOption): ApiSubmissionOptionSpec =
        this.byOption[option] ?: throw IllegalArgumentException("The submission option '$option' is unknown.")

    /**
     * Returns the specification of the given [option], or null if the option is unknown.
     *
     * @param option The option to describe.
     * @return [ApiSubmissionOptionSpec]?
     */
    fun ofOrNull(option: ApiSubmissionOption): ApiSubmissionOptionSpec? = this.byOption[option]

    /**
     * Builds the configuration key of a parameter, i.e. `<option>.<name>`.
     *
     * @param option The option the parameter belongs to.
     * @param name The parameter name.
     * @return [String]
     */
    fun key(option: ApiSubmissionOption, name: String): String = "${option.name}.$name"

    /** A limit parameter with the shared bounds. */
    private fun limit(description: String) = ApiSubmissionParameterSpec(
        name = "limit",
        label = "Limit",
        description = description,
        type = ApiSubmissionParameterType.INTEGER,
        default = "1",
        minimum = 1,
        maximum = MAXIMUM_LIMIT
    )
}
