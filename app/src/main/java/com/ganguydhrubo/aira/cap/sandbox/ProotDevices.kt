package com.ganguydhrubo.aira.cap.sandbox

import com.ganguydhrubo.aira.core.workspace.WorkspaceFileGate
import java.io.File

/**
 * The /dev visible inside PRoot. The whole /dev is not bound: `/dev/socket/` (such as dnsproxyd, through which the system can resolve domain names for the sandbox)
 * and binder devices (`/dev/binder`, `/dev/hwbinder`, `/dev/vndbinder`, through which system services can carry data out)
 * can both get around the network cut-off, so only the character devices below are bound; `/dev/fd`, `/dev/stdin` and so on are made in the root filesystem as symbolic links pointing to /proc.
 */
object ProotDevices {
    /** Bound only if it exists on the host; the same path is bound at the same place in the sandbox. */
    val DEVICE_BINDS = listOf(
        "/dev/null",
        "/dev/zero",
        "/dev/random",
        "/dev/urandom",
        "/dev/tty",
        "/dev/ptmx",
        "/dev/pts",
    )

    /** Symbolic links in the root filesystem's /dev: name -> target. */
    val DEV_SYMLINKS = linkedMapOf(
        "fd" to "/proc/self/fd",
        "stdin" to "/proc/self/fd/0",
        "stdout" to "/proc/self/fd/1",
        "stderr" to "/proc/self/fd/2",
    )

    /** The `-b` arguments of PRoot (containing only devices that exist on the host). */
    fun bindArgs(exists: (String) -> Boolean = { File(it).exists() }): List<String> =
        DEVICE_BINDS.filter(exists).flatMap { listOf("-b", it) }

    /** Makes the /dev directory and [DEV_SYMLINKS] in the root filesystem; ones already right are left alone. Through the gate: when dev is swapped for a link nothing is built outside. */
    fun prepareRootfsDev(rootfs: File, gate: WorkspaceFileGate) {
        for ((name, target) in DEV_SYMLINKS) gate.symlink(rootfs, "dev/$name", target)
    }
}
