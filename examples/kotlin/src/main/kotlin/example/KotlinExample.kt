package example

import com.elonzh.dshjk.client.DeepSeekHarness
import com.elonzh.dshjk.error.TransportClosedException
import com.elonzh.dshjk.protocol.AssistantStreamFrame
import com.elonzh.dshjk.protocol.AssistantStreamOutcome
import com.elonzh.dshjk.protocol.AssistantStreamUpdate
import com.elonzh.dshjk.protocol.ContentBlock
import com.elonzh.dshjk.protocol.HarnessNotification
import com.elonzh.dshjk.protocol.SessionEventData
import com.elonzh.dshjk.protocol.StreamChunk
import com.elonzh.dshjk.protocol.TurnEndReason
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** Streams live assistant thinking/reply deltas alongside native SDK lifecycle events. */
fun main(args: Array<String>) = runBlocking {
    val harness = DeepSeekHarness()
    try {
        System.err.println("[runtime] ${harness.start().serverInfo}")
        val session = harness.session()
        System.err.println("[session] ${session.id}")
        System.err.println("[cwd] ${session.getWorkingDirectory()}")
        if (args.isEmpty()) return@runBlocking

        // Registration is eager; events remain buffered until the collector runs.
        val notifications = harness.client.subscribe(session.id)
        val display = ConsoleDisplay(session.id)
        var closing = false
        val collector = launch {
            try {
                notifications.events.collect(display::render)
            } catch (error: TransportClosedException) {
                if (!closing) throw error
            }
        }
        try {
            val result = session.runStreaming(args[0])
            closing = true
            harness.closeAsync()
            collector.join() // Drain buffered output before finishing the example.
            display.finishOpenLines()
            System.err.println("[run complete] ${result.finishReason?.wireName ?: "no terminal event"}")
            // Text was already printed by the collector; do not print finalResponse again.
        } finally {
            withContext(NonCancellable) {
                collector.cancelAndJoin()
                notifications.close()
            }
        }
    } finally { harness.closeAsync() }
}

private class ConsoleDisplay(private val rootSessionId: String) {
    private var inReasoning = false
    private var streamedText = false
    private var textEndedWithNewline = true

    fun render(notification: HarnessNotification) {
        val stream = AssistantStreamUpdate.from(notification)
        if (stream != null) {
            if (stream.sessionId == rootSessionId) renderStream(stream)
            return
        }
        when (notification) {
            is HarnessNotification.Event -> {
                val prefix = "[${notification.sessionId}] "
                when (val data = notification.event.data) {
                    is SessionEventData.AssistantMessage -> {
                        val text = data.message.content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }
                        if (notification.sessionId == rootSessionId) {
                            finishReasoning()
                            if (streamedText) finishText() else printText(text)
                            streamedText = false
                        } else {
                            log("${prefix}assistant: $text")
                        }
                    }
                    is SessionEventData.TurnStarted -> log("${prefix}turn ${data.turn} started")
                    is SessionEventData.ToolCalled -> log("${prefix}tool ${data.name} started: ${data.callId}")
                    is SessionEventData.ToolResult -> {
                        val status = if (data.message.isError == true) "error" else "ok"
                        log("${prefix}tool result ${data.message.toolCallId}: $status")
                    }
                    is SessionEventData.CommandRun -> log("${prefix}command /${data.name} started")
                    is SessionEventData.CommandDone -> {
                        log("${prefix}command ${data.commandId}: ${data.kind.wireName}")
                        if (notification.sessionId == rootSessionId) data.text?.let(::printText)
                    }
                    is SessionEventData.TurnEnded -> {
                        log("${prefix}turn ${data.turn}: ${data.reason.kind.wireName}")
                        val failure = data.reason as? TurnEndReason.Error
                        if (failure != null) log("$prefix${failure.error.code}: ${failure.error.message}")
                    }
                    else -> Unit
                }
            }
            is HarnessNotification.Status -> log("[${notification.sessionId}] status: ${notification.status.wireName}")
            is HarnessNotification.SubagentStarted -> log("[subagent started] ${notification.childSessionId}")
            is HarnessNotification.SubagentFinished -> log("[subagent finished] ${notification.childSessionId}: ${notification.stopReason.wireName}")
            else -> Unit
        }
    }

    private fun renderStream(update: AssistantStreamUpdate) {
        when (val frame = update.frame) {
            is AssistantStreamFrame.Start -> {
                finishOpenLines()
                streamedText = false
            }
            is AssistantStreamFrame.Chunk -> when (val chunk = frame.chunk) {
                is StreamChunk.ReasoningDelta -> {
                    if (!inReasoning) {
                        System.err.print("[thinking] ")
                        inReasoning = true
                    }
                    System.err.print(chunk.text)
                    System.err.flush()
                }
                is StreamChunk.TextDelta -> {
                    finishReasoning()
                    if (chunk.text.isNotEmpty()) {
                        print(chunk.text)
                        System.out.flush()
                        streamedText = true
                        textEndedWithNewline = chunk.text.endsWith("\n")
                    }
                }
                else -> Unit
            }
            is AssistantStreamFrame.End -> {
                finishOpenLines()
                if (frame.outcome is AssistantStreamOutcome.Abandoned) {
                    log("[${update.sessionId}] stream abandoned")
                }
                streamedText = false
            }
        }
    }

    fun finishOpenLines() {
        finishReasoning()
        finishText()
    }

    private fun finishReasoning() {
        if (!inReasoning) return
        System.err.println()
        System.err.flush()
        inReasoning = false
    }

    private fun finishText() {
        if (!streamedText || textEndedWithNewline) return
        println()
        System.out.flush()
        textEndedWithNewline = true
    }

    private fun log(line: String) {
        finishReasoning()
        System.err.println(line)
    }

    private fun printText(text: String) {
        if (text.isEmpty()) return
        print(text)
        if (!text.endsWith("\n")) println()
        System.out.flush()
    }
}
