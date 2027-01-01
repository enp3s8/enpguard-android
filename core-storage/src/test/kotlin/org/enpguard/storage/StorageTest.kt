// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.storage

import org.enpguard.model.AppConfig
import org.enpguard.model.AutoConnectConfig
import org.enpguard.model.Engine
import org.enpguard.model.Profile
import org.enpguard.model.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class StorageTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun profileStoreCrudDeduplicateAndPermissions() {
        val dir = tempFolder.newFolder("state")
        val st = ProfileStore(dir)

        val p1 = st.add(
            Profile(
                name = "Initial",
                protocol = Protocol.VLESS,
                engine = Engine.XRAY,
                server = "example.com",
                port = 443,
                sourceUri = "vless://uuid@example.com:443#Initial",
            ),
        )
        assertEquals(16, p1.id.length)
        assertTrue(p1.id.all { it in '0'..'9' || it in 'a'..'f' })

        val perms = Files.getPosixFilePermissions(File(dir, "profiles.json").toPath())
        assertEquals("rw-------", PosixFilePermissions.toString(perms))

        // Duplicate SourceURI updates name and preserves ID.
        val p1Dup = st.add(
            Profile(
                name = "Renamed",
                protocol = Protocol.VLESS,
                engine = Engine.XRAY,
                server = "example.com",
                port = 443,
                sourceUri = "vless://uuid@example.com:443#Initial",
            ),
        )
        assertEquals(p1.id, p1Dup.id)
        assertEquals("Renamed", p1Dup.name)

        // Re-open store from disk.
        val st2 = ProfileStore(dir)
        val got = st2.get(p1.id)
        assertNotNull(got)
        assertEquals("Renamed", got!!.name)

        st2.delete(p1.id)
        assertNull(st2.get(p1.id))

        val delAgain = runCatching { st2.delete(p1.id) }
        assertTrue(delAgain.exceptionOrNull() is ProfileNotFoundException)
    }

    @Test
    fun profileStoreDesktopJsonExportAndImportCompatibility() {
        val dir = tempFolder.newFolder("import_state")
        val st = ProfileStore(dir)

        val desktopProfilesJson = """
            {
              "profiles": [
                {
                  "id": "deadbeef01020304",
                  "name": "Desktop VLESS",
                  "protocol": "vless",
                  "engine": "xray",
                  "server": "vpn.example.com",
                  "port": 443,
                  "uuid": "11111111-2222-3333-4444-555555555555",
                  "flow": "xtls-rprx-vision",
                  "encryption": "none",
                  "security": {
                    "type": "reality",
                    "sni": "www.microsoft.com",
                    "fingerprint": "chrome",
                    "public_key": "pubKey",
                    "short_id": "a1b2"
                  },
                  "source_uri": "vless://11111111-2222-3333-4444-555555555555@vpn.example.com:443#Desktop",
                  "created_at": "2026-11-28T10:00:00Z"
                }
              ]
            }
        """.trimIndent()

        val imported = st.importDesktopJson(desktopProfilesJson)
        assertEquals(1, imported.size)
        assertEquals("Desktop VLESS", imported[0].name)

        val toggled = st.setInsecure(imported[0].id, true)
        assertTrue(toggled.security.insecure)
        assertTrue(ProfileStore(dir).get(imported[0].id)!!.security.insecure)

        val exported = st.exportJson()
        assertTrue(exported.contains("\"profiles\""))
        assertTrue(exported.contains("\"source_uri\""))
        assertTrue(exported.contains("\"public_key\""))

        // Reject invalid / disallowed profiles in desktop JSON import
        val badPortJson = """
            {"profiles":[{"name":"BadPort","protocol":"vless","engine":"xray","server":"example.com","port":0}]}
        """.trimIndent()
        assertTrue(runCatching { st.importDesktopJson(badPortJson) }.isFailure)

        val badRawTypeJson = """
            {"profiles":[{"name":"DirectBypass","protocol":"mihomo-raw","engine":"mihomo","server":"example.com","port":443,"raw":{"type":"direct","server":"example.com","port":443}}]}
        """.trimIndent()
        assertTrue(runCatching { st.importDesktopJson(badRawTypeJson) }.isFailure)
    }

    @Test
    fun configStoreLoadMissingSaveAndAutoConnectSelection() {
        val dir = tempFolder.newFolder("cfg_state")
        val store = ConfigStore(dir)

        // Missing config.json returns valid default
        val def = store.load()
        assertEquals(10808, def.socksPort)
        assertEquals("172.19.0.1/30", def.tun.ipv4)

        val saved = store.updateLastConnectedProfile("abcd1234abcd1234")
        assertEquals("abcd1234abcd1234", saved.autoConnect.profileId)
        assertEquals("abcd1234abcd1234", store.load().autoConnect.profileId)

        // Unknown field rejection
        File(dir, ConfigStore.FILE_NAME).writeText("""{"bogus":1}""")
        assertTrue(runCatching { store.load() }.isFailure)

        // Auto-connect profile selection priority (ensure-tun.sh parity)
        val p1 = Profile(id = "id1", name = "P1", protocol = Protocol.VLESS, engine = Engine.XRAY, server = "a", port = 443)
        val p2 = Profile(id = "id2", name = "P2", protocol = Protocol.HYSTERIA2, engine = Engine.MIHOMO, server = "b", port = 443)
        val list = listOf(p1, p2)

        assertEquals(
            "id2",
            ConfigStore.pickAutoConnectProfileId(
                AppConfig.default().copy(autoConnect = AutoConnectConfig(enabled = true, profileId = "id2")),
                list,
                activeProfileId = "id1",
            ),
        )
        assertEquals(
            "id2",
            ConfigStore.pickAutoConnectProfileId(
                AppConfig.default().copy(autoConnect = AutoConnectConfig(enabled = true, profileId = "deleted")),
                list,
                activeProfileId = "id2",
            ),
        )
        assertEquals(
            "id1",
            ConfigStore.pickAutoConnectProfileId(
                AppConfig.default(),
                list,
                activeProfileId = null,
            ),
        )
        assertNull(ConfigStore.pickAutoConnectProfileId(AppConfig.default(), emptyList(), null))
    }
}
