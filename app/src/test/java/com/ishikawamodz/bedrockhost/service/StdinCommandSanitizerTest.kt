package com.ishikawamodz.bedrockhost.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class StdinCommandSanitizerTest {

    @Test
    fun `rejects newlines, carriage returns, NUL, ANSI escapes, unicode separators, and oversized payloads`() {
        val rejectedPayloads = listOf(
            "say hi\nstop",
            "say hi\rstop",
            "say\u0000hi",
            "\u001b[2Jclear",
            "say hi\u2028stop",
            "say hi\u2029stop",
            "   \t  ",
            "",
            "a".repeat(10 * 1024),
            "a".repeat(StdinCommandSanitizer.MAX_COMMAND_LENGTH + 1),
        )

        for (payload in rejectedPayloads) {
            val result = StdinCommandSanitizer.sanitize(payload)
            assertTrue("Expected rejection for payload: ${payload.take(32)}", result.isFailure)
            assertTrue(result.exceptionOrNull() is InvalidCommandException)
        }
    }

    @Test
    fun `accepts trimmed single-line command up to 512 chars and writes UTF-8 with newline`() {
        val maxCmd = "say " + "x".repeat(StdinCommandSanitizer.MAX_COMMAND_LENGTH - 4)
        assertEquals(StdinCommandSanitizer.MAX_COMMAND_LENGTH, maxCmd.length)
        assertEquals(maxCmd, StdinCommandSanitizer.sanitize("  $maxCmd  ").getOrThrow())

        val out = ByteArrayOutputStream()
        val res = StdinCommandSanitizer.writeSanitizedCommand(out, "  say hello world  ")
        assertTrue(res.isSuccess)
        assertEquals("say hello world\n", out.toString(StandardCharsets.UTF_8.name()))
    }

    @Test
    fun `validates and quotes templated player names strictly`() {
        assertEquals("Steve", StdinCommandSanitizer.formatPlayerArgument("Steve").getOrThrow())
        assertEquals(
            "\"Player One\"",
            StdinCommandSanitizer.formatPlayerArgument("Player One").getOrThrow(),
        )
        assertEquals(
            "kick \"Player One\" AFK",
            StdinCommandSanitizer.buildTemplatedCommand("kick", "Player One", listOf("AFK")).getOrThrow(),
        )

        assertTrue(StdinCommandSanitizer.validatePlayerName("bad\nname").isFailure)
        assertTrue(StdinCommandSanitizer.validatePlayerName("bad;name").isFailure)
        assertTrue(StdinCommandSanitizer.validatePlayerName(" leading").isFailure)
        assertTrue(StdinCommandSanitizer.validatePlayerName("a".repeat(33)).isFailure)
    }
}
