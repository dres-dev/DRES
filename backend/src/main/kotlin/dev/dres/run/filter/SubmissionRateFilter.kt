package dev.dres.run.filter

import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.data.model.admin.UserId
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.run.filter.basics.AbstractSubmissionFilter
import dev.dres.run.filter.basics.SubmissionFilter
import java.util.concurrent.ConcurrentHashMap

/**
 * A [SubmissionFilter] that checks that the specified submission rate is not exceeded.
 *
 * The timestamp is only advanced by a submission that passed, so a rejected one does not push the next
 * opportunity further away.
 *
 * @author Ralph Gasser
 * @author Luca Rossetto
 * @author Loris Sauter
 * @version 3.0.0
 */
class SubmissionRateFilter(private val parameters: Map<String, String> = emptyMap()) :
    AbstractSubmissionFilter({ "Not enough time has passed since last submission. Delay needs to be at least ${delay(parameters)} ms." }) {

    /**
     * Constructor with an explicit delay.
     *
     * @param limit The minimum delay in milliseconds.
     */
    constructor(limit: Int) : this(mapOf(PARAMETER_KEY_DELAY to limit.toString()))

    companion object {
        /** The name for the delay parameter. */
        val PARAMETER_KEY_DELAY = SubmissionOptionSpecs.key(ApiSubmissionOption.MINIMUM_TIME_GAP, "delay")

        /** The default value for the limit parameter. */
        const val PARAMETER_KEY_DELAY_DEFAULT = 500

        private fun delay(parameters: Map<String, String>) = readInt(parameters, PARAMETER_KEY_DELAY,
            PARAMETER_KEY_DELAY_DEFAULT
        )
    }

    /** Internal map of [UserId] to the timestamp of the last submission that passed. */
    private val submissions = ConcurrentHashMap<UserId, Long>()

    /**
     * Tests the given [ApiClientSubmission] with this [SubmissionFilter] return true, if test succeeds.
     *
     * Requires an ongoing transaction!
     *
     * @param t The [ApiClientSubmission] to check.
     * @return True on success, false otherwise.
     */
    override fun test(t: ApiClientSubmission): Boolean {
        require(t.userId != null) { "Submission ${t.submissionId} is not associated with a user." }
        val lastSubmission = this.submissions[t.userId]
        val currentSubmission = System.currentTimeMillis()
        if (lastSubmission != null && currentSubmission - lastSubmission < delay(this.parameters)) {
            return false
        }
        this.submissions[t.userId!!] = currentSubmission
        return true
    }
}
