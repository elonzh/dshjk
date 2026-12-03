package com.elonzh.dshjk.protocol

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.json.*

/**
 * One durable session event recorded by `dsh`, pairing typed [data] with the complete original JSON envelope [raw].
 *
 * @property data Strongly typed payload for built-in events, or [SessionEventData.Extension] for plugin-owned events.
 * @property raw Complete original JSON envelope including surface metadata and any unknown fields.
 */
class SessionEvent internal constructor(val data: SessionEventData, val raw: JsonObject) {
    /** Event type discriminator (`SessionEventType.Builtin` or `SessionEventType.Extension`). */
    val type: SessionEventType get() = data.type

    /** Monotonic non-negative event sequence number within the session log. */
    val seq: Long get() = (raw["seq"] as? JsonPrimitive)?.longOrNull ?: throw com.elonzh.dshjk.error.ProtocolException("Invalid event seq")

    /** Event creation timestamp in epoch milliseconds. */
    val time: Long get() = (raw["time"] as? JsonPrimitive)?.longOrNull ?: throw com.elonzh.dshjk.error.ProtocolException("Invalid event time")

    /** Decodes a plugin-owned `data` payload using a custom Kotlin serialization [deserializer]. */
    fun <T> decodeData(deserializer: DeserializationStrategy<T>): T = HarnessProtocol.json.decodeFromJsonElement(deserializer, raw.getValue("data"))
}

/**
 * Server-to-host JSON-RPC notification received from `dsh --profile sdk`.
 *
 * The six official SDK notifications have dedicated typed subclasses; plugin-defined notifications (including
 * `dshjk.assistant-stream`, decoded via [AssistantStreamUpdate.from]) arrive as [Extension].
 *
 * @property method Typed notification method (`NotificationMethod.Builtin` or `NotificationMethod.Extension`).
 * @property params Complete original JSON `params` object.
 */
sealed class HarnessNotification(val method: NotificationMethod, open val params: JsonObject) {
    /** Durable session event notification (`session.event`). */
    data class Event(val sessionId: String, val event: SessionEvent, override val params: JsonObject) : HarnessNotification(NotificationMethod.Builtin.SESSION_EVENT, params)

    /** Agent running/idle lifecycle change (`session.status`). */
    data class Status(val sessionId: String, val status: AgentStatus, override val params: JsonObject) : HarnessNotification(NotificationMethod.Builtin.SESSION_STATUS, params)

    /** Completion notification for a native slash command submitted via `session/query` (`session.query.completed`). */
    data class QueryCompleted(val sessionId: String, val commandId: String, val finalResponse: String, val finishReason: FinishReason,
        override val params: JsonObject) : HarnessNotification(NotificationMethod.Builtin.SESSION_QUERY_COMPLETED, params)

    /** Notification that a child subagent session has started (`subagent.started`). */
    data class SubagentStarted(val parentSessionId: String, val childSessionId: String, override val params: JsonObject) : HarnessNotification(NotificationMethod.Builtin.SUBAGENT_STARTED, params)

    /** Notification that a child subagent session has terminated (`subagent.finished`). */
    data class SubagentFinished(val provider: String, val agentId: String, val parentSessionId: String, val childSessionId: String,
        val status: RunStatus, val stopReason: SubagentStopReason, val lastAssistantMessage: List<ContentBlock>?,
        override val params: JsonObject) : HarnessNotification(NotificationMethod.Builtin.SUBAGENT_FINISHED, params)

    /** Runtime cancellation of an in-flight `user-question/ask` host callback (`user-question.cancelled`). */
    data class QuestionCancelled(val requestId: String, val sessionId: String, override val params: JsonObject) : HarnessNotification(NotificationMethod.Builtin.USER_QUESTION_CANCELLED, params)

    /** Plugin-defined or future notification whose wire method is not in [NotificationMethod.Builtin]. */
    data class Extension(val name: String, override val params: JsonObject) : HarnessNotification(NotificationMethod.Extension(name), params)
}

/**
 * Full outcome of a [com.elonzh.dshjk.client.HarnessSession.run] call, including collected events and notifications.
 *
 * @property sessionId Root session id where the turn ran.
 * @property finalResponse Joined text blocks from the root session's last settled `assistant/message` (or command result).
 * @property finishReason Terminal turn finish reason from the last root `turn/end` event, if present.
 * @property events Durable [SessionEvent] items belonging to the root session (subagent events excluded).
 * @property notifications Native [HarnessNotification] items observed during the run (transient live stream frames excluded).
 */
data class RunResult(val sessionId: String, val finalResponse: String, val finishReason: FinishReason?,
    val events: List<SessionEvent>, val notifications: List<HarnessNotification>)

/**
 * Lightweight final outcome returned by [com.elonzh.dshjk.client.HarnessSession.runStreaming].
 *
 * @property sessionId Root session id where the turn ran.
 * @property finalResponse Joined text blocks from the root session's last settled `assistant/message` (or command result).
 * @property finishReason Terminal turn finish reason from the last root `turn/end` event, if present.
 */
data class RunSummary(val sessionId: String, val finalResponse: String, val finishReason: FinishReason?)
