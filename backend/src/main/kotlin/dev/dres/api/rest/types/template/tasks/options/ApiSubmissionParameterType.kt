package dev.dres.api.rest.types.template.tasks.options

/**
 * The type of value a submission option parameter expects.
 *
 * Used by clients to render a suitable control and by the template validation to parse and range-check
 * the configured value.
 *
 * @author Ralph Gasser
 * @version 1.0.0
 */
enum class ApiSubmissionParameterType {
    INTEGER, TEXT, BOOLEAN
}
