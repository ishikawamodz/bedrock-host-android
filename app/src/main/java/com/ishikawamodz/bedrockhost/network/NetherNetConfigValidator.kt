package com.ishikawamodz.bedrockhost.network

import com.ishikawamodz.bedrockhost.bds.ServerPropertiesDocument
import com.ishikawamodz.bedrockhost.core.model.NetworkMode

data class PortRange(
    val start: Int,
    val end: Int,
) {
    init {
        require(start in 1..65535) { "Start port out of range: $start" }
        require(end in 1..65535) { "End port out of range: $end" }
        require(start <= end) { "Port range start ($start) must be <= end ($end)" }
    }

    val count: Int get() = end - start + 1

    fun format(): String = "$start-$end"

    companion object {
        fun parse(raw: String): PortRange {
            val trimmed = raw.trim()
            val dashIndex = trimmed.indexOf('-')
            return if (dashIndex < 0) {
                val single = trimmed.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid port: '$raw'")
                PortRange(single, single)
            } else {
                val left = trimmed.substring(0, dashIndex).toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid start port in '$raw'")
                val right = trimmed.substring(dashIndex + 1).toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid end port in '$raw'")
                PortRange(left, right)
            }
        }
    }
}

data class FixedUdpMapping(
    val ipLiteral: String,
    val externalRange: PortRange,
    val internalRange: PortRange,
) {
    val normalizedIpLiteral: String = ipLiteral.trim().removePrefix("[").removeSuffix("]")

    init {
        require(NetherNetConfigValidator.isNumericIpLiteral(normalizedIpLiteral)) {
            "server-udp-ports requires a numeric IPv4 or IPv6 literal (DNS hostnames trigger Bedrock error 'Door'): $ipLiteral"
        }
        require(externalRange.count == internalRange.count) {
            "External port range count (${externalRange.count}) must match internal port range count (${internalRange.count})"
        }
    }

    fun format(): String {
        val hostPart = if (NetherNetConfigValidator.isNumericIpv6(normalizedIpLiteral)) {
            "[$normalizedIpLiteral]"
        } else {
            normalizedIpLiteral
        }
        return "$hostPart:${externalRange.format()}:${internalRange.format()}"
    }
}

sealed interface UdpPortsValidationResult {
    data class Valid(val mapping: FixedUdpMapping) : UdpPortsValidationResult
    data class Invalid(val reason: String) : UdpPortsValidationResult
}

/**
 * Validates and builds BDS 26.60+ / 1.26+ NetherNet `server.properties` configuration.
 *
 * Enforces:
 * - `transport=nethernet` + `server-port` for `PORT_FORWARD` / `PLAYIT`
 * - `server-udp-ports` left unset by default unless a validated Fixed UDP Mapping is supplied
 * - Pure numeric IPv4/IPv6 literal check (ZERO DNS lookups; rejects DNS hostnames to prevent
 *   Bedrock client error `Door`) and 1:1 external/internal port range count parity.
 */
object NetherNetConfigValidator {

    const val KEY_TRANSPORT = "transport"
    const val KEY_SERVER_PORT = "server-port"
    const val KEY_SERVER_UDP_PORTS = "server-udp-ports"
    const val TRANSPORT_NETHERNET = "nethernet"

