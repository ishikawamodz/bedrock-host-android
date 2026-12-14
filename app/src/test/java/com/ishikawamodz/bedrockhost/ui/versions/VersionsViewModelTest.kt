package com.ishikawamodz.bedrockhost.ui.versions

import com.ishikawamodz.bedrockhost.bds.BdsHttpClient
import com.ishikawamodz.bedrockhost.bds.BdsReleaseChannel
import com.ishikawamodz.bedrockhost.bds.BdsReleaseInfo
import com.ishikawamodz.bedrockhost.bds.BdsVersionManager
import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.core.model.ServerState
import com.ishikawamodz.bedrockhost.core.model.ServerType
import com.ishikawamodz.bedrockhost.data.InMemoryHostStateStore
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.JvmPosixOps
import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import com.ishikawamodz.bedrockhost.runtime.ServerEngineAdapter
import com.ishikawamodz.bedrockhost.runtime.ServerLogLine
import com.ishikawamodz.bedrockhost.runtime.ServerStartRequest
import com.ishikawamodz.bedrockhost.service.ServerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream

@OptIn(ExperimentalCoroutinesApi::class)
class VersionsViewModelTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildZip(file: File, entries: List<Pair<String, ByteArray>>): File {
        ZipArchiveOutputStream(FileOutputStream(file)).use { zos ->
            for ((name, data) in entries) {
                val entry = ZipArchiveEntry(name)
                entry.size = data.size.toLong()
                entry.unixMode = if (name == "bedrock_server") 493 else 420
                zos.putArchiveEntry(entry)
                if (!name.endsWith("/")) {
                    zos.write(data)
                }
                zos.closeArchiveEntry()
            }
        }
        return file
    }

    @Test
    fun `evaluateBdsUpdateStatus distinguishes outdated, up to date, unknown, and uninstalled`() {
        assertEquals(BdsUpdateStatus.NOT_INSTALLED, evaluateBdsUpdateStatus(null, "1.26.70.3"))
        assertEquals(BdsUpdateStatus.NOT_INSTALLED, evaluateBdsUpdateStatus("  ", "1.26.70.3"))
        assertEquals(BdsUpdateStatus.UNKNOWN_INSTALLED, evaluateBdsUpdateStatus("installed", "1.26.70.3"))
        assertEquals(BdsUpdateStatus.UPDATE_AVAILABLE, evaluateBdsUpdateStatus("1.26.60.3", "1.26.70.3"))
        assertEquals(BdsUpdateStatus.UP_TO_DATE, evaluateBdsUpdateStatus("1.26.70.3", "1.26.70.3"))
        assertEquals(BdsUpdateStatus.UP_TO_DATE, evaluateBdsUpdateStatus("1.26.80.1", "1.26.70.3"))
    }

    @Test
    fun `VersionsViewModel syncs fresh install ports and resets state across server switches`() = runTest {
        val serversRoot = tempFolder.newFolder("versions-srv")
        val cacheDir = tempFolder.newFolder("versions-cache")
        val repo = ServerRepository(
            store = InMemoryHostStateStore(),
            serversRootDir = serversRoot,
            nowEpochMs = { 1_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val srv1 = repo.ensureDefaultServerIfEmpty().selectedServer!!
        val srv2 = repo.createServer("Skyblock Hub", ipv4Port = 24400, ipv6Port = 24401).getOrThrow()
        repo.selectServer(srv1.id)

        val bdsZip = buildZip(
            tempFolder.newFile("bds-vm-test.zip"),
            listOf(
                "bedrock_server" to "elf-bin".toByteArray(),
                "server.properties" to "server-name=Dedicated Server\nserver-port=19132\nserver-portv6=19133\n".toByteArray(),
            ),
        )
        val linksJson = """
            {
              "result": {
                "links": [
                  {
                    "downloadType": "serverBedrockLinux",
                    "downloadUrl": "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.70.3.zip"
                  },
                  {
                    "downloadType": "serverBedrockPreviewLinux",
                    "downloadUrl": "https://www.minecraft.net/bedrockdedicatedserver/bin-linux-preview/bedrock-server-1.26.80.20.zip"
                  }
                ]
              }
            }
        """.trimIndent()
        val versionsJson = """
            {
              "linux": {
                "stable": "1.26.70.3",
                "preview": "1.26.80.20",
                "versions": ["1.26.60.3", "1.26.70.3"],
                "preview_versions": ["1.26.80.20"]
              }
            }
        """.trimIndent()

        val httpClient = object : BdsHttpClient {
            override suspend fun fetchText(url: String): String {
                return if (url.contains("links")) linksJson else versionsJson
            }

            override suspend fun downloadToFile(
                url: String,
                destinationFile: File,
                onProgress: ((Long, Long?) -> Unit)?,
            ) {
                bdsZip.copyTo(destinationFile, overwrite = true)
                onProgress?.invoke(destinationFile.length(), destinationFile.length())
            }
        }

        val fakeAdapter = object : ServerEngineAdapter {
            override val serverType = ServerType.BEDROCK_VANILLA
            override val state = MutableStateFlow<ServerState>(ServerState.Stopped)
            override val logLines = MutableSharedFlow<ServerLogLine>()
            override suspend fun start(request: ServerStartRequest) = Result.success(Unit)
            override suspend fun stop(gracefulTimeoutMs: Long) = Result.success(Unit)
            override suspend fun sendCommand(rawCommand: String) = Result.success(Unit)
            override suspend fun updateConfig(serverDirectoryPath: String, patch: ServerConfigPatch) =
                Result.success(Unit)
            override fun isLiveLockedPath(relativePath: String) = false
        }
        val manager = ServerManager(adapter = fakeAdapter, box64CacheDir = cacheDir, ioDispatcher = Dispatchers.Unconfined)
        val bdsManager = BdsVersionManager(
            httpClient = httpClient,
            posixOps = JvmPosixOps(),
            ioDispatcher = Dispatchers.Unconfined,
        )
        val vm = VersionsViewModel(
            serverRepository = repo,
            serverManager = manager,
            bdsVersionManager = bdsManager,
            box64CacheDir = cacheDir,
        )

        val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
        vm.refresh(forceCatalogRefresh = true)
        advanceUntilIdle()

        // Switch server 2 and install release — fresh server.properties gets Skyblock Hub + 24400/24401
        repo.selectServer(srv2.id)
        vm.refresh(forceCatalogRefresh = false)
        advanceUntilIdle()

        vm.selectPickerVersion("1.26.60.3")
        assertEquals("1.26.60.3", vm.uiState.value.selectedPickerVersion)

        val release = BdsReleaseInfo(
            version = "1.26.60.3",
            channel = BdsReleaseChannel.STABLE,
            downloadUrl = "https://www.minecraft.net/bedrockdedicatedserver/bin-linux/bedrock-server-1.26.60.3.zip",
        )
        vm.installOrUpgrade(release)
        advanceUntilIdle()

        assertEquals("1.26.60.3", vm.uiState.value.installedVersion)
        assertTrue(vm.uiState.value.isUpdateAvailable)
        assertEquals(BdsUpdateStatus.UPDATE_AVAILABLE, vm.uiState.value.updateStatus)

        val props = ServerPropertiesStore.readFile(File(repo.serverDirectory(srv2.id), "server.properties"))
        assertEquals("Skyblock Hub", props["server-name"])
        assertEquals("24400", props["server-port"])
        assertEquals("24401", props["server-portv6"])

        // Switch back to srv1 -> picker selection, upgrade result, and installedVersion reset cleanly
        repo.selectServer(srv1.id)
        advanceUntilIdle()
        assertNull(vm.uiState.value.lastUpgradeResult)
        assertNull(vm.uiState.value.selectedPickerVersion)
        assertFalse(vm.uiState.value.isUpdateAvailable)

        collectJob.cancel()
        manager.shutdown()
    }
}
