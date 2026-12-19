package dev.dres.run.filter

import dev.dres.api.rest.types.evaluation.submission.ApiClientAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.run.filter.basics.AbstractSubmissionFilter
import dev.dres.run.filter.basics.SubmissionFilter
import kotlinx.dnq.query.*

/**
 * A [SubmissionFilter] that filters duplicate [DbSubmission]s in terms of content.
 *
 * Two answer sets count as duplicates only if they carry the same answers: a submission that adds an answer to a
 * previously submitted set is a new submission, not a repetition.
 *
 * @author Luca Rossetto
 * @version 1.2.0
 */
class DuplicateSubmissionFilter : AbstractSubmissionFilter("Duplicate submission received.") {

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
        for ((taskId, incoming) in t.answerSets.groupBy { it.taskId }) {
            val existingAnswerSets = DbAnswerSet.filter { (it.taskId eq taskId) and (it.submission.team.id eq t.teamId!!) }
            for (answerSet in existingAnswerSets) {
                if (incoming.any { isEquivalent(answerSet, it) }) {
                    return false
                }
            }
        }
        return true
    }

    /**
     * Checks a [DbAnswerSet] and an [ApiClientAnswerSet] for equivalence.
     *
     * @param a The [DbAnswerSet].
     * @param b The [ApiClientAnswerSet]
     * @return True, if both sets carry exactly the same answers and thus are duplicates.
     */
    private fun isEquivalent(a: DbAnswerSet, b: ApiClientAnswerSet): Boolean =
        answersOf(a) == answersOf(b)

    /** Normalises the answers of a [DbAnswerSet] into a comparable, order independent form. */
    private fun answersOf(a: DbAnswerSet): List<Triple<String?, Pair<Long?, Long?>, String?>> = a.answers.asSequence()
        .map { answer -> Triple(answer.text, answer.start to answer.end, answer.item?.name) }
        .sortedBy { it.toString() }
        .toList()

    /** Normalises the answers of an [ApiClientAnswerSet] into a comparable, order independent form. */
    private fun answersOf(b: ApiClientAnswerSet): List<Triple<String?, Pair<Long?, Long?>, String?>> = b.answers
        .map { answer -> Triple(answer.text, answer.start to answer.end, answer.mediaItemName) }
        .sortedBy { it.toString() }
}
