// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.storage

import android.content.Context
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.enpguard.model.EnpGuardJson
import org.enpguard.model.Profile
import org.enpguard.model.ProfileSecurity
import org.enpguard.model.ProfilesDiskState
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

class ProfileNotFoundException(id: String) : NoSuchElementException("profile not found: $id")

/**
 * Atomic JSON store backed by <stateDir>/profiles.json (0600) with SourceURI deduplication,
 * 16-hex random IDs, rollback on disk failure, and 100% JSON compatibility with desktop vpn-daemon.
 *
 * 1:1 port of desktop vpn-daemon internal/profile/store.go.
 */
class ProfileStore(stateDir: File) {

    private val lock = ReentrantReadWriteLock()
    private val rng = SecureRandom()
    val file: File = File(stateDir, FILE_NAME)

    private var profiles: MutableList<Profile> = mutableListOf()
    private var byId: MutableMap<String, Profile> = mutableMapOf()
    private var lastLoadedModTime: Long = -1L
    private var lastLoadedLength: Long = -1L

    init {
        DeviceProtectedStorage.ensurePrivateDir(stateDir)
        loadLocked()
    }

    fun reload() {
        lock.write {
            loadLocked()
        }
    }

    /**
     * Reloads from disk if another process (:app vs :vpn) atomically replaced profiles.json.
     */
    fun reloadIfChanged() {
        val exists = file.exists()
        val mod = if (exists) file.lastModified() else -1L
        val len = if (exists) file.length() else -1L
        val needsReload = lock.read { mod != lastLoadedModTime || len != lastLoadedLength }
        if (needsReload) {
            lock.write { loadLocked() }
        }
    }

    fun list(): List<Profile> {
        reloadIfChanged()
        return lock.read { profiles.toList() }
    }

    fun get(id: String): Profile? {
        reloadIfChanged()
        return lock.read { byId[id] }
    }

    fun add(profile: Profile): Profile = addMany(listOf(profile)).first()

    /**
     * Inserts or updates (deduplicating by non-empty SourceURI) multiple profiles in a single atomic disk write.
     */
    fun addMany(items: List<Profile>): List<Profile> {
        if (items.isEmpty()) return emptyList()
        return lock.write {
            loadLocked()
            val prevSnapshot = profiles.toList()
            val out = ArrayList<Profile>(items.size)
            var dirty = false

            try {
                for (incoming in items) {
                    val existingIdx = findIndexBySourceUriLocked(incoming.sourceUri)
                    if (existingIdx >= 0) {
                        val existing = profiles[existingIdx]
                        val updated = if (incoming.name.isNotEmpty() && existing.name != incoming.name) {
                            dirty = true
                            existing.copy(name = incoming.name).also {
                                profiles[existingIdx] = it
                                byId[it.id] = it
                            }
                        } else {
                            existing
                        }
                        out.add(updated)
                        continue
                    }

                    val id = nextIdLocked()
                    val created = incoming.createdAt.ifEmpty {
                        Instant.now().truncatedTo(ChronoUnit.SECONDS).toString()
                    }
                    val stored = incoming.copy(id = id, createdAt = created)
                    profiles.add(stored)
                    byId[stored.id] = stored
                    out.add(stored)
                    dirty = true
                }

                if (dirty) {
                    saveLocked()
                }
            } catch (e: Exception) {
                profiles = prevSnapshot.toMutableList()
                rebuildIndexLocked()
                throw e
            }

            out
        }
    }

    fun delete(id: String) {
        lock.write {
            loadLocked()
            val idx = profiles.indexOfFirst { it.id == id }
            if (idx < 0) throw ProfileNotFoundException(id)

            val prevSnapshot = profiles.toList()
            profiles.removeAt(idx)
            byId.remove(id)
            try {
                saveLocked()
            } catch (e: Exception) {
                profiles = prevSnapshot.toMutableList()
                rebuildIndexLocked()
                throw e
            }
        }
    }

