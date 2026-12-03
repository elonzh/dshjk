package com.elonzh.dshjk.configuration

import com.elonzh.dshjk.protocol.*
import java.nio.file.Path
import java.time.Duration

private object HarnessTimeoutDefaults {
    val initialize = Duration.ofSeconds(30)
    val shutdown = Duration.ofSeconds(1)
    val eofGrace = Duration.ofSeconds(6)
    val terminateGrace = Duration.ofSeconds(3)
}

/**
 * Immutable launch and runtime configuration for a [com.elonzh.dshjk.client.DeepSeekHarness]
 * or [com.elonzh.dshjk.client.HarnessClient].
 *
 * The runtime process and all durable resources (session history, credentials, attachments) remain owned by `dsh`.
 * Java callers can construct an instance with [builder].
 *
 * @property dshHome Optional override for `DSH_HOME`. Omit to let `dsh` resolve `DSH_HOME` and then `~/.dsh`.
 * @property cwd Initial agent workspace directory passed to `initialize`. Relative paths in agent sessions resolve here.
 * @property runtime Command used to launch `dsh`. Defaults to the bundled platform runtime, falling back to `dsh` on `PATH`.
 * @property profile Native `dsh` profile name (for example `"sdk"` or `"sdk-minimal"`).
 * @property processCwd Operating-system working directory of the spawned `dsh` child process. Defaults to [cwd];
 * set separately when the agent workspace should differ from the process directory used for local module resolution.
 * @property inheritEnvironment Whether the child process inherits the JVM process environment before applying [environment].
 * Set `false` for a fully isolated child environment.
 * @property provider Default provider route sent during `initialize` (for example `"deepseek-official"` or a custom provider id).
 * @property model Default model id sent during `initialize`.
 * @property reasoningEffort Optional provider-specific reasoning effort sent during `initialize`. Omit to use adapter defaults.
 * @property maxTokens Optional positive output token cap sent during `initialize`. Omit to use adapter defaults.
 * @property initializeTimeout Maximum wait time for the initial `initialize` handshake (default 30 seconds).
 * @property requestTimeout Optional timeout for sending a single JSON-RPC request and receiving its direct RPC response.
 * `null` (default) means unbounded. Does not cap overall agent turn duration after `session/query` is accepted.
 * @property shutdownTimeout Maximum wait time for the protocol `shutdown` RPC response during close (default 1 second).
 * @property eofGrace Grace period after closing the child's stdin for `dsh` to flush state and exit cleanly before
 * receiving a termination signal (default 6 seconds).
 * @property terminateGrace Grace period after sending a termination signal to wait for the child and its descendant
 * processes to exit before force-killing them (default 3 seconds).
 * @property notificationBufferCapacity Per-subscription queue capacity for durable native SDK notifications
 * (default `8192`). Each [com.elonzh.dshjk.client.NotificationSubscription] has its own buffer; if a slow consumer lets
 * native notifications exceed this capacity, that subscription fails with
 * [com.elonzh.dshjk.error.SlowConsumerException] without affecting other subscriptions or the transport.
 * Transient live assistant stream frames (`dshjk.assistant-stream`) share delivery order but use a separate bounded quota
 * (capped at `minOf(notificationBufferCapacity, 256)`) and drop excess live frames instead of failing the subscription.
 * @property approvalHandler Optional host callback for runtime `approval/request` prompts. When `null`, the runtime's
 * built-in approval policy stays in control.
 * @property userQuestionHandler Optional host callback for runtime `user-question/ask` prompts. When `null`, the
 * runtime's built-in answerer chain stays in control.
 * @param patches Inline typed Cordis patch operations applied on launch before [patchFiles].
 * @param environment Additional environment variables for the child process. Overrides inherited variables when
 * [inheritEnvironment] is `true`.
 * @param patchFiles Ordered YAML/JSON patch files passed to `dsh --patch` after inline [patches], allowing file overrides.
 */
