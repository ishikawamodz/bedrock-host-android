package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

/**
 * Strictly allowlist-validated opt-in custom Box64 v0.4.4 DynaRec & DynaCache overrides.
 *
 * Security & recovery invariants:
 * - Zero free-form text or arbitrary env injection (all integer values validated against
 *   upstream Box64 v0.4.4 allowed sets).
 * - Always ignored when [Box64Preset.SAFE] is active (including CrashWatchdog SAFE recovery).
 */
@Serializable
data class Box64CustomTuning(
    val enabled: Boolean = false,
    val strongMem: Int = 2,
    val bigBlock: Int = 0,
    val callRet: Int = 0,
    val safeFlags: Int = 1,
    val forward: Int = 256,
    val alignedAtomics: Boolean = false,
    val dynaCacheReadOnly: Boolean = false,
) {
    init {
        require(strongMem in ALLOWED_STRONGMEM) {
            "strongMem must be in $ALLOWED_STRONGMEM (got $strongMem)"
        }
        require(bigBlock in ALLOWED_BIGBLOCK) {
            "bigBlock must be in $ALLOWED_BIGBLOCK (got $bigBlock)"
        }
        require(callRet in ALLOWED_CALLRET) {
            "callRet must be in $ALLOWED_CALLRET (got $callRet)"
        }
        require(safeFlags in ALLOWED_SAFEFLAGS) {
            "safeFlags must be in $ALLOWED_SAFEFLAGS (got $safeFlags)"
        }
        require(forward in ALLOWED_FORWARD) {
            "forward must be in $ALLOWED_FORWARD (got $forward)"
        }
    }

    /**
     * Returns `true` when any JIT code-generation flag differs from [other].
     * Toggling [dynaCacheReadOnly] alone does NOT affect generated JIT blocks and must
     * never wipe `/box64_cache`.
     */
    fun affectsDynaCache(other: Box64CustomTuning): Boolean {
        return enabled != other.enabled ||
            strongMem != other.strongMem ||
            bigBlock != other.bigBlock ||
            callRet != other.callRet ||
            safeFlags != other.safeFlags ||
            forward != other.forward ||
            alignedAtomics != other.alignedAtomics
    }

    companion object {
        val ALLOWED_STRONGMEM: List<Int> = listOf(0, 1, 2, 3)
        val ALLOWED_BIGBLOCK: List<Int> = listOf(0, 1, 2)
        val ALLOWED_CALLRET: List<Int> = listOf(0, 1, 2)
        val ALLOWED_SAFEFLAGS: List<Int> = listOf(0, 1, 2)
        val ALLOWED_FORWARD: List<Int> = listOf(128, 256, 512, 1024)
    }
}

/**
 * Box64 v0.4.4 DynaRec & DynaCache presets.
 * Uses exact upstream Box64 v0.4.4 environment variable names only.
 */
@Serializable
enum class Box64Preset(
    val displayName: String,
    val envOverrides: Map<String, String>,
) {
    BALANCED(
        displayName = "Default",
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "0",
            "BOX64_DYNAREC_FORWARD" to "128",
            "BOX64_DYNAREC_CALLRET" to "0",
            "BOX64_DYNAREC_STRONGMEM" to "2",
            "BOX64_DYNAREC_SAFEFLAGS" to "2",
            "BOX64_DYNAREC_WEAKBARRIER" to "1",
            "BOX64_DYNAREC_NATIVEFLAGS" to "1",
            "BOX64_DYNAREC_FASTROUND" to "1",
            "BOX64_DYNAREC_FASTNAN" to "1",
            "BOX64_DYNACACHE" to "1",
            "BOX64_DYNACACHE_LIMIT" to "256",
            "BOX64_DYNACACHE_FOLDER" to "/box64_cache",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    ),
    PERFORMANCE(
        displayName = "Performance",
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "0",
            "BOX64_DYNAREC_CALLRET" to "0",
            "BOX64_DYNAREC_FORWARD" to "256",
            "BOX64_DYNAREC_STRONGMEM" to "1",
            "BOX64_DYNAREC_SAFEFLAGS" to "1",
            "BOX64_DYNAREC_WEAKBARRIER" to "1",
            "BOX64_DYNAREC_NATIVEFLAGS" to "1",
            "BOX64_DYNAREC_FASTROUND" to "1",
            "BOX64_DYNAREC_FASTNAN" to "1",
            "BOX64_DYNACACHE" to "1",
            "BOX64_DYNACACHE_LIMIT" to "256",
            "BOX64_DYNACACHE_FOLDER" to "/box64_cache",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    ),
    SAFE(
        displayName = "Safe",
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "0",
            "BOX64_DYNAREC_FORWARD" to "128",
            "BOX64_DYNAREC_CALLRET" to "0",
            "BOX64_DYNAREC_STRONGMEM" to "2",
            "BOX64_DYNAREC_SAFEFLAGS" to "2",
            "BOX64_DYNAREC_WEAKBARRIER" to "0",
            "BOX64_DYNAREC_NATIVEFLAGS" to "0",
            "BOX64_DYNAREC_FASTROUND" to "0",
            "BOX64_DYNAREC_FASTNAN" to "0",
            "BOX64_DYNACACHE" to "0",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    );

    fun toEnvMap(
        dynaCacheEnabled: Boolean = true,
        dynarecPause: Boolean = false,
        customTuning: Box64CustomTuning? = null,
    ): Map<String, String> {
        val result = envOverrides.toMutableMap()
        if (this != SAFE && customTuning?.enabled == true) {
            result["BOX64_DYNAREC_STRONGMEM"] = customTuning.strongMem.toString()
            result["BOX64_DYNAREC_BIGBLOCK"] = customTuning.bigBlock.toString()
            result["BOX64_DYNAREC_CALLRET"] = customTuning.callRet.toString()
            result["BOX64_DYNAREC_SAFEFLAGS"] = customTuning.safeFlags.toString()
            result["BOX64_DYNAREC_FORWARD"] = customTuning.forward.toString()
            if (customTuning.alignedAtomics) {
                result["BOX64_DYNAREC_ALIGNED_ATOMICS"] = "1"
            } else {
                result.remove("BOX64_DYNAREC_ALIGNED_ATOMICS")
            }
        }
        if (!dynaCacheEnabled) {
            result["BOX64_DYNACACHE"] = "0"
            result.remove("BOX64_DYNACACHE_LIMIT")
            result.remove("BOX64_DYNACACHE_FOLDER")
        } else if (this != SAFE && customTuning?.enabled == true && customTuning.dynaCacheReadOnly) {
            result["BOX64_DYNACACHE"] = "2"
        }
        if (dynarecPause) {
            result["BOX64_DYNAREC_PAUSE"] = "1"
        }
        return result
    }
}
