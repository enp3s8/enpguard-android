// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.storage

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Resolves Device Protected Storage directories so BootReceiver (LOCKED_BOOT_COMPLETED)
 * and Always-on VpnService can access profiles.json and config.json before first user unlock.
 */
object DeviceProtectedStorage {

    private const val STATE_SUBDIR = "enpguard_state"

    fun stateDir(context: Context): File {
        val dpsContext = context.createDeviceProtectedStorageContext()
        val dir = File(dpsContext.filesDir, STATE_SUBDIR)
        ensurePrivateDir(dir)
        return dir
    }

    internal fun ensurePrivateDir(dir: File) {
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory) {
            throw IllegalStateException("Failed to create state directory: ${dir.absolutePath}")
        }
        try {
            Files.setPosixFilePermissions(dir.toPath(), PosixFilePermissions.fromString("rwx------"))
        } catch (_: UnsupportedOperationException) {
            dir.setReadable(false, false)
            dir.setReadable(true, true)
            dir.setWritable(false, false)
            dir.setWritable(true, true)
            dir.setExecutable(false, false)
            dir.setExecutable(true, true)
        } catch (_: Exception) {
            // Best-effort on non-POSIX filesystems
        }
    }

    /**
     * Atomically writes bytes to [target] with 0600 permissions (temp -> chmod 0600 -> fsync -> atomic rename).
     */
    internal fun atomicWrite0600(target: File, payload: ByteArray) {
        val dir = target.parentFile ?: throw IllegalArgumentException("Target has no parent dir: $target")
        ensurePrivateDir(dir)

        val tmp = File.createTempFile("${target.name}.tmp-", null, dir)
        var committed = false
        try {
            setMode0600(tmp)
            FileOutputStream(tmp).use { fos ->
                fos.write(payload)
                fos.flush()
                fos.fd.sync()
            }
            setMode0600(tmp)
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            committed = true
        } finally {
            if (!committed) {
                tmp.delete()
            }
        }
    }

    private fun setMode0600(file: File) {
        try {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        } catch (_: UnsupportedOperationException) {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
            file.setExecutable(false, false)
        } catch (_: Exception) {
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }
}
