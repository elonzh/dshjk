package com.elonzh.dshjk.client

import com.elonzh.dshjk.client.internal.RuntimeConnection
import com.elonzh.dshjk.configuration.HarnessConfig
import com.elonzh.dshjk.error.ProtocolException
import com.elonzh.dshjk.protocol.*
import com.elonzh.dshjk.runtime.internal.DshRuntime
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.time.Duration

/**
 * Low-level JSON-RPC client for the native `dsh --profile sdk` protocol.
 *
 * When constructed directly (rather than accessed through [DeepSeekHarness.client]), call [initialize] once before
 * sending session requests.
 *
 * @property config Launch and transport configuration.
 */
class HarnessClient internal constructor(val config: HarnessConfig, runtime: DshRuntime) : AutoCloseable {
    @JvmOverloads constructor(config: HarnessConfig = HarnessConfig()) : this(config, DshRuntime(config))

    private val connection = RuntimeConnection(config, runtime)

    /** OS process id of the running `dsh` child process, or `null` if not started yet. */
    val pid: Long? get() = connection.pid

    /** Whether the `dsh` child process is currently alive. */
    val isAlive: Boolean get() = connection.isAlive

    /** Returns up to the last 64 KiB of diagnostic output captured from the child process's stderr. */
    fun stderr(): String = connection.stderr()

    /** Starts the child process without sending `initialize`. Idempotent once started. */
    fun start() = connection.start()

    /**
     * Eagerly registers an independent notification subscription.
     *
     * Register before sending input so early notifications are buffered until consumed. Close the returned
     * [NotificationSubscription] when no longer needed.
     *
     * @param sessionTreeRoot Optional root session id to filter on. When provided, only notifications belonging to that
     * session and its discovered subagents are delivered; when `null`, notifications from all sessions are delivered.
     */
    @JvmOverloads fun subscribe(sessionTreeRoot: String? = null): NotificationSubscription = connection.subscribe(sessionTreeRoot)

    /**
     * Performs the `initialize` JSON-RPC handshake and validates the server identity.
     *
     * Uses [HarnessConfig.initializeTimeout] as its timeout.
     */
    @JvmSynthetic suspend fun initialize(params: InitializeParams): InitializeResult {
        val value = request(SdkRequestMethod.INITIALIZE, HarnessProtocol.json.encodeToJsonElement(params).jsonObject, config.initializeTimeout)
        val result = boundary("initialize result") { HarnessProtocol.json.decodeFromJsonElement<InitializeResult>(value) }
        if (result.serverInfo.name != "deepseek-harness-sdk-runtime" || result.serverInfo.version.isBlank())
            throw ProtocolException("Unexpected SDK server identity: ${result.serverInfo}")
        return result
    }

    /**
     * Queues [blocks] directly on [sessionId] via `session/prompt`, bypassing slash-command routing.
     *
     * Returns immediately with a [PromptReceipt] once persisted to the session inbox.
     */
    @JvmSynthetic suspend fun prompt(sessionId: String, blocks: List<ContentBlock>): PromptReceipt =
        PromptReceipt(request(SdkRequestMethod.SESSION_PROMPT, input(sessionId, blocks)).objectValue().string("messageId"))

    /**
     * Sends [blocks] on [sessionId] via `session/query`, supporting both ordinary prompts and native slash commands.
     */
    @JvmSynthetic suspend fun query(sessionId: String, blocks: List<ContentBlock>): QueryResult =
        HarnessProtocol.query(request(SdkRequestMethod.SESSION_QUERY, input(sessionId, blocks)))

    /** Restores a previously persisted session via `session/resume` without queueing new input. */
    @JvmSynthetic suspend fun resumeSession(sessionId: String) { request(SdkRequestMethod.SESSION_RESUME, session(sessionId)).objectValue() }

    /** Waits until [sessionId] and its managed subagents become idle via `session/wait`. */
    @JvmSynthetic suspend fun waitForSession(sessionId: String) { request(SdkRequestMethod.SESSION_WAIT, session(sessionId)).objectValue() }

    /** Returns the current effective absolute working directory of [sessionId]. */
    @JvmSynthetic suspend fun getWorkingDirectory(sessionId: String): String =
        request(SdkRequestMethod.SESSION_WORKING_DIRECTORY_GET, session(sessionId)).objectValue().string("cwd")

