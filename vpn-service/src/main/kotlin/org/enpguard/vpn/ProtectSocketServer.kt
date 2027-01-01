// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.util.Log
import java.io.Closeable
import java.io.FileDescriptor
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Serves an abstract Unix Domain Socket (@enpguard_protect_<random_uuid>) inside :vpn.
 * Isolated worker processes (:core_xray, :core_mihomo) send outbound socket fds via SCM_RIGHTS
 * prior to connect(). Only connections whose kernel SO_PEERCRED UID matches Process.myUid()
 * are accepted and passed to physical network binding + VpnService.protect(fd).
 *
 * Uses abstract namespace (zero filesystem path) to prevent SELinux denials on MIUI/HyperOS/ColorOS.
 */
class ProtectSocketServer(
    private val protectFn: (FileDescriptor, Int) -> Boolean,
) : Closeable {

    val abstractSocketName: String =
        "enpguard_protect_${UUID.randomUUID().toString().replace("-", "")}"

    private val running = AtomicBoolean(false)
    private var serverSocket: LocalServerSocket? = null
    private var acceptThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val srv = LocalServerSocket(abstractSocketName)
        serverSocket = srv
        val thread = Thread({ acceptLoop(srv) }, "enpguard-protect-srv").apply {
            isDaemon = true
            start()
        }
        acceptThread = thread
    }

    private fun acceptLoop(srv: LocalServerSocket) {
        val expectedUid = Process.myUid()
        while (running.get()) {
            val client: LocalSocket = try {
                srv.accept()
            } catch (_: IOException) {
                if (running.get()) {
                    Log.w(TAG, "ProtectSocketServer accept interrupted")
                }
                break
            }
            handleClient(client, expectedUid)
        }
    }

    private fun handleClient(client: LocalSocket, expectedUid: Int) {
        try {
            client.soTimeout = 3000
            val creds = client.peerCredentials
            if (creds == null || creds.uid != expectedUid) {
                Log.w(TAG, "Rejected unauthorized protect socket peer uid=${creds?.uid}")
                return
            }

            // Reading at least 1 byte is required on Android LocalSocket to populate ancillaryFileDescriptors.
            val trigger = client.inputStream.read()
            if (trigger < 0) return

            val fds: Array<FileDescriptor>? = client.ancillaryFileDescriptors
            var ok = false
            if (fds != null && fds.isNotEmpty()) {
                ok = true
                for (fdObj in fds) {
                    try {
                        // Duplicate to obtain raw int fd without reflection/hidden APIs;
                        // binding/protecting marks the underlying kernel struct sock (fwmark).
                        val protected = ParcelFileDescriptor.dup(fdObj).use { dupPfd ->
                            protectFn(dupPfd.fileDescriptor, dupPfd.fd)
                        }
                        if (!protected) {
                            ok = false
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to protect received fd", e)
                        ok = false
                    } finally {
                        try {
                            Os.close(fdObj)
                        } catch (_: Exception) {
                            // Best-effort cleanup of received SCM_RIGHTS fd
                        }
                    }
                }
            }

            client.outputStream.write(if (ok) 0x00 else 0x01)
            client.outputStream.flush()
        } catch (e: Exception) {
            Log.d(TAG, "ProtectSocketServer client error: ${e.message}")
        } finally {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        try {
            acceptThread?.join(500)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        acceptThread = null
    }

    companion object {
        private const val TAG = "ProtectSocketServer"
    }
}
