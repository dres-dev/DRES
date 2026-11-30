package dev.dres.api.rest.types.evaluation

import kotlinx.serialization.Serializable

/**
 * Whether a task's queries (hints and the media behind them) are shown to participants.
 *
 * Queries are what a task asks for, not what a team produced; see [ApiResultVisibility] for the other axis. A visible
 * query reveals the search goal itself, which is why it is a separate choice and not a level of result visibility.
 */
@Serializable
enum class ApiHintVisibility {

    /** Participants do not see hints or hint media. */
    NONE,

    /** Participants see hints and hint media. */
    ALL;

    /** True when hints are shown, i.e. when this is [ALL]. */
    val visible: Boolean
        get() = this == ALL
}
