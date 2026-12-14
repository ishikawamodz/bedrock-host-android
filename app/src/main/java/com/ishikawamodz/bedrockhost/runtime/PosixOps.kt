package com.ishikawamodz.bedrockhost.runtime

import android.os.Process
import android.system.Os
import android.system.OsConstants

/**
 * Abstraction over POSIX operations (`chmod`, `symlink`, `sysconf`, `myUid`) so
 * archive extraction, runtime provisioning, and PRoot hygiene can run under both
 * Android Bionic and host JVM unit tests without mocking static platform calls.
 */
interface PosixOps {
    fun chmod(path: String, mode: Int)
    fun symlink(target: String, linkPath: String)
    fun sysconfPageSize(): Int
    fun myUid(): Int
}

object AndroidPosixOps : PosixOps {
    override fun chmod(path: String, mode: Int) {
        Os.chmod(path, mode)
    }

    override fun symlink(target: String, linkPath: String) {
        Os.symlink(target, linkPath)
    }

    override fun sysconfPageSize(): Int {
        return Os.sysconf(OsConstants._SC_PAGESIZE).toInt()
    }

    override fun myUid(): Int {
        return Process.myUid()
    }
}
