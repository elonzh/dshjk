package com.elonzh.dshjk.plugins

import com.elonzh.dshjk.configuration.ASSISTANT_STREAM_PLUGIN_ID
import com.elonzh.dshjk.configuration.HarnessPatch
import com.elonzh.dshjk.configuration.HarnessPlugin
import com.elonzh.dshjk.runtime.internal.RuntimeFiles
import java.nio.file.Files

/** Built-in DSH Cordis plugins packaged under `com/elonzh/dshjk/plugins/`. */
internal enum class BundledPlugin(val id: String, val fileName: String) {
    ASSISTANT_STREAM(ASSISTANT_STREAM_PLUGIN_ID, "assistant-stream.mjs"),
    ATTACHMENTS("dshjk-attachments", "attachments.mjs");

    fun materialize(files: RuntimeFiles): HarnessPlugin {
        val module = files.path(fileName)
        checkNotNull(BundledPlugin::class.java.getResourceAsStream(fileName)) {
            "Missing bundled DSH plugin resource: $fileName"
        }.use { Files.copy(it, module) }
        return HarnessPlugin(id, module.toUri().toString())
    }

    fun insertPatch(files: RuntimeFiles): HarnessPatch = HarnessPatch(insert = listOf(materialize(files)))
}
