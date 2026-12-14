package com.ishikawamodz.bedrockhost.service

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.atomic.AtomicInteger

enum class ConsoleLineTag {
    GENERAL,
    HOST,
    SERVER_STARTED,
    ACCEPTING_CLIENTS,
    SIGNALING_READY,
    PLAYER_JOIN,
    PLAYER_LEAVE,
    SCRIPTING,
    ERROR,
}

data class ConsoleLine(
    val sequenceId: Long,
    val timestampEpochMs: Long,
    val text: String,
    val isErrorStream: Boolean = false,
    val tag: ConsoleLineTag = ConsoleLineTag.GENERAL,
)

data class ParsedLogSignals(
    val serverStarted: Boolean = false,
    val acceptingClients: Boolean = false,
    val signalingSignedIn: Boolean = false,
    val connectedPlayers: Set<String> = emptySet(),
    val connectedPlayerXuids: Map<String, String> = emptyMap(),
    val scriptingLineCount: Int = 0,
    val totalLinesSeen: Long = 0L,
)

/**
 * Thread-safe fixed-capacity (2,000-line) console ring buffer.
 *
 * Performs O(1) line parsing on append with zero UI snapshot copying when unobserved.
 * Collectors of [observeSnapshots] receive throttled (~150 ms) snapshots only while active.
 */
class ConsoleRingBuffer(
    private val capacity: Int = DEFAULT_CAPACITY,
) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    companion object {
        const val DEFAULT_CAPACITY = 2_000
        const val DEFAULT_THROTTLE_MS = 150L
        private val XUID_MARKER_REGEX = Regex("""xuid:\s*(\d+)""", RegexOption.IGNORE_CASE)
    }

    private val lock = Any()
    private val buffer = ArrayDeque<ConsoleLine>(capacity)
    private var nextSequenceId = 1L

    private val _signals = MutableStateFlow(ParsedLogSignals())
    val signals: StateFlow<ParsedLogSignals> = _signals.asStateFlow()

    private val activeObservers = AtomicInteger(0)
    private val _bufferVersion = MutableStateFlow(0L)

    // Exposed strictly for performance verification in tests
    internal var snapshotCopyCount: Int = 0
        private set

    fun append(
        text: String,
        isErrorStream: Boolean = false,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): ConsoleLine {
        val tag: ConsoleLineTag
        val line: ConsoleLine
        val updatedSignals: ParsedLogSignals
        synchronized(lock) {
            val prev = _signals.value
            tag = classifyLine(text, isErrorStream)
            line = ConsoleLine(
                sequenceId = nextSequenceId++,
                timestampEpochMs = timestampEpochMs,
                text = text,
                isErrorStream = isErrorStream,
                tag = tag,
            )
            if (buffer.size >= capacity) {
                buffer.removeFirst()
            }
            buffer.addLast(line)

            val updatedPlayers = when (tag) {
                ConsoleLineTag.PLAYER_JOIN -> {
                    val name = extractPlayerName(text, "Player connected:")
                    if (name != null) prev.connectedPlayers + name else prev.connectedPlayers
                }
                ConsoleLineTag.PLAYER_LEAVE -> {
                    val name = extractPlayerName(text, "Player disconnected:")
                    if (name != null) prev.connectedPlayers - name else prev.connectedPlayers
                }
                else -> prev.connectedPlayers
            }
            val updatedXuids = when (tag) {
                ConsoleLineTag.PLAYER_JOIN -> {
                    val name = extractPlayerName(text, "Player connected:")
                    val xuid = extractPlayerXuid(text)
                    if (name != null && xuid != null) {
                        prev.connectedPlayerXuids + (name to xuid)
                    } else {
                        prev.connectedPlayerXuids
                    }
                }
                ConsoleLineTag.PLAYER_LEAVE -> {
                    val name = extractPlayerName(text, "Player disconnected:")
                    if (name != null) prev.connectedPlayerXuids - name else prev.connectedPlayerXuids
                }
                else -> prev.connectedPlayerXuids
            }

            updatedSignals = ParsedLogSignals(
                serverStarted = prev.serverStarted || tag == ConsoleLineTag.SERVER_STARTED,
                acceptingClients = prev.acceptingClients || tag == ConsoleLineTag.ACCEPTING_CLIENTS,
                signalingSignedIn = prev.signalingSignedIn || tag == ConsoleLineTag.SIGNALING_READY,
                connectedPlayers = updatedPlayers,
                connectedPlayerXuids = updatedXuids,
                scriptingLineCount = prev.scriptingLineCount + if (tag == ConsoleLineTag.SCRIPTING) 1 else 0,
                totalLinesSeen = prev.totalLinesSeen + 1L,
            )
            _signals.value = updatedSignals
            _bufferVersion.value += 1L
        }
        return line
    }

    fun snapshot(): List<ConsoleLine> = synchronized(lock) {
        snapshotCopyCount += 1
        buffer.toList()
    }

    fun size(): Int = synchronized(lock) { buffer.size }

    fun reset() {
        synchronized(lock) {
            buffer.clear()
            _signals.value = ParsedLogSignals()
            _bufferVersion.value += 1L
        }
    }

    fun observeSnapshots(throttleMs: Long = DEFAULT_THROTTLE_MS): Flow<List<ConsoleLine>> = flow {
        activeObservers.incrementAndGet()
        try {
            var first = true
            _bufferVersion.collect {
                if (first) {
                    first = false
                } else if (throttleMs > 0L) {
                    delay(throttleMs)
                }
                emit(snapshot())
            }
        } finally {
            activeObservers.decrementAndGet()
        }
    }

    private fun classifyLine(line: String, isErrorStream: Boolean): ConsoleLineTag {
        return when {
            line.contains("[Scripting]", ignoreCase = false) -> ConsoleLineTag.SCRIPTING
            line.contains("Server started.", ignoreCase = true) -> ConsoleLineTag.SERVER_STARTED
            line.contains("Accepting clients", ignoreCase = true) -> ConsoleLineTag.ACCEPTING_CLIENTS
            line.contains("Signed in to signaling service successfully", ignoreCase = true) ->
                ConsoleLineTag.SIGNALING_READY
            line.contains("Player connected:", ignoreCase = true) -> ConsoleLineTag.PLAYER_JOIN
            line.contains("Player disconnected:", ignoreCase = true) -> ConsoleLineTag.PLAYER_LEAVE
            isErrorStream -> ConsoleLineTag.ERROR
            line.startsWith("[Host]") -> ConsoleLineTag.HOST
            else -> ConsoleLineTag.GENERAL
        }
    }

    private fun extractPlayerName(line: String, marker: String): String? {
        val idx = line.indexOf(marker, ignoreCase = true)
        if (idx < 0) return null
        val after = line.substring(idx + marker.length).trimStart()
        val commaIdx = after.indexOf(", xuid:", ignoreCase = true)
        val rawName = if (commaIdx >= 0) after.substring(0, commaIdx) else after
        return rawName.trim().takeIf { it.isNotEmpty() }
    }

    private fun extractPlayerXuid(line: String): String? {
        val match = XUID_MARKER_REGEX.find(line) ?: return null
        return match.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
    }
}
