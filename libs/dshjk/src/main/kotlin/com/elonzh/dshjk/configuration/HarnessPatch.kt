package com.elonzh.dshjk.configuration

import kotlinx.serialization.json.*
import java.net.URI
import java.time.Duration

internal const val ASSISTANT_STREAM_PLUGIN_ID = "dshjk-assistant-stream"

/**
 * One native Cordis startup patch operation passed to `dsh --patch`.
 *
 * Either targets an existing plugin entry by [id] (to replace its [config] or toggle [disabled]), or inserts new
 * plugins via [insert] (optionally targeting a group [id]). Plugin [config] accepts arbitrary JSON-compatible values.
 *
 * @property id Target plugin or group id. Required unless [insert] is provided.
 * @property config Complete replacement configuration map for the targeted plugin entry.
 * @property disabled Toggles whether the targeted plugin entry is disabled.
 * @property name Optional plugin package/name match constraint when targeting an existing entry.
 * @property insert New plugins to insert (cannot be combined with [config], [disabled], or [name]).
 */
data class HarnessPatch @JvmOverloads constructor(
    val id: String? = null,
    val config: Map<String, Any?>? = null,
    val disabled: Boolean? = null,
    val name: String? = null,
    val insert: List<HarnessPlugin>? = null,
) {
    init {
        require(id == null || id.isNotBlank()) { "Patch id must not be blank" }
        require(insert != null || id != null) { "A patch needs an id or inserted plugins" }
        require(insert == null || (config == null && disabled == null && name == null)) {
            "An insertion contains plugins and an optional target group id"
        }
    }

    /** Serializes this patch operation into the native Cordis JSON format. */
    fun toJson(): JsonObject = buildJsonObject {
        id?.let { put("id", it) }
        config?.let { put("config", jsonValue(it)) }
        disabled?.let { put("disabled", it) }
        name?.let { put("name", it) }
        insert?.let { put("insert", JsonArray(it.map(HarnessPlugin::toJson))) }
    }

    companion object {
        /**
         * Configures the bundled `dshjk-assistant-stream` live streaming plugin on `sdk` and `sdk-minimal` profiles.
         *
         * By default the plugin is enabled and forwards thinking ([AssistantStreamChunkKind.REASONING_DELTA]) and
         * reply ([AssistantStreamChunkKind.TEXT_DELTA]) chunks, excluding tool-call argument deltas.
         *
         * @param enabled `true` to keep the plugin active, `false` to disable it.
         * @param chunks Optional explicit set of live chunk kinds to forward; `null` keeps the plugin default.
         */
        @JvmStatic @JvmOverloads
        fun assistantStream(enabled: Boolean, chunks: Set<AssistantStreamChunkKind>? = null): HarnessPatch = HarnessPatch(
            id = ASSISTANT_STREAM_PLUGIN_ID,
            disabled = !enabled,
            config = chunks?.let { mapOf("chunks" to it.map(AssistantStreamChunkKind::wireName)) },
        )

        /**
         * Configures custom LLM providers on the native `@deepseek-ai/dsh-llm-pi-ai` multi-provider adapter.
         *
         * Overriding `llm-pi-ai` replaces its entire provider map, so include every provider you want to retain.
         *
         * @param providers Map from provider route name (referenced by [HarnessConfig.provider]) to its connection config.
         * @param insertAdapter Set `true` on `sdk-minimal` (which does not include `llm-pi-ai` by default); leave `false`
         * on `sdk` to override the existing adapter entry.
         */
        @JvmStatic @JvmOverloads
        fun providers(providers: Map<String, LlmProviderConfig>, insertAdapter: Boolean = false): HarnessPatch {
            providers.keys.forEach { require(it.isNotBlank()) { "Provider name must not be blank" } }
            val config = mapOf("providers" to providers.mapValues { it.value.toConfig() })
            return if (insertAdapter) HarnessPatch(insert = listOf(HarnessPlugin(
                "llm-pi-ai", "@deepseek-ai/dsh-llm-pi-ai", config,
            ))) else HarnessPatch(id = "llm-pi-ai", config = config)
        }

        /**
         * Inserts native Streamable HTTP MCP client plugins (`@deepseek-ai/dsh-mcp-client`) for each named server.
         *
         * Server names must match `[A-Za-z0-9_-]{1,32}`; models see exposed tools as `mcp__<serverName>__<toolName>`.
         */
        @JvmStatic
        fun mcpServers(servers: Map<String, McpServerConfig>): HarnessPatch = HarnessPatch(insert = servers.map { (name, server) ->
            require(name.matches(Regex("[A-Za-z0-9_-]{1,32}"))) { "Invalid MCP server name: $name" }
            HarnessPlugin("dshjk-mcp-$name", "@deepseek-ai/dsh-mcp-client", buildMap {
                put("serverName", name)
                put("transport", "streamable-http")
                put("url", server.url.toString())
                put("headers", server.headers)
                server.startupTimeout?.let { put("startupTimeoutMs", it.toMillis()) }
                server.toolCallTimeout?.let { put("toolCallTimeoutMs", it.toMillis()) }
            })
        })
    }
}

