package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.core.model.RuntimeDiagnostics
import kotlin.coroutines.cancellation.CancellationException

/**
 * Adaptive [RuntimeEngine] coordinating opt-in [RootChrootRuntimeEngine] with automatic
 * seamless fallback to [ProotRuntimeEngine] whenever root (`su`) is unavailable, denied,
 * or temp root cleared after a reboot.
 */
class AdaptiveRuntimeEngine(
    private val prootEngine: ProotRuntimeEngine,
    private val rootChrootEngine: RootChrootRuntimeEngine,
) : RuntimeEngine {

    @Volatile
    var preferRootChroot: Boolean = false

    @Volatile
    var lastLaunchBackendId: String = ProotRuntimeEngine.ENGINE_ID
        private set

    @Volatile
    var lastFallbackReason: String? = null
        private set

    val isRootChrootActive: Boolean
        get() = lastLaunchBackendId == RootChrootRuntimeEngine.ENGINE_ID

    override val id: String
        get() = lastLaunchBackendId

    override suspend fun launch(spec: RuntimeLaunchSpec): RuntimeProcessHandle {
        if (!preferRootChroot) {
            lastFallbackReason = null
            lastLaunchBackendId = prootEngine.id
            return prootEngine.launch(spec)
        }

        val rootAvailable = rootChrootEngine.isRootAvailable()
        if (!rootAvailable) {
            lastFallbackReason = "Root (su) unavailable or denied — falling back to PRoot + Box64"
            lastLaunchBackendId = prootEngine.id
            return prootEngine.launch(spec)
        }

        return try {
            val handle = rootChrootEngine.launch(spec)
            lastFallbackReason = null
            lastLaunchBackendId = rootChrootEngine.id
            handle
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            val detail = t.message?.takeIf { it.isNotBlank() } ?: "launch error"
            lastFallbackReason = "Root chroot failed ($detail) — falling back to PRoot + Box64"
            lastLaunchBackendId = prootEngine.id
            prootEngine.launch(spec)
        }
    }

    override suspend fun executeOneshot(spec: RuntimeLaunchSpec): RuntimeExecResult {
        if (preferRootChroot && rootChrootEngine.isRootAvailable()) {
            return try {
                rootChrootEngine.executeOneshot(spec)
            } catch (t: CancellationException) {
                throw t
            } catch (_: Throwable) {
                prootEngine.executeOneshot(spec)
            }
        }
        return prootEngine.executeOneshot(spec)
    }

    override suspend fun probeDiagnostics(): RuntimeDiagnostics {
        return prootEngine.probeDiagnostics().copy(
            activeBackendId = lastLaunchBackendId,
            backendFallbackReason = lastFallbackReason,
        )
    }
}
