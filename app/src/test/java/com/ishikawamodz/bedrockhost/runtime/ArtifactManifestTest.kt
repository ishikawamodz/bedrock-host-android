package com.ishikawamodz.bedrockhost.runtime

import com.ishikawamodz.bedrockhost.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class ArtifactManifestTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `pinned runtime-assets-v1 digests and URLs match published release`() {
        assertEquals(
            "https://github.com/ishikawamodz/bedrock-host-android/releases/download/runtime-assets-v1/",
            ArtifactManifest.BASE_URL,
        )
        assertEquals(
            "1168559f017bf9738152fe2758bbe71b2affcb3b27994581b6b8506b676181fb",
            ArtifactManifest.PROOT_BIONIC.sha256,
        )
        assertEquals(
            "ee2f686c978ef9edff446ba4b47c6fa0f6c05d363b2612453c8bfe4c07050073",
            ArtifactManifest.PROOT_LOADER_BIONIC.sha256,
        )
        assertEquals(
            BuildConfig.ROOTFS_SHA256,
            ArtifactManifest.UBUNTU_ROOTFS_ARM64.sha256,
        )
        assertTrue(
            ArtifactManifest.constantTimeHashEquals(
                BuildConfig.ROOTFS_SHA256,
                ArtifactManifest.UBUNTU_ROOTFS_ARM64.sha256,
            ),
        )
        assertEquals(
            39_209_280L,
            ArtifactManifest.UBUNTU_ROOTFS_ARM64.expectedSizeBytes,
        )
        assertEquals(
            BuildConfig.PLAYIT_SHA256,
            ArtifactManifest.PLAYIT_DAEMON_ARM64.sha256,
        )
        assertTrue(
            ArtifactManifest.constantTimeHashEquals(
                BuildConfig.PLAYIT_SHA256,
                ArtifactManifest.PLAYIT_DAEMON_ARM64.sha256,
            ),
        )
        assertFalse(ArtifactManifest.PLAYIT_DAEMON_ARM64.required)
        assertTrue(ArtifactManifest.allAssets.all { it.downloadUrl?.startsWith("https://") == true })
    }

    @Test
    fun `constantTimeHashEquals validates 64-char lowercase hex and equality`() {
        val digest = "23bf8e134b518bcae2f1fb8cb3615841b15443f0560bc8e0a68a91ab2e4426ca"
        assertTrue(ArtifactManifest.constantTimeHashEquals(digest, digest))
        assertFalse(ArtifactManifest.constantTimeHashEquals(digest, digest.uppercase()))
        assertFalse(
            ArtifactManifest.constantTimeHashEquals(
                digest,
                "23bf8e134b518bcae2f1fb8cb3615841b15443f0560bc8e0a68a91ab2e4426cb",
            ),
        )
        assertFalse(ArtifactManifest.constantTimeHashEquals(digest, "short"))
    }

    @Test
    fun `verifyFileSha256 accepts valid file and rejects and deletes tampered or truncated files`() {
        val payload = "bedrock-host-test-payload".toByteArray(StandardCharsets.UTF_8)
        val expectedHex = ArtifactManifest.bytesToHex(
            MessageDigest.getInstance("SHA-256").digest(payload),
        )

        val validFile = tempFolder.newFile("valid.bin").apply { writeBytes(payload) }
        assertEquals(expectedHex, ArtifactManifest.verifyFileSha256(validFile, expectedHex))
        assertTrue(validFile.exists())

        val tamperedBytes = payload.copyOf().apply { this[0] = (this[0].toInt() xor 0x01).toByte() }
        val tamperedFile = tempFolder.newFile("tampered.bin").apply { writeBytes(tamperedBytes) }
        assertThrows(ArtifactIntegrityException::class.java) {
            ArtifactManifest.verifyFileSha256(tamperedFile, expectedHex, deleteOnMismatch = true)
        }
        assertFalse("Tampered file must be deleted", tamperedFile.exists())

        val truncatedFile = tempFolder.newFile("truncated.bin").apply {
            writeBytes(payload.copyOf(payload.size - 3))
        }
        assertThrows(ArtifactIntegrityException::class.java) {
            ArtifactManifest.verifyFileSha256(truncatedFile, expectedHex, deleteOnMismatch = true)
        }
        assertFalse("Truncated file must be deleted", truncatedFile.exists())
    }

    @Test
    fun `requireHttpsUrl rejects cleartext http and non-http schemes`() {
        assertEquals(
            "https://example.com/a.tar.gz",
            ArtifactManifest.requireHttpsUrl("https://example.com/a.tar.gz"),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ArtifactManifest.requireHttpsUrl("http://example.com/a.tar.gz")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ArtifactManifest.requireHttpsUrl("file:///tmp/a.tar.gz")
        }
    }
}
