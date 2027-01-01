// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.configgen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.enpguard.model.AppConfig
import org.enpguard.model.Engine
import org.enpguard.model.Profile
import org.enpguard.model.Protocol
import org.enpguard.model.RoutingConfig
import org.enpguard.model.Security
import org.enpguard.parser.SubscriptionParser
import org.enpguard.parser.UriParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import java.io.File
import java.util.concurrent.TimeUnit

class ConfigGenTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun xrayGeneratesValidFakeDnsConfigsAndValidatesWithRealXrayBinary() {
        val opts = CoreRuntimeOptions.fromAppConfig(
            cfg = AppConfig.default(),
            serverAddr = "203.0.113.10",
            socksPortOverride = 21808,
            httpPortOverride = 21809,
        )

        val uris = listOf(
            "reality_vision" to "vless://11111111-2222-3333-4444-555555555555@example.com:443?type=tcp&security=reality&flow=xtls-rprx-vision&pbk=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&sid=1234#r1",
            "ws_tls" to "vless://11111111-2222-3333-4444-555555555555@ws.example.com:443?type=ws&security=tls&path=%2Fws&alpn=h2,http/1.1#ws1",
            "grpc_multi" to "vless://11111111-2222-3333-4444-555555555555@grpc.example.com:443?type=grpc&mode=multi&serviceName=svc&security=tls#g1",
            "xhttp_extra" to """vless://11111111-2222-3333-4444-555555555555@x.example.com:443?type=xhttp&mode=auto&path=%2Fxh&security=tls&extra=%7B%22noGRPCHeader%22%3Afalse%7D#xh1""",
            "httpupgrade" to "vless://11111111-2222-3333-4444-555555555555@hu.example.com:443?type=httpupgrade&path=%2Fhu&security=tls#hu1",
        )

