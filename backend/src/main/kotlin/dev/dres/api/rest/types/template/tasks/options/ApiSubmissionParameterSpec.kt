package dev.dres.api.rest.types.template.tasks.options

import kotlinx.serialization.Serializable

/**
 * Describes a single configuration parameter of an [ApiSubmissionOption].
 *
 * The key a client has to send is `<option>.<name>`, e.g. `LIMIT_CORRECT_PER_TEAM.limit`.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
@Serializable
data class ApiSubmissionParameterSpec(
    /** Parameter name, to be appended to the option name to form the configuration key. */
    val name: String,
    /** Short human readable label. */
    val label: String,
    /** Explanation of what the parameter does, including the unit if one applies. */
    val description: String,
    /** The type of value expected. */
    val type: ApiSubmissionParameterType,
    /** The value used when the parameter is not configured. */
    val default: String,
    /** Lowest accepted value, for [ApiSubmissionParameterType.INTEGER]. */
    val minimum: Int? = null,
    /** Highest accepted value, for [ApiSubmissionParameterType.INTEGER]. */
    val maximum: Int? = null,
    /** Unit of the value, e.g. `milliseconds`. */
    val unit: String? = null
) {
    /**
     * Checks [raw] against this specification and returns its canonical form, or null if it does not fit.
     *
     * @param raw The value as sent by a client.
     * @return Canonical value, or null on mismatch.
     */
    fun validate(raw: String): String? {
        val trimmed = raw.trim()
        return when (this.type) {
            ApiSubmissionParameterType.INTEGER -> {
                val parsed = trimmed.toIntOrNull()
                if (parsed == null || (this.minimum != null && parsed < this.minimum) || (this.maximum != null && parsed > this.maximum)) null else parsed.toString()
            }

            ApiSubmissionParameterType.BOOLEAN -> trimmed.lowercase().takeIf { it == "true" || it == "false" }
            ApiSubmissionParameterType.TEXT -> trimmed.takeIf { it.isNotEmpty() }
        }
    }

    /** Human readable description of the accepted values, used in error messages. */
    val rangeDescription: String
        get() = when (this.type) {
            ApiSubmissionParameterType.INTEGER -> when {
                this.minimum != null && this.maximum != null -> "a whole number between ${this.minimum} and ${this.maximum}"
                this.minimum != null -> "a whole number of at least ${this.minimum}"
                else -> "a whole number"
            }

            ApiSubmissionParameterType.BOOLEAN -> "true or false"
            ApiSubmissionParameterType.TEXT -> "a non-empty text"
        }
}
