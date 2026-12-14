package com.ishikawamodz.bedrockhost.bds

import com.ishikawamodz.bedrockhost.runtime.AndroidPosixOps
import com.ishikawamodz.bedrockhost.runtime.ArchiveExtractor
import com.ishikawamodz.bedrockhost.runtime.ArtifactManifest
import com.ishikawamodz.bedrockhost.runtime.PosixOps
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.internal.http2.StreamResetException
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

interface BdsHttpClient {
    suspend fun fetchText(url: String): String
    suspend fun downloadToFile(
        url: String,
        destinationFile: File,
        onProgress: ((bytesRead: Long, totalBytes: Long?) -> Unit)? = null,
    )
}

/**
 * Akamai-safe OkHttp client sending custom non-default User-Agent + Accept-Language
 * headers on `www.minecraft.net` and retrying automatically over HTTP/1.1 if an HTTP/2
 * stream reset occurs.
 */
class OkHttpBdsHttpClient(
    private val baseClient: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BdsHttpClient {

    companion object {
        const val CUSTOM_USER_AGENT = "bedrock-host-android/1.0"
        const val ACCEPT_LANGUAGE = "en-US,en;q=0.9"
    }

    private val http1FallbackClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()
    }

    override suspend fun fetchText(url: String): String = withContext(ioDispatcher) {
        val httpsUrl = ArtifactManifest.requireHttpsUrl(url)
        executeWithHttp1Fallback(httpsUrl) { client ->
            val call = client.newCall(buildRequest(httpsUrl))
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} fetching $httpsUrl")
                    }
                    response.body.string()
                }
            } catch (t: Throwable) {
                call.cancel()
                if (t is CancellationException) throw t
                throw t
            }
        }
    }

    override suspend fun downloadToFile(
        url: String,
        destinationFile: File,
        onProgress: ((bytesRead: Long, totalBytes: Long?) -> Unit)?,
    ) = withContext(ioDispatcher) {
        val httpsUrl = ArtifactManifest.requireHttpsUrl(url)
        executeWithHttp1Fallback(httpsUrl) { client ->
            val call = client.newCall(buildRequest(httpsUrl))
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} downloading $httpsUrl")
                    }
                    val body = response.body
                    val total = body.contentLength().takeIf { it > 0L }
                    val buffer = ByteArray(64 * 1024)
                    var readSoFar = 0L
                    FileOutputStream(destinationFile).use { out ->
                        body.byteStream().use { input ->
                            while (true) {
                                val read = input.read(buffer)
                                if (read < 0) break
                                if (read > 0) {
                                    out.write(buffer, 0, read)
                                    readSoFar += read
                                    onProgress?.invoke(readSoFar, total)
                                }
                            }
                        }
                        out.fd.sync()
                    }
                }
            } catch (t: Throwable) {
                call.cancel()
                if (t is CancellationException) throw t
                throw t
            }
        }
    }

    internal fun buildRequest(httpsUrl: String): Request {
        return Request.Builder()
            .url(httpsUrl)
            .header("User-Agent", CUSTOM_USER_AGENT)
            .header("Accept-Language", ACCEPT_LANGUAGE)
            .build()
    }

    private fun <T> executeWithHttp1Fallback(url: String, block: (OkHttpClient) -> T): T {
        return try {
            block(baseClient)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (isHttp2StreamReset(t)) {
                block(http1FallbackClient)
            } else {
                throw t
            }
        }
    }

    internal fun isHttp2StreamReset(t: Throwable): Boolean {
        var current: Throwable? = t
        while (current != null) {
            if (current is StreamResetException) return true
            val msg = current.message ?: ""
            if (msg.contains("stream was reset", ignoreCase = true) ||
                msg.contains("RST_STREAM", ignoreCase = true) ||
                msg.contains("PROTOCOL_ERROR", ignoreCase = true)
            ) {
                return true
            }
            current = current.cause
        }
        return false
    }
}

@Serializable
private data class MojangLinksEnvelope(
    val result: MojangLinksResult,
)

@Serializable
private data class MojangLinksResult(
    val links: List<MojangLinkEntry> = emptyList(),
)

@Serializable
private data class MojangLinkEntry(
    val downloadType: String,
    val downloadUrl: String,
)

@Serializable
private data class BedrockOssVersionsRoot(
    @SerialName("cdn_root") val cdnRoot: String = "https://www.minecraft.net/bedrockdedicatedserver",
    val linux: BedrockOssPlatformVersions? = null,
)

@Serializable
private data class BedrockOssPlatformVersions(
    val stable: String? = null,
    val preview: String? = null,
    val versions: List<String> = emptyList(),
    @SerialName("preview_versions") val previewVersions: List<String> = emptyList(),
)

