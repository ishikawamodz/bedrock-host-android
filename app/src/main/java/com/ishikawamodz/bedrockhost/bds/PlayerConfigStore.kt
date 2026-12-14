package com.ishikawamodz.bedrockhost.bds

import com.ishikawamodz.bedrockhost.service.StdinCommandSanitizer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class AllowlistEntry(
    val name: String,
    val xuid: String? = null,
    val ignoresPlayerLimit: Boolean = false,
)

@Serializable
enum class PlayerPermissionLevel(val displayName: String, val bdsCommandValue: String) {
    @SerialName("visitor")
    VISITOR("Visitor", "visitor"),

    @SerialName("member")
    MEMBER("Member", "member"),

    @SerialName("operator")
    OPERATOR("Operator", "operator"),
}

@Serializable
data class PermissionEntry(
    val permission: PlayerPermissionLevel,
    val xuid: String,
)

/**
 * Atomic JSON store for BDS `allowlist.json` and `permissions.json`.
 */
object PlayerConfigStore {

    const val ALLOWLIST_FILE_NAME = "allowlist.json"
    const val PERMISSIONS_FILE_NAME = "permissions.json"

    private val XUID_REGEX = Regex("^[0-9]{1,32}$")
    private val JSON = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun isValidXuid(raw: String): Boolean = XUID_REGEX.matches(raw.trim())

    fun readAllowlist(serverDir: File): List<AllowlistEntry> {
        val file = File(serverDir.canonicalFile, ALLOWLIST_FILE_NAME)
        if (!file.isFile) return emptyList()
        val content = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()?.trim()
            ?: return emptyList()
        if (content.isEmpty()) return emptyList()
        return runCatching { JSON.decodeFromString<List<AllowlistEntry>>(content) }
            .getOrDefault(emptyList())
    }

    fun writeAllowlistAtomic(serverDir: File, entries: List<AllowlistEntry>) {
        val file = File(serverDir.canonicalFile, ALLOWLIST_FILE_NAME)
        val encoded = JSON.encodeToString(entries) + "\n"
        writeTextAtomic(file, encoded)
    }

    fun addAllowlistPlayer(
        serverDir: File,
        playerName: String,
        xuid: String? = null,
        ignoresPlayerLimit: Boolean = false,
    ): Result<List<AllowlistEntry>> {
        val cleanName = StdinCommandSanitizer.validatePlayerName(playerName.trim()).getOrElse {
            return Result.failure(it)
        }
        val cleanXuid = xuid?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanXuid != null && !isValidXuid(cleanXuid)) {
            return Result.failure(IllegalArgumentException("XUID must be 1–32 numeric digits"))
        }
        val current = readAllowlist(serverDir).toMutableList()
        val existingIdx = current.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) }
        val entry = AllowlistEntry(
            name = cleanName,
            xuid = cleanXuid,
            ignoresPlayerLimit = ignoresPlayerLimit,
        )
        if (existingIdx >= 0) {
            current[existingIdx] = entry
        } else {
            current += entry
        }
        writeAllowlistAtomic(serverDir, current)
        return Result.success(current)
    }

    fun removeAllowlistPlayer(serverDir: File, playerName: String): List<AllowlistEntry> {
        val updated = readAllowlist(serverDir).filterNot {
            it.name.equals(playerName.trim(), ignoreCase = true)
        }
        writeAllowlistAtomic(serverDir, updated)
        return updated
    }

    fun toggleIgnoresPlayerLimit(
        serverDir: File,
        playerName: String,
        ignoresPlayerLimit: Boolean,
    ): List<AllowlistEntry> {
        val updated = readAllowlist(serverDir).map { entry ->
            if (entry.name.equals(playerName.trim(), ignoreCase = true)) {
                entry.copy(ignoresPlayerLimit = ignoresPlayerLimit)
            } else {
                entry
            }
        }
        writeAllowlistAtomic(serverDir, updated)
        return updated
    }

    fun readPermissions(serverDir: File): List<PermissionEntry> {
        val file = File(serverDir.canonicalFile, PERMISSIONS_FILE_NAME)
        if (!file.isFile) return emptyList()
        val content = runCatching { file.readText(StandardCharsets.UTF_8) }.getOrNull()?.trim()
            ?: return emptyList()
        if (content.isEmpty()) return emptyList()
        return runCatching { JSON.decodeFromString<List<PermissionEntry>>(content) }
            .getOrDefault(emptyList())
    }

    fun writePermissionsAtomic(serverDir: File, entries: List<PermissionEntry>) {
        val file = File(serverDir.canonicalFile, PERMISSIONS_FILE_NAME)
        val encoded = JSON.encodeToString(entries) + "\n"
        writeTextAtomic(file, encoded)
    }

    fun upsertPermission(
        serverDir: File,
        xuid: String,
        level: PlayerPermissionLevel,
    ): Result<List<PermissionEntry>> {
        val cleanXuid = xuid.trim()
        if (!isValidXuid(cleanXuid)) {
            return Result.failure(IllegalArgumentException("XUID must be 1–32 numeric digits"))
        }
        val current = readPermissions(serverDir).toMutableList()
        val existingIdx = current.indexOfFirst { it.xuid == cleanXuid }
        val entry = PermissionEntry(permission = level, xuid = cleanXuid)
        if (existingIdx >= 0) {
            current[existingIdx] = entry
        } else {
            current += entry
        }
        writePermissionsAtomic(serverDir, current)
        return Result.success(current)
    }

    fun removePermission(serverDir: File, xuid: String): List<PermissionEntry> {
        val updated = readPermissions(serverDir).filterNot { it.xuid == xuid.trim() }
        writePermissionsAtomic(serverDir, updated)
        return updated
    }

    private fun writeTextAtomic(targetFile: File, text: String) {
        val parent = targetFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tempFile = File(parent ?: File("."), "${targetFile.name}.tmp.${UUID.randomUUID()}")
        try {
            FileOutputStream(tempFile).use { fos ->
                fos.write(text.toByteArray(StandardCharsets.UTF_8))
                fos.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: IOException) {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
        } finally {
            tempFile.delete()
        }
    }
}
