package dev.dres.run

/**
 * Current WebSocket presence for one viewer session.
 *
 * Besides liveness this carries the two figures the admin overview needs to judge whether a viewer is actually
 * working: how long it took to become ready after the task was prepared, and the latency it reports on its own ping.
 *
 * @param host The host the viewer connects from.
 * @param ready Whether the viewer has acknowledged the current task.
 * @param connected Whether a WebSocket currently serves this viewer.
 * @param lastSeen When the viewer was last seen, in milliseconds.
 * @param prepared When the viewer was first told about the current task, in milliseconds.
 * @param readyDelay Milliseconds between [prepared] and the READY acknowledgement, or null while it has not arrived.
 * @param latencyMs Latency the client measured on its last ping, or null while it reported none.
 * @param limited Whether the viewer was refused a slot by the per-user or per-team cap.
 */
data class ViewerPresence(
    val host: String,
    val ready: Boolean,
    val connected: Boolean,
    val lastSeen: Long,
    val prepared: Long = lastSeen,
    val readyDelay: Long? = null,
    val latencyMs: Long? = null,
    val limited: Boolean = false
)
