package dev.dres.api.rest.types.evaluation.websocket

/**
 * Message send by the DRES client via WebSocket to communicate with the DRES server.
 *
 * @author Ralph Gasser
 * @version 1.0
 */
data class ClientMessage(
    val evaluationId: String,
    val type: ClientMessageType,
    /**
     * Latency in milliseconds a client measured on its own ping, sent with [ClientMessageType.ACK].
     *
     * Reported by the client because only it sees both ends of its ping; the server side would measure a different
     * leg. Null when the client does not measure, which the admin overview then shows as "unknown".
     */
    val latencyMs: Long? = null
)

