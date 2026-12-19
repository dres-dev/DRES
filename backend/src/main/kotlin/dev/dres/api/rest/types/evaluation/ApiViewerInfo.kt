package dev.dres.api.rest.types.evaluation

import kotlinx.serialization.Serializable

/**
 * Basic information regarding a viewer instance.
 *
 * Besides identity and liveness this carries the figures an organiser needs to tell a working viewer from a stuck one:
 * how long it took to acknowledge the current task and what latency it reports. Both are null when unknown, which is
 * different from zero.
 *
 * @author Ralph Gasser
 * @version 1.2.0
 */
@Serializable
data class ApiViewerInfo(
    val viewersId: String,
    val username: String,
    val host: String,
    val ready: Boolean,
    val connected: Boolean = false,
    val lastSeen: Long? = null,
    /** Milliseconds between the task being shown and the viewer acknowledging it, or null if it never did. */
    val readyDelay: Long? = null,
    /** Latency the viewer reported on its last ping in milliseconds, or null if it reported none. */
    val latency: Long? = null,
    /** True when this viewer was refused a slot by the viewer cap. */
    val limited: Boolean = false
)
