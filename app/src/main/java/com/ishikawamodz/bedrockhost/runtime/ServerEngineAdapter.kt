package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.ServerInstance
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

data class ServerConfigPatch(
    val entries: Map<String, String>,
)

data class ServerLogLine(
    val timestampEpochMs: Long,
    val text: String,
    val isErrorStream: Boolean = false,
)

data class ServerStartRequest(
    val instance: ServerInstance,
    val serverDirectoryPath: String,
) {
    init {
        require(serverDirectoryPath.isNotBlank()) { "serverDirectoryPath must not be blank" }
    }
}

interface ServerEngineAdapter {
    val serverType: ServerType
    val state: StateFlow<ServerState>
    val logLines: SharedFlow<ServerLogLine>

    suspend fun start(request: ServerStartRequest): Result<Unit>
    suspend fun stop(gracefulTimeoutMs: Long = 15_000L): Result<Unit>
    suspend fun sendCommand(rawCommand: String): Result<Unit>
    suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch): Result<Unit>
    fun isLiveLockedPath(relativePath: String): Boolean
}
