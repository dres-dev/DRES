package dev.dres.run.filter

import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.run.filter.basics.AbstractSubmissionFilter
import dev.dres.run.filter.basics.SubmissionFilter
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.singleOrNull

/**
 * A [SubmissionFilter] that caps how often a team may answer the same media item correctly.
 *
 * Intended for ad-hoc search on a segment basis: once a team submitted a correct answer for an item, any further
 * segment of that same item is rejected, while every other item stays available. Answers are matched by item name,
 * because that is what a client answer carries.
 *
 * The limit is read from the configuration on every test, so an edit to the task type takes effect without
 * restarting the run.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
class MaximumCorrectPerItemAndTeamFilter(private val parameters: Map<String, String> = emptyMap()) :
    AbstractSubmissionFilter({ "Maximum number of correct submissions (${limit(parameters)}) exceeded for this item and the team." }) {

    /**
     * Constructor with an explicit limit.
     *
     * @param limit The limit to enforce.
     */
    constructor(limit: Int) : this(mapOf(PARAMETER_KEY_LIMIT to limit.toString()))

    companion object {
        /** The name for the limit parameter. */
        val PARAMETER_KEY_LIMIT = SubmissionOptionSpecs.key(ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM, "limit")

        /** The default value for the limit parameter. */
        const val PARAMETER_KEY_LIMIT_DEFAULT = 1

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
        require(t.teamId != null) { "Submission ${t.submissionId} is not associated with a team. This is a programmer's error!" }
        val limit = limit(this.parameters)
        for (answerSet in t.answerSets) {
            require(answerSet.taskId != null) { "Answer for submission ${t.submissionId} is not associated with a task." }
            val task = DbTask.filter { it.id eq answerSet.taskId }.singleOrNull() ?: throw IllegalStateException("The specified task ${answerSet.taskId} does not exist in the database.")
            val answered = answerSet.answers.mapNotNull { it.mediaItemName }.toSet()
            if (answered.isEmpty()) {
                continue
            }
            val previous = SubmissionLimits.correctItemNameCounts(task.template.id, t.teamId!!)
            for (name in answered) {
                if ((previous[name] ?: 0) >= limit) {
                    return false
                }
            }
        }
        return true
    }
}