    /** Changes the working directory of [sessionId] and returns the new effective absolute path. */
    @JvmSynthetic suspend fun setWorkingDirectory(sessionId: String, path: String): String =
        request(SdkRequestMethod.SESSION_WORKING_DIRECTORY_SET, buildJsonObject { put("sessionId", sessionId); put("path", path) }).objectValue().string("cwd")

    /** Sends an explicit low-level `shutdown` RPC. Call [close] or [closeAsync] to also reap the child process. */
    @JvmSynthetic suspend fun shutdown() { request(SdkRequestMethod.SHUTDOWN).objectValue() }

    /**
     * Sends a raw JSON-RPC request by wire method name (useful for plugin-added methods).
     *
     * @param method Exact JSON-RPC method name.
     * @param params JSON object parameters (defaults to `{}`).
     * @param timeout Optional wait timeout; `null` waits indefinitely.
     */
    @JvmSynthetic suspend fun request(method: String, params: JsonObject = JsonObject(emptyMap()), timeout: Duration? = config.requestTimeout): JsonElement =
        connection.request(method, params, timeout)

    /** Typed overload of [request] for built-in [SdkRequestMethod] values. */
    @JvmSynthetic suspend fun request(method: SdkRequestMethod, params: JsonObject = JsonObject(emptyMap()), timeout: Duration? = config.requestTimeout): JsonElement =
        request(method.wireName, params, timeout)

    /** Blocking equivalent of [request] for Java callers. */
    @JvmName("request") @JvmOverloads fun requestBlocking(method: SdkRequestMethod, params: JsonObject = JsonObject(emptyMap())): JsonElement = runBlocking { request(method, params) }

    /** Gracefully shuts down the connection, terminates any remaining child processes, and cleans up temporary files. */
    @JvmSynthetic suspend fun closeAsync() = connection.close()

    /** Blocking equivalent of [closeAsync] for Java callers and `try-with-resources`. */
    override fun close() = runBlocking { closeAsync() }

    /** Blocking equivalent of [initialize] for Java callers. */
    @JvmName("initialize") fun initializeBlocking(params: InitializeParams): InitializeResult = runBlocking { initialize(params) }

    /** Blocking equivalent of [prompt] for Java callers. */
    @JvmName("prompt") fun promptBlocking(sessionId: String, blocks: List<ContentBlock>): PromptReceipt = runBlocking { prompt(sessionId, blocks) }

    /** Blocking equivalent of [query] for Java callers. */
    @JvmName("query") fun queryBlocking(sessionId: String, blocks: List<ContentBlock>): QueryResult = runBlocking { query(sessionId, blocks) }

    /** Blocking equivalent of [resumeSession] for Java callers. */
    @JvmName("resumeSession") fun resumeSessionBlocking(sessionId: String) = runBlocking { resumeSession(sessionId) }

    /** Blocking equivalent of [waitForSession] for Java callers. */
    @JvmName("waitForSession") fun waitForSessionBlocking(sessionId: String) = runBlocking { waitForSession(sessionId) }

    /** Blocking equivalent of [getWorkingDirectory] for Java callers. */
    @JvmName("getWorkingDirectory") fun getWorkingDirectoryBlocking(sessionId: String): String = runBlocking { getWorkingDirectory(sessionId) }

    /** Blocking equivalent of [setWorkingDirectory] for Java callers. */
    @JvmName("setWorkingDirectory") fun setWorkingDirectoryBlocking(sessionId: String, path: String): String = runBlocking { setWorkingDirectory(sessionId, path) }

    /** Blocking equivalent of [shutdown] for Java callers. */
    @JvmName("shutdown") fun shutdownBlocking() = runBlocking { shutdown() }

    /** Blocking equivalent of [request] for Java callers. */
    @JvmName("request") @JvmOverloads fun requestBlocking(method: String, params: JsonObject = JsonObject(emptyMap())): JsonElement = runBlocking { request(method, params) }

    private fun session(id: String) = buildJsonObject { require(id.isNotBlank()); put("sessionId", id) }
    private fun input(id: String, blocks: List<ContentBlock>) = buildJsonObject {
        require(id.isNotBlank()); put("sessionId", id); put("contentBlocks", JsonArray(blocks.map { it.toJson() }))
    }
}