    /**
     * Toggles [org.enpguard.model.Security.insecure] on a profile and persists atomically.
     */
    fun setInsecure(id: String, insecure: Boolean): Profile = lock.write {
        loadLocked()
        val idx = profiles.indexOfFirst { it.id == id }
        if (idx < 0) throw ProfileNotFoundException(id)

        val current = profiles[idx]
        val currentRawInsecure = ProfileSecurity.hasRawSkipCertVerify(current.raw)
        if (current.security.insecure == insecure && currentRawInsecure == insecure) return@write current

        val prevSnapshot = profiles.toList()
        val updatedRaw = current.raw?.let { rawObj ->
            val m = LinkedHashMap(rawObj)
            if (m.containsKey("skip-cert-verify") || insecure) {
                m["skip-cert-verify"] = JsonPrimitive(insecure)
            }
            JsonObject(m)
        }
        val updated = current.copy(
            security = current.security.copy(insecure = insecure),
            raw = updatedRaw,
        )
        profiles[idx] = updated
        byId[id] = updated
        try {
            saveLocked()
            updated
        } catch (e: Exception) {
            profiles = prevSnapshot.toMutableList()
            rebuildIndexLocked()
            throw e
        }
    }

    /**
     * Exports all profiles in desktop-compatible profiles.json format.
     */
    fun exportJson(): String {
        val snapshot = list()
        return EnpGuardJson.profiles.encodeToString(
            ProfilesDiskState.serializer(),
            ProfilesDiskState(profiles = snapshot),
        ) + "\n"
    }

    /**
     * Imports profiles from a desktop profiles.json snapshot, validating each profile and
     * preserving deduplication and atomic persistence.
     */
    fun importDesktopJson(rawJson: String): List<Profile> {
        val state = EnpGuardJson.profiles.decodeFromString<ProfilesDiskState>(rawJson)
        val validated = state.profiles.map { ProfileSecurity.validateImportedProfile(it) }
        return addMany(validated)
    }

    private fun loadLocked() {
        profiles.clear()
        byId.clear()
        if (!file.exists()) {
            lastLoadedModTime = -1L
            lastLoadedLength = -1L
            return
        }
        val raw = file.readText(Charsets.UTF_8)
        val disk = EnpGuardJson.profiles.decodeFromString<ProfilesDiskState>(raw)
        for (p in disk.profiles) {
            if (p.id.isEmpty()) continue
            profiles.add(p)
            byId[p.id] = p
        }
        lastLoadedModTime = file.lastModified()
        lastLoadedLength = file.length()
    }

    private fun saveLocked() {
        val encoded = EnpGuardJson.profiles.encodeToString(
            ProfilesDiskState.serializer(),
            ProfilesDiskState(profiles = profiles),
        ) + "\n"
        DeviceProtectedStorage.atomicWrite0600(file, encoded.toByteArray(Charsets.UTF_8))
        lastLoadedModTime = file.lastModified()
        lastLoadedLength = file.length()
    }

    private fun findIndexBySourceUriLocked(uri: String): Int {
        if (uri.isEmpty()) return -1
        return profiles.indexOfFirst { it.sourceUri == uri }
    }

    private fun nextIdLocked(): String {
        val raw = ByteArray(8)
        while (true) {
            rng.nextBytes(raw)
            val id = buildString(16) {
                for (b in raw) {
                    val v = b.toInt() and 0xFF
                    append(HEX[v ushr 4])
                    append(HEX[v and 0x0F])
                }
            }
            if (!byId.containsKey(id)) return id
        }
    }

    private fun rebuildIndexLocked() {
        byId = LinkedHashMap(profiles.size)
        for (p in profiles) {
            byId[p.id] = p
        }
    }

    companion object {
        const val FILE_NAME = "profiles.json"
        private const val HEX = "0123456789abcdef"

        fun fromDeviceProtectedStorage(context: Context): ProfileStore =
            ProfileStore(DeviceProtectedStorage.stateDir(context))
    }
}
