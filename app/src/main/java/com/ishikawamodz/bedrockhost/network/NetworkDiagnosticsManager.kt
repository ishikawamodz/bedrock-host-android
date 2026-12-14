package com.ishikawamodz.bedrockhost.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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

enum class ActiveNetworkTransport {
    WIFI,
    CELLULAR,
    ETHERNET,
    VPN,
    OTHER,
    NONE,
}

data class ActiveNetworkInfo(
    val ipv4: String?,
    val transport: ActiveNetworkTransport,
) {
    val isWifi: Boolean get() = transport == ActiveNetworkTransport.WIFI
    val isCellular: Boolean get() = transport == ActiveNetworkTransport.CELLULAR
    val isVpn: Boolean get() = transport == ActiveNetworkTransport.VPN
    val isCgnatIpv4: Boolean get() = ipv4 != null && NetworkAddressClassifier.isCgnatIpv4(ipv4)
    val isWifiLanCapable: Boolean get() = isWifi && !isCgnatIpv4 && !ipv4.isNullOrBlank()
}

data class ActiveNetworkPresentation(
    val ipLabel: String,
    val summaryLine: String,
    val advisoryNote: String?,
    val isWifiLanReady: Boolean,
)

object NetworkAddressClassifier {

    fun isCgnatIpv4(ipv4: String): Boolean {
        if (!NetherNetConfigValidator.isNumericIpv4(ipv4)) return false
        val parts = ipv4.trim().split('.')
        val first = parts[0].toIntOrNull() ?: return false
        val second = parts[1].toIntOrNull() ?: return false
        return first == 100 && second in 64..127
    }

    fun describeActiveNetwork(info: ActiveNetworkInfo, port: Int): ActiveNetworkPresentation {
        val (ipLabel, advisoryNote) = when (info.transport) {
            ActiveNetworkTransport.WIFI -> if (info.isCgnatIpv4) {
                "Active Device IPv4 (CGNAT)" to
                    "Carrier CGNAT (100.64.0.0/10) detected. LAN Only & Port Forward require standard Wi-Fi LAN; use Playit.gg instead."
            } else {
                "Active Wi-Fi IPv4" to null
            }

            ActiveNetworkTransport.CELLULAR -> {
                val advisory = if (info.isCgnatIpv4) {
                    "Carrier CGNAT (100.64.0.0/10) detected on cellular. LAN Only & Port Forward require Wi-Fi; use Playit.gg on cellular."
                } else {
                    "Cellular connection active. LAN Only & Port Forward require Wi-Fi; use Playit.gg on cellular."
                }
                "Active Device IPv4 (Cellular)" to advisory
            }

            ActiveNetworkTransport.ETHERNET -> if (info.isCgnatIpv4) {
                "Active Device IPv4 (CGNAT)" to
                    "Carrier CGNAT (100.64.0.0/10) detected. LAN Only & Port Forward require standard Wi-Fi LAN; use Playit.gg instead."
            } else {
                "Active Device IPv4 (Ethernet)" to null
            }

            ActiveNetworkTransport.VPN -> "Active Device IPv4 (VPN)" to
                "VPN tunnel active. LAN Only & Port Forward require direct Wi-Fi LAN without VPN routing; disable VPN or use Playit.gg."

            ActiveNetworkTransport.OTHER -> if (info.isCgnatIpv4) {
                "Active Device IPv4 (Cellular)" to
                    "Carrier CGNAT (100.64.0.0/10) detected. LAN Only & Port Forward require Wi-Fi; use Playit.gg."
            } else {
                "Active Device IPv4 (Other)" to
                    "Non-Wi-Fi transport active. LAN Only & Port Forward require Wi-Fi."
            }

            ActiveNetworkTransport.NONE -> "Active Device IPv4" to
                "Not connected to Wi-Fi. LAN Only & Port Forward require an active Wi-Fi connection."
        }

        return ActiveNetworkPresentation(
            ipLabel = ipLabel,
            summaryLine = "$ipLabel: ${info.ipv4 ?: "Not connected"} • Port $port",
            advisoryNote = advisoryNote,
            isWifiLanReady = info.isWifiLanCapable,
        )
    }
}

fun interface LocalNetworkProvider {
    fun getActiveNetworkInfo(): ActiveNetworkInfo

    fun getActiveWifiIpv4(): String? {
        val info = getActiveNetworkInfo()
        return if (info.isWifiLanCapable) info.ipv4 else null
    }
}

class AndroidLocalNetworkProvider(
    private val context: Context,
) : LocalNetworkProvider {
    override fun getActiveNetworkInfo(): ActiveNetworkInfo {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return ActiveNetworkInfo(null, ActiveNetworkTransport.NONE)
        val network = runCatching { cm.activeNetwork }.getOrNull()
            ?: return ActiveNetworkInfo(null, ActiveNetworkTransport.NONE)
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
        val linkProps = runCatching { cm.getLinkProperties(network) }.getOrNull()
        val candidates = linkProps?.linkAddresses
            ?.map { it.address }
            ?.filterIsInstance<Inet4Address>()
            ?.filter { !it.isLoopbackAddress }
            .orEmpty()
        val preferred = candidates.firstOrNull { it.isSiteLocalAddress } ?: candidates.firstOrNull()
        val ipv4 = preferred?.hostAddress?.takeIf { NetherNetConfigValidator.isNumericIpv4(it) }
        val transport = when {
            caps == null && ipv4 == null -> ActiveNetworkTransport.NONE
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true -> ActiveNetworkTransport.VPN
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> ActiveNetworkTransport.WIFI
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> ActiveNetworkTransport.CELLULAR
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> ActiveNetworkTransport.ETHERNET
            else -> ActiveNetworkTransport.OTHER
        }
        return ActiveNetworkInfo(ipv4 = ipv4, transport = transport)
    }
}

data class LanIpDriftResult(
    val currentLanIp: String?,
    val previousLanIp: String?,
    val hasDrifted: Boolean,
    val activeNetwork: ActiveNetworkInfo = ActiveNetworkInfo(
        ipv4 = currentLanIp,
        transport = if (currentLanIp != null) ActiveNetworkTransport.WIFI else ActiveNetworkTransport.NONE,
    ),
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
    val activeNetwork: ActiveNetworkInfo = ActiveNetworkInfo(
        ipv4 = lanIp,
        transport = if (lanIp != null) ActiveNetworkTransport.WIFI else ActiveNetworkTransport.NONE,
    ),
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

    fun getActiveNetworkInfo(): ActiveNetworkInfo = localNetworkProvider.getActiveNetworkInfo()

    fun checkLanIpv4Drift(previousLanIp: String?): LanIpDriftResult {
        val info = localNetworkProvider.getActiveNetworkInfo()
        val wifiLanIp = if (info.isWifiLanCapable) info.ipv4 else null
        val drifted = !previousLanIp.isNullOrBlank() &&
            !wifiLanIp.isNullOrBlank() &&
            previousLanIp != wifiLanIp
        return LanIpDriftResult(
            currentLanIp = wifiLanIp,
            previousLanIp = previousLanIp,
            hasDrifted = drifted,
            activeNetwork = info,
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
        val activeNet = localNetworkProvider.getActiveNetworkInfo()
        val lanIp = activeNet.ipv4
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
                activeNetwork = activeNet,
            )
        } catch (t: Throwable) {
            call.cancel()
            if (t is CancellationException) throw t
            PublicReachabilityReport(
                publicIp = null,
                lanIp = lanIp,
                localJoinHealth = joinHealth,
                errorMessage = t.message ?: "Public IP check failed",
                activeNetwork = activeNet,
            )
        }
    }
}
