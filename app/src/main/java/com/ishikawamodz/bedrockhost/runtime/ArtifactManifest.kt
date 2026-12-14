package com.ishikawamodz.bedrockhost.runtime

import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class ArtifactIntegrityException(
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * Source-pinned artifact URLs, sizes, and SHA-256 digests for `runtime-assets-v1`.
 *
 * Security rule (`android-security-guard` §5): never fetch digests from the same
 * host as the downloaded artifact; verify every downloaded binary/rootfs against
 * these source-pinned digests using constant-time equality before use.
 */
object ArtifactManifest {
    const val RELEASE_TAG = "runtime-assets-v1"
    const val BASE_URL =
        "https://github.com/ishikawamodz/bedrock-host-android/releases/download/$RELEASE_TAG/"

    const val PROOT_VERSION = "5.1.107.105"
    const val BOX64_VERSION = "v0.4.4"
    const val PLAYIT_VERSION = "v2.1.0"
    const val ROOTFS_VERSION = "24.04"

    private val HEX_DIGEST_REGEX = Regex("^[0-9a-f]{64}$")

    val PROOT_BIONIC = RuntimeAssetSpec(
        id = RuntimeArtifactId.PROOT_BIONIC,
        fileName = "libproot.so",
        version = PROOT_VERSION,
        sha256 = "1168559f017bf9738152fe2758bbe71b2affcb3b27994581b6b8506b676181fb",
        downloadUrl = "${BASE_URL}libproot.so",
        required = true,
        expectedSizeBytes = 311_168L,
    )

    val PROOT_LOADER_BIONIC = RuntimeAssetSpec(
        id = RuntimeArtifactId.PROOT_LOADER_BIONIC,
        fileName = "libproot_loader.so",
        version = PROOT_VERSION,
        sha256 = "ee2f686c978ef9edff446ba4b47c6fa0f6c05d363b2612453c8bfe4c07050073",
        downloadUrl = "${BASE_URL}libproot_loader.so",
        required = true,
        expectedSizeBytes = 17_624L,
    )

    val UBUNTU_ROOTFS_ARM64 = RuntimeAssetSpec(
        id = RuntimeArtifactId.UBUNTU_ROOTFS_ARM64,
        fileName = "ubuntu-24.04-bds-rootfs-arm64.tar.gz",
        version = ROOTFS_VERSION,
        sha256 = "9037dfb757299dc495c417866e4bcbd0a435b6397fa44ce8c93c7ef67541408d",
        downloadUrl = "${BASE_URL}ubuntu-24.04-bds-rootfs-arm64.tar.gz",
        required = true,
        expectedSizeBytes = 39_209_292L,
    )

    val PLAYIT_DAEMON_ARM64 = RuntimeAssetSpec(
        id = RuntimeArtifactId.PLAYIT_DAEMON_ARM64,
        fileName = "playitd-linux-aarch64",
        version = PLAYIT_VERSION,
        sha256 = "b72725a627685e0064ba3c5ccf3ac5ba45278620e3fc1bba1bb5d9f8ec40a538",
        downloadUrl = "${BASE_URL}playitd-linux-aarch64",
        required = false,
        expectedSizeBytes = 9_418_952L,
    )

    val allAssets: List<RuntimeAssetSpec> = listOf(
        PROOT_BIONIC,
        PROOT_LOADER_BIONIC,
        UBUNTU_ROOTFS_ARM64,
        PLAYIT_DAEMON_ARM64,
    )

    val requiredAssets: List<RuntimeAssetSpec> = allAssets.filter { it.required }

    fun assetFor(id: RuntimeArtifactId): RuntimeAssetSpec = when (id) {
        RuntimeArtifactId.PROOT_BIONIC -> PROOT_BIONIC
        RuntimeArtifactId.PROOT_LOADER_BIONIC -> PROOT_LOADER_BIONIC
        RuntimeArtifactId.UBUNTU_ROOTFS_ARM64 -> UBUNTU_ROOTFS_ARM64
        RuntimeArtifactId.PLAYIT_DAEMON_ARM64 -> PLAYIT_DAEMON_ARM64
    }

    fun requireHttpsUrl(url: String): String {
        val trimmed = url.trim()
        require(trimmed.startsWith("https://", ignoreCase = false)) {
            "Artifact URL must use HTTPS: $url"
        }
        return trimmed
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (read > 0) {
                    digest.update(buffer, 0, read)
                }
            }
        }
        return bytesToHex(digest.digest())
    }

    fun bytesToHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[value ushr 4]
            chars[i * 2 + 1] = hex[value and 0x0F]
        }
        return String(chars)
    }

    fun constantTimeHashEquals(expectedHex: String, actualHex: String): Boolean {
        if (!HEX_DIGEST_REGEX.matches(expectedHex) || !HEX_DIGEST_REGEX.matches(actualHex)) {
            return false
        }
        return MessageDigest.isEqual(
            expectedHex.toByteArray(StandardCharsets.US_ASCII),
            actualHex.toByteArray(StandardCharsets.US_ASCII),
        )
    }

    fun verifyFileSha256(
        file: File,
        expectedSha256Hex: String,
        deleteOnMismatch: Boolean = true,
    ): String {
        if (!file.isFile) {
            throw ArtifactIntegrityException("Artifact file does not exist: ${file.name}")
        }
        val actual = sha256Hex(file)
        if (!constantTimeHashEquals(expectedSha256Hex, actual)) {
            if (deleteOnMismatch) {
                file.delete()
            }
            throw ArtifactIntegrityException(
                "SHA-256 verification failed for ${file.name}: expected $expectedSha256Hex, got $actual",
            )
        }
        return actual
    }
}
