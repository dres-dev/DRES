package dev.dres.run.filter.basics

import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.data.model.template.task.options.Parameters
import dev.dres.run.filter.SubmissionRejectedException
import org.slf4j.LoggerFactory

/**
 * Base class for [SubmissionFilter]s that reject a submission with a fixed reason.
 *
 * The reason is a provider rather than a value, because limit filters re-read their configuration while a task
 * runs; the sentence they report therefore has to be built at rejection time.
 *
 * @author Ralph Gasser
 * @version 1.1
 */
abstract class AbstractSubmissionFilter(private val reason: () -> String) : SubmissionFilter {

    /**
     * Constructor using a constant reason.
     *
     * @param reason The reason reported on rejection.
     */
    constructor(reason: String) : this({ reason })

    companion object {
        private val LOGGER = LoggerFactory.getLogger(SubmissionFilter::class.java)

        /**
         * Reads an integer parameter, honouring the legacy alias of [key] and falling back to [default].
         *
         * A value that does not parse is ignored, so that a template saved before validation existed still runs.
         *
         * @param parameters The configuration of the task type.
         * @param key The current parameter key.
         * @param default The value used when the parameter is absent.
         * @return [Int]
         */
        internal fun readInt(parameters: Map<String, String>, key: String, default: Int): Int =
            Parameters.value(parameters, key)?.trim()?.toIntOrNull() ?: default

    }

    /**
     * Tests the given [ApiClientSubmission] for the provided [AbstractTask] with this [SubmissionFilter] and throws a [SubmissionRejectedException], if the test fails.
     *
     * @param submission The [ApiClientSubmission] to check.
     * @throws SubmissionRejectedException on failure
     */
    final override fun acceptOrThrow(submission: ApiClientSubmission) {
        if (!this.test(submission)) {
            val reason = this.reason()
            LOGGER.info("Submission ${submission.submissionId} was rejected by filter: $reason")
            throw SubmissionRejectedException(submission, reason)
        }
    }
}
