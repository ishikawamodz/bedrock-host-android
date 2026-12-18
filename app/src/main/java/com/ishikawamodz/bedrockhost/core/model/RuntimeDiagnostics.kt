package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

@Serializable
data class RuntimeDiagnostics(
    val deviceAbi: String,
    val pageSizeBytes: Int,
    val prootPresent: Boolean,
    val prootLoaderPresent: Boolean,
    val rootfsInstalled: Boolean,
    val box64Version: String? = null,
    val playitInstalled: Boolean = false,
    val freeStorageBytes: Long = 0L,
    val totalRamBytes: Long = 0L,
    val availableRamBytes: Long = 0L,
    val cpuCoreCount: Int = 1,
    val seccompEnabled: Boolean = true,
    val isDegradedNoSeccomp: Boolean = false,
    val dynaCacheEnabled: Boolean = true,
    val dynaCacheSizeBytes: Long = 0L,
    val selfCheckOutput: String? = null,
    val activeBackendId: String = "proot-box64",
    val backendFallbackReason: String? = null,
) {
    init {
        require(deviceAbi.isNotBlank()) { "deviceAbi must not be blank" }
        require(pageSizeBytes > 0) { "pageSizeBytes must be positive" }
        require(freeStorageBytes >= 0L) { "freeStorageBytes must be non-negative" }
        require(totalRamBytes >= 0L) { "totalRamBytes must be non-negative" }
        require(availableRamBytes >= 0L) { "availableRamBytes must be non-negative" }
        require(cpuCoreCount >= 1) { "cpuCoreCount must be at least 1" }
        require(dynaCacheSizeBytes >= 0L) { "dynaCacheSizeBytes must be non-negative" }
    }

    val isHostReady: Boolean
        get() = prootPresent && prootLoaderPresent && rootfsInstalled

    val nonStandardPageSizeNote: String?
        get() = if (pageSizeBytes != 4096) {
            "Host uses ${pageSizeBytes}-byte memory pages (non-4 KB; ensure Bionic PRoot binaries stay 16 KB aligned)."
        } else {
            null
        }

    fun buildSanitizedDiagnosticsReport(additionalContext: String? = null): String {
        val report = buildString {
            appendLine("Bedrock Host Runtime Diagnostics")
            appendLine("ABI: $deviceAbi")
            appendLine("Page size: $pageSizeBytes bytes")
            nonStandardPageSizeNote?.let { appendLine("Note: $it") }
            appendLine("CPU cores: $cpuCoreCount")
            appendLine("Backend: $activeBackendId")
            if (!backendFallbackReason.isNullOrBlank()) {
                appendLine("Backend fallback: ${backendFallbackReason.trim()}")
            }
            appendLine("PRoot present: $prootPresent (loader: $prootLoaderPresent)")
            appendLine("Rootfs installed: $rootfsInstalled")
            appendLine("Playit installed: $playitInstalled")
            appendLine(
                "Seccomp: " + when {
                    isDegradedNoSeccomp -> "DEGRADED (PROOT_NO_SECCOMP=1 fallback)"
                    seccompEnabled -> "enabled"
                    else -> "disabled"
                },
            )
            appendLine("Box64: ${box64Version ?: "unknown"}")
            appendLine("DynaCache: enabled=$dynaCacheEnabled sizeBytes=$dynaCacheSizeBytes")
            appendLine("Storage freeBytes=$freeStorageBytes RAM available=$availableRamBytes total=$totalRamBytes")
            if (!selfCheckOutput.isNullOrBlank()) {
                appendLine("Self-check output:")
                appendLine(selfCheckOutput.trim())
            }
            if (!additionalContext.isNullOrBlank()) {
                appendLine("Context:")
                appendLine(additionalContext.trim())
            }
        }.trimEnd()
        return DiagnosticsSanitizer.sanitize(report)
    }
}

