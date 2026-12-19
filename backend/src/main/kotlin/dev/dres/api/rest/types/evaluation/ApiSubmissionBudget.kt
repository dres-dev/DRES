package dev.dres.api.rest.types.evaluation

import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import kotlinx.serialization.Serializable

/**
 * How much of a submission budget the requesting team has used up on the current task.
 *
 * Reported alongside task information so a participant can see how many attempts are left, instead of learning
 * about a limit only from the rejection sentence of a filter.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
@Serializable
data class ApiSubmissionBudget(
    val option: ApiSubmissionOption,
    val used: Int,
    val limit: Int
)
