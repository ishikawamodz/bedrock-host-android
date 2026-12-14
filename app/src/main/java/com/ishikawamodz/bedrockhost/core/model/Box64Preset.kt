package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class Box64Preset(
    val displayName: String,
    val envOverrides: Map<String, String>,
) {
    BALANCED(
        displayName = "Balanced",
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_STRONGMEM" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "1",
            "BOX64_DYNAREC_SAFEFLAGS" to "1",
            "BOX64_LOG" to "0",
        ),
    ),
    LOW_MEMORY(
        displayName = "Low Memory",
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_STRONGMEM" to "1",
            "BOX64_DYNAREC_BIGBLOCK" to "0",
            "BOX64_DYNAREC_FASTNAN" to "1",
            "BOX64_NOBANNER" to "1",
            "BOX64_LOG" to "0",
        ),
    ),
    SAFE_COMPAT(
        displayName = "Safe Compat",
        envOverrides = mapOf(
            "BOX64_DYNAREC" to "1",
            "BOX64_DYNAREC_STRONGMEM" to "2",
            "BOX64_DYNAREC_SAFEFLAGS" to "2",
            "BOX64_DYNAREC_BIGBLOCK" to "0",
            "BOX64_DYNAREC_FASTROUND" to "0",
            "BOX64_LOG" to "1",
        ),
    ),
}
