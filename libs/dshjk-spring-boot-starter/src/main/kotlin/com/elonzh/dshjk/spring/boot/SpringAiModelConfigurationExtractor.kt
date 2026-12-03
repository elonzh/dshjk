package com.elonzh.dshjk.spring.boot

import org.springframework.ai.chat.model.ChatModel

/**
 * Extension point for translating a Spring AI [ChatModel] bean into a native `dsh` [SpringAiModelConfiguration].
 *
 * Register as an `@Order`-annotated Spring bean to support custom `ChatModel` implementations or custom HTTP clients.
 */
fun interface SpringAiModelConfigurationExtractor {
    /**
     * Extracts native provider settings from [model], or returns `null` if this extractor does not support [model].
     */
    fun extract(model: ChatModel): SpringAiModelConfiguration?
}