class HarnessConfig(
    /** Optional override for `DSH_HOME`. Omit to let `dsh` resolve `DSH_HOME`, then `~/.dsh`. */
    val dshHome: Path? = null,
    /** Initial agent workspace directory passed to `initialize`. */
    val cwd: Path = Path.of("").toAbsolutePath(),
    /** Command used to launch `dsh`. Defaults to the bundled platform runtime, then `dsh` on `PATH`. */
    val runtime: RuntimeCommand = RuntimeCommand.automatic,
    /** Native `dsh` profile name (defaults to `"sdk"`). */
    val profile: String = "sdk",
    patches: List<HarnessPatch> = emptyList(),
    /** OS working directory of the spawned `dsh` child process. Defaults to [cwd]. */
    val processCwd: Path = cwd,
    environment: Map<String, String> = emptyMap(),
    /** Whether the child process inherits the JVM environment before applying [environment]. */
    val inheritEnvironment: Boolean = true,
    /** Default provider route passed to `initialize`. */
    val provider: String = "deepseek-official",
    /** Default model id passed to `initialize`. */
    val model: String = "deepseek-v4-flash",
    /** Optional reasoning effort passed to `initialize`. */
    val reasoningEffort: String? = null,
    /** Optional positive max output token cap passed to `initialize`. */
    val maxTokens: Int? = null,
    /** Timeout for the initial `initialize` handshake (default 30s). */
    val initializeTimeout: Duration = HarnessTimeoutDefaults.initialize,
    /** Optional timeout for a single RPC request/response round-trip (`null` = unbounded). */
    val requestTimeout: Duration? = null,
    /** Timeout for the graceful `shutdown` RPC during close (default 1s). */
    val shutdownTimeout: Duration = HarnessTimeoutDefaults.shutdown,
    /** Grace period after closing stdin for `dsh` to exit cleanly before termination signals (default 6s). */
    val eofGrace: Duration = HarnessTimeoutDefaults.eofGrace,
    /** Grace period after termination signals before force-killing remaining descendant processes (default 3s). */
    val terminateGrace: Duration = HarnessTimeoutDefaults.terminateGrace,
    /**
     * Per-subscription buffer capacity for native notifications (default `8192`).
     * Exceeding this capacity fails only that subscription with [com.elonzh.dshjk.error.SlowConsumerException];
     * live assistant stream frames use a separate drop-on-full quota (`minOf(capacity, 256)`).
     */
    val notificationBufferCapacity: Int = 8192,
    /** Optional host callback for `approval/request` prompts. */
    val approvalHandler: ApprovalHandler? = null,
    /** Optional host callback for `user-question/ask` prompts. */
    val userQuestionHandler: UserQuestionHandler? = null,
    patchFiles: List<Path> = emptyList(),
) {
    internal val sdkInvocation = ProfileInvocation(profile, patches = patches, patchFiles = patchFiles)

    /** Immutable snapshot of inline Cordis patch operations applied on launch before [patchFiles]. */
    val patches: List<HarnessPatch> get() = sdkInvocation.patches

    /** Immutable list of normalized external patch files applied after inline [patches]. */
    val patchFiles: List<Path> get() = sdkInvocation.patchFiles

    /** Immutable environment variable overrides applied to the child process. */
    val environment: Map<String, String> = java.util.Map.copyOf(environment)

    init {
        require(provider.isNotBlank() && model.isNotBlank())
        require(reasoningEffort == null || reasoningEffort.isNotBlank())
        require(maxTokens == null || maxTokens > 0)
        require(notificationBufferCapacity > 0)
        listOfNotNull(initializeTimeout, requestTimeout, shutdownTimeout, eofGrace, terminateGrace).forEach {
            require(it.toMillis() > 0) { "Timeouts must be at least one millisecond" }
        }
    }

    /** Java-friendly mutable builder for [HarnessConfig]. */
    class Builder internal constructor(private var home: Path?) {
        private var cwd = Path.of("").toAbsolutePath()
        private var runtime = RuntimeCommand.automatic
        private var profile = "sdk"
        private var patches = emptyList<HarnessPatch>()
        private var patchFiles = emptyList<Path>()
        private var environment = emptyMap<String, String>()
        private var inheritEnvironment = true
        private var processCwd: Path? = null
        private var provider = "deepseek-official"
        private var model = "deepseek-v4-flash"
        private var effort: String? = null
        private var tokens: Int? = null
        private var initializeTimeout = HarnessTimeoutDefaults.initialize
        private var requestTimeout: Duration? = null
        private var shutdownTimeout = HarnessTimeoutDefaults.shutdown
        private var eofGrace = HarnessTimeoutDefaults.eofGrace
        private var terminateGrace = HarnessTimeoutDefaults.terminateGrace
        private var capacity = 8192
        private var approval: ApprovalHandler? = null
        private var question: UserQuestionHandler? = null

        /** Overrides `DSH_HOME` for the child runtime. */
        fun dshHome(value: Path) = apply { home = value }

        /** Sets the initial agent workspace directory. */
        fun cwd(value: Path) = apply { cwd = value }

        /** Overrides the `dsh` launch command instead of auto-detecting the bundled runtime or `PATH`. */
        fun runtime(value: RuntimeCommand) = apply { runtime = value }

        /** Selects the native `dsh` profile (for example `"sdk"` or `"sdk-minimal"`). */
        fun profile(value: String) = apply { profile = value }

        /** Replaces the inline typed patch list applied before [patchFiles]. */
        fun patches(value: List<HarnessPatch>) = apply { patches = value.toList() }

        /** Replaces the ordered external YAML/JSON patch files applied after inline [patches]. */
        fun patchFiles(value: List<Path>) = apply { patchFiles = value.toList() }

        /** Replaces the child process environment overrides. */
        fun environment(value: Map<String, String>) = apply { environment = value.toMap() }

        /** Controls whether the child process inherits the JVM process environment. */
        fun inheritEnvironment(value: Boolean) = apply { inheritEnvironment = value }

        /** Sets the OS working directory of the child process independently of [cwd]. */
        fun processCwd(value: Path) = apply { processCwd = value }

        /** Sets the default provider route passed to `initialize`. */
        fun provider(value: String) = apply { provider = value }

        /** Sets the default model id passed to `initialize`. */
        fun model(value: String) = apply { model = value }

        /** Sets the provider reasoning effort passed to `initialize`. */
        fun reasoningEffort(value: String) = apply { effort = value }

        /** Sets the positive maximum output token cap passed to `initialize`. */
        fun maxTokens(value: Int) = apply { tokens = value }

        /** Sets the timeout for the initial `initialize` handshake. */
        fun initializeTimeout(value: Duration) = apply { initializeTimeout = value }

        /** Sets the timeout for a single JSON-RPC request/response round-trip. */
        fun requestTimeout(value: Duration) = apply { requestTimeout = value }

        /** Sets the timeout for the graceful `shutdown` RPC during close. */
        fun shutdownTimeout(value: Duration) = apply { shutdownTimeout = value }

        /** Sets the grace period after stdin EOF before sending termination signals. */
        fun eofGrace(value: Duration) = apply { eofGrace = value }

        /** Sets the grace period after termination signals before force-killing remaining descendants. */
        fun terminateGrace(value: Duration) = apply { terminateGrace = value }

        /**
         * Sets the per-subscription native notification buffer capacity (default `8192`).
         * Exceeding this capacity fails only that subscription with [com.elonzh.dshjk.error.SlowConsumerException];
         * live assistant stream frames use a separate drop-on-full quota (`minOf(value, 256)`).
         */
        fun notificationBufferCapacity(value: Int) = apply { capacity = value }

        /** Registers the host callback for runtime `approval/request` prompts. */
        fun approvalHandler(value: ApprovalHandler) = apply { approval = value }

        /** Registers the host callback for runtime `user-question/ask` prompts. */
        fun userQuestionHandler(value: UserQuestionHandler) = apply { question = value }

        /** Builds an immutable [HarnessConfig]. */
        fun build() = HarnessConfig(home, cwd, runtime, profile, patches, processCwd ?: cwd, environment,
            inheritEnvironment, provider, model, effort, tokens, initializeTimeout, requestTimeout,
            shutdownTimeout, eofGrace, terminateGrace, capacity, approval, question, patchFiles)
    }

    companion object {
        /** Creates a new [Builder], optionally pre-populated with [dshHome]. */
        @JvmStatic @JvmOverloads fun builder(dshHome: Path? = null) = Builder(dshHome)
    }
}

