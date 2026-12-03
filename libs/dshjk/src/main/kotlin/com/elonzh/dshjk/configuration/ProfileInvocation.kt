package com.elonzh.dshjk.configuration

import kotlinx.serialization.json.JsonArray
import java.nio.file.Path

/**
 * Launch specification for a single `dsh --profile <profile>` invocation.
 *
 * Inline [patches] are written first and passed before external [patchFiles], allowing external files to override
 * inline entries. Application [arguments] are forwarded after `--`.
 *
 * @property profile Native `dsh` profile name (for example `"headless"`, `"sdk"`, or a custom profile).
 * @param arguments Application arguments passed after `--` to the profile's CLI plugin.
 * @param patches Inline typed Cordis patch operations applied on launch.
 * @param patchFiles Ordered external YAML/JSON patch files applied after inline [patches].
 */
class ProfileInvocation @JvmOverloads constructor(
    val profile: String,
    arguments: List<String> = emptyList(),
    patches: List<HarnessPatch> = emptyList(),
    patchFiles: List<Path> = emptyList(),
) {
    /** Immutable application arguments forwarded after `--`. */
    val arguments: List<String> = java.util.List.copyOf(arguments)

    /** Immutable inline Cordis patch operations applied before [patchFiles]. */
    val patches: List<HarnessPatch> = java.util.List.copyOf(patches)

    /** Immutable normalized external patch files applied after inline [patches]. */
    val patchFiles: List<Path> = java.util.List.copyOf(patchFiles.map { it.toAbsolutePath().normalize() })
    internal val patchDocument = patchDocument(this.patches)

    init {
        require(profile.isNotBlank() && !profile.startsWith("-")) { "Invalid profile" }
    }
}

internal fun patchDocument(patches: List<HarnessPatch>): String = JsonArray(patches.map(HarnessPatch::toJson)).toString()
