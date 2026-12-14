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
) {
    init {
        require(deviceAbi.isNotBlank()) { "deviceAbi must not be blank" }
        require(pageSizeBytes > 0) { "pageSizeBytes must be positive" }
        require(freeStorageBytes >= 0L) { "freeStorageBytes must be non-negative" }
        require(totalRamBytes >= 0L) { "totalRamBytes must be non-negative" }
        require(availableRamBytes >= 0L) { "availableRamBytes must be non-negative" }
    }

    val isHostReady: Boolean
        get() = prootPresent && prootLoaderPresent && rootfsInstalled
}
