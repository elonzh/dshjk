package com.elonzh.dshjk.spring.boot

import com.elonzh.dshjk.configuration.LlmProviderConfig

/**
 * Provider connection snapshot extracted from a Spring AI `ChatModel` by a [SpringAiModelConfigurationExtractor].
 *
 * When [apiKey] is provided, the starter passes it to `dsh` in a dedicated `DSH_SPRING_AI_API_KEY_*` child environment
 * variable (filtered out from tool subprocesses) and stores only the variable name in the generated provider patch.
 *
 * @property provider Provider route name written into the generated `llm-pi-ai` patch and [com.elonzh.dshjk.configuration.HarnessConfig.provider].
 * @property model Model identifier sent during `initialize`.
 * @property connection Typed provider endpoint and model metadata.
 * @property apiKey Optional static API key to inject via an isolated child environment variable (redacted in [toString]).
 * @property maxTokens Optional positive output token cap forwarded to [com.elonzh.dshjk.configuration.HarnessConfig.maxTokens].
 */
data class SpringAiModelConfiguration @JvmOverloads constructor(
    val provider: String,
    val model: String,
    val connection: LlmProviderConfig,
    val apiKey: String? = null,
    val maxTokens: Int? = null,
) {
    init {
        require(provider.isNotBlank() && model.isNotBlank())
        require(apiKey == null || apiKey.isNotBlank())
        require(maxTokens == null || maxTokens > 0)
    }
    override fun toString(): String = "SpringAiModelConfiguration(provider=$provider, model=$model, credentials=<redacted>)"
}