/**
 * Direct process launch specification (executable plus leading argv), executed without shell interpretation.
 *
 * @property executable Executable name on `PATH` or absolute filesystem path.
 */
class RuntimeCommand private constructor(
    val executable: String,
    arguments: List<String>,
    internal val nodeModule: Path? = null,
) {
    /** Immutable leading arguments prepended before SDK/CLI profile flags. */
    val arguments: List<String> = java.util.List.copyOf(arguments)
    init { require(executable.isNotBlank()) }

    companion object {
        internal val automatic = RuntimeCommand("dsh", emptyList())

        /** Launches an executable directly (for example `"dsh"`, `"dsoffice"`, or an absolute binary path). */
        @JvmStatic fun executable(command: String) = RuntimeCommand(command, emptyList())

        /**
         * Launches a JavaScript CLI entry module [cli] with [node] (defaults to `"node"` on `PATH`).
         *
         * @param cli Path to the JS CLI script (for example `@deepseek-ai/dsh/lib/bin.js`).
         * @param node Node executable name or path.
         */
        @JvmStatic @JvmOverloads fun node(cli: Path, node: String = "node") =
            cli.toAbsolutePath().normalize().let { RuntimeCommand(node, listOf(it.toString()), it) }

        /**
         * Launches with an explicit executable and leading argument prefix (for example a custom Node loader or wrapper).
         * Profile and command flags are appended after [arguments].
         */
        @JvmStatic fun of(executable: String, arguments: List<String>) = RuntimeCommand(executable, arguments)
    }
}
