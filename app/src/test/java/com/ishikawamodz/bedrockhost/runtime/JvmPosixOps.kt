package com.ishikawamodz.bedrockhost.runtime

import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.attribute.PosixFilePermission

class JvmPosixOps(
    private val pageSize: Int = 4096,
    private val uid: Int = 10242,
) : PosixOps {

    data class ChmodCall(val path: String, val mode: Int)
    data class SymlinkCall(val target: String, val linkPath: String)

    val chmodCalls = mutableListOf<ChmodCall>()
    val symlinkCalls = mutableListOf<SymlinkCall>()

    override fun chmod(path: String, mode: Int) {
        chmodCalls += ChmodCall(path, mode)
        val p = Paths.get(path)
        if (!Files.exists(p)) return
        val perms = mutableSetOf<PosixFilePermission>()
        if ((mode and 0b100_000_000) != 0) perms += PosixFilePermission.OWNER_READ
        if ((mode and 0b010_000_000) != 0) perms += PosixFilePermission.OWNER_WRITE
        if ((mode and 0b001_000_000) != 0) perms += PosixFilePermission.OWNER_EXECUTE
        if ((mode and 0b000_100_000) != 0) perms += PosixFilePermission.GROUP_READ
        if ((mode and 0b000_010_000) != 0) perms += PosixFilePermission.GROUP_WRITE
        if ((mode and 0b000_001_000) != 0) perms += PosixFilePermission.GROUP_EXECUTE
        if ((mode and 0b000_000_100) != 0) perms += PosixFilePermission.OTHERS_READ
        if ((mode and 0b000_000_010) != 0) perms += PosixFilePermission.OTHERS_WRITE
        if ((mode and 0b000_000_001) != 0) perms += PosixFilePermission.OTHERS_EXECUTE
        runCatching { Files.setPosixFilePermissions(p, perms) }
    }

    override fun symlink(target: String, linkPath: String) {
        symlinkCalls += SymlinkCall(target, linkPath)
        Files.createSymbolicLink(Paths.get(linkPath), Paths.get(target))
    }

    override fun sysconfPageSize(): Int = pageSize

    override fun myUid(): Int = uid
}
