package com.elonzh.dshjk.client

import com.elonzh.dshjk.error.ProtocolException
import com.elonzh.dshjk.protocol.*
import kotlinx.coroutines.runBlocking

/**
 * Handle for one persistent native session inside a [DeepSeekHarness].
 *
 * The `dsh` runtime owns conversation history, working directory, tools, permissions, and goals. Reuse the same
 * [HarnessSession] across turns to continue a conversation, or persist [id] and call [DeepSeekHarness.resumeSession] later.
 *
 * @property harness Owning [DeepSeekHarness] instance.
 * @property id Stable native session identifier.
 */
class HarnessSession internal constructor(val harness: DeepSeekHarness, val id: String) {

    /** Returns the session's current effective absolute working directory. */
    @JvmSynthetic suspend fun getWorkingDirectory(): String { harness.start(); return harness.client.getWorkingDirectory(id) }

    /**
     * Changes the session's working directory and returns the new effective absolute path.
     *
     * @param path Absolute path or path relative to the session's current working directory.
     */
    @JvmSynthetic suspend fun setWorkingDirectory(path: String): String { harness.start(); return harness.client.setWorkingDirectory(id, path) }

    /** Waits until this session and its managed subagents become idle. */
    @JvmSynthetic suspend fun waitForIdle() { harness.start(); harness.client.waitForSession(id) }

    /**
     * Sends a text prompt or slash command in this session and returns the full [RunResult].
     *
     * Transient live assistant stream frames are delivered to [observer] during execution but omitted from
     * [RunResult.notifications].
     *
     * @param input User prompt text or native slash command.
     * @param observer Optional synchronous callback receiving notifications as they arrive.
     */
    @JvmSynthetic suspend fun run(input: String, observer: NotificationObserver? = null): RunResult = run(HarnessProtocol.text(input), observer)

    /**
     * Sends structured [ContentBlock] input in this session and returns the full [RunResult].
     *
     * @param input Content blocks sent via `session/query`.
     * @param observer Optional synchronous callback receiving notifications as they arrive.
     */
    @JvmSynthetic suspend fun run(input: List<ContentBlock>, observer: NotificationObserver? = null): RunResult {
        val notifications = mutableListOf<HarnessNotification>()
        val summary = runStreaming(input) {
            if (!it.isAssistantStream) notifications.add(it)
            observer?.onNotification(it)
        }
        val events = notifications.mapNotNull { notification ->
            (notification as? HarnessNotification.Event)?.takeIf { it.sessionId == id }?.event
        }
        return RunResult(id, summary.finalResponse, summary.finishReason, events, notifications.toList())
    }

    /**
     * Sends a text prompt or slash command, streaming notifications to [observer] and retaining only [RunSummary].
     *
     * @param input User prompt text or native slash command.
     * @param observer Optional synchronous callback receiving notifications (including live stream frames) as they arrive.
     */
    @JvmSynthetic suspend fun runStreaming(input: String, observer: NotificationObserver? = null): RunSummary =
        runStreaming(HarnessProtocol.text(input), observer)

    /**
     * Sends structured [ContentBlock] input, delivering notifications to [observer] as they arrive and retaining only
     * the final root reply and finish reason in [RunSummary].
     *
     * Subscribes before issuing `session/query` so early notifications are not missed. If [observer] throws, collection
     * stops and the subscription closes without cancelling work already queued in the runtime.
     *
     * @param input Content blocks sent via `session/query`.
     * @param observer Optional synchronous callback receiving notifications as they arrive.
     */
    @JvmSynthetic suspend fun runStreaming(input: List<ContentBlock>, observer: NotificationObserver? = null): RunSummary {
        harness.start()
        val subscription = harness.client.subscribe(id)
        try {
            val response = harness.client.query(id, input)
            val activity = RunActivity(id, response, observer)
            while (true) {
                val notification = subscription.next()
                if (response is QueryResult.Command && notification is HarnessNotification.QueryCompleted && notification.sessionId == id) {
                    if (notification.commandId != response.execution.commandId) continue
                    // A failure completion can precede its queued command/done on the same stream.
                    while (!activity.commandDone) activity.record(subscription.tryNext() ?: break)
                    if (!activity.commandDone) throw ProtocolException("Command completion missing matching lifecycle events")
                    return activity.result(notification)
                }
                if (!activity.record(notification)) continue
                if (response is QueryResult.Prompt && notification is HarnessNotification.Status && notification.sessionId == id && notification.status == AgentStatus.IDLE)
                    return activity.result()
            }
        } finally { subscription.close() }
    }

    /** Blocking equivalent of [getWorkingDirectory] for Java callers. */
    @JvmName("getWorkingDirectory") fun getWorkingDirectoryBlocking(): String = runBlocking { getWorkingDirectory() }

    /** Blocking equivalent of [setWorkingDirectory] for Java callers. */
    @JvmName("setWorkingDirectory") fun setWorkingDirectoryBlocking(path: String): String = runBlocking { setWorkingDirectory(path) }

    /** Blocking equivalent of [waitForIdle] for Java callers. */
    @JvmName("waitForIdle") fun waitForIdleBlocking() = runBlocking { waitForIdle() }

    /** Blocking equivalent of [run] for Java callers. */
    @JvmName("run") @JvmOverloads fun runBlocking(input: String, observer: NotificationObserver? = null): RunResult = runBlocking { run(input, observer) }

    /** Blocking equivalent of [run] for Java callers. */
    @JvmName("run") @JvmOverloads fun runBlocking(input: List<ContentBlock>, observer: NotificationObserver? = null): RunResult = runBlocking { run(input, observer) }

    /** Blocking equivalent of [runStreaming] for Java callers. */
    @JvmName("runStreaming") @JvmOverloads fun runStreamingBlocking(input: String, observer: NotificationObserver? = null): RunSummary =
        runBlocking { runStreaming(input, observer) }

    /** Blocking equivalent of [runStreaming] for Java callers. */
    @JvmName("runStreaming") @JvmOverloads fun runStreamingBlocking(input: List<ContentBlock>, observer: NotificationObserver? = null): RunSummary =
        runBlocking { runStreaming(input, observer) }
}

private class RunActivity(private val id: String, private val receipt: QueryResult, private val observer: NotificationObserver?) {
    private var received = false
    var commandDone = false
        private set
    private var finalResponse = ""
    private var finishReason: FinishReason? = null
    fun record(n: HarnessNotification): Boolean {
        if (n is HarnessNotification.QueryCompleted) return false
        val event = (n as? HarnessNotification.Event)?.takeIf { it.sessionId == id }?.event
        if (!received) {
            received = when(receipt) {
                is QueryResult.Prompt -> (event?.data as? SessionEventData.InboxSpliced)?.inserted?.any { it.id == receipt.messageId } == true
                is QueryResult.Command -> (event?.data as? SessionEventData.CommandRun)?.commandId == receipt.execution.commandId
            }
            if (!received) return false
        }
        when (val data = event?.data) {
            is SessionEventData.CommandDone -> if (receipt is QueryResult.Command && data.commandId == receipt.execution.commandId) {
                commandDone = true
            }
            is SessionEventData.AssistantMessage -> {
                finalResponse = data.message.content.filterIsInstance<ContentBlock.Text>().joinToString("") { it.text }
            }
            is SessionEventData.TurnEnded -> finishReason = data.reason.kind
            else -> Unit
        }
        observer?.onNotification(n)
        return true
    }
    fun result(completed: HarnessNotification.QueryCompleted? = null): RunSummary =
        RunSummary(id, completed?.finalResponse ?: finalResponse, completed?.finishReason ?: finishReason)
}
