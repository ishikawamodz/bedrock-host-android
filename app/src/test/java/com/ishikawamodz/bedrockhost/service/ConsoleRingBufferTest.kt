package com.ishikawamodz.bedrockhost.service

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConsoleRingBufferTest {

    @Test
    fun `evicts oldest lines beyond 2000 capacity and does zero snapshot copies when unobserved`() {
        val ring = ConsoleRingBuffer()
        for (i in 1..2_250) {
            ring.append("Line $i")
        }

        assertEquals(2_000, ring.size())
        assertEquals(0, ring.snapshotCopyCount)

        val lines = ring.snapshot()
        assertEquals(2_000, lines.size)
        assertEquals("Line 251", lines.first().text)
        assertEquals("Line 2250", lines.last().text)
    }

    @Test
    fun `parses BDS startup, signaling, player join leave, and scripting signals in O(1)`() {
        val ring = ConsoleRingBuffer()

        ring.append("[INFO] Starting Server")
        assertFalse(ring.signals.value.serverStarted)

        ring.append("[INFO] Server started.")
        assertTrue(ring.signals.value.serverStarted)

        ring.append("[INFO] Accepting clients on 0.0.0.0:19132")
        assertTrue(ring.signals.value.acceptingClients)

        ring.append("[INFO] Signed in to signaling service successfully")
        assertTrue(ring.signals.value.signalingSignedIn)

        ring.append("[INFO] Player connected: Alex Smith, xuid: 253541234567")
        ring.append("[INFO] Player connected: Steve, xuid: 253547654321")
        assertEquals(setOf("Alex Smith", "Steve"), ring.signals.value.connectedPlayers)

        ring.append("[Scripting] Loaded custom script pack")
        ring.append("[Scripting] Script tick stable")
        assertEquals(2, ring.signals.value.scriptingLineCount)

        ring.append("[INFO] Player disconnected: Alex Smith, xuid: 253541234567")
        assertEquals(setOf("Steve"), ring.signals.value.connectedPlayers)
    }

    @Test
    fun `observeSnapshots emits throttled snapshots only while collected`() = runTest {
        val ring = ConsoleRingBuffer()
        ring.append("Boot line")

        val emitted = mutableListOf<List<ConsoleLine>>()
        val collectorJob = launch {
            ring.observeSnapshots(throttleMs = 50L)
                .take(2)
                .collect { emitted += it }
        }
        kotlinx.coroutines.yield()
        assertEquals(1, emitted.size)
        assertEquals("Boot line", emitted.first().single().text)

        ring.append("Burst 1")
        ring.append("Burst 2")
        ring.append("Burst 3")
        kotlinx.coroutines.delay(100L)
        collectorJob.join()

        assertEquals(2, emitted.size)
        assertEquals(4, emitted.last().size)
        assertEquals("Burst 3", emitted.last().last().text)
    }

    @Test
    fun `sequenceId stays monotonic across reset, Scripting cannot spoof lifecycle or players, and Host tag works`() {
        val ring = ConsoleRingBuffer()
        ring.append("[INFO] Line 1")
        val seq1 = ring.snapshot().last().sequenceId

        ring.reset()
        ring.append("[INFO] Line after reset")
        val seq2 = ring.snapshot().single().sequenceId
        assertTrue("Sequence ID must keep incrementing across reset()", seq2 > seq1)

        // [Scripting] containing server started or player connected must NOT spoof signals
        ring.append("[Scripting] Server started.")
        ring.append("[Scripting] Player connected: FakePlayer, xuid: 999999")
        ring.append("[Scripting] Signed in to signaling service successfully")
        ring.append("[Scripting] Accepting clients on 0.0.0.0:19132")
        val afterScript = ring.signals.value
        assertFalse(afterScript.serverStarted)
        assertFalse(afterScript.acceptingClients)
        assertFalse(afterScript.signalingSignedIn)
        assertTrue(afterScript.connectedPlayers.isEmpty())
        assertEquals(4, afterScript.scriptingLineCount)
        assertTrue(ring.snapshot().drop(1).all { it.tag == ConsoleLineTag.SCRIPTING })

        // Non-error [Host] -> HOST, error stream -> ERROR
        ring.append("[Host] Launching PRoot + Box64...", isErrorStream = false)
        ring.append("[Host] Fatal failure", isErrorStream = true)
        val snap = ring.snapshot()
        assertEquals(ConsoleLineTag.HOST, snap[snap.size - 2].tag)
        assertEquals(ConsoleLineTag.ERROR, snap.last().tag)
    }
}
