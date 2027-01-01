// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import kotlinx.serialization.json.Json

/**
 * Shared JSON codecs preserving strict parity with desktop vpn-daemon profiles.json.
 */
object EnpGuardJson {
    /**
     * Codec for profiles.json: omits empty default fields (like Go omitempty),
     * ignores unknown keys when importing desktop/future snapshots, pretty-printed.
     */
    val profiles: Json = Json {
        prettyPrint = true
        encodeDefaults = false
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /**
     * Strict codec for AppConfig: rejects unknown keys (mirroring Go DisallowUnknownFields).
     */
    val strictConfig: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = false
        explicitNulls = false
    }

    /**
     * Lenient codec for IPC JSON payloads between :vpn and :app.
     */
    val ipc: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
    }
}