/**
 * Live model stream chunk kinds that the bundled `dshjk-assistant-stream` plugin can forward.
 *
 * @property wireName Exact `chunk.type` string emitted by DSH's `agent/assistant-stream`.
 */
enum class AssistantStreamChunkKind(val wireName: String) {
    /** Assistant reply text increments (`text-delta`). Enabled by default. */
    TEXT_DELTA("text-delta"),
    /** Assistant reasoning/thinking increments (`reasoning-delta`). Enabled by default. */
    REASONING_DELTA("reasoning-delta"),
    /** Incremental tool-call argument fragments (`tool-call-delta`). Disabled by default. */
    TOOL_CALL_DELTA("tool-call-delta"),
}

/**
 * One plugin entry to insert via [HarnessPatch.insert].
 *
 * @property id Unique entry id inside the Cordis plugin tree.
 * @property name Package name or module URL to load (for example `"@deepseek-ai/dsh-mcp-client"` or a `file:` URI).
 * @property config JSON-compatible plugin configuration map.
 * @property inject Optional explicit Cordis service dependency names.
 */
data class HarnessPlugin @JvmOverloads constructor(
    val id: String,
    val name: String,
    val config: Map<String, Any?> = emptyMap(),
    val inject: List<String>? = null,
) {
    init { require(id.isNotBlank() && name.isNotBlank()) { "Plugin id and name must not be blank" } }

    /** Serializes this plugin definition into the native Cordis JSON format. */
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("config", jsonValue(config))
        inject?.let { put("inject", JsonArray(it.map(::JsonPrimitive))) }
    }
}

/**
 * Wire API dialects supported by the native `@deepseek-ai/dsh-llm-pi-ai` multi-provider adapter.
 *
 * @property wireName Exact protocol identifier expected by DSH.
 */
enum class LlmApi(val wireName: String) {
    /** OpenAI Chat Completions compatible API (`/chat/completions`). */
    OPENAI_COMPLETIONS("openai-completions"),
    /** OpenAI Responses API (`/responses`). */
    OPENAI_RESPONSES("openai-responses"),
    /** Anthropic Messages API (`/v1/messages`). */
    ANTHROPIC_MESSAGES("anthropic-messages"),
}

/**
 * Typed configuration for one provider route in [HarnessPatch.providers].
 *
 * Keep API secrets out of patch files: set [apiKeyEnv] to the environment variable name and supply the secret value
 * through [HarnessConfig.environment] or the process environment.
 *
 * @property api Wire API dialect (required for custom endpoints).
 * @property baseUrl Absolute HTTP(S) base URL without credentials, query parameters, or fragment.
 * @property apiKeyEnv Name of the environment variable holding the provider's API key (not the secret value itself).
 * @property models Explicit model catalog exposed under this provider.
 * @property headers Additional static HTTP headers sent with model requests.
 * @property reasoning Optional adapter reasoning mode setting.
 * @property defaultContextWindow Optional fallback context window (tokens) for models that omit one.
 * @property defaultMaxTokens Optional fallback max output tokens for models that omit one.
 */
