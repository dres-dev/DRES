package dev.dres.run.filter

import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.run.filter.basics.AbstractSubmissionFilter
import dev.dres.run.filter.basics.SubmissionFilter
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.singleOrNull

/**
 * A [SubmissionFilter] that checks that the maximum number of wrong submissions has not been exceeded for the submitting team and task.
 *
 * The limit is read from the configuration on every test, so an edit to the task type takes effect without restarting the run.
 *
 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 3.0.0
 */
class MaximumWrongPerTeamFilter(private val parameters: Map<String, String> = emptyMap()) :
    AbstractSubmissionFilter({ "Maximum number of incorrect submissions (${limit(parameters)}) exceeded for the team." }) {

    init {
        require(limit(this.parameters) > 0) { "Value of limit must be greater than zero for MaximumWrongPerTeamFilter." }
    }

    /**
     * Constructor with an explicit limit.
     *
     * @param limit The limit to enforce.
     */
    constructor(limit: Int) : this(mapOf(PARAMETER_KEY_LIMIT to limit.toString()))

    companion object {
        /** The name for the limit parameter. */
        val PARAMETER_KEY_LIMIT = SubmissionOptionSpecs.key(ApiSubmissionOption.LIMIT_WRONG_PER_TEAM, "limit")

        /** The default value for the limit parameter. */
        const val PARAMETER_KEY_LIMIT_DEFAULT = 3

        private fun limit(parameters: Map<String, String>) = readInt(parameters, PARAMETER_KEY_LIMIT,
            PARAMETER_KEY_LIMIT_DEFAULT
        )
    }

    /**
     * Tests the given [ApiClientSubmission] with this [SubmissionFilter] return true, if test succeeds.
     *
     * Requires an ongoing transaction!
     *
     * @param t The [ApiClientSubmission] to check.
     * @return True on success, false otherwise.
     */
    override fun test(t: ApiClientSubmission): Boolean {
        require(t.teamId != null) { "Submission ${t.submissionId} is not associated with a team." }
        val limit = limit(this.parameters)
        for (answerSet in t.answerSets) {
            require(answerSet.taskId != null) { "Answer for submission ${t.submissionId} is not associated with a task." }
            val task = DbTask.filter { it.id eq answerSet.taskId }.singleOrNull() ?: throw IllegalStateException("The specified task ${answerSet.taskId} does not exist in the database.")
            if (SubmissionLimits.used(DbSubmissionOption.LIMIT_WRONG_PER_TEAM, task.template.id, t.teamId!!) >= limit) {
                return false
            }
        }
        return true
    }
}
