package dev.dres.api.rest.types.template.tasks.options

import kotlinx.serialization.Serializable

/**
 * Describes a single [ApiSubmissionOption] and the parameters it understands.
 *
 * Serves as the machine readable counterpart of the filter implementations, so that clients can render
 * configuration controls instead of asking the user to type keys and values from memory.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
@Serializable
data class ApiSubmissionOptionSpec(
    /** The option this specification belongs to. */
    val option: ApiSubmissionOption,
    /** Explanation of the effect the option has on a submission. */
    val description: String,
    /** The parameters the option reads. Empty for options that need no configuration. */
    val parameters: List<ApiSubmissionParameterSpec> = emptyList()
)
