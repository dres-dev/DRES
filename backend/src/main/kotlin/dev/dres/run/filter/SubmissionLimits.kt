package dev.dres.run.filter

import dev.dres.data.model.admin.UserId
import dev.dres.data.model.media.MediaItemId
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.task.TaskTemplateId
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.data.model.template.team.TeamId
import kotlinx.dnq.query.and
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.toList

/**
 * Counts what a team already spent of its submission budget.
 *
 * Counts span every run of the same task template, so skipping a task and coming back does not hand out a fresh
 * budget. Both the limit filters and the submission budget reported to clients use this, so the number a
 * participant sees and the number the filter compares against cannot drift apart.
 *
 * Requires an ongoing transaction.
 *
 * @author Ralph Gasser
 * @version 1.1.0
 */
object SubmissionLimits {

    /**
     * Counts the answer sets the given [option] accounted for so far.
     *
     * @param option The option to count for.
     * @param templateId The task template that is being submitted to.
     * @param teamId The submitting team.
     * @param userId The submitting member, required for [DbSubmissionOption.LIMIT_CORRECT_PER_MEMBER].
     * @param itemId The answered media item, required for [DbSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM].
     * @return [Int]
     */
    fun used(
        option: DbSubmissionOption,
        templateId: TaskTemplateId,
        teamId: TeamId,
        userId: UserId? = null,
        itemId: MediaItemId? = null
    ): Int = this.candidates(templateId, teamId).count { it.matches(option, userId, itemId) }

    /**
     * Counts how often the team already answered each media item correctly on the given template, keyed by item name.
     *
     * Client answers only carry the item name, so the per-item limit compares names.
     *
     * @param templateId The task template that is being submitted to.
     * @param teamId The submitting team.
     * @return [Map]
     */
    fun correctItemNameCounts(templateId: TaskTemplateId, teamId: TeamId): Map<String, Int> = this.candidates(templateId, teamId)
        .filter { it.status == DbVerdictStatus.CORRECT }
        .flatMap { it.answers.asSequence().mapNotNull { answer -> answer.item?.name }.toList() }
        .groupingBy { it }
        .eachCount()

    /**
     * Counts the distinct media items the team already answered correctly on the given template.
     *
     * @param templateId The task template that is being submitted to.
     * @param teamId The submitting team.
     * @return [Int]
     */
    fun correctItems(templateId: TaskTemplateId, teamId: TeamId): Int = this.correctItemNameCounts(templateId, teamId).size

    /** All answer sets of the given team for the given task template. */
    private fun candidates(templateId: TaskTemplateId, teamId: TeamId): List<DbAnswerSet> = DbAnswerSet.filter {
        (it.task.template.id eq templateId) and (it.submission.team.id eq teamId)
    }.toList()

    /** True, if the given answer set counts against the given [option]. */
    private fun DbAnswerSet.matches(option: DbSubmissionOption, userId: UserId?, itemId: MediaItemId?): Boolean =
        when (option) {
            DbSubmissionOption.LIMIT_CORRECT_PER_TEAM -> this.status == DbVerdictStatus.CORRECT
            DbSubmissionOption.LIMIT_WRONG_PER_TEAM -> this.status == DbVerdictStatus.WRONG
            DbSubmissionOption.LIMIT_TOTAL_PER_TEAM -> true
            DbSubmissionOption.LIMIT_CORRECT_PER_MEMBER ->
                (this.status == DbVerdictStatus.CORRECT) && userId != null && this.submission.user.id == userId
            DbSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM ->
                (this.status == DbVerdictStatus.CORRECT) && itemId != null &&
                    this.answers.asSequence().any { answer -> answer.item?.mediaItemId == itemId }
            else -> false
        }
}
