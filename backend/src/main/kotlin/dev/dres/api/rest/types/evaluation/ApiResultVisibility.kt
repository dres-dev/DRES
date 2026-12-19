package dev.dres.api.rest.types.evaluation

import kotlinx.serialization.Serializable

/**
 * Which results of a run a participant may see.
 *
 * Results are submissions, verdicts, scores and targets, i.e. what a team produced. They are independent of the
 * [ApiHintVisibility], which covers the queries a task poses: a public screen may legitimately show the query while
 * hiding what the teams did, and a team screen may show its own results while the query stays hidden.
 *
 * Judges and admins are unaffected by this setting and always see everything.
 */
@Serializable
enum class ApiResultVisibility {

    /** Participants see nothing of the run; together with [ApiHintVisibility.NONE] the viewer is closed to them. */
    NONE,

    /** Participants see their own team, and nothing of other teams. */
    OWN,

    /** Participants see their own team and every team that shares at least one team group with it. */
    GROUP,

    /** Participants see everything. */
    ALL;

    /** True when participants see at least something, i.e. when this is not [NONE]. */
    val visible: Boolean
        get() = this != NONE
}
