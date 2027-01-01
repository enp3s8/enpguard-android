// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.vpn

/**
 * Pure retry/backoff policies ported from desktop vpn-daemon:
 * - Worker crash auto-restart backoff: 1s, 2s, 4s, 8s, 16s (internal/core/manager.go)
 * - Boot / Always-on settle retries: 500ms, 2s, 4s, 8s, 15s (cmd/daemon/main.go)
 */
object ReconnectPolicy {

    val WORKER_BACKOFF_MS: List<Long> = listOf(
        1_000L,
        2_000L,
        4_000L,
        8_000L,
        16_000L,
    )

    val BOOT_RETRY_DELAYS_MS: List<Long> = listOf(
        500L,
        2_000L,
        4_000L,
        8_000L,
        15_000L,
    )

    fun workerBackoffDelayMs(attemptIndex: Int): Long {
        if (attemptIndex <= 0) return WORKER_BACKOFF_MS.first()
        return WORKER_BACKOFF_MS[attemptIndex.coerceAtMost(WORKER_BACKOFF_MS.lastIndex)]
    }
}
