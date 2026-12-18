package com.ishikawamodz.bedrockhost.service

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class HostPriorityControllerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeDndController(
        var granted: Boolean = true,
        var currentFilter: Int = HostPriorityController.INTERRUPTION_FILTER_ALL,
    ) : DndPolicyController {
        val setHistory = mutableListOf<Int>()

        override fun isPolicyAccessGranted(): Boolean = granted
        override fun getCurrentInterruptionFilter(): Int = currentFilter
        override fun setInterruptionFilter(filter: Int): Boolean {
            if (!granted) return false
            currentFilter = filter
            setHistory += filter
            return true
        }
    }

    @Test
    fun `CpuCoreMaskCalculator computes exact masks for heterogeneous SoCs and null for symmetric topologies`() {
        // 4+4 (cores 0..3 little, 4..7 big) -> 0xf0
        val fourPlusFour = mapOf(
            0 to 1_800_000L, 1 to 1_800_000L, 2 to 1_800_000L, 3 to 1_800_000L,
            4 to 2_400_000L, 5 to 2_400_000L, 6 to 2_400_000L, 7 to 2_400_000L,
        )
        assertEquals("f0", CpuCoreMaskCalculator.calculateBigCoreHexMask(fourPlusFour))

        // 1+3+4 (cores 0..3 little, 4..6 mid, 7 prime) -> 0xf0
        val oneThreeFour = mapOf(
            0 to 1_800_000L, 1 to 1_800_000L, 2 to 1_800_000L, 3 to 1_800_000L,
            4 to 2_400_000L, 5 to 2_400_000L, 6 to 2_400_000L, 7 to 3_200_000L,
        )
        assertEquals("f0", CpuCoreMaskCalculator.calculateBigCoreHexMask(oneThreeFour))

        // 2+6 (cores 0..5 little, 6..7 big) -> null under default minBigCores = 4 so chunk workers keep all cores
        val twoPlusSix = mapOf(
            0 to 1_800_000L, 1 to 1_800_000L, 2 to 1_800_000L,
            3 to 1_800_000L, 4 to 1_800_000L, 5 to 1_800_000L,
            6 to 2_800_000L, 7 to 2_800_000L,
        )
        assertNull(CpuCoreMaskCalculator.calculateBigCoreHexMask(twoPlusSix))
        assertEquals("c0", CpuCoreMaskCalculator.calculateBigCoreHexMask(twoPlusSix, minBigCores = 2))

        // Symmetric (all 8 cores same frequency) -> null
        val symmetric = (0..7).associateWith { 2_000_000L }
        assertNull(CpuCoreMaskCalculator.calculateBigCoreHexMask(symmetric))

        // Empty or single core -> null
        assertNull(CpuCoreMaskCalculator.calculateBigCoreHexMask(emptyMap()))
        assertNull(CpuCoreMaskCalculator.calculateBigCoreHexMask(mapOf(0 to 2_000_000L)))
    }

    @Test
    fun `CpuCoreMaskCalculator readSysfsTopology skips symlinks and reads valid cpuinfo_max_freq files`() {
        val fakeSysCpu = tempFolder.newFolder("sys_cpu")
        for (cpu in 0..3) {
            File(fakeSysCpu, "cpu$cpu/cpufreq").apply { mkdirs() }
            File(fakeSysCpu, "cpu$cpu/cpufreq/cpuinfo_max_freq").writeText("1800000\n")
        }
        for (cpu in 4..7) {
            File(fakeSysCpu, "cpu$cpu/cpufreq").apply { mkdirs() }
            File(fakeSysCpu, "cpu$cpu/cpufreq/cpuinfo_max_freq").writeText("2600000\n")
        }
        // Symlinked core must be ignored
        val outside = tempFolder.newFile("outside_freq").apply { writeText("9999999\n") }
        File(fakeSysCpu, "cpu8/cpufreq").apply { mkdirs() }
        Files.createSymbolicLink(
            File(fakeSysCpu, "cpu8/cpufreq/cpuinfo_max_freq").toPath(),
            outside.toPath(),
        )

        val topology = CpuCoreMaskCalculator.readSysfsTopology(fakeSysCpu)
        assertEquals(8, topology.size)
        assertFalse(topology.containsKey(8))
        assertEquals("f0", CpuCoreMaskCalculator.calculateBigCoreHexMask(topology))
    }

    @Test
    fun `buildRootBoostScript validates PIDs and hex mask and emits expected priority commands`() {
        // Reject invalid PIDs and malformed masks
        assertTrue(runCatching { HostPriorityController.buildRootBoostScript(1L, 100L, "f0", false) }.isFailure)
        assertTrue(runCatching { HostPriorityController.buildRootBoostScript(100L, 0L, "f0", false) }.isFailure)
        assertTrue(runCatching { HostPriorityController.buildRootBoostScript(100L, 200L, "f0; rm -rf /", false) }.isFailure)
        assertTrue(runCatching { HostPriorityController.buildRootBoostScript(100L, 200L, "F0", false) }.isFailure)
        assertTrue(runCatching { HostPriorityController.buildRootBoostScript(100L, 200L, "", false) }.isFailure)
        assertTrue(runCatching { HostPriorityController.buildRootRevertScript(1L) }.isFailure)

        val scriptWithTrim = HostPriorityController.buildRootBoostScript(
            appPid = 4321L,
            rootChildPid = 5678L,
            bigCoreHexMask = "f0",
            trimBackgroundApps = true,
        )
        assertTrue(scriptWithTrim.contains("APP_PID=4321"))
        assertTrue(scriptWithTrim.contains("QUEUE=\"5678\""))
        assertTrue(scriptWithTrim.contains("renice -n -10 -p \$tid 2>/dev/null || true"))
        assertTrue(scriptWithTrim.contains("ionice -c 1 -n 0 -p \$pid 2>/dev/null || ionice -c 2 -n 0 -p \$pid 2>/dev/null || true"))
        assertTrue(scriptWithTrim.contains("taskset -p f0 \$tid 2>/dev/null || true"))
        assertTrue(scriptWithTrim.contains("echo -200 > /proc/\$pid/oom_score_adj 2>/dev/null || true"))
        assertTrue(scriptWithTrim.contains("echo -200 > /proc/\$APP_PID/oom_score_adj 2>/dev/null || true"))
        assertTrue(scriptWithTrim.contains("am kill-all 2>/dev/null || true"))

        val scriptNoMaskNoTrim = HostPriorityController.buildRootBoostScript(
            appPid = 4321L,
            rootChildPid = 5678L,
            bigCoreHexMask = null,
            trimBackgroundApps = false,
        )
        assertFalse(scriptNoMaskNoTrim.contains("taskset"))
        assertFalse(scriptNoMaskNoTrim.contains("am kill-all"))

        val revertScript = HostPriorityController.buildRootRevertScript(4321L)
        assertEquals("echo 0 > /proc/4321/oom_score_adj 2>/dev/null || true", revertScript)
    }

    @Test
    fun `Auto-DND activates from ALL, restores on deactivate, and preserves pre-existing user DND`() = runTest {
        val dnd = FakeDndController(
            granted = true,
            currentFilter = HostPriorityController.INTERRUPTION_FILTER_ALL,
        )
        val controller = HostPriorityController(
            dndPolicyController = dnd,
            rootCommandExecutor = { _, _ -> error("su must not be called when root boost disabled") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val console = ConsoleRingBuffer()

        val config = FocusPriorityConfig(
            focusPriorityModeEnabled = true,
            focusAutoDndEnabled = true,
            rootPriorityBoostEnabled = false,
        )

        val res = controller.activate(config, rootChildPid = 500L, consoleBuffer = console)
        assertTrue(res.dndActivated)
        assertEquals(HostPriorityController.INTERRUPTION_FILTER_PRIORITY, dnd.currentFilter)
        assertTrue(console.snapshot().any { it.text.contains("Auto-DND ON") })

        // Deactivate restores INTERRUPTION_FILTER_ALL
        controller.deactivate()
        assertEquals(HostPriorityController.INTERRUPTION_FILTER_ALL, dnd.currentFilter)

        // Second deactivate is a no-op
        val historyCountBefore = dnd.setHistory.size
        controller.deactivate()
        assertEquals(historyCountBefore, dnd.setHistory.size)

        // Pre-existing user-enabled DND must NEVER be overwritten or cleared on deactivate
        val userDnd = FakeDndController(
            granted = true,
            currentFilter = HostPriorityController.INTERRUPTION_FILTER_PRIORITY,
        )
        val controller2 = HostPriorityController(
            dndPolicyController = userDnd,
            rootCommandExecutor = { _, _ -> error("su unused") },
            ioDispatcher = Dispatchers.Unconfined,
        )
        val res2 = controller2.activate(config, rootChildPid = 501L)
        assertFalse(res2.dndActivated)
        assertEquals("DND already active", res2.dndSkippedReason)
        assertTrue(userDnd.setHistory.isEmpty())

        controller2.deactivate()
        assertEquals(HostPriorityController.INTERRUPTION_FILTER_PRIORITY, userDnd.currentFilter)
        assertTrue(userDnd.setHistory.isEmpty())
    }

    @Test
    fun `root boost executes script, skips am kill-all on second pass, dispatches detached revert on deactivate, and handles denial gracefully`() =
        runTest {
            val dnd = FakeDndController(granted = false)
            val executedScripts = mutableListOf<String>()
            val controller = HostPriorityController(
                dndPolicyController = dnd,
                rootCommandExecutor = { script, _ ->
                    executedScripts += script
                    if (script == "id") {
                        RootCommandResult(0, "uid=0(root) gid=0(root)\n", "")
                    } else {
                        RootCommandResult(0, "", "")
                    }
                },
                cpuTopologyReader = {
                    mapOf(
                        0 to 1_800_000L, 1 to 1_800_000L, 2 to 1_800_000L, 3 to 1_800_000L,
                        4 to 2_500_000L, 5 to 2_500_000L, 6 to 2_500_000L, 7 to 2_500_000L,
                    )
                },
                appPidProvider = { 2000L },
                ioDispatcher = Dispatchers.Unconfined,
            )

            assertTrue(controller.probeRootAccess())

            val config = FocusPriorityConfig(
                focusPriorityModeEnabled = true,
                focusAutoDndEnabled = false,
                rootPriorityBoostEnabled = true,
                rootPinBigCoresEnabled = true,
                rootTrimBackgroundAppsEnabled = true,
            )
            val console = ConsoleRingBuffer()

            val pass1 = controller.activate(config, rootChildPid = 3000L, consoleBuffer = console, isSecondPass = false)
            assertTrue(pass1.rootBoostApplied)
            assertEquals("f0", pass1.rootBigCoreMask)
            assertTrue(pass1.rootTrimmedBackgroundApps)
            assertTrue(executedScripts.last().contains("am kill-all"))
            assertTrue(console.snapshot().any { it.text.contains("Root priority boost applied") })

            // Second pass refreshes worker threads WITHOUT re-running am kill-all
            val pass2 = controller.activate(config, rootChildPid = 3000L, consoleBuffer = console, isSecondPass = true)
            assertTrue(pass2.rootBoostApplied)
            assertFalse(pass2.rootTrimmedBackgroundApps)
            assertFalse(executedScripts.last().contains("am kill-all"))

            // Deactivate dispatches detached root revert restoring appPid oom_score_adj to 0
            controller.deactivate()
            assertEquals("echo 0 > /proc/2000/oom_score_adj 2>/dev/null || true", executedScripts.last())

            // Root denial is handled gracefully without throwing or dispatching revert
            val deniedScripts = mutableListOf<String>()
            val deniedController = HostPriorityController(
                dndPolicyController = dnd,
                rootCommandExecutor = { script, _ ->
                    deniedScripts += script
                    RootCommandResult(1, "", "Permission denied")
                },
                appPidProvider = { 2001L },
                ioDispatcher = Dispatchers.Unconfined,
            )
            assertFalse(deniedController.probeRootAccess())
            val deniedConsole = ConsoleRingBuffer()
            val deniedRes = deniedController.activate(config, rootChildPid = 3001L, consoleBuffer = deniedConsole)
            assertFalse(deniedRes.rootBoostApplied)
            assertTrue(deniedRes.rootSkippedReason?.contains("Root denied/unavailable") == true)
            assertTrue(deniedConsole.snapshot().any { it.text.contains("Root denied/unavailable") })

            val countBeforeDeactivate = deniedScripts.size
            deniedController.deactivate()
            assertEquals(countBeforeDeactivate, deniedScripts.size)
        }

    @Test
    fun `buildGovernorLockScript and buildGovernorRestoreScript are dynamic, idempotent, and restore governor before scaling_min_freq`() =
        runTest {
            val markerFile = File(tempFolder.newFolder("gov-cache"), "governor_restore.txt")

            // Reject invalid / relative / traversal marker paths
            assertTrue(runCatching { HostPriorityController.buildGovernorLockScript("relative.txt") }.isFailure)
            assertTrue(runCatching { HostPriorityController.buildGovernorLockScript("/tmp/../etc/x") }.isFailure)
            assertTrue(runCatching { HostPriorityController.buildGovernorRestoreScript("") }.isFailure)

            val lockScript = HostPriorityController.buildGovernorLockScript(markerFile.absolutePath)
            assertTrue(lockScript.contains("/sys/devices/system/cpu/cpufreq/policy*"))
            assertFalse("Must never hardcode policy0", lockScript.contains("policy0"))
            assertFalse("Must never hardcode policy4", lockScript.contains("policy4"))
            assertFalse("Must never hardcode policy6", lockScript.contains("policy6"))
            assertTrue("Must guard marker creation idempotently", lockScript.contains("if [ ! -f \"\$MARKER\" ]; then"))
            assertTrue(lockScript.contains("echo performance > \"\$POLICY/scaling_governor\""))
            assertTrue(lockScript.contains("scaling_max_freq"))
            assertTrue(lockScript.contains("scaling_min_freq"))

            val restoreScript = HostPriorityController.buildGovernorRestoreScript(markerFile.absolutePath)
            assertTrue(restoreScript.contains("if [ -f \"\$MARKER\" ]; then"))
            assertTrue(restoreScript.contains("schedutil"))
            val govIdx = restoreScript.indexOf("scaling_governor")
            val minFreqIdx = restoreScript.indexOf("scaling_min_freq")
            assertTrue("scaling_governor must be restored BEFORE scaling_min_freq", govIdx in 0 until minFreqIdx)
            assertTrue(restoreScript.contains("rm -f \"\$MARKER\""))

            if (File("/bin/sh").canExecute()) {
                assertEquals(0, ProcessBuilder("/bin/sh", "-n", "-c", lockScript).start().waitFor())
                assertEquals(0, ProcessBuilder("/bin/sh", "-n", "-c", restoreScript).start().waitFor())
            }

            // Lifecycle: activate locks on first pass, skips on second pass, deactivate restores
            val dnd = FakeDndController(granted = false)
            val scripts = mutableListOf<String>()
            val controller = HostPriorityController(
                dndPolicyController = dnd,
                rootCommandExecutor = { script, _ ->
                    scripts += script
                    RootCommandResult(0, "", "")
                },
                cpuTopologyReader = {
                    mapOf(
                        0 to 1_800_000L, 1 to 1_800_000L, 2 to 1_800_000L, 3 to 1_800_000L,
                        4 to 2_500_000L, 5 to 2_500_000L, 6 to 2_500_000L, 7 to 2_500_000L,
                    )
                },
                appPidProvider = { 4444L },
                ioDispatcher = Dispatchers.Unconfined,
                governorRestoreFile = markerFile,
            )

            val config = FocusPriorityConfig(
                focusPriorityModeEnabled = true,
                rootPriorityBoostEnabled = true,
                rootPinBigCoresEnabled = true,
                rootPerformanceGovernorEnabled = true,
            )
            val console = ConsoleRingBuffer()

            val pass1 = controller.activate(config, rootChildPid = 5555L, consoleBuffer = console, isSecondPass = false)
            assertTrue(pass1.rootBoostApplied)
            assertTrue(pass1.rootGovernorLocked)
            assertTrue(scripts.any { it.contains("echo performance >") })
            assertTrue(console.snapshot().any { it.text.contains("gov=performance") })

            val scriptsCountAfterPass1 = scripts.size
            val pass2 = controller.activate(config, rootChildPid = 5555L, consoleBuffer = console, isSecondPass = true)
            assertTrue(pass2.rootBoostApplied)
            assertFalse("Second pass must skip re-locking governor", pass2.rootGovernorLocked)
            // Only the boost script runs on pass 2, NOT a second governor lock script
            assertEquals(scriptsCountAfterPass1 + 1, scripts.size)
            assertFalse(scripts.last().contains("echo performance >"))

            controller.deactivate()
            assertTrue(scripts.any { it.contains("echo 0 > /proc/4444/oom_score_adj") })
            assertTrue(scripts.any { it.contains("rm -f \"\$MARKER\"") && it.contains("schedutil") })

            // Crash recovery: leftover marker file on disk triggers restore on deactivate even without prior activate()
            val leftoverMarker = File(tempFolder.newFolder("gov-recover"), "governor_restore.txt").apply {
                writeText("/sys/devices/system/cpu/cpufreq/policy0|schedutil|300000\n")
            }
            val recoveryScripts = mutableListOf<String>()
            val recoveryController = HostPriorityController(
                dndPolicyController = dnd,
                rootCommandExecutor = { script, _ ->
                    recoveryScripts += script
                    RootCommandResult(0, "", "")
                },
                ioDispatcher = Dispatchers.Unconfined,
                governorRestoreFile = leftoverMarker,
            )
            recoveryController.deactivate()
            assertEquals(1, recoveryScripts.size)
            assertTrue(recoveryScripts.single().contains("scaling_governor"))
        }

    @Test
    fun `governor lock activates and restores cleanly even when rootPriorityBoostEnabled is false`() = runTest {
        val markerFile = File(tempFolder.newFolder("gov-standalone"), "governor_restore.txt")
        val scripts = mutableListOf<String>()
        val controller = HostPriorityController(
            dndPolicyController = FakeDndController(granted = false),
            rootCommandExecutor = { script, _ ->
                scripts += script
                RootCommandResult(0, "", "")
            },
            appPidProvider = { 4445L },
            ioDispatcher = Dispatchers.Unconfined,
            governorRestoreFile = markerFile,
        )
        val console = ConsoleRingBuffer()
        val config = FocusPriorityConfig(
            focusPriorityModeEnabled = true,
            focusAutoDndEnabled = false,
            rootPriorityBoostEnabled = false,
            rootPerformanceGovernorEnabled = true,
        )

        val result = controller.activate(config, rootChildPid = 5556L, consoleBuffer = console, isSecondPass = false)
        assertFalse(result.rootBoostApplied)
        assertTrue(result.rootGovernorLocked)
        assertEquals(1, scripts.size)
        assertTrue(scripts.single().contains("echo performance >"))
        assertFalse("Must not run renice/ionice boost script", scripts.single().contains("renice"))
        assertTrue(console.snapshot().any { it.text.contains("gov=performance") })

        // Deactivate restores governor cleanly even though appliedRootAppPid is null
        controller.deactivate()
        assertEquals(2, scripts.size)
        assertTrue(scripts.last().contains("scaling_governor"))
        assertTrue(scripts.last().contains("rm -f \"\$MARKER\""))
        assertFalse("Must not write oom_score_adj when root boost was never applied", scripts.last().contains("oom_score_adj"))
    }
}