object DiagnosticsSanitizer {
    private val SECRET_TOML_REGEX = Regex(
        pattern = """(?im)(\bsecret(?:_key)?\s*=\s*)"[^"]*"""",
    )
    private val SECRET_KV_REGEX = Regex(
        pattern = """(?i)(\b(?:playit_secret|secret_key|claim_code|secret)\s*[:=]\s*)([^\s"']+)""",
    )
    private val SECRET_CLI_FLAG_REGEX = Regex(
        pattern = """(--secret(?:\s+|=))(\S+)""",
    )
    private val VERSION_PREFIX_REGEX = Regex(
        pattern = """(?i)\b(?:version|ver|proot|box64|bds|talloc|bedrock-server|release|v)[\s:=/-]*$""",
    )
    private val IPV4_REGEX = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})\b""")
    private val IPV6_BRACKET_REGEX = Regex("""\[([0-9A-Fa-f:]{3,39}(?:%[A-Za-z0-9_.-]+)?)\]""")
    private val IPV6_BARE_REGEX = Regex(
        """(?<![A-Za-z0-9:])((?:[0-9A-Fa-f]{1,4}:){2,7}[0-9A-Fa-f]{0,4}|::(?:[0-9A-Fa-f]{1,4}:){0,5}[0-9A-Fa-f]{1,4}|[0-9A-Fa-f]{1,4}::(?:[0-9A-Fa-f]{1,4}:){0,5}[0-9A-Fa-f]{1,4})(?:%[A-Za-z0-9_.-]+)?(?![A-Za-z0-9:])""",
    )

    fun sanitize(raw: String): String {
        var sanitized = raw
        sanitized = SECRET_TOML_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}\"<REDACTED_SECRET>\""
        }
        sanitized = SECRET_CLI_FLAG_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}<REDACTED_SECRET>"
        }
        sanitized = SECRET_KV_REGEX.replace(sanitized) { match ->
            "${match.groupValues[1]}<REDACTED_SECRET>"
        }

        sanitized = IPV4_REGEX.replace(sanitized) { match ->
            val octets = listOf(
                match.groupValues[1].toIntOrNull(),
                match.groupValues[2].toIntOrNull(),
                match.groupValues[3].toIntOrNull(),
                match.groupValues[4].toIntOrNull(),
            )
            if (octets.any { it == null || it !in 0..255 }) {
                return@replace match.value
            }
            val a = octets[0]!!
            val b = octets[1]!!
            if (a == 127 && b == 0 && octets[2] == 0 && octets[3] == 1) {
                return@replace match.value
            }
            val prefixWindowStart = (match.range.first - 24).coerceAtLeast(0)
            val prefix = sanitized.substring(prefixWindowStart, match.range.first)
            if (VERSION_PREFIX_REGEX.containsMatchIn(prefix)) {
                return@replace match.value
            }
            if (isLanOrCgnatIpv4(a, b)) {
                "<REDACTED_LAN_IP>"
            } else {
                "<REDACTED_PUBLIC_IP>"
            }
        }

        sanitized = IPV6_BRACKET_REGEX.replace(sanitized) { match ->
            val inner = match.groupValues[1].substringBefore('%')
            if (isLoopbackIpv6(inner)) match.value else "[<REDACTED_IP>]"
        }
        sanitized = IPV6_BARE_REGEX.replace(sanitized) { match ->
            val candidate = match.groupValues[1].substringBefore('%')
            if (!looksLikeIpv6(candidate) || isLoopbackIpv6(candidate)) {
                match.value
            } else {
                "<REDACTED_IP>"
            }
        }
        return sanitized
    }

    private fun isLanOrCgnatIpv4(a: Int, b: Int): Boolean {
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }

    private fun isLoopbackIpv6(ip: String): Boolean {
        val lower = ip.lowercase()
        return lower == "::1" || lower == "0:0:0:0:0:0:0:1"
    }

    private fun looksLikeIpv6(candidate: String): Boolean {
        if (candidate == "::") return false
        val hasDoubleColon = candidate.contains("::")
        val colonCount = candidate.count { it == ':' }
        if (hasDoubleColon) return true
        // Avoid false positives on HH:MM:SS timestamps (2 colons of 2 digits)
        return colonCount >= 3
    }
}
