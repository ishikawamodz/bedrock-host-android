package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

@Serializable
data class ServerInstance(
    val id: String,
    val name: String,
    val type: ServerType = ServerType.BEDROCK_VANILLA,
    val serverVersion: String = "",
    val ipv4Port: Int = 19132,
    val ipv6Port: Int = 19133,
    val networkMode: NetworkMode = NetworkMode.LAN_ONLY,
    val box64Preset: Box64Preset = Box64Preset.BALANCED,
    val createdAtEpochMs: Long,
) {
    init {
        require(id.isNotBlank()) { "Server id must not be blank" }
        require(name.isNotBlank()) { "Server name must not be blank" }
        require(ipv4Port in 1..65535) { "IPv4 port out of range: $ipv4Port" }
        require(ipv6Port in 1..65535) { "IPv6 port out of range: $ipv6Port" }
        require(createdAtEpochMs >= 0L) { "createdAtEpochMs must be non-negative" }
    }
}
