package com.ishikawamodz.bedrockhost.bds

import kotlinx.serialization.Serializable
import java.io.File

@Serializable
enum class BdsReleaseChannel {
    STABLE,
    PREVIEW,
}

@Serializable
data class BdsReleaseInfo(
    val version: String,
    val channel: BdsReleaseChannel,
    val downloadUrl: String,
    val sha256: String? = null,
)

@Serializable
data class BdsCatalog(
    val cdnRoot: String,
    val latestStable: BdsReleaseInfo?,
    val latestPreview: BdsReleaseInfo?,
    val stableVersions: List<BdsReleaseInfo>,
    val previewVersions: List<BdsReleaseInfo>,
)

data class BdsUpgradeResult(
    val serverDirectory: File,
    val installedVersion: String?,
    val backupArchive: File?,
    val wipedBox64CacheFiles: Int,
    val preservedPaths: List<String>,
)

/**
 * Flexible numeric BDS version parser supporting both legacy `1.26.x`/`1.27.x`
 * and year-based `26.60+` version schemes.
 */
data class BdsVersion(
    val raw: String,
    val segments: List<Int>,
) : Comparable<BdsVersion> {

    val major: Int get() = segments.getOrElse(0) { 0 }
    val minor: Int get() = segments.getOrElse(1) { 0 }
    val patch: Int get() = segments.getOrElse(2) { 0 }
    val build: Int get() = segments.getOrElse(3) { 0 }

    val isNetherNetDefault: Boolean
        get() = when {
            major >= 26 -> major > 26 || minor >= 60
            major == 1 -> minor > 26 || (minor == 26 && patch >= 60)
            else -> false
        }

    override fun compareTo(other: BdsVersion): Int {
        val maxLen = maxOf(segments.size, other.segments.size)
        for (i in 0 until maxLen) {
            val a = segments.getOrElse(i) { 0 }
            val b = other.segments.getOrElse(i) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }

    override fun toString(): String = raw

    companion object {
        private val VERSION_REGEX = Regex("""^v?(\d+(?:\.\d+){1,3})$""")
        private val URL_VERSION_REGEX = Regex("""bedrock-server-(\d+(?:\.\d+){1,3})\.zip""")

        fun parseOrNull(raw: String): BdsVersion? {
            val trimmed = raw.trim()
            val match = VERSION_REGEX.matchEntire(trimmed) ?: return null
            val numeric = match.groupValues[1]
            val parsedSegments = numeric.split('.').map { part ->
                part.toIntOrNull() ?: return null
            }
            return BdsVersion(raw = numeric, segments = parsedSegments)
        }

        fun parse(raw: String): BdsVersion {
            return parseOrNull(raw)
                ?: throw IllegalArgumentException("Invalid BDS version string: '$raw'")
        }

        fun parseFromUrl(url: String): BdsVersion? {
            val match = URL_VERSION_REGEX.find(url) ?: return null
            return parseOrNull(match.groupValues[1])
        }
    }
}
