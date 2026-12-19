package dres.integration

import dev.dres.run.filter.*
import dev.dres.api.rest.types.evaluation.submission.ApiClientAnswer
import dev.dres.api.rest.types.evaluation.submission.ApiClientAnswerSet
import dev.dres.api.rest.types.evaluation.submission.ApiClientSubmission
import dev.dres.data.model.admin.DbUser
import dev.dres.data.model.media.DbMediaItem
import dev.dres.data.model.run.DbTask
import dev.dres.data.model.submissions.DbAnswer
import dev.dres.data.model.submissions.DbAnswerSet
import dev.dres.data.model.submissions.DbAnswerType
import dev.dres.data.model.submissions.DbSubmission
import dev.dres.data.model.submissions.DbVerdictStatus
import dev.dres.data.model.template.team.DbTeam
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import kotlinx.dnq.query.first
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Integration tests for the DB-backed submission filters (issue #489, robustness of submission endpoint).
 *
 * These filters query the live Xodus store for existing verdicts, so they cannot be tested
 * as plain unit tests and require the full entity store to be running.
 */
class DbBackedSubmissionFilterTest : AbstractDresIntegrationTest() {

    // ── Shared fixture helpers ─────────────────────────────────────────────────

    /** Creates a one-task evaluation and returns the task alongside team and user. */
    private fun createFilterFixture(suffix: String = UUID.randomUUID().toString()): Triple<
            dev.dres.data.model.run.DbTask,
            dev.dres.data.model.template.team.DbTeam,
            dev.dres.data.model.admin.DbUser
            > {
        val col = createTestCollection()
        val template = createTemplateShell("filter-$suffix", teamCount = 1)
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        addTask(template, group, col, "Filter-Task-$suffix")
        val dbEval = createEvaluation(template, "filter-eval-$suffix", "INTERACTIVE_SYNCHRONOUS")
        val tmplId = store.transactional(true) {
            dbEval.template.tasks.asSequence().first().id
        }
        val task = createPersistedTask(dbEval, tmplId)
        val team = store.transactional(true) { dbEval.template.teams.asSequence().first() }
        val user = createTestUser(suffix.take(8))
        return Triple(task, team, user)
    }


    // ── Item-level fixture helpers ─────────────────────────────────────────────

    /** Persists a submission for the item of the given name with the given verdict. */
    private fun createItemSubmission(task: DbTask, team: DbTeam, user: DbUser, verdict: String, name: String) {
        store.transactional {
            val item = DbMediaItem.filter { it.name eq name }.first()
            val verdictStatus = DbVerdictStatus.filter { it.description eq verdict }.first()
            val answerType = DbAnswerType.filter { it.description eq "TEXT" }.first()
            val submission = DbSubmission.new {
                this.timestamp = System.currentTimeMillis()
                this.team = team
                this.user = user
            }
            val answerSet = DbAnswerSet.new {
                this.submission = submission
                this.status = verdictStatus
                this.task = task
            }
            DbAnswer.new {
                this.answerSet = answerSet
                this.type = answerType
                this.item = item
                this.text = item.name
            }
        }
    }

    /** Builds a client submission answering the item of the given name. */
    private fun clientItemSubmission(task: DbTask, team: DbTeam, user: DbUser, name: String): ApiClientSubmission =
        ApiClientSubmission(
            answerSets = listOf(
                ApiClientAnswerSet(
                    taskId = store.transactional(true) { task.taskId },
                    answers = listOf(ApiClientAnswer(text = name, mediaItemName = name))
                )
            ),
            teamId = store.transactional(true) { team.teamId },
            userId = store.transactional(true) { user.id }
        )

    // ── MaximumCorrectPerItemAndTeamFilter ────────────────────────────────────────────

    @Test
    fun `MaximumCorrectPerTeamFilter accepts first submission when no correct ones exist`() {
        val (task, team, user) = createFilterFixture()
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamFilter(1)
            assertTrue(filter.test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerTeamFilter rejects when correct limit is reached`() {
        val (task, team, user) = createFilterFixture()
        createSubmission(task, team, user, "CORRECT")
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamFilter(1)
            assertFalse(filter.test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerTeamFilter accepts when correct count is below limit`() {
        val (task, team, user) = createFilterFixture()
        createSubmission(task, team, user, "CORRECT")
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamFilter(2)
            assertTrue(filter.test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerTeamFilter is not affected by WRONG verdicts`() {
        val (task, team, user) = createFilterFixture()
        repeat(5) { createSubmission(task, team, user, "WRONG") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamFilter(1)
            assertTrue(filter.test(submission))
        }
    }


    @Test
    fun `MaximumCorrectPerItemAndTeamFilter accepts the first answer for an item`() {
        val (task, team, user) = createFilterFixture()
        val submission = clientItemSubmission(task, team, user, "video1")
        store.transactional {
            assertTrue(MaximumCorrectPerItemAndTeamFilter(1).test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerItemAndTeamFilter rejects another segment of an item that was answered correctly`() {
        val (task, team, user) = createFilterFixture()
        createItemSubmission(task, team, user, "CORRECT", "video1")
        val submission = clientItemSubmission(task, team, user, "video1")
        store.transactional {
            assertFalse(MaximumCorrectPerItemAndTeamFilter(1).test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerItemAndTeamFilter accepts a different item`() {
        val (task, team, user) = createFilterFixture()
        createItemSubmission(task, team, user, "CORRECT", "video1")
        val submission = clientItemSubmission(task, team, user, "image1")
        store.transactional {
            assertTrue(MaximumCorrectPerItemAndTeamFilter(1).test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerItemAndTeamFilter ignores wrong answers for the item`() {
        val (task, team, user) = createFilterFixture()
        repeat(3) { createItemSubmission(task, team, user, "WRONG", "video1") }
        val submission = clientItemSubmission(task, team, user, "video1")
        store.transactional {
            assertTrue(MaximumCorrectPerItemAndTeamFilter(1).test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerItemAndTeamFilter accepts a second segment when the limit is higher`() {
        val (task, team, user) = createFilterFixture()
        createItemSubmission(task, team, user, "CORRECT", "video1")
        val submission = clientItemSubmission(task, team, user, "video1")
        store.transactional {
            assertTrue(MaximumCorrectPerItemAndTeamFilter(2).test(submission))
        }
    }

    // ── MaximumWrongPerTeamFilter ──────────────────────────────────────────────

    @Test
    fun `MaximumWrongPerTeamFilter accepts first submission when no wrong ones exist`() {
        val (task, team, user) = createFilterFixture()
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumWrongPerTeamFilter(3)
            assertTrue(filter.test(submission))
        }
    }

    @Test
    fun `MaximumWrongPerTeamFilter rejects when wrong limit is reached`() {
        val (task, team, user) = createFilterFixture()
        repeat(3) { createSubmission(task, team, user, "WRONG") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumWrongPerTeamFilter(3)
            assertFalse(filter.test(submission))
        }
    }

    @Test
    fun `MaximumWrongPerTeamFilter accepts when wrong count is below limit`() {
        val (task, team, user) = createFilterFixture()
        repeat(2) { createSubmission(task, team, user, "WRONG") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumWrongPerTeamFilter(3)
            assertTrue(filter.test(submission))
        }
    }

    @Test
    fun `MaximumWrongPerTeamFilter is not affected by CORRECT verdicts`() {
        val (task, team, user) = createFilterFixture()
        repeat(5) { createSubmission(task, team, user, "CORRECT") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumWrongPerTeamFilter(1)
            assertTrue(filter.test(submission))
        }
    }

    // ── MaximumTotalPerTeamFilter ──────────────────────────────────────────────

    @Test
    fun `MaximumTotalPerTeamFilter accepts first submission`() {
        val (task, team, user) = createFilterFixture()
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumTotalPerTeamFilter(5)
            assertTrue(filter.test(submission))
        }
    }

    @Test
    fun `MaximumTotalPerTeamFilter rejects when total limit is reached`() {
        val (task, team, user) = createFilterFixture()
        repeat(5) { createSubmission(task, team, user, "WRONG") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumTotalPerTeamFilter(5)
            assertFalse(filter.test(submission))
        }
    }

    @Test
    fun `MaximumTotalPerTeamFilter counts both correct and wrong submissions`() {
        val (task, team, user) = createFilterFixture()
        repeat(2) { createSubmission(task, team, user, "CORRECT") }
        repeat(2) { createSubmission(task, team, user, "WRONG") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumTotalPerTeamFilter(4)
            assertFalse(filter.test(submission))
        }
    }

    @Test
    fun `MaximumTotalPerTeamFilter accepts when total count is below limit`() {
        val (task, team, user) = createFilterFixture()
        repeat(3) { createSubmission(task, team, user, "WRONG") }
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumTotalPerTeamFilter(5)
            assertTrue(filter.test(submission))
        }
    }

    // ── MaximumCorrectPerTeamMemberFilter ──────────────────────────────────────

    @Test
    fun `MaximumCorrectPerTeamMemberFilter accepts first submission from member`() {
        val (task, team, user) = createFilterFixture()
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamMemberFilter(1)
            assertTrue(filter.test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerTeamMemberFilter rejects when member correct limit is reached`() {
        val (task, team, user) = createFilterFixture()
        createSubmission(task, team, user, "CORRECT")
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamMemberFilter(1)
            assertFalse(filter.test(submission))
        }
    }

    @Test
    fun `MaximumCorrectPerTeamMemberFilter tracks per user not per team`() {
        val (task, team, user1) = createFilterFixture()
        val user2 = createTestUser()
        createSubmission(task, team, user1, "CORRECT") // user1 at limit

        val sub2 = clientSubmission(task, team, user2)
        store.transactional {
            val filter = MaximumCorrectPerTeamMemberFilter(1)
            assertTrue(filter.test(sub2), "User2 should not be blocked by user1's correct submission")
        }
    }

    @Test
    fun `MaximumCorrectPerTeamMemberFilter allows second member correct if limit is higher`() {
        val (task, team, user) = createFilterFixture()
        createSubmission(task, team, user, "CORRECT")
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = MaximumCorrectPerTeamMemberFilter(2)
            assertTrue(filter.test(submission))
        }
    }

    // ── DuplicateSubmissionFilter ──────────────────────────────────────────────

    @Test
    fun `DuplicateSubmissionFilter accepts submission when no previous submissions exist`() {
        val (task, team, user) = createFilterFixture()
        val submission = clientSubmission(task, team, user)
        store.transactional {
            val filter = DuplicateSubmissionFilter()
            assertTrue(filter.test(submission))
        }
    }
}
