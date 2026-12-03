@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
package com.elonzh.dshjk.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** A transient frame from the bundled dshjk plugin. */
@Serializable
data class AssistantStreamUpdate(val sessionId: String, val frame: AssistantStreamFrame) {
    companion object {
        const val METHOD = "dshjk.assistant-stream"

        @JvmStatic
        fun from(notification: HarnessNotification): AssistantStreamUpdate? =
            if (notification.isAssistantStream) boundary(METHOD) {
                HarnessProtocol.json.decodeFromJsonElement(serializer(), notification.params)
            } else null
    }
}

internal val HarnessNotification.isAssistantStream: Boolean
    get() = method.wireName == AssistantStreamUpdate.METHOD

@Serializable @JsonClassDiscriminator("type")
sealed interface AssistantStreamFrame {
    val attemptId: String
    val revision: Long

    @Serializable @SerialName("start")
    data class Start(override val attemptId: String, override val revision: Long, val turn: Long, val step: Long) : AssistantStreamFrame

    @Serializable @SerialName("chunk")
    data class Chunk(override val attemptId: String, override val revision: Long, val index: Long,
        val time: Long, val chunk: StreamChunk) : AssistantStreamFrame

    @Serializable @SerialName("end")
    data class End(override val attemptId: String, override val revision: Long, val index: Long,
        val outcome: AssistantStreamOutcome) : AssistantStreamFrame
}

@Serializable @JsonClassDiscriminator("kind")
sealed interface AssistantStreamOutcome {
    @Serializable @SerialName("committed")
    data class Committed(val eventType: SessionEventType, val seq: Long) : AssistantStreamOutcome

    @Serializable @SerialName("abandoned")
    data object Abandoned : AssistantStreamOutcome
}
