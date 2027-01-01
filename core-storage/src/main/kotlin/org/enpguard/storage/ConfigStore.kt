// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.storage

import android.content.Context
import org.enpguard.model.AppConfig
import org.enpguard.model.EnpGuardJson
import org.enpguard.model.Profile
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.write

/**
 * Atomic JSON store for AppConfig (including auto_connect settings) stored inside
 * Device Protected Storage so BootReceiver (LOCKED_BOOT_COMPLETED) and Always-on VPN
 * can read configuration before first user unlock.
 */
class ConfigStore(stateDir: File) {

    private val lock = ReentrantReadWriteLock()
    val file: File = File(stateDir, FILE_NAME)

    init {
        DeviceProtectedStorage.ensurePrivateDir(stateDir)
    }

    fun load(): AppConfig = lock.write {
        if (!file.exists()) {
            val def = AppConfig.default()
            def.validate().getOrThrow()
            return@write def
        }
        val raw = file.readText(Charsets.UTF_8)
        val cfg = EnpGuardJson.strictConfig.decodeFromString<AppConfig>(raw)
        cfg.validate().getOrThrow()
        cfg
    }

    fun save(config: AppConfig): AppConfig = lock.write {
        config.validate().getOrThrow()
        val encoded = EnpGuardJson.strictConfig.encodeToString(AppConfig.serializer(), config) + "\n"
        DeviceProtectedStorage.atomicWrite0600(file, encoded.toByteArray(Charsets.UTF_8))
        config
    }

    /**
     * Records the last successfully connected profile ID for boot auto-connect / Always-on VPN
     * (mirrors desktop Manager.persistLastProfile).
     */
    fun updateLastConnectedProfile(profileId: String): AppConfig = lock.write {
        val current = if (file.exists()) {
            EnpGuardJson.strictConfig.decodeFromString<AppConfig>(file.readText(Charsets.UTF_8))
        } else {
            AppConfig.default()
        }
        if (current.autoConnect.profileId == profileId) {
            return@write current
        }
        val updated = current.copy(autoConnect = current.autoConnect.copy(profileId = profileId))
        updated.validate().getOrThrow()
        val encoded = EnpGuardJson.strictConfig.encodeToString(AppConfig.serializer(), updated) + "\n"
        DeviceProtectedStorage.atomicWrite0600(file, encoded.toByteArray(Charsets.UTF_8))
        updated
    }

    companion object {
        const val FILE_NAME = "config.json"

        fun fromDeviceProtectedStorage(context: Context): ConfigStore =
            ConfigStore(DeviceProtectedStorage.stateDir(context))

        /**
         * Selects the target profile for boot auto-connect / Always-on VPN.
         * Exact priority parity with Desktop/vpn-gui/ensure-tun.sh (pick_profile_id):
         * 1. Configured auto_connect.profile_id if valid
         * 2. Currently active profile if valid
         * 3. First stored profile
         */
        fun pickAutoConnectProfileId(
            config: AppConfig,
            profiles: List<Profile>,
            activeProfileId: String? = null,
        ): String? {
            val validIds = profiles.mapTo(HashSet()) { it.id }
            val configured = config.autoConnect.profileId
            if (configured.isNotEmpty() && configured in validIds) {
                return configured
            }
            if (!activeProfileId.isNullOrEmpty() && activeProfileId in validIds) {
                return activeProfileId
            }
            return profiles.firstOrNull { it.id.isNotEmpty() }?.id
        }
    }
}
