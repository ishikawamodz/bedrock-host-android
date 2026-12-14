package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.Flow

data class RuntimeLaunchSpec(
    val command: List<String>,
    val workingDirectory: String,
    val environment: Map<String, String> = emptyMap(),
    val bindMounts: Map<String, String> = emptyMap(),
) {
    init {
        require(command.isNotEmpty()) { "Launch command must not be empty" }
        require(workingDirectory.isNotBlank()) { "Working directory must not be blank" }
    }
}

interface RuntimeProcessHandle {
    val pid: Long
    val outputLines: Flow<String>
    val exitCode: Deferred<Int>

    suspend fun writeStdinLine(line: String)
    fun destroy()
    fun destroyForcibly()
}

data class RuntimeExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
)

interface RuntimeEngine {
    val id: String

    suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle
    suspend fun executeOneshot(spec: RuntimeLaunchSpec): RuntimeExecResult
    suspend fun probeDiagnostics(): RuntimeDiagnostics
}
