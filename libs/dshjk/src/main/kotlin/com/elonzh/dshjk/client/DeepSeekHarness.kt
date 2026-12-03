package com.elonzh.dshjk.client

import com.elonzh.dshjk.cli.HarnessCli
import com.elonzh.dshjk.configuration.HarnessConfig
import com.elonzh.dshjk.protocol.*
import com.elonzh.dshjk.runtime.internal.DshRuntime
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * High-level entry point for running DeepSeek Harness sessions, streaming events, and invoking DSH CLI profiles.
 *
 * One [DeepSeekHarness] owns a lazily started `dsh --profile sdk` child process shared across all sessions created
 * from it. Treat it as a long-lived process-level resource and close it via [closeAsync] (Kotlin) or [close] (Java)
 * when shutting down.
 *
 * @property config Immutable launch and runtime configuration.
 */
class DeepSeekHarness @JvmOverloads constructor(val config: HarnessConfig = HarnessConfig()) : AutoCloseable {
    private val runtime = DshRuntime(config)

    /** Low-level JSON-RPC client sharing the same runtime process. */
    val client = HarnessClient(config, runtime)

    /** Runner for one-shot DSH CLI profiles sharing this harness's runtime, environment, and `DSH_HOME`. */
    val cli = HarnessCli(runtime)
    private val lifecycle = Mutex()
    private var initialized: InitializeResult? = null

    /**
     * Lazily starts and initializes the SDK runtime process.
     *
     * Concurrent callers share one handshake. If initialization fails, the runtime is closed and this instance becomes
     * terminal; create a new [DeepSeekHarness] after correcting configuration.
     */
    @JvmSynthetic suspend fun start(): InitializeResult = lifecycle.withLock {
        runtime.checkOpen()
        initialized?.let { return@withLock it }
        try {
            client.initialize(InitializeParams(config.cwd.toAbsolutePath().normalize().toString(), config.provider, config.model,
                config.reasoningEffort, config.maxTokens, config.approvalHandler?.let { true }, config.userQuestionHandler?.let { Capabilities() }))
                .also { initialized = it }
        } catch (error: Throwable) {
            try { closeRuntime() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }

    /**
     * Returns a lazy session handle without starting the runtime process.
     *
     * @param id Optional explicit session id. When `null`, generates an official SDK id (`session-<32 hex digits>`).
     */
    @JvmOverloads fun session(id: String? = null): HarnessSession {
        val sessionId = id ?: HarnessProtocol.newSessionId()
        require(sessionId.isNotBlank()); return HarnessSession(this, sessionId)
    }

    /**
     * Restores a previously persisted session from [HarnessConfig.dshHome] and returns its handle.
     *
     * @param id Persisted session id returned from an earlier run.
     */
    @JvmSynthetic suspend fun resumeSession(id: String): HarnessSession {
        start(); client.resumeSession(id); return session(id)
    }

    /**
     * Runs a single text prompt or slash command and collects its final reply, durable events, and native notifications.
     *
     * @param input User prompt text or native slash command (for example `"/compact"`).
     * @param sessionId Optional target session id; omit to create a fresh session.
     * @param observer Optional synchronous callback receiving notifications (including live stream frames) as they arrive.
     */
    @JvmSynthetic suspend fun run(input: String, sessionId: String? = null, observer: NotificationObserver? = null): RunResult =
        session(sessionId).run(input, observer)

    /**
     * Runs structured [ContentBlock] input (text, encoded images, attachment references) and returns the full [RunResult].
     *
     * @param input Non-empty list of content blocks sent via `session/query`.
     * @param sessionId Optional target session id; omit to create a fresh session.
     * @param observer Optional synchronous callback receiving notifications (including live stream frames) as they arrive.
     */
    @JvmSynthetic suspend fun run(input: List<ContentBlock>, sessionId: String? = null, observer: NotificationObserver? = null): RunResult =
        session(sessionId).run(input, observer)

    /**
     * Runs a text prompt or slash command while delivering notifications to [observer], retaining only the final [RunSummary].
     *
     * Prefer this over [run] for long-running or streaming workloads where retaining the full notification list is unnecessary.
     *
     * @param input User prompt text or native slash command.
     * @param sessionId Optional target session id; omit to create a fresh session.
     * @param observer Optional synchronous callback receiving notifications (including live stream frames) as they arrive.
     */
    @JvmSynthetic suspend fun runStreaming(input: String, sessionId: String? = null, observer: NotificationObserver? = null): RunSummary =
        session(sessionId).runStreaming(input, observer)

    /**
     * Runs structured [ContentBlock] input while delivering notifications to [observer], retaining only the final [RunSummary].
     *
     * @param input Content blocks sent via `session/query`.
     * @param sessionId Optional target session id; omit to create a fresh session.
     * @param observer Optional synchronous callback receiving notifications (including live stream frames) as they arrive.
     */
    @JvmSynthetic suspend fun runStreaming(input: List<ContentBlock>, sessionId: String? = null, observer: NotificationObserver? = null): RunSummary =
        session(sessionId).runStreaming(input, observer)

    /**
     * Gracefully shuts down the SDK process, cancels in-flight CLI/attachment/Office commands bound to this harness,
     * reaps remaining descendant processes, and cleans up temporary launch files. Idempotent and terminal.
     */
    @JvmSynthetic suspend fun closeAsync() {
        // Teardown must not wait for an initialize response holding lifecycle.
        closeRuntime()
        withContext(NonCancellable) { lifecycle.withLock { initialized = null } }
    }
    private suspend fun closeRuntime() = withContext(NonCancellable) {
        runtime.stopAccepting()
        try { client.closeAsync() } finally { runtime.awaitCommands() }
    }

    /** Blocking equivalent of [closeAsync] for Java callers and `try-with-resources`. */
    override fun close() = runBlocking { closeAsync() }

    /** Blocking equivalent of [start] for Java callers. */
    @JvmName("start") fun startBlocking(): InitializeResult = runBlocking { start() }

    /** Blocking equivalent of [resumeSession] for Java callers. */
    @JvmName("resumeSession") fun resumeSessionBlocking(id: String): HarnessSession = runBlocking { resumeSession(id) }

    /** Blocking equivalent of [run] for Java callers. */
    @JvmName("run") @JvmOverloads fun runBlocking(input: String, sessionId: String? = null, observer: NotificationObserver? = null): RunResult =
        runBlocking { run(input, sessionId, observer) }

    /** Blocking equivalent of [run] for Java callers. */
    @JvmName("run") @JvmOverloads fun runBlocking(input: List<ContentBlock>, sessionId: String? = null, observer: NotificationObserver? = null): RunResult =
        runBlocking { run(input, sessionId, observer) }

    /** Blocking equivalent of [runStreaming] for Java callers. */
    @JvmName("runStreaming") @JvmOverloads fun runStreamingBlocking(input: String, sessionId: String? = null, observer: NotificationObserver? = null): RunSummary =
        runBlocking { runStreaming(input, sessionId, observer) }

    /** Blocking equivalent of [runStreaming] for Java callers. */
    @JvmName("runStreaming") @JvmOverloads fun runStreamingBlocking(input: List<ContentBlock>, sessionId: String? = null, observer: NotificationObserver? = null): RunSummary =
        runBlocking { runStreaming(input, sessionId, observer) }
}