/**
 * Manages Bedrock Dedicated Server version discovery (Mojang official links +
 * Bedrock-OSS/BDS-Versions), Akamai-safe ZIP download, Zip Slip–safe extraction,
 * and safe in-place upgrades preserving worlds, configs, keys, and packs.
 */
class BdsVersionManager(
    private val httpClient: BdsHttpClient,
    private val posixOps: PosixOps = AndroidPosixOps,
    private val nowEpochMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    companion object {
        const val MOJANG_LINKS_URL =
            "https://net-secondary.web.minecraft-services.net/api/v1.0/download/links"
        const val BEDROCK_OSS_VERSIONS_URL =
            "https://raw.githubusercontent.com/Bedrock-OSS/BDS-Versions/main/versions.json"
        const val DEFAULT_CDN_ROOT = "https://www.minecraft.net/bedrockdedicatedserver"
        const val VERSION_MARKER_FILE = ".bedrockhost-bds-version"

        val PRESERVED_ROOT_ENTRIES = setOf(
            "worlds",
            "config",
            "keys",
            "server.properties",
            "allowlist.json",
            "permissions.json",
            "behavior_packs",
            "resource_packs",
            "backups",
        )

        private val JSON = Json { ignoreUnknownKeys = true }
    }

    suspend fun fetchCatalog(): Result<BdsCatalog> = withContext(ioDispatcher) {
        val mojangResult = runCatching {
            parseMojangLinks(httpClient.fetchText(MOJANG_LINKS_URL))
        }.onFailure { if (it is CancellationException) throw it }

        val ossResult = runCatching {
            parseBedrockOssVersions(httpClient.fetchText(BEDROCK_OSS_VERSIONS_URL))
        }.onFailure { if (it is CancellationException) throw it }

        if (mojangResult.isFailure && ossResult.isFailure) {
            return@withContext Result.failure(
                mojangResult.exceptionOrNull()
                    ?: ossResult.exceptionOrNull()
                    ?: IOException("Failed to fetch BDS catalog"),
            )
        }

        val mojangPair = mojangResult.getOrNull()
        val ossCatalog = ossResult.getOrNull()
        val cdnRoot = ossCatalog?.cdnRoot ?: DEFAULT_CDN_ROOT

        val stableMap = linkedMapOf<String, BdsReleaseInfo>()
        ossCatalog?.stableVersions?.forEach { stableMap[it.version] = it }
        mojangPair?.first?.let { stableMap[it.version] = it }

        val previewMap = linkedMapOf<String, BdsReleaseInfo>()
        ossCatalog?.previewVersions?.forEach { previewMap[it.version] = it }
        mojangPair?.second?.let { previewMap[it.version] = it }

        val sortedStable = stableMap.values.sortedWith(
            compareByDescending<BdsReleaseInfo> { BdsVersion.parseOrNull(it.version) }
                .thenByDescending { it.version },
        )
        val sortedPreview = previewMap.values.sortedWith(
            compareByDescending<BdsReleaseInfo> { BdsVersion.parseOrNull(it.version) }
                .thenByDescending { it.version },
        )

        Result.success(
            BdsCatalog(
                cdnRoot = cdnRoot,
                latestStable = mojangPair?.first ?: ossCatalog?.latestStable ?: sortedStable.firstOrNull(),
                latestPreview = mojangPair?.second ?: ossCatalog?.latestPreview ?: sortedPreview.firstOrNull(),
                stableVersions = sortedStable,
                previewVersions = sortedPreview,
            ),
        )
    }

    internal fun parseMojangLinks(jsonText: String): Pair<BdsReleaseInfo?, BdsReleaseInfo?> {
        val envelope = JSON.decodeFromString<MojangLinksEnvelope>(jsonText)
        var stable: BdsReleaseInfo? = null
        var preview: BdsReleaseInfo? = null
        for (entry in envelope.result.links) {
            when (entry.downloadType) {
                "serverBedrockLinux" -> {
                    val url = ArtifactManifest.requireHttpsUrl(entry.downloadUrl)
                    val version = BdsVersion.parseFromUrl(url)?.raw ?: "latest"
                    stable = BdsReleaseInfo(
                        version = version,
                        channel = BdsReleaseChannel.STABLE,
                        downloadUrl = url,
                    )
                }
                "serverBedrockPreviewLinux" -> {
                    val url = ArtifactManifest.requireHttpsUrl(entry.downloadUrl)
                    val version = BdsVersion.parseFromUrl(url)?.raw ?: "preview"
                    preview = BdsReleaseInfo(
                        version = version,
                        channel = BdsReleaseChannel.PREVIEW,
                        downloadUrl = url,
                    )
                }
            }
        }
        return stable to preview
    }

    internal fun parseBedrockOssVersions(jsonText: String): BdsCatalog {
        val parsed = JSON.decodeFromString<BedrockOssVersionsRoot>(jsonText)
        val cdn = ArtifactManifest.requireHttpsUrl(parsed.cdnRoot).trimEnd('/')
        val linux = parsed.linux
            ?: return BdsCatalog(cdn, null, null, emptyList(), emptyList())

        val stableInfos = linux.versions.mapNotNull { ver ->
            val valid = BdsVersion.parseOrNull(ver) ?: return@mapNotNull null
            BdsReleaseInfo(
                version = valid.raw,
                channel = BdsReleaseChannel.STABLE,
                downloadUrl = "$cdn/bin-linux/bedrock-server-${valid.raw}.zip",
            )
        }
        val previewInfos = linux.previewVersions.mapNotNull { ver ->
            val valid = BdsVersion.parseOrNull(ver) ?: return@mapNotNull null
            BdsReleaseInfo(
                version = valid.raw,
                channel = BdsReleaseChannel.PREVIEW,
                downloadUrl = "$cdn/bin-linux-preview/bedrock-server-${valid.raw}.zip",
            )
        }

        val latestStable = linux.stable?.let { ver ->
            stableInfos.firstOrNull { it.version == ver } ?: BdsVersion.parseOrNull(ver)?.let {
                BdsReleaseInfo(
                    version = it.raw,
                    channel = BdsReleaseChannel.STABLE,
                    downloadUrl = "$cdn/bin-linux/bedrock-server-${it.raw}.zip",
                )
            }
        }
        val latestPreview = linux.preview?.let { ver ->
            previewInfos.firstOrNull { it.version == ver } ?: BdsVersion.parseOrNull(ver)?.let {
                BdsReleaseInfo(
                    version = it.raw,
                    channel = BdsReleaseChannel.PREVIEW,
                    downloadUrl = "$cdn/bin-linux-preview/bedrock-server-${it.raw}.zip",
                )
            }
        }

        return BdsCatalog(
            cdnRoot = cdn,
            latestStable = latestStable,
            latestPreview = latestPreview,
            stableVersions = stableInfos,
            previewVersions = previewInfos,
        )
    }

    suspend fun installOrUpgrade(
        downloadUrl: String,
        serverDir: File,
        box64CacheDir: File,
        expectedVersion: String? = null,
        onProgress: ((bytesRead: Long, totalBytes: Long?) -> Unit)? = null,
    ): Result<BdsUpgradeResult> = withContext(ioDispatcher) {
        val httpsUrl = ArtifactManifest.requireHttpsUrl(downloadUrl)
        val parentDir = serverDir.parentFile ?: File(".")
        parentDir.mkdirs()
        serverDir.mkdirs()

        val tempZip = File(parentDir, ".bds-download-${UUID.randomUUID()}.zip")
        val stagingExtract = File(parentDir, ".bds-stage-${UUID.randomUUID()}")

        try {
            httpClient.downloadToFile(httpsUrl, tempZip, onProgress)
            ArchiveExtractor.extractZip(
                archiveFile = tempZip,
                destDir = stagingExtract,
                posixOps = posixOps,
            )

            val backupZip = createWorldsPreUpgradeBackupIfNeeded(serverDir)
            val preserved = applyUpgradePreservingUserData(
                stagingDir = stagingExtract,
                serverDir = serverDir,
            )

            val bedrockBinary = File(serverDir, "bedrock_server")
            if (bedrockBinary.isFile) {
                posixOps.chmod(bedrockBinary.absolutePath, ArchiveExtractor.MODE_FILE_EXEC)
            }

            val resolvedVersion = expectedVersion ?: BdsVersion.parseFromUrl(httpsUrl)?.raw
            if (resolvedVersion != null) {
                File(serverDir, VERSION_MARKER_FILE).writeText(resolvedVersion + "\n")
            }

            val wipedCount = wipeBox64Cache(box64CacheDir)

            Result.success(
                BdsUpgradeResult(
                    serverDirectory = serverDir,
                    installedVersion = resolvedVersion,
                    backupArchive = backupZip,
                    wipedBox64CacheFiles = wipedCount,
                    preservedPaths = preserved,
                ),
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Result.failure(t)
        } finally {
            tempZip.delete()
            stagingExtract.deleteRecursively()
        }
    }

    private fun createWorldsPreUpgradeBackupIfNeeded(serverDir: File): File? {
        val worldsDir = File(serverDir, "worlds")
        if (!worldsDir.isDirectory || worldsDir.listFiles().isNullOrEmpty()) {
            return null
        }
        val backupsDir = File(serverDir, "backups").apply { mkdirs() }
        val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val timestamp = fmt.format(Date(nowEpochMs()))
        val backupFile = File(backupsDir, "pre-upgrade-$timestamp.zip")
        val tempBackup = File(backupsDir, "pre-upgrade-$timestamp.${UUID.randomUUID()}.zip.part")
        val canonicalWorlds = worldsDir.canonicalFile.toPath()

        try {
            ZipArchiveOutputStream(FileOutputStream(tempBackup)).use { zos ->
                worldsDir.walkTopDown()
                    .onEnter { dir -> !Files.isSymbolicLink(dir.toPath()) }
                    .forEach { entryFile ->
                        if (entryFile == worldsDir) return@forEach
                        val entryPath = entryFile.toPath()
                        if (Files.isSymbolicLink(entryPath)) return@forEach
                        val canonicalEntry = entryFile.canonicalFile.toPath()
                        if (!canonicalEntry.startsWith(canonicalWorlds)) return@forEach

                        val rel = canonicalWorlds.relativize(canonicalEntry).toString()
                            .replace('\\', '/')
                        val zipName = if (entryFile.isDirectory) "worlds/$rel/" else "worlds/$rel"
                        val zipEntry = ZipArchiveEntry(zipName)
                        if (entryFile.isFile) {
                            zipEntry.size = entryFile.length()
                        }
                        zos.putArchiveEntry(zipEntry)
                        if (entryFile.isFile) {
                            FileInputStream(entryFile).use { it.copyTo(zos) }
                        }
                        zos.closeArchiveEntry()
                    }
            }
            try {
                Files.move(
                    tempBackup.toPath(),
                    backupFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    tempBackup.toPath(),
                    backupFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            return backupFile
        } finally {
            tempBackup.delete()
        }
    }

    private fun applyUpgradePreservingUserData(
        stagingDir: File,
        serverDir: File,
    ): List<String> {
        val preserved = mutableListOf<String>()
        for (name in PRESERVED_ROOT_ENTRIES) {
            if (File(serverDir, name).exists()) {
                preserved += name
            }
        }

        // Remove stale non-preserved entries at root before copying new engine files.
        serverDir.listFiles()?.forEach { existingChild ->
            val name = existingChild.name
            if (name !in PRESERVED_ROOT_ENTRIES && name != VERSION_MARKER_FILE) {
                if (Files.isSymbolicLink(existingChild.toPath())) {
                    existingChild.delete()
                } else {
                    existingChild.deleteRecursively()
                }
            }
        }

        val canonicalServer = serverDir.canonicalFile
        stagingDir.listFiles()?.forEach { stagedChild ->
            val name = stagedChild.name
            val destChild = File(canonicalServer, name)
            if (name in PRESERVED_ROOT_ENTRIES && destChild.exists()) {
                // Strictly preserve user worlds, config, keys, properties, allowlist, permissions, packs, backups.
                return@forEach
            }
            copyDirectoryTreeSafely(stagedChild, destChild, posixOps)
        }
        return preserved
    }

    private fun copyDirectoryTreeSafely(source: File, dest: File, posixOps: PosixOps) {
        if (Files.isSymbolicLink(source.toPath())) return
        if (source.isDirectory) {
            dest.mkdirs()
            posixOps.chmod(dest.absolutePath, ArchiveExtractor.MODE_DIR)
            source.listFiles()?.forEach { child ->
                copyDirectoryTreeSafely(child, File(dest, child.name), posixOps)
            }
        } else if (Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            dest.parentFile?.mkdirs()
            Files.copy(
                source.toPath(),
                dest.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                LinkOption.NOFOLLOW_LINKS,
            )
            val mode = if (source.canExecute()) {
                ArchiveExtractor.MODE_FILE_EXEC
            } else {
                ArchiveExtractor.MODE_FILE_PLAIN
            }
            posixOps.chmod(dest.absolutePath, mode)
        }
    }

    private fun wipeBox64Cache(box64CacheDir: File): Int {
        if (!box64CacheDir.exists()) return 0
        var removed = 0
        box64CacheDir.listFiles()?.forEach { child ->
            if (Files.isSymbolicLink(child.toPath())) {
                if (child.delete()) removed += 1
            } else if (child.isFile) {
                if (child.delete()) removed += 1
            } else if (child.isDirectory) {
                val count = child.walkTopDown().count { it.isFile }
                if (child.deleteRecursively()) removed += count
            }
        }
        return removed
    }
}
