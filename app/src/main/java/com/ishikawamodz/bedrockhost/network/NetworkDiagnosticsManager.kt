package com.ishikawamodz.bedrockhost.network

import android.content.Context
import android.net.ConnectivityManager
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

fun interface LocalNetworkProvider {
    fun getActiveWifiIpv4(): String?
}

class AndroidLocalNetworkProvider(
    private val context: Context,
) : LocalNetworkProvider {
    override fun getActiveWifiIpv4(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val network = runCatching { cm.activeNetwork }.getOrNull() ?: return null
        val linkProps = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return null
        val candidates = linkProps.linkAddresses
            .map { it.address }
            .filterIsInstance<Inet4Address>()
            .filter { !it.isLoopbackAddress }
        val preferred = candidates.firstOrNull { it.isSiteLocalAddress } ?: candidates.firstOrNull()
        return preferred?.hostAddress?.takeIf { NetherNetConfigValidator.isNumericIpv4(it) }
    }
}

data class LanIpDriftResult(
    val currentLanIp: String?,
    val previousLanIp: String?,
    val hasDrifted: Boolean,
)

data class JoinEndpointHealth(
    val port: Int,
    val tcpReachable: Boolean,
    val httpStatusCode: Int?,
    val acceptingClientsObserved: Boolean,
    val isReady: Boolean,
    val errorMessage: String? = null,
)

data class PublicReachabilityReport(
    val publicIp: String?,
    val lanIp: String?,
    val localJoinHealth: JoinEndpointHealth,
    val errorMessage: String? = null,
)

/**
 * One-shot and manual-only network diagnostics (zero background polling).
 *
 * - Startup Wi-Fi LAN IPv4 drift check via [checkLanIpv4Drift]
 * - Local `GET http://127.0.0.1:<port>/v1/join` health probe paired with `Accepting clients`
 * - Manual-only [checkPublicIpAndReachability]
 */
class NetworkDiagnosticsManager(
    private val localNetworkProvider: LocalNetworkProvider,
    baseHttpClient: OkHttpClient = OkHttpClient(),
    private val publicIpLookupUrl: String = DEFAULT_PUBLIC_IP_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    companion object {
        const val DEFAULT_PUBLIC_IP_URL = "https://api.ipify.org"
    }

    private val probeClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .callTimeout(3, TimeUnit.SECONDS)
        .build()

    fun checkLanIpv4Drift(previousLanIp: String?): LanIpDriftResult {
        val current = localNetworkProvider.getActiveWifiIpv4()
        val drifted = !previousLanIp.isNullOrBlank() &&
            !current.isNullOrBlank() &&
            previousLanIp != current
        return LanIpDriftResult(
            currentLanIp = current,
            previousLanIp = previousLanIp,
            hasDrifted = drifted,
        )
    }

    suspend fun probeLocalJoinEndpoint(
        port: Int,
        acceptingClientsObserved: Boolean,
    ): JoinEndpointHealth = withContext(ioDispatcher) {
        if (port !in 1..65535) {
            return@withContext JoinEndpointHealth(
                port = port,
                tcpReachable = false,
                httpStatusCode = null,
                acceptingClientsObserved = acceptingClientsObserved,
                isReady = false,
                errorMessage = "Invalid port $port",
            )
        }
        val url = "http://127.0.0.1:$port/v1/join"
        val request = Request.Builder().url(url).get().build()
        val call = probeClient.newCall(request)
        try {
            call.execute().use { response ->
                JoinEndpointHealth(
                    port = port,
                    tcpReachable = true,
                    httpStatusCode = response.code,
                    acceptingClientsObserved = acceptingClientsObserved,
                    isReady = acceptingClientsObserved,
                )
            }
        } catch (t: Throwable) {
            call.cancel()
            if (t is CancellationException) throw t
            JoinEndpointHealth(
                port = port,
                tcpReachable = false,
                httpStatusCode = null,
                acceptingClientsObserved = acceptingClientsObserved,
                isReady = false,
                errorMessage = t.message ?: "Local join probe failed",
            )
        }
    }

    suspend fun checkPublicIpAndReachability(
        serverPort: Int,
        acceptingClientsObserved: Boolean,
    ): PublicReachabilityReport = withContext(ioDispatcher) {
        val lanIp = localNetworkProvider.getActiveWifiIpv4()
        val joinHealth = probeLocalJoinEndpoint(serverPort, acceptingClientsObserved)
        val httpsUrl = ArtifactManifest.requireHttpsUrl(publicIpLookupUrl)
        val request = Request.Builder()
            .url(httpsUrl)
            .header("User-Agent", "bedrock-host-android/1.0")
            .get()
            .build()
        val call = probeClient.newCall(request)
        try {
            val publicIp = call.execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} checking public IP")
                }
                val candidate = response.body.string().trim()
                if (!NetherNetConfigValidator.isNumericIpLiteral(candidate)) {
                    throw IOException("Public IP check returned non-IP payload")
                }
                candidate
            }
            PublicReachabilityReport(
                publicIp = publicIp,
                lanIp = lanIp,
                localJoinHealth = joinHealth,
            )
        } catch (t: Throwable) {
            call.cancel()
            if (t is CancellationException) throw t
            PublicReachabilityReport(
                publicIp = null,
                lanIp = lanIp,
                localJoinHealth = joinHealth,
                errorMessage = t.message ?: "Public IP check failed",
            )
        }
    }
}