data class LlmProviderConfig @JvmOverloads constructor(
    val api: LlmApi? = null,
    val baseUrl: URI? = null,
    val apiKeyEnv: String? = null,
    val models: List<LlmModelConfig> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val reasoning: String? = null,
    val defaultContextWindow: Int? = null,
    val defaultMaxTokens: Int? = null,
) {
    init {
        baseUrl?.let { requireHttpEndpoint(it) }
        require(apiKeyEnv == null || apiKeyEnv.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))) { "Invalid credential reference" }
        require(defaultContextWindow == null || defaultContextWindow > 0)
        require(defaultMaxTokens == null || defaultMaxTokens > 0)
    }
    internal fun toConfig(): Map<String, Any?> = buildMap {
        api?.let { put("api", it.wireName) }
        baseUrl?.let { put("baseURL", it.toString()) }
        apiKeyEnv?.let { put("apiKeyEnv", it) }
        if (models.isNotEmpty()) put("models", models.map { it.toConfig() })
        if (headers.isNotEmpty()) put("headers", headers)
        reasoning?.let { put("reasoning", it) }
        defaultContextWindow?.let { put("defaultContextWindow", it) }
        defaultMaxTokens?.let { put("defaultMaxTokens", it) }
    }
}

/**
 * Model metadata entry inside [LlmProviderConfig.models].
 *
 * @property id Exact model identifier sent to the provider API.
 * @property contextWindow Optional maximum context window in tokens.
 * @property maxTokens Optional maximum output tokens per completion.
 * @property reasoningEfforts Optional mapping of reasoning effort names to provider-specific values.
 */
data class LlmModelConfig @JvmOverloads constructor(
    val id: String,
    val contextWindow: Int? = null,
    val maxTokens: Int? = null,
    val reasoningEfforts: Map<String, String?>? = null,
) {
    init {
        require(id.isNotBlank())
        require(contextWindow == null || contextWindow > 0)
        require(maxTokens == null || maxTokens > 0)
    }
    internal fun toConfig(): Map<String, Any?> = buildMap {
        put("id", id)
        contextWindow?.let { put("contextWindow", it) }
        maxTokens?.let { put("maxTokens", it) }
        reasoningEfforts?.let { put("reasoningEfforts", it) }
    }
}

/**
 * Streamable HTTP MCP server connection settings used by [HarnessPatch.mcpServers].
 *
 * @property url Absolute HTTP(S) endpoint of the MCP server (for example `http://127.0.0.1:8080/mcp`).
 * @property headers Optional HTTP headers sent on MCP requests (such as authentication tokens).
 * @property startupTimeout Optional native timeout for establishing the initial MCP connection and discovering tools.
 * @property toolCallTimeout Optional native timeout for a single MCP tool invocation.
 */
data class McpServerConfig @JvmOverloads constructor(
    val url: URI,
    val headers: Map<String, String> = emptyMap(),
    val startupTimeout: Duration? = null,
    val toolCallTimeout: Duration? = null,
) {
    init {
        require(url.host != null && url.scheme?.lowercase() in setOf("http", "https")) { "Expected an absolute HTTP(S) MCP endpoint" }
        listOfNotNull(startupTimeout, toolCallTimeout).forEach {
            require(it.toMillis() > 0) { "MCP timeouts must be at least one millisecond" }
        }
    }
}

private fun requireHttpEndpoint(uri: URI) {
    require(uri.host != null && uri.scheme?.lowercase() in setOf("http", "https") &&
        uri.userInfo == null && uri.query == null && uri.fragment == null) { "Expected an absolute HTTP(S) endpoint without credentials, query or fragment" }
}

private fun jsonValue(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is JsonElement -> value
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Number -> {
        require(value.toDouble().isFinite()) { "JSON numbers must be finite" }
        JsonPrimitive(value)
    }
    is Map<*, *> -> JsonObject(value.entries.associate { (key, item) ->
        require(key is String) { "Plugin configuration keys must be strings" }
        key to jsonValue(item)
    })
    is Iterable<*> -> JsonArray(value.map(::jsonValue))
    else -> throw IllegalArgumentException("Plugin configuration must contain JSON values")
}
