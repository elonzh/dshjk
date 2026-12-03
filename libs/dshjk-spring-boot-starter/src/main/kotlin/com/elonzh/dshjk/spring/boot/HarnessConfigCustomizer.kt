package com.elonzh.dshjk.spring.boot

import com.elonzh.dshjk.configuration.HarnessConfig

/**
 * Callback hook for fine-tuning the auto-configured [HarnessConfig.Builder] before creating [HarnessConfig].
 *
 * Runs after `dshjk.*` properties, Spring AI model discovery, and callback bean wiring, in Spring's `@Order` sequence.
 * Ignored when the application supplies its own [HarnessConfig] or [com.elonzh.dshjk.client.DeepSeekHarness] bean.
 */
fun interface HarnessConfigCustomizer {
    /** Mutates [builder] in place; collection setters replace the corresponding collection. */
    fun customize(builder: HarnessConfig.Builder)
}
