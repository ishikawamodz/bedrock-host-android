package com.ishikawamodz.bedrockhost.bds

import com.ishikawamodz.bedrockhost.runtime.ServerConfigPatch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

sealed interface PropertyLine {
    data class CommentOrBlank(val rawLine: String) : PropertyLine
    data class Entry(
        val key: String,
        val value: String,
    ) : PropertyLine
}

data class PropertyDiffEntry(
    val key: String,
    val previousValue: String?,
    val newValue: String,
)

data class ServerPropertiesDocument(
    val lines: List<PropertyLine> = emptyList(),
    val trailingNewline: Boolean = true,
) {
    operator fun get(key: String): String? {
        return lines.filterIsInstance<PropertyLine.Entry>()
            .lastOrNull { it.key == key }
            ?.value
    }

    fun withProperty(key: String, value: String): ServerPropertiesDocument {
        require(key.isNotBlank() && !key.contains('=') && !key.contains('\n') && !key.contains('\r')) {
            "Invalid property key: $key"
        }
        require(!value.contains('\n') && !value.contains('\r')) {
            "Property value must be single-line: $key"
        }
        var replaced = false
        val updated = lines.map { line ->
            if (line is PropertyLine.Entry && line.key == key && !replaced) {
                replaced = true
                line.copy(value = value)
            } else if (line is PropertyLine.Entry && line.key == key) {
                null
            } else {
                line
            }
        }.filterNotNull().toMutableList()

        if (!replaced) {
            updated += PropertyLine.Entry(key = key, value = value)
        }
        return copy(lines = updated)
    }

    fun withoutProperty(key: String): ServerPropertiesDocument {
        val updated = lines.filterNot { it is PropertyLine.Entry && it.key == key }
        return copy(lines = updated)
    }

    fun withProperties(entries: Map<String, String>): ServerPropertiesDocument {
        var current = this
        for ((k, v) in entries) {
            current = current.withProperty(k, v)
        }
        return current
    }

    fun toMap(): Map<String, String> {
        val map = linkedMapOf<String, String>()
        for (line in lines) {
            if (line is PropertyLine.Entry) {
                map[line.key] = line.value
            }
        }
        return map
    }

    fun serialize(lineSeparator: String = "\n"): String {
        if (lines.isEmpty()) return ""
        val joined = lines.joinToString(separator = lineSeparator) { line ->
            when (line) {
                is PropertyLine.CommentOrBlank -> line.rawLine
                is PropertyLine.Entry -> "${line.key}=${line.value}"
            }
        }
        return if (trailingNewline) joined + lineSeparator else joined
    }
}

/**
 * Lossless `server.properties` parser/writer with opt-in Vanilla-Safe performance presets
 * returning exact property diffs.
 */
object ServerPropertiesStore {

    fun parse(content: String): ServerPropertiesDocument {
        if (content.isEmpty()) {
            return ServerPropertiesDocument(emptyList(), trailingNewline = true)
        }
        val normalized = content.replace("\r\n", "\n").replace("\r", "\n")
        val trailingNewline = normalized.endsWith("\n")
        val rawLines = if (trailingNewline) {
            normalized.dropLast(1).split('\n')
        } else {
            normalized.split('\n')
        }
        val parsed = rawLines.map { raw ->
            val trimmed = raw.trimStart()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                PropertyLine.CommentOrBlank(raw)
            } else {
                val eqIndex = raw.indexOf('=')
                val key = if (eqIndex > 0) raw.substring(0, eqIndex).trim() else ""
                if (eqIndex <= 0 || key.isEmpty()) {
                    PropertyLine.CommentOrBlank(raw)
                } else {
                    val value = raw.substring(eqIndex + 1)
                    PropertyLine.Entry(key = key, value = value)
                }
            }
        }
        return ServerPropertiesDocument(lines = parsed, trailingNewline = trailingNewline)
    }

    fun readFile(file: File): ServerPropertiesDocument {
        if (!file.isFile) {
            return ServerPropertiesDocument(emptyList(), trailingNewline = true)
        }
        return parse(file.readText(StandardCharsets.UTF_8))
    }

    fun writeAtomic(file: File, document: ServerPropertiesDocument) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tempFile = File(parent ?: File("."), "${file.name}.tmp.${UUID.randomUUID()}")
        try {
            val content = document.serialize()
            FileOutputStream(tempFile).use { fos ->
                fos.write(content.toByteArray(StandardCharsets.UTF_8))
                fos.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    tempFile.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            tempFile.delete()
        }
    }

    fun applyConfigPatch(serverDirectoryPath: String, patch: ServerConfigPatch): Result<Unit> {
        return try {
            val serverDir = File(serverDirectoryPath).canonicalFile
            val propsFile = File(serverDir, "server.properties")
            val updated = readFile(propsFile).withProperties(patch.entries)
            writeAtomic(propsFile, updated)
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun smartMaxThreads(cpuCores: Int): Int {
        return (cpuCores.coerceAtLeast(1) / 2).coerceIn(1, 4)
    }

    fun vanillaSafeRecommendations(cpuCores: Int): Map<String, String> = linkedMapOf(
        "compression-algorithm" to "snappy",
        "compression-threshold" to "256",
        "max-threads" to smartMaxThreads(cpuCores).toString(),
        "content-log-file-enabled" to "false",
    )

    fun previewVanillaSafeOptimizations(
        document: ServerPropertiesDocument,
        cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    ): List<PropertyDiffEntry> {
        val target = vanillaSafeRecommendations(cpuCores)
        val diffs = mutableListOf<PropertyDiffEntry>()
        for ((key, recommended) in target) {
            val current = document[key]
            if (current != recommended) {
                diffs += PropertyDiffEntry(
                    key = key,
                    previousValue = current,
                    newValue = recommended,
                )
            }
        }
        return diffs
    }

    fun applyVanillaSafeOptimizations(
        document: ServerPropertiesDocument,
        cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    ): Pair<ServerPropertiesDocument, List<PropertyDiffEntry>> {
        val diffs = previewVanillaSafeOptimizations(document, cpuCores)
        if (diffs.isEmpty()) {
            return document to emptyList()
        }
        var updated = document
        for (diff in diffs) {
            updated = updated.withProperty(diff.key, diff.newValue)
        }
        return updated to diffs
    }

    fun applyVanillaSafeOptimizationsToFile(
        file: File,
        cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    ): List<PropertyDiffEntry> {
        val doc = readFile(file)
        val (updated, diffs) = applyVanillaSafeOptimizations(doc, cpuCores)
        if (diffs.isNotEmpty()) {
            writeAtomic(file, updated)
        }
        return diffs
    }
}
