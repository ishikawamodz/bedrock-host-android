package com.ishikawamodz.bedrockhost.service

import java.io.OutputStream
import java.nio.charset.StandardCharsets

class InvalidCommandException(message: String) : IllegalArgumentException(message)

/**
 * Single shared validator for all BDS console stdin writes (`android-security-guard` §3).
 *
 * Rejects (never silently strips) line breaks (`\n`, `\r`), any ISO control character
 * (including `\u0000` and ANSI escape `\u001b`), and Unicode line/paragraph separators
 * (`\u2028`, `\u2029`). Enforces max 512 chars after trimming and writes UTF-8 `cmd + "\n"`.
 */
object StdinCommandSanitizer {
    const val MAX_COMMAND_LENGTH = 512
    private val PLAYER_NAME_REGEX = Regex("^[A-Za-z0-9 _-]{1,32}$")
    private val COMMAND_VERB_REGEX = Regex("^[A-Za-z][A-Za-z0-9_-]{0,31}$")

    fun sanitize(raw: String): Result<String> {
        for (i in raw.indices) {
            val c = raw[i]
            if (c == '\n' || c == '\r' || c.isISOControl() || c == '\u2028' || c == '\u2029') {
                return Result.failure(
                    InvalidCommandException(
                        "Console command contains forbidden control or separator character at index $i",
                    ),
                )
            }
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(InvalidCommandException("Console command must not be blank"))
        }
        if (trimmed.length > MAX_COMMAND_LENGTH) {
            return Result.failure(
                InvalidCommandException(
                    "Console command length (${trimmed.length}) exceeds max $MAX_COMMAND_LENGTH characters",
                ),
            )
        }
        return Result.success(trimmed)
    }

    fun formatLineBytes(raw: String): Result<ByteArray> {
        return sanitize(raw).map { clean ->
            (clean + "\n").toByteArray(StandardCharsets.UTF_8)
        }
    }

    fun writeSanitizedCommand(output: OutputStream, raw: String): Result<Unit> {
        val bytes = formatLineBytes(raw).getOrElse { return Result.failure(it) }
        return try {
            output.write(bytes)
            output.flush()
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun validatePlayerName(name: String): Result<String> {
        if (name != name.trim()) {
            return Result.failure(
                InvalidCommandException("Player name must not have leading or trailing whitespace"),
            )
        }
        if (!PLAYER_NAME_REGEX.matches(name)) {
            return Result.failure(
                InvalidCommandException("Player name must match ^[A-Za-z0-9 _-]{1,32}$"),
            )
        }
        return Result.success(name)
    }

    fun formatPlayerArgument(name: String): Result<String> {
        return validatePlayerName(name).map { valid ->
            if (valid.contains(' ')) "\"$valid\"" else valid
        }
    }

    fun buildTemplatedCommand(
        verb: String,
        playerName: String,
        extraArgs: List<String> = emptyList(),
    ): Result<String> {
        if (!COMMAND_VERB_REGEX.matches(verb)) {
            return Result.failure(InvalidCommandException("Invalid command verb: $verb"))
        }
        val playerArg = formatPlayerArgument(playerName).getOrElse { return Result.failure(it) }
        val full = buildString {
            append(verb).append(' ').append(playerArg)
            for (arg in extraArgs) {
                append(' ').append(arg)
            }
        }
        return sanitize(full)
    }
}
