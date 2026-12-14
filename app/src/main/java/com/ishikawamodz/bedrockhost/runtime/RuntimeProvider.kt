package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import kotlinx.coroutines.flow.StateFlow

enum class RuntimeArtifactId {
    PROOT_BIONIC,
    PROOT_LOADER_BIONIC,
    UBUNTU_ROOTFS_ARM64,
    PLAYIT_DAEMON_ARM64,
}

data class RuntimeAssetSpec(
    val id: RuntimeArtifactId,
    val fileName: String,
    val version: String,
    val sha256: String,
    val downloadUrl: String?,
    val required: Boolean,
    val expectedSizeBytes: Long? = null,
) {
    init {
        require(fileName.isNotBlank()) { "fileName must not be blank" }
        require(version.isNotBlank()) { "version must not be blank" }
        require(sha256.matches(Regex("^[0-9a-f]{64}$"))) {
            "sha256 must be a 64-character lowercase hex digest"
        }
        if (expectedSizeBytes != null) {
            require(expectedSizeBytes > 0L) { "expectedSizeBytes must be positive" }
        }
    }
}

sealed interface RuntimeInstallState {
    data object NotInstalled : RuntimeInstallState

    data class Installing(
        val step: String,
        val progressFraction: Float? = null,
    ) : RuntimeInstallState {
        init {
            require(step.isNotBlank()) { "Installing step must not be blank" }
            if (progressFraction != null) {
                require(progressFraction in 0f..1f) {
                    "progressFraction must be in 0f..1f"
                }
            }
        }
    }

    data class Ready(val diagnostics: RuntimeDiagnostics) : RuntimeInstallState

    data class Error(val message: String) : RuntimeInstallState {
        init {
            require(message.isNotBlank()) { "Error message must not be blank" }
        }
    }
}

interface RuntimeProvider {
    val installState: StateFlow<RuntimeInstallState>

    suspend fun isRuntimeReady(): Boolean
    suspend fun ensureInstalled(): Result<RuntimeDiagnostics>
    suspend fun ensureOptionalComponent(id: RuntimeArtifactId): Result<Unit>
    suspend fun verifyIntegrity(): Result<RuntimeDiagnostics>
    suspend fun resetRuntime(): Result<Unit>
}
