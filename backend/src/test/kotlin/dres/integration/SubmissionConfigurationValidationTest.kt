package dres.integration

import dev.dres.api.rest.types.template.tasks.options.ApiSubmissionOption
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.task.DbTaskGroup
import dev.dres.data.model.template.task.options.DbConfiguredOption
import dev.dres.data.model.template.task.options.DbSubmissionOption
import dev.dres.mgmt.TemplateManager
import kotlinx.dnq.query.first
import kotlinx.dnq.query.asSequence
import kotlinx.dnq.query.eq
import kotlinx.dnq.query.filter
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Tests that a task type cannot be saved with an unusable submission configuration.
 *
 * A mistyped parameter used to be dropped by the filter and silently replaced with the default, so a template that
 * looked configured behaved like a stock one.
 */
class SubmissionConfigurationValidationTest : AbstractDresIntegrationTest() {

    /** Adds [option] to the type of [group] and stores [key] -> [value] as configuration. */
    private fun configure(group: DbTaskGroup, option: ApiSubmissionOption, key: String, value: String) {
        store.transactional {
            group.type.submission.add(DbSubmissionOption.filter { it.description eq option.name }.first())
            group.type.configurations.add(DbConfiguredOption.new {
                this.key = key
                this.value = value
            })
        }
    }

    /** Copies the persisted template of [group] into an API template. */
    private fun templateOf(group: DbTaskGroup): dev.dres.api.rest.types.template.ApiEvaluationTemplate =
        store.transactional(true) { group.type.evaluation.toApi() }

    /** Saves the current state of [group]'s template through the manager, which validates it. */
    private fun save(group: DbTaskGroup) = store.transactional {
        val template: DbEvaluationTemplate = group.type.evaluation
        TemplateManager.init(store)
        TemplateManager.updateTemplate(template, template.toApi())
    }

    @Test
    fun `an unknown parameter is rejected`() {
        val template = createTemplateShell("validation-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        configure(group, ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM, "LIMIT_CORRECT_PER_TEAM.lmit", "2")

        val exception = assertThrows(IllegalArgumentException::class.java) {
            save(group)
        }
        assertTrue(exception.message!!.contains("lmit"), exception.message)
    }

    @Test
    fun `a parameter for a disabled option is rejected`() {
        val template = createTemplateShell("validation-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        store.transactional {
            group.type.configurations.add(DbConfiguredOption.new {
                this.key = "LIMIT_WRONG_PER_TEAM.limit"
                this.value = "3"
            })
        }

        val exception = assertThrows(IllegalArgumentException::class.java) {
            save(group)
        }
        assertTrue(exception.message!!.contains("not enabled"), exception.message)
    }

    @Test
    fun `a limit below one is rejected`() {
        val template = createTemplateShell("validation-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        configure(group, ApiSubmissionOption.LIMIT_TOTAL_PER_TEAM, "LIMIT_TOTAL_PER_TEAM.limit", "0")

        val exception = assertThrows(IllegalArgumentException::class.java) {
            save(group)
        }
        assertTrue(exception.message!!.contains("between 1 and"), exception.message)
    }

    @Test
    fun `a non numeric limit is rejected`() {
        val template = createTemplateShell("validation-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        configure(group, ApiSubmissionOption.MINIMUM_TIME_GAP, "MINIMUM_TIME_GAP.delay", "soon")

        val exception = assertThrows(IllegalArgumentException::class.java) {
            save(group)
        }
        assertTrue(exception.message!!.contains("whole number"), exception.message)
    }

    @Test
    fun `a legacy key is normalised instead of rejected`() {
        val template = createTemplateShell("validation-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        configure(group, ApiSubmissionOption.LIMIT_CORRECT_PER_TEAM, "LIMIT_CORRECT_PER_TEAM", "4")

        save(group)

        val keys = store.transactional(true) { group.type.configurations.asSequence().map { it.key }.toList() }
        assertEquals(listOf("LIMIT_CORRECT_PER_TEAM.limit"), keys)
        val value = store.transactional(true) { group.type.configurations.asSequence().single().value }
        assertEquals("4", value)
    }

    @Test
    fun `a valid configuration is accepted`() {
        val template = createTemplateShell("validation-${UUID.randomUUID()}")
        val group = addTaskTypeAndGroup(template, "KIS", "KIS", "KIS", "MEDIA_ITEM")
        configure(group, ApiSubmissionOption.LIMIT_CORRECT_PER_ITEM_AND_TEAM, "LIMIT_CORRECT_PER_ITEM_AND_TEAM.limit", "1")

        save(group)

        assertTrue(store.transactional(true) { group.type.submission.asSequence().map { it.description }.toList() }
            .contains("LIMIT_CORRECT_PER_ITEM_AND_TEAM"))
    }
}
