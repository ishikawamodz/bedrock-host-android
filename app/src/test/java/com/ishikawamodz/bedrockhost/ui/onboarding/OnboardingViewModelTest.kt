package com.ishikawamodz.bedrockhost.ui.onboarding

import com.ishikawamodz.bedrockhost.bds.ServerPropertiesStore
import com.ishikawamodz.bedrockhost.data.HostStoreSnapshot
import com.ishikawamodz.bedrockhost.data.InMemoryHostStateStore
import com.ishikawamodz.bedrockhost.data.ServerRepository
import com.ishikawamodz.bedrockhost.runtime.RuntimeInstallState
import com.ishikawamodz.bedrockhost.ui.settings.OsSurvivalStatus
import com.ishikawamodz.bedrockhost.ui.settings.PpkCheckStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class OnboardingViewModelTest {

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

    private fun createRepo(
        initialSnapshot: HostStoreSnapshot = HostStoreSnapshot(),
    ): ServerRepository {
        return ServerRepository(
            store = InMemoryHostStateStore(initialSnapshot),
            serversRootDir = tempFolder.newFolder("servers-${System.nanoTime()}"),
            nowEpochMs = { 5_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `waits for initial gate resolution without flash and auto-completes when runtime is already ready`() =
        runTest {
            val repo = createRepo(HostStoreSnapshot(onboardingCompleted = false))
            val runtimeGate = CompletableDeferred<Boolean>()
            val vm = OnboardingViewModel(
                serverRepository = repo,
                runtimeInstallStateFlow = MutableStateFlow<RuntimeInstallState>(RuntimeInstallState.NotInstalled),
                checkRuntimeReady = { runtimeGate.await() },
                ensureRuntimeInstalled = { Result.success(Unit) },
                runRuntimeSelfCheck = { Result.failure(UnsupportedOperationException()) },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
            // Before gate resolves, hasResolvedInitialOnboardingGate is false and onboarding is not flashed
            assertFalse(vm.uiState.value.hasResolvedInitialOnboardingGate)
            assertFalse(vm.uiState.value.shouldShowOnboarding)

            val resolveJob = launch(testDispatcher) { vm.resolveInitialGate() }
            assertFalse(vm.uiState.value.hasResolvedInitialOnboardingGate)
            assertFalse(vm.uiState.value.shouldShowOnboarding)

            // Existing install has runtime ready -> auto-completes onboarding & skips wizard
            runtimeGate.complete(true)
            resolveJob.join()
            advanceUntilIdle()

            assertTrue(vm.uiState.value.hasResolvedInitialOnboardingGate)
            assertFalse(vm.uiState.value.shouldShowOnboarding)
            assertTrue(vm.uiState.value.isRuntimeReady)
            assertTrue(repo.snapshot.first().onboardingCompleted)

            collectJob.cancel()
        }

    @Test
    fun `stays active when runtime is not ready, advances steps cleanly, reflects live OsSurvival updates, and applies defaults on finish`() =
        runTest {
            val repo = createRepo(HostStoreSnapshot(onboardingCompleted = false))
            val vm = OnboardingViewModel(
                serverRepository = repo,
                runtimeInstallStateFlow = MutableStateFlow<RuntimeInstallState>(RuntimeInstallState.NotInstalled),
                checkRuntimeReady = { false },
                ensureRuntimeInstalled = { Result.success(Unit) },
                runRuntimeSelfCheck = { Result.failure(UnsupportedOperationException()) },
                cpuCoresProvider = { 8 },
                ioDispatcher = Dispatchers.Unconfined,
            )

            val collectJob = launch(testDispatcher) { vm.uiState.collect { } }
            val shouldShow = vm.resolveInitialGate()
            advanceUntilIdle()

            assertTrue(shouldShow)
            assertTrue(vm.uiState.value.hasResolvedInitialOnboardingGate)
            assertTrue(vm.uiState.value.shouldShowOnboarding)
            assertFalse(repo.snapshot.first().onboardingCompleted)
            assertEquals(OnboardingStep.WELCOME, vm.uiState.value.currentStep)

            // Advance through steps and test back navigation
            vm.nextStep()
            assertEquals(OnboardingStep.PERMISSIONS, vm.uiState.value.currentStep)

            // Live OsSurvivalChecker update reflected in state
            vm.updateSystemStatus(
                OsSurvivalStatus(
                    batteryUnrestricted = true,
                    notificationsEnabled = true,
                    ppkStatus = PpkCheckStatus.DISABLED_SAFE,
                    shizukuInstalled = false,
                ),
            )
            assertTrue(vm.uiState.value.osStatus.batteryUnrestricted)
            assertTrue(vm.uiState.value.osStatus.notificationsEnabled)
            assertEquals(3, vm.uiState.value.osStatus.passedVerifiableChecksCount)

            vm.nextStep()
            assertEquals(OnboardingStep.RUNTIME_AND_BDS, vm.uiState.value.currentStep)
            vm.previousStep()
            assertEquals(OnboardingStep.PERMISSIONS, vm.uiState.value.currentStep)
            vm.nextStep()
            vm.nextStep()
            assertEquals(OnboardingStep.DEFAULTS, vm.uiState.value.currentStep)

            // Prepare server.properties for Vanilla-Safe optimization on finish
            val selectedId = repo.snapshot.first().selectedServer!!.id
            val propsFile = File(repo.serverDirectory(selectedId), "server.properties")
            propsFile.writeText(
                "compression-algorithm=zlib\ncompression-threshold=1\nmax-threads=8\ncontent-log-file-enabled=true\n",
            )

            vm.setLeanHostModeEnabled(true)
            vm.setAutoOledOnServerStart(true)
            advanceUntilIdle()

            var completedCalled = false
            vm.finishOnboarding { completedCalled = true }
            advanceUntilIdle()

            assertTrue(completedCalled)
            assertFalse(vm.uiState.value.shouldShowOnboarding)
            val finalSnap = repo.snapshot.first()
            assertTrue(finalSnap.onboardingCompleted)
            assertTrue(finalSnap.leanHostModeEnabled)
            assertTrue(finalSnap.autoOledOnServerStart)

            // Vanilla-Safe optimization applied cleanly on Finish
            val savedProps = ServerPropertiesStore.readFile(propsFile)
            assertEquals("snappy", savedProps["compression-algorithm"])
            assertEquals("256", savedProps["compression-threshold"])
            assertEquals("4", savedProps["max-threads"])
            assertEquals("false", savedProps["content-log-file-enabled"])

            collectJob.cancel()
        }
}
