package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

/**
 * Box64 v0.4.4 DynaRec & DynaCache presets.
 * Uses exact upstream Box64 v0.4.4 environment variable names only.
 */
@Serializable
enum class Box64Preset(
    val displayName: String,
    val requiresDataLossWarning: Boolean,
    val envOverrides: Map<String, String>,
) {
    BALANCED(
        displayName = "Balanced",
        requiresDataLossWarning = false,
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "2",
            "BOX64_DYNAREC_FORWARD" to "512",
            "BOX64_DYNAREC_CALLRET" to "2",
            "BOX64_DYNAREC_STRONGMEM" to "1",
            "BOX64_DYNAREC_WEAKBARRIER" to "1",
            "BOX64_DYNAREC_FASTROUND" to "1",
            "BOX64_DYNACACHE" to "1",
            "BOX64_DYNACACHE_LIMIT" to "256",
            "BOX64_DYNACACHE_FOLDER" to "/box64_cache",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    ),
    FAST(
        displayName = "Fast (Experimental)",
        requiresDataLossWarning = true,
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "3",
            "BOX64_DYNAREC_FORWARD" to "512",
            "BOX64_DYNAREC_CALLRET" to "2",
            "BOX64_DYNAREC_STRONGMEM" to "0",
            "BOX64_DYNAREC_WEAKBARRIER" to "1",
            "BOX64_DYNAREC_FASTROUND" to "1",
            "BOX64_DYNACACHE" to "1",
            "BOX64_DYNACACHE_LIMIT" to "256",
            "BOX64_DYNACACHE_FOLDER" to "/box64_cache",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    ),
    SAFE(
        displayName = "Safe",
        requiresDataLossWarning = false,
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "0",
            "BOX64_DYNAREC_STRONGMEM" to "2",
            "BOX64_DYNAREC_SAFEFLAGS" to "2",
            "BOX64_DYNACACHE" to "0",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    );

    fun toEnvMap(
        dynaCacheEnabled: Boolean = true,
        dynarecPause: Boolean = false,
    ): Map<String, String> {
        val result = envOverrides.toMutableMap()
        if (!dynaCacheEnabled) {
            result["BOX64_DYNACACHE"] = "0"
            result.remove("BOX64_DYNACACHE_LIMIT")
            result.remove("BOX64_DYNACACHE_FOLDER")
        }
        if (dynarecPause) {
            result["BOX64_DYNAREC_PAUSE"] = "1"
        }
        return result
    }
}
