package dev.dres.data.model.run

import dev.dres.api.rest.types.evaluation.ApiHintVisibility
import dev.dres.api.rest.types.evaluation.ApiResultVisibility
import kotlinx.serialization.Serializable

/**
 * The properties of a run that are editable while it exists.
 *
 * Visibility has two independent axes: [resultVisibility] says whose results a participant may see, [hintVisibility]
 * whether the queries themselves are shown. Either axis being open grants access to the run's viewer surface, which is
 * what [participantCanView] mirrors.
 */
@Serializable
data class ApiRunProperties (
    /**
     * Whether participants may use the viewer at all.
     *
     * Deprecated mirror of the two visibility fields. It is still accepted so that older clients and imported
     * templates keep working: `false` means "nothing at all", anything else derives from the two axes. On read it is
     * always derived, so a client that knows the axes can ignore it.
     */
    @Deprecated("Use resultVisibility and hintVisibility, this is only the derived sum of both.")
    val participantCanView: Boolean? = null,
    val shuffleTasks: Boolean = false, //is only used for asynchronous runs
    val allowRepeatedTasks: Boolean = false,
    val limitSubmissionPreviews: Int = -1,
    /** Which results participants may see; null means "derive from [participantCanView]". */
    val resultVisibility: ApiResultVisibility? = null,
    /** Whether participants may see queries; null means "derive from [participantCanView]". */
    val hintVisibility: ApiHintVisibility? = null,
    /** Maximum viewer sessions per participant user; 0 or less means unlimited. */
    val limitViewersPerUser: Int = 2,
    /** Maximum viewer sessions per team across its members; 0 or less means unlimited. */
    val limitViewersPerTeam: Int = 0,
) {

    /** The result visibility, resolved against the deprecated mirror when the axis was not sent. */
    val results: ApiResultVisibility
        get() {
            @Suppress("DEPRECATION")
            return this.resultVisibility ?: if (this.participantCanView == false) ApiResultVisibility.NONE else ApiResultVisibility.ALL
        }

    /** The hint visibility, resolved against the deprecated mirror when the axis was not sent. */
    val hints: ApiHintVisibility
        get() {
            @Suppress("DEPRECATION")
            return this.hintVisibility ?: if (this.participantCanView == false) ApiHintVisibility.NONE else ApiHintVisibility.ALL
        }

    /** Whether participants may open the viewer at all: either axis is open. */
    val allowsParticipantsToView: Boolean
        get() = this.results.visible || this.hints.visible

    /** This instance as the canonical set of fields, with both axes resolved and the mirror derived. */
    fun normalized(): ApiRunProperties = this.copy(
        participantCanView = this.allowsParticipantsToView,
        resultVisibility = this.results,
        hintVisibility = this.hints
    )
}
