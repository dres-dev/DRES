package dres.integration

import dev.dres.api.rest.types.template.ApiEvaluationTemplate
import dev.dres.api.rest.types.template.team.ApiTeam
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.data.model.template.DbEvaluationTemplate
import dev.dres.data.model.template.team.DbTeam
import dev.dres.mgmt.TemplateManager
import kotlinx.dnq.query.toList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * Tests the rule that a participant is a member of at most one team of a template.
 *
 * Nothing enforced it: every team was reconciled on its own, so two teams could hold the same user. Callers that
 * need "the" team of a participant resolve it by order, which made the resulting behaviour depend on team order.
 */
class TeamMembershipValidationTest : AbstractDresIntegrationTest() {

    private fun save(template: dev.dres.data.model.template.DbEvaluationTemplate) = store.transactional {
        TemplateManager.init(store)
        TemplateManager.updateTemplate(template, template.toApi())
    }

    private fun teams(template: DbEvaluationTemplate): List<DbTeam> =
        store.transactional(true) { template.teams.toList() }

    private fun membersOf(team: DbTeam): List<String> =
        store.transactional(true) { team.users.toList().mapNotNull { user -> user.username } }

    private fun templateWith(teams: Int, name: String): DbEvaluationTemplate {
        val template = createTemplateShell(name, teams)
        return template
    }

    private fun addUser(team: ApiTeam, name: String): ApiUser =
        ApiUser(store.transactional { createTestUser(name).id }, name, ApiRole.PARTICIPANT)

    @Test
    fun `a participant in two teams is rejected`() {
        val template = templateWith(2, "member-${UUID.randomUUID()}")
        val api: ApiEvaluationTemplate = store.transactional(true) { template.toApi() }
        val user = addUser(api.teams.first(), "double")

        val first = api.teams.first().copy(users = listOf(user))
        val second = api.teams[1].copy(users = listOf(user))

        val exception = assertThrows(IllegalArgumentException::class.java) {
            store.transactional { TemplateManager.init(store); TemplateManager.updateTemplate(template, api.copy(teams = listOf(first, second))) }
        }
        assertTrue(exception.message!!.contains("already a member"), exception.message)
    }

    @Test
    fun `a participant listed twice in the same team is rejected`() {
        val template = templateWith(1, "member-${UUID.randomUUID()}")
        val api: ApiEvaluationTemplate = store.transactional(true) { template.toApi() }
        val user = addUser(api.teams.first(), "twice")

        val exception = assertThrows(IllegalArgumentException::class.java) {
            store.transactional {
                TemplateManager.init(store)
                TemplateManager.updateTemplate(template, api.copy(teams = listOf(api.teams.first().copy(users = listOf(user, user)))))
            }
        }
        assertTrue(exception.message!!.contains("appears twice"), exception.message)
    }

    @Test
    fun `distinct participants in different teams are accepted`() {
        val template = templateWith(2, "member-${UUID.randomUUID()}")
        val api: ApiEvaluationTemplate = store.transactional(true) { template.toApi() }
        val teams = listOf(
            api.teams.first().copy(users = listOf(addUser(api.teams.first(), "left"))),
            api.teams[1].copy(users = listOf(addUser(api.teams[1], "right"))),
        )

        store.transactional { TemplateManager.init(store); TemplateManager.updateTemplate(template, api.copy(teams = teams)) }

        val members = teams(template).flatMap { team: DbTeam -> membersOf(team) }
        assertEquals(setOf("user-left", "user-right"), members.toSet())
    }

    @Test
    fun `a team may start out empty`() {
        val template = templateWith(2, "member-${UUID.randomUUID()}")
        val api: ApiEvaluationTemplate = store.transactional(true) { template.toApi() }
        val teams = listOf(api.teams.first().copy(users = listOf(addUser(api.teams.first(), "only"))), api.teams[1])

        store.transactional { TemplateManager.init(store); TemplateManager.updateTemplate(template, api.copy(teams = teams)) }

        val empty = teams(template).firstOrNull { team: DbTeam -> store.transactional(true) { team.users.toList().isEmpty() } }
        assertNotNull(empty)
        assertTrue(membersOf(empty!!).isEmpty())
    }
}
