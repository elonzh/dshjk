@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package com.elonzh.dshjk.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * Decoded live assistant stream notification emitted by the bundled `dshjk-assistant-stream` plugin.
 *
 * Transported over JSON-RPC as a [HarnessNotification.Extension] with method [METHOD] (`dshjk.assistant-stream`) so
 * [HarnessNotification] remains strictly aligned with the official SDK protocol. Use [from] to decode matching
 * notifications in Kotlin or Java.
 *
 * @property sessionId Session that produced this model attempt (root session or a subagent session).
 * @property frame Ordered [AssistantStreamFrame] (`Start`, `Chunk`, or `End`) mirroring DSH's `agent/assistant-stream`.
 */
@Serializable
data class AssistantStreamUpdate(val sessionId: String, val frame: AssistantStreamFrame) {
    companion object {
        /** Extension JSON-RPC notification method name used by the bundled live assistant plugin. */
        const val METHOD = "dshjk.assistant-stream"

        /**
         * Decodes [notification] into an [AssistantStreamUpdate] when its method is [METHOD], or returns `null`
         * for all other notifications.
         *
         * @throws com.elonzh.dshjk.error.ProtocolException if a `dshjk.assistant-stream` payload is malformed.
         */
        @JvmStatic
        fun from(notification: HarnessNotification): AssistantStreamUpdate? =
            if (notification.isAssistantStream) boundary(METHOD) {
                HarnessProtocol.json.decodeFromJsonElement(serializer(), notification.params)
            } else null
    }
}

internal val HarnessNotification.isAssistantStream: Boolean
    get() = method.wireName == AssistantStreamUpdate.METHOD

/**
 * One transient frame from DSH's `agent/assistant-stream` lifecycle for a single model attempt.
 *
 * Group live previews by `(sessionId, attemptId)`. Because live frames can be dropped under backpressure, treat
 * durable `assistant/message` (or `assistant/attempt`) events as authoritative on settlement.
 *
 * @property attemptId Identifier correlating all frames (`Start`, `Chunk`, `End`) of one model invocation attempt.
 * @property revision Monotonic stream revision for this attempt.
 */
@Serializable @JsonClassDiscriminator("type")
sealed interface AssistantStreamFrame {
    val attemptId: String
    val revision: Long

    /**
     * Marks the start of a live model attempt.
     *
     * @property turn One-based turn counter within the session.
     * @property step One-based model step counter within [turn].
     */
    @Serializable @SerialName("start")
    data class Start(override val attemptId: String, override val revision: Long, val turn: Long, val step: Long) : AssistantStreamFrame

    /**
     * Carries one incremental model output chunk (for example [StreamChunk.ReasoningDelta] or [StreamChunk.TextDelta]).
     *
     * @property index Zero-based sequence index of this frame within the attempt.
     * @property time Epoch timestamp in milliseconds when the chunk was produced.
     * @property chunk Typed incremental model output chunk.
     */
    @Serializable @SerialName("chunk")
    data class Chunk(override val attemptId: String, override val revision: Long, val index: Long,
        val time: Long, val chunk: StreamChunk) : AssistantStreamFrame

    /**
     * Marks the end of a live model attempt.
     *
     * @property index Sequence index immediately following the last chunk of the attempt.
     * @property outcome Whether the attempt settled into a durable session event ([AssistantStreamOutcome.Committed])
     * or was discarded ([AssistantStreamOutcome.Abandoned]).
     */
    @Serializable @SerialName("end")
    data class End(override val attemptId: String, override val revision: Long, val index: Long,
        val outcome: AssistantStreamOutcome) : AssistantStreamFrame
}

/** Terminal disposition carried by [AssistantStreamFrame.End]. */
@Serializable @JsonClassDiscriminator("kind")
sealed interface AssistantStreamOutcome {
    /**
     * The attempt settled into a durable session event (typically `assistant/message` or `assistant/attempt`).
     *
     * @property eventType Durable session event type recorded before this `End` frame was emitted.
     * @property seq Sequence number (`SessionEvent.seq`) of the recorded durable event.
     */
    @Serializable @SerialName("committed")
    data class Committed(val eventType: SessionEventType, val seq: Long) : AssistantStreamOutcome

    /** The attempt was aborted or discarded without committing a settled message; clear any preview for this attempt. */
    @Serializable @SerialName("abandoned")
    data object Abandoned : AssistantStreamOutcome
}
