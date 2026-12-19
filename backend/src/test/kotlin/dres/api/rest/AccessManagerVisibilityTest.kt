package dres.api.rest

import dev.dres.api.rest.AccessManager
import dev.dres.api.rest.types.users.ApiRole
import dev.dres.api.rest.types.users.ApiUser
import dev.dres.api.rest.types.evaluation.ApiHintVisibility
import dev.dres.api.rest.types.evaluation.ApiResultVisibility
import dev.dres.data.model.run.ApiRunProperties
import dres.integration.AbstractDresIntegrationTest
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

/**
 * The participant visibility rule: results and hints are decided separately, and a participant reaches the viewer only
 * when at least one of them is open.
 *
 * The rule is what the whole viewer surface hangs on, so it is pinned here without a request.
 */
class AccessManagerVisibilityTest : AbstractDresIntegrationTest() {

    private fun session(role: ApiRole): String {
        val user = createTestUser()
        val (userId, username) = store.transactional(true) { user.id!! to user.username }
        val token = "visibility-${UUID.randomUUID()}"
        AccessManager.registerUserForSession(token, ApiUser(id = userId, username = username, role = role))
        return token
    }

    private fun properties(results: ApiResultVisibility, hints: ApiHintVisibility) =
        ApiRunProperties(resultVisibility = results, hintVisibility = hints)

    @Test
    fun `a participant reaches the viewer when results are open`() {
        val session = session(ApiRole.PARTICIPANT)
        val properties = properties(ApiResultVisibility.OWN, ApiHintVisibility.NONE)
        assertTrue(AccessManager.canObserveRunState(session, properties))
        assertTrue(AccessManager.canSeeResults(session, properties))
    }

    @Test
    fun `a participant reaches the viewer when only hints are open`() {
        val session = session(ApiRole.PARTICIPANT)
        assertTrue(AccessManager.canObserveRunState(session, properties(ApiResultVisibility.NONE, ApiHintVisibility.ALL)))
    }

    @Test
    fun `a participant without both axes is kept out`() {
        val session = session(ApiRole.PARTICIPANT)
        assertFalse(AccessManager.canObserveRunState(session, properties(ApiResultVisibility.NONE, ApiHintVisibility.NONE)))
    }

    @Test
    fun `an admin is never restricted`() {
        val session = session(ApiRole.ADMIN)
        assertTrue(AccessManager.canObserveRunState(session, properties(ApiResultVisibility.NONE, ApiHintVisibility.NONE)))
    }

    @Test
    fun `a judge is not treated as a participant`() {
        val session = session(ApiRole.JUDGE)
        assertTrue(AccessManager.canObserveRunState(session, properties(ApiResultVisibility.NONE, ApiHintVisibility.NONE)))
    }

    @Test
    fun `the axes are decided on their own`() {
        val session = session(ApiRole.PARTICIPANT)
        val properties = properties(ApiResultVisibility.NONE, ApiHintVisibility.ALL)
        assertFalse(AccessManager.canSeeResults(session, properties))
        assertTrue(AccessManager.canSeeHints(session, properties))
    }

    @Test
    fun `an unknown session is not a participant`() {
        assertTrue(AccessManager.canObserveRunState("nobody", properties(ApiResultVisibility.NONE, ApiHintVisibility.NONE)))
    }
}
