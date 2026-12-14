package com.ishikawamodz.bedrockhost.core.model

import kotlinx.serialization.Serializable

@Serializable
sealed interface ServerState {
    @Serializable
    data object Stopped : ServerState

    @Serializable
    data class Preparing(val step: String) : ServerState {
        init {
            require(step.isNotBlank()) { "Preparing step must not be blank" }
        }
    }

    @Serializable
    data object Starting : ServerState

    @Serializable
    data class Running(
        val pid: Long,
        val startedAtEpochMs: Long,
        val onlinePlayers: Int = 0,
        val maxPlayers: Int = 10,
    ) : ServerState {
        init {
            require(pid > 0L) { "Running pid must be positive" }
            require(startedAtEpochMs >= 0L) { "startedAtEpochMs must be non-negative" }
            require(onlinePlayers >= 0) { "onlinePlayers must be non-negative" }
            require(maxPlayers >= 1) { "maxPlayers must be at least 1" }
        }
    }

    @Serializable
    data object Stopping : ServerState

    @Serializable
    data class Failed(
        val reason: String,
        val exitCode: Int? = null,
    ) : ServerState {
        init {
            require(reason.isNotBlank()) { "Failure reason must not be blank" }
        }
    }
}