        val xrayBin = File("/usr/bin/xray")
        for ((name, uri) in uris) {
            val profile = UriParser.parseUri(uri)
            val jsonStr = XrayConfigGenerator.buildConfig(profile, opts)
            val root = Json.parseToJsonElement(jsonStr).jsonObject

            // Verify unified FakeDNS pool & sniffing invariants
            val fakeDns = root["fakedns"]!!.jsonArray
            assertEquals("198.18.0.0/15", fakeDns[0].jsonObject["ipPool"]!!.jsonPrimitive.content)

            val dns = root["dns"]!!.jsonObject
            assertEquals("UseIPv4", dns["queryStrategy"]!!.jsonPrimitive.content)

            val socksIn = root["inbounds"]!!.jsonArray[0].jsonObject
            assertEquals("Only authenticated socks-in should be exposed", 1, root["inbounds"]!!.jsonArray.size)
            val socksSettings = socksIn["settings"]!!.jsonObject
            assertEquals("password", socksSettings["auth"]!!.jsonPrimitive.content)
            val acct = socksSettings["accounts"]!!.jsonArray[0].jsonObject
            assertEquals(opts.socksUsername, acct["user"]!!.jsonPrimitive.content)
            assertEquals(opts.socksPassword, acct["pass"]!!.jsonPrimitive.content)
            val sniffing = socksIn["sniffing"]!!.jsonObject
            assertTrue(sniffing["enabled"]!!.jsonPrimitive.boolean)
            assertFalse("routeOnly MUST be false when fakedns is active", sniffing["routeOnly"]!!.jsonPrimitive.boolean)
            assertTrue(sniffing["destOverride"]!!.jsonArray.any { it.jsonPrimitive.content == "fakedns" })

            // Verify no desktop sockopt.mark or external API port
            assertNull(root["api"])
            val proxyOut = root["outbounds"]!!.jsonArray[0].jsonObject
            val stream = proxyOut["streamSettings"]!!.jsonObject
            assertNull(stream["sockopt"])
            val vnext = proxyOut["settings"]!!.jsonObject["vnext"]!!.jsonArray[0].jsonObject
            assertEquals("203.0.113.10", vnext["address"]!!.jsonPrimitive.content)

            if (name == "reality_vision") {
                assertEquals("example.com", stream["realitySettings"]!!.jsonObject["serverName"]!!.jsonPrimitive.content)
            }
            if (name == "ws_tls") {
                assertEquals("ws.example.com", stream["wsSettings"]!!.jsonObject["host"]!!.jsonPrimitive.content)
            }

            // Live schema check against host Xray 26+ binary when available
            if (xrayBin.isFile && xrayBin.canExecute()) {
                val cfgFile = tempFolder.newFile("xray-$name.json")
                cfgFile.writeText(jsonStr)
                val (exit, out) = runCommand(listOf(xrayBin.absolutePath, "run", "-test", "-c", cfgFile.absolutePath))
                assertEquals("xray run -test failed for $name:\n$out", 0, exit)
            }
        }
    }

    @Test
    fun xrayRejectsAllowInsecureInXray26() {
        val p = Profile(
            protocol = Protocol.VLESS,
            engine = Engine.XRAY,
            server = "example.com",
            port = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            security = Security(type = "tls", insecure = true),
        )
        val res = runCatching { XrayConfigGenerator.buildConfig(p, CoreRuntimeOptions()) }
        assertTrue(res.isFailure)
    }

    @Test
    fun mihomoGeneratesValidDirectTunFakeIpConfigsAndValidatesWithRealMihomoBinary() {
        val cases = listOf(
            "hysteria2" to "hy2://secret@hy.example.com:443,20000-30000?obfs=salamander&obfs-password=obfsp&pinSHA256=01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF&upmbps=50&downmbps=100#hy",
            "trojan_ws" to "trojan://trpass@tr.example.com:443?type=ws&path=%2Ftr&alpn=h2,http/1.1&fp=chrome#tr",
            "tuic" to "tuic://11111111-2222-3333-4444-555555555555:tuicpw@tuic.example.com:443?congestion_control=bbr&udp_relay_mode=native&reduce_rtt=1#tu",
            "wireguard" to "wireguard://AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=@wg.example.com:51820?publickey=BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB=&presharedkey=CCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCCC=&address=10.0.0.2/32,fd00::2/128&reserved=1,2,3&mtu=1420#wg",
        )

        val mihomoBin = File("/usr/bin/mihomo")
        val yamlLoader = Load(LoadSettings.builder().build())

        for ((name, uri) in cases) {
            val p = UriParser.parseUri(uri)
            val opts = CoreRuntimeOptions.fromAppConfig(
                cfg = AppConfig.default(),
                serverAddr = "203.0.113.20",
                tunFd = 42,
                socksPortOverride = 21808,
                httpPortOverride = 21809,
            )
            val yamlStr = MihomoConfigGenerator.buildConfig(p, opts)

            @Suppress("UNCHECKED_CAST")
            val doc = yamlLoader.loadFromString(yamlStr) as Map<String, Any>
            assertEquals(false, doc["ipv6"])
            assertEquals("off", doc["find-process-mode"])
            assertNull(doc["routing-mark"])
            assertNull(doc["interface-name"])
            assertNull(doc["external-controller"])
            assertNull(doc["socks-port"])
            assertNull(doc["port"])
            assertNull(doc["bind-address"])

            @Suppress("UNCHECKED_CAST")
            val tun = doc["tun"] as Map<String, Any>
            assertEquals(true, tun["enable"])
            assertEquals("gvisor", tun["stack"])
            assertEquals(false, tun["auto-route"])
            assertEquals(false, tun["auto-detect-interface"])
            assertEquals(42, tun["file-descriptor"])

            @Suppress("UNCHECKED_CAST")
            val dns = doc["dns"] as Map<String, Any>
            assertEquals(true, dns["enable"])
            assertEquals("fake-ip", dns["enhanced-mode"])
            assertEquals("198.18.0.0/15", dns["fake-ip-range"])
            assertEquals(false, dns["ipv6"])
            assertEquals(true, dns["respect-rules"])

            @Suppress("UNCHECKED_CAST")
            val rules = doc["rules"] as List<String>
            assertTrue("IPv6 must be explicitly rejected when disabled", rules.contains("IP-CIDR6,::/0,REJECT,no-resolve"))

            @Suppress("UNCHECKED_CAST")
            val proxy = (doc["proxies"] as List<Map<String, Any>>)[0]
            assertEquals("203.0.113.20", proxy["server"])

            if (mihomoBin.isFile && mihomoBin.canExecute()) {
                val workDir = tempFolder.newFolder("mihomo-$name")
                val cfgFile = File(workDir, "config.yaml")
                cfgFile.writeText(yamlStr)
                val (exit, out) = runCommand(listOf(mihomoBin.absolutePath, "-t", "-d", workDir.absolutePath, "-f", cfgFile.absolutePath))
                assertEquals("mihomo -t failed for $name:\n$out\nYAML:\n$yamlStr", 0, exit)
            }
        }
    }

    @Test
    fun mihomoRawYamlSubscriptionTransformsServerAndSniAndValidates() {
        val sub = """
            proxies:
              - name: Edge VLESS
                type: vless
                server: edge.example.com
                port: 443
                uuid: 11111111-2222-3333-4444-555555555555
                tls: true
                network: ws
        """.trimIndent()
        val parsed = SubscriptionParser.parseSubscription(sub.toByteArray(Charsets.UTF_8))
        assertEquals(1, parsed.profiles.size)

        val opts = CoreRuntimeOptions.fromAppConfig(
            cfg = AppConfig.default(),
            serverAddr = "203.0.113.99",
            tunFd = 17,
            socksPortOverride = 21808,
            httpPortOverride = 21809,
        )
        val yamlStr = MihomoConfigGenerator.buildConfig(parsed.profiles[0], opts)

        @Suppress("UNCHECKED_CAST")
        val doc = Load(LoadSettings.builder().build()).loadFromString(yamlStr) as Map<String, Any>

        @Suppress("UNCHECKED_CAST")
        val proxy = (doc["proxies"] as List<Map<String, Any>>)[0]
        assertEquals("proxy", proxy["name"])
        assertEquals("203.0.113.99", proxy["server"])
        assertEquals("edge.example.com", proxy["servername"])

        val mihomoBin = File("/usr/bin/mihomo")
        if (mihomoBin.isFile && mihomoBin.canExecute()) {
            val workDir = tempFolder.newFolder("mihomo-raw")
            val cfgFile = File(workDir, "config.yaml")
            cfgFile.writeText(yamlStr)
            val (exit, out) = runCommand(listOf(mihomoBin.absolutePath, "-t", "-d", workDir.absolutePath, "-f", cfgFile.absolutePath))
            assertEquals("mihomo -t failed for raw sub:\n$out", 0, exit)
        }
    }

    @Test
    fun hysteria2AllowInsecureAlpnAndPinNormalization() {
        val uri = "hysteria2://test-password@203.0.113.20:4433?alpn=h3&fp=firefox&obfs=salamander&obfs-password=test-obfs-password&security=tls&sni=example.com#hy2-test"
        val p = UriParser.parseUri(uri)
        val cfg = AppConfig.default().copy(routing = RoutingConfig(allowInsecure = true))
        val opts = CoreRuntimeOptions.fromAppConfig(
            cfg = cfg,
            serverAddr = "203.0.113.20",
            tunFd = 17,
            socksPortOverride = 21808,
            httpPortOverride = 21809,
        )
        val yamlStr = MihomoConfigGenerator.buildConfig(p, opts)

        @Suppress("UNCHECKED_CAST")
        val doc = Load(LoadSettings.builder().build()).loadFromString(yamlStr) as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        val proxy = (doc["proxies"] as List<Map<String, Any>>)[0]
        assertEquals(true, proxy["skip-cert-verify"])
        assertEquals(listOf("h3"), proxy["alpn"])

        val pinned = UriParser.parseUri("hy2://test-password@203.0.113.20:4433?obfs=none&pinSHA256=sha256/01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF:01:23:45:67:89:AB:CD:EF#pinned")
        val pinnedYaml = MihomoConfigGenerator.buildConfig(pinned, opts)
        @Suppress("UNCHECKED_CAST")
        val pinnedDoc = Load(LoadSettings.builder().build()).loadFromString(pinnedYaml) as Map<String, Any>
        @Suppress("UNCHECKED_CAST")
        val pinnedProxy = (pinnedDoc["proxies"] as List<Map<String, Any>>)[0]
        assertFalse(pinnedProxy.containsKey("obfs"))
        assertEquals(false, pinnedProxy["skip-cert-verify"])
        assertEquals("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", pinnedProxy["fingerprint"])

        // Probe configs must be minimal (outbound-only) without inbounds/TUN.
        val mihomoProbe = MihomoConfigGenerator.buildProbeConfig(p, opts)
        @Suppress("UNCHECKED_CAST")
        val probeDoc = Load(LoadSettings.builder().build()).loadFromString(mihomoProbe) as Map<String, Any>
        assertFalse(probeDoc.containsKey("tun"))
        assertEquals(1, (probeDoc["proxies"] as List<*>).size)

        val vless = UriParser.parseUri("vless://11111111-2222-3333-4444-555555555555@example.com:443?type=tcp&security=reality&flow=xtls-rprx-vision&pbk=aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa&sid=1234#r1")
        val xrayProbe = XrayConfigGenerator.buildProbeConfig(vless, opts)
        val xrayProbeObj = Json.parseToJsonElement(xrayProbe).jsonObject
        assertFalse(xrayProbeObj.containsKey("inbounds"))
        assertFalse(xrayProbeObj.containsKey("fakedns"))
        assertEquals(2, xrayProbeObj["outbounds"]!!.jsonArray.size)

        val mihomoBin = File("/usr/bin/mihomo")
        if (mihomoBin.isFile && mihomoBin.canExecute()) {
            val workDir = tempFolder.newFolder("mihomo-hy2-allow-insecure")
            val cfgFile = File(workDir, "config.yaml")
            cfgFile.writeText(yamlStr)
            val (exit, out) = runCommand(listOf(mihomoBin.absolutePath, "-t", "-d", workDir.absolutePath, "-f", cfgFile.absolutePath))
            assertEquals("mihomo -t failed for hy2 allowInsecure:\n$out", 0, exit)
        }
    }

    @Test
    fun hevTunnelConfigDisablesMapDnsAndRespectsIpv6Flag() {
        val v4OnlyYaml = HevTunnelConfigGenerator.buildConfig(CoreRuntimeOptions(enableIpv6 = false, socksPort = 10808))
        assertFalse("mapdns must not be enabled (conflicts with FakeIP)", v4OnlyYaml.contains("mapdns"))
        assertTrue(v4OnlyYaml.contains("ipv4: 172.19.0.1"))
        assertFalse("ipv6 must be omitted when enableIpv6=false", v4OnlyYaml.contains("ipv6:"))
        assertTrue(v4OnlyYaml.contains("udp: 'udp'"))

        val dualStackYaml = HevTunnelConfigGenerator.buildConfig(
            CoreRuntimeOptions(
                enableIpv6 = true,
                socksPort = 10808,
                socksUsername = "u1234567890",
                socksPassword = "p1234567890",
            ),
        )
        assertTrue(dualStackYaml.contains("ipv6: 'fd76:706e:6400::1'"))
        assertTrue(dualStackYaml.contains("address: '127.0.0.1'"))
        assertTrue(dualStackYaml.contains("username: 'u1234567890'"))
        assertTrue(dualStackYaml.contains("password: 'p1234567890'"))
    }

    private fun runCommand(cmd: List<String>): Pair<Int, String> {
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        val finished = proc.waitFor(15, TimeUnit.SECONDS)
        if (!finished) {
            proc.destroyForcibly()
            return -1 to "timed out: $output"
        }
        return proc.exitValue() to output
    }
}