    fun isNumericIpv4(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return false
        val parts = trimmed.split('.')
        if (parts.size != 4) return false
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return false
            if (!part.all { it in '0'..'9' }) return false
            if (part.length > 1 && part.startsWith('0')) return false
            val num = part.toIntOrNull() ?: return false
            if (num !in 0..255) return false
        }
        return true
    }

    fun isNumericIpv6(raw: String): Boolean {
        val unwrapped = raw.trim().let {
            if (it.startsWith('[') && it.endsWith(']')) it.substring(1, it.length - 1) else it
        }
        if (unwrapped.isEmpty() || unwrapped.contains('%') || unwrapped.contains('.')) return false
        if (!unwrapped.contains(':')) return false
        if (!unwrapped.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) {
            return false
        }
        if (unwrapped == "::") return false
        val doubleColonIndex = unwrapped.indexOf("::")
        if (doubleColonIndex >= 0) {
            if (unwrapped.indexOf("::", doubleColonIndex + 2) >= 0) return false
            val leftRaw = unwrapped.substring(0, doubleColonIndex)
            val rightRaw = unwrapped.substring(doubleColonIndex + 2)
            val leftParts = if (leftRaw.isEmpty()) emptyList() else leftRaw.split(':')
            val rightParts = if (rightRaw.isEmpty()) emptyList() else rightRaw.split(':')
            if (leftParts.any { !isValidHextet(it) } || rightParts.any { !isValidHextet(it) }) {
                return false
            }
            return leftParts.size + rightParts.size <= 7
        } else {
            val parts = unwrapped.split(':')
            if (parts.size != 8) return false
            return parts.all(::isValidHextet)
        }
    }

    fun isNumericIpLiteral(raw: String): Boolean {
        return isNumericIpv4(raw) || isNumericIpv6(raw)
    }

    fun validateServerUdpPorts(raw: String): UdpPortsValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return UdpPortsValidationResult.Invalid("server-udp-ports must not be blank")
        }

        val ipLiteral: String
        val remainder: String
        if (trimmed.startsWith('[')) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx <= 1 || closeIdx + 1 >= trimmed.length || trimmed[closeIdx + 1] != ':') {
                return UdpPortsValidationResult.Invalid("Malformed bracketed IPv6 in server-udp-ports")
            }
            ipLiteral = trimmed.substring(1, closeIdx)
            remainder = trimmed.substring(closeIdx + 2)
        } else {
            val firstColon = trimmed.indexOf(':')
            if (firstColon <= 0) {
                return UdpPortsValidationResult.Invalid("Expected <ip>:<extStart>-<extEnd>:<intStart>-<intEnd>")
            }
            ipLiteral = trimmed.substring(0, firstColon)
            remainder = trimmed.substring(firstColon + 1)
        }

        if (!isNumericIpLiteral(ipLiteral)) {
            return UdpPortsValidationResult.Invalid(
                "Host must be a numeric IPv4 or IPv6 address (DNS hostnames cause error 'Door'): $ipLiteral",
            )
        }

        val portSegments = remainder.split(':')
        if (portSegments.size != 2) {
            return UdpPortsValidationResult.Invalid(
                "Expected external and internal port ranges (<extStart>-<extEnd>:<intStart>-<intEnd>)",
            )
        }

        return try {
            val externalRange = PortRange.parse(portSegments[0])
            val internalRange = PortRange.parse(portSegments[1])
            val mapping = FixedUdpMapping(
                ipLiteral = ipLiteral,
                externalRange = externalRange,
                internalRange = internalRange,
            )
            UdpPortsValidationResult.Valid(mapping)
        } catch (e: IllegalArgumentException) {
            UdpPortsValidationResult.Invalid(e.message ?: "Invalid port mapping")
        }
    }

    fun applyNetworkMode(
        document: ServerPropertiesDocument,
        mode: NetworkMode,
        serverPort: Int = 19132,
        fixedUdpMapping: FixedUdpMapping? = null,
    ): Result<ServerPropertiesDocument> {
        if (serverPort !in 1..65535) {
            return Result.failure(IllegalArgumentException("serverPort out of range: $serverPort"))
        }
        return try {
            var updated = document.withProperty(KEY_SERVER_PORT, serverPort.toString())
            when (mode) {
                NetworkMode.LAN_ONLY -> {
                    updated = updated.withoutProperty(KEY_SERVER_UDP_PORTS)
                }

                NetworkMode.PORT_FORWARD,
                NetworkMode.PLAYIT,
                -> {
                    updated = updated.withProperty(KEY_TRANSPORT, TRANSPORT_NETHERNET)
                    updated = if (fixedUdpMapping != null) {
                        updated.withProperty(KEY_SERVER_UDP_PORTS, fixedUdpMapping.format())
                    } else {
                        updated.withoutProperty(KEY_SERVER_UDP_PORTS)
                    }
                }
            }
            Result.success(updated)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun isValidHextet(segment: String): Boolean {
        if (segment.isEmpty() || segment.length > 4) return false
        return segment.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
    }
}
