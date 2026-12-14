package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class NetworkMode {
    LAN_ONLY,
    PORT_FORWARD,
    PLAYIT,
}
