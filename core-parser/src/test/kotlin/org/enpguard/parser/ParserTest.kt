// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.parser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.enpguard.model.Engine
import org.enpguard.model.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ParserTest {

    @Test
    fun parseVlessRealityVision() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@203.0.113.10:443?type=tcp&security=reality&flow=xtls-rprx-vision&sni=www.microsoft.com&pbk=pubKeyValue&sid=a1b2&spx=%2F&pqv=mlDsaPub#DE%20%D0%A1%D0%B5%D1%80%D0%B2%D0%B5%D1%80"
        val p = UriParser.parseUri(uri)
        assertEquals(Engine.XRAY, p.engine)
        assertEquals(Protocol.VLESS, p.protocol)
        assertEquals("DE Сервер", p.name)
        assertEquals("xtls-rprx-vision", p.flow)
        assertEquals("tcp", p.transport.type)
        assertEquals("reality", p.security.type)
        assertEquals("chrome", p.security.fingerprint)
        assertEquals("pubKeyValue", p.security.publicKey)
        assertEquals("a1b2", p.security.shortId)
        assertEquals("/", p.security.spiderX)
        assertEquals("mlDsaPub", p.security.mldsa65Verify)
    }

    @Test
    fun parseVlessWsTls() {
        val uri = "vless://uuid-1@ws.example.com:8443?type=ws&security=tls&sni=ws.example.com&host=cdn.example.com&path=%2Fws%3Fed%3D2048&alpn=h2,http/1.1#ws"
        val p = UriParser.parseUri(uri)
        assertEquals("ws", p.transport.type)
        assertEquals("cdn.example.com", p.transport.host)
        assertEquals("/ws?ed=2048", p.transport.path)
        assertEquals(listOf("h2", "http/1.1"), p.security.alpn)
    }

    @Test
    fun parseVlessGrpcMultiAndDefaultName() {
        val uri = "vless://uuid-2@grpc.example.com:443?type=grpc&mode=multi&serviceName=tunSvc&authority=auth.example.com&security=tls"
        val p = UriParser.parseUri(uri)
        assertEquals("grpc", p.transport.type)
        assertEquals("multi", p.transport.mode)
        assertEquals("tunSvc", p.transport.serviceName)
        assertEquals("auth.example.com", p.transport.authority)
        assertEquals("vless grpc.example.com:443", p.name)
    }

    @Test
    fun parseVlessXhttpIpv6ExtraJson() {
        val uri = """vless://uuid-3@[2001:db8::1]:443?type=xhttp&mode=auto&host=x.example.com&path=%2Fxh&security=tls&extra=%7B%22noGRPCHeader%22%3Afalse%7D#v6"""
        val p = UriParser.parseUri(uri)
        assertEquals("2001:db8::1", p.server)
        assertEquals(443, p.port)
        assertEquals("xhttp", p.transport.type)
        assertEquals("auto", p.transport.mode)
        val extraObj = p.transport.extra as? JsonObject
        assertNotNull(extraObj)
        assertEquals(false, extraObj!!["noGRPCHeader"]!!.jsonPrimitive.boolean)
        assertEquals("""{"noGRPCHeader":false}""", Json.encodeToString(p.transport.extra))
    }

    @Test
    fun parseHysteria2PortHoppingAndObfs() {
        val uri = "hy2://user:pa%20ss@hy.example.com:443,20000-30000?obfs=salamander&obfs-password=obfsKey%2B1&sni=hy.example.com&insecure=1&upmbps=50&downmbps=100#hy"
        val p = UriParser.parseUri(uri)
        assertEquals(Engine.MIHOMO, p.engine)
        assertEquals(Protocol.HYSTERIA2, p.protocol)
        assertEquals(443, p.port)
        assertEquals("user:pa ss", p.password)
        val hy2 = p.hysteria2!!
        assertEquals("443,20000-30000", hy2.ports)
        assertEquals("salamander", hy2.obfs)
        assertEquals("obfsKey+1", hy2.obfsPassword)
        assertEquals(50, hy2.upMbps)
        assertEquals(100, hy2.downMbps)
        assertTrue(p.security.insecure)
    }

    @Test
    fun parseHysteria2AliasWithMport() {
        val uri = "hysteria2://pass@hy2.example.com:8443?mport=10000-20000&sni=hy2.example.com"
        val p = UriParser.parseUri(uri)
        assertEquals(8443, p.port)
        assertEquals("10000-20000", p.hysteria2!!.ports)
    }

    @Test
    fun parseTrojanWs() {
        val uri = "trojan://trpass@tr.example.com:443?type=ws&path=%2Ftr&host=cdn.tr&sni=tr.example.com&fp=firefox"
        val p = UriParser.parseUri(uri)
        assertEquals(Engine.MIHOMO, p.engine)
        assertEquals(Protocol.TROJAN, p.protocol)
        assertEquals("ws", p.transport.type)
        assertEquals("/tr", p.transport.path)
        assertEquals("firefox", p.security.fingerprint)
    }

    @Test
    fun parseTuic() {
        val uri = "tuic://11111111-1111-1111-1111-111111111111:tuicpass@tuic.example.com:443?congestion_control=bbr&udp_relay_mode=quic&reduce_rtt=1&sni=tuic.example.com"
        val p = UriParser.parseUri(uri)
        assertEquals(Engine.MIHOMO, p.engine)
        assertEquals(Protocol.TUIC, p.protocol)
        assertEquals("11111111-1111-1111-1111-111111111111", p.uuid)
        assertEquals("tuicpass", p.password)
        assertTrue(p.tuic!!.reduceRtt)
        assertEquals("quic", p.tuic!!.udpRelayMode)
    }

    @Test
    fun parseWireGuardRawPlusSlashAndPercentEncodedKeys() {
        val rawUri = "wireguard://priv+Key/with/Slash=@wg.example.com:51820?publickey=pub+Key/Abc=&presharedkey=psk+Key/123=&address=10.0.0.2/32,fd00::2/128&reserved=1,2,3&mtu=1280#wg-raw"
        val p1 = UriParser.parseUri(rawUri)
        assertEquals(Engine.MIHOMO, p1.engine)
        assertEquals(Protocol.WIREGUARD, p1.protocol)
        val wg1 = p1.wireguard!!
        assertEquals("priv+Key/with/Slash=", wg1.privateKey)
        assertEquals("pub+Key/Abc=", wg1.publicKey)
        assertEquals("psk+Key/123=", wg1.preSharedKey)
        assertEquals(listOf(1, 2, 3), wg1.reserved)
        assertEquals(1280, wg1.mtu)

        val encUri = "wg://priv%2BKey%2F1%3D@wg.example.com:51820?publicKey=pub%2BKey%2F2%3D&ip=10.8.0.2/24"
        val p2 = UriParser.parseUri(encUri)
        assertEquals("priv+Key/1=", p2.wireguard!!.privateKey)
        assertEquals("pub+Key/2=", p2.wireguard!!.publicKey)
    }

    @Test
    fun parsesHysteria2AliasesAlpnAndStripsObfsNone() {
        val uri = "hy2://test-password@203.0.113.20:4433?alpn=h3&obfs=none&ports=4433,5000-5010&up=100&down=200&peer=example.com&allow_insecure=1#hy2-aliases"
        val p = UriParser.parseUri(uri)
        assertEquals("example.com", p.security.sni)
        assertTrue(p.security.insecure)
        assertEquals(listOf("h3"), p.security.alpn)
        val hy2 = p.hysteria2!!
        assertEquals("", hy2.obfs)
        assertEquals("4433,5000-5010", hy2.ports)
        assertEquals(100, hy2.upMbps)
        assertEquals(200, hy2.downMbps)
    }

    @Test
    fun rejectsInvalidUris() {
        val badUris = listOf(
            "vmess://eyJhZGQiOiIxLjIuMy40In0=",
            "vless://uuid@example.com:443?security=reality&sni=www.microsoft.com",
            "vless://uuid@example.com:443?type=xhttp&extra=not-json",
            "wireguard://priv@wg.example.com:51820?publickey=pub&address=10.0.0.2/32&reserved=1,2",
        )
        for (u in badUris) {
            val res = runCatching { UriParser.parseUri(u) }
            assertTrue("Expected failure for $u", res.isFailure)
        }
    }

    @Test
    fun parseSubscriptionBase64AndYaml() {
        val lines = "vless://u1@a.example.com:443?security=tls#n1\nhy2://pw@b.example.com:443#n2\ninvalid://foo\n"
        val b64 = Base64.getEncoder().encodeToString(lines.toByteArray(Charsets.UTF_8))

        val sub1 = SubscriptionParser.parseSubscription(b64.toByteArray(Charsets.UTF_8))
        assertEquals(2, sub1.profiles.size)
        assertEquals(1, sub1.warnings.size)

        // Also test unpadded URL-safe Base64
        val b64UrlUnpadded = Base64.getUrlEncoder().withoutPadding().encodeToString(lines.toByteArray(Charsets.UTF_8))
        val subUrl = SubscriptionParser.parseSubscription(b64UrlUnpadded.toByteArray(Charsets.UTF_8))
        assertEquals(2, subUrl.profiles.size)

        val yamlSub = """
            proxies:
              - name: Tokyo HY2
                type: hysteria2
                server: jp.example.com
                port: 443
                password: secret
              - name: Broken
                type: trojan
        """.trimIndent()
        val sub2 = SubscriptionParser.parseSubscription(yamlSub.toByteArray(Charsets.UTF_8))
        assertEquals(1, sub2.profiles.size)
        assertEquals(1, sub2.warnings.size)
        assertEquals(Engine.MIHOMO, sub2.profiles[0].engine)
        assertEquals(Protocol.MIHOMO_RAW, sub2.profiles[0].protocol)
        assertNotNull(sub2.profiles[0].raw)
    }

    @Test
    fun rejectsDisallowedMihomoRawTypesStripsForbiddenKeysAndBlocksYamlAliases() {
        val yamlSub = """
            proxies:
              - name: DirectSneak
                type: direct
                server: example.com
                port: 443
              - name: PlainHttp
                type: http
                server: 127.0.0.1
                port: 8080
              - name: SafeTrojan
                type: trojan
                server: tr.example.com
                port: 443
                password: secret
                interface-name: wlan0
                routing-mark: 255
                dialer-proxy: other
                skip-cert-verify: true
        """.trimIndent()
        val parsed = SubscriptionParser.parseSubscription(yamlSub.toByteArray(Charsets.UTF_8))
        assertEquals(1, parsed.profiles.size)
        assertEquals(2, parsed.warnings.size)
        val p = parsed.profiles[0]
        assertEquals("SafeTrojan", p.name)
        assertTrue(p.security.insecure)
        assertTrue("interface-name" !in p.raw!!)
        assertTrue("routing-mark" !in p.raw!!)
        assertTrue("dialer-proxy" !in p.raw!!)

        // YAML alias bomb must be rejected (maxAliasesForCollections = 0)
        val yamlBomb = """
            a: &a ["x", "x"]
            b: &b [*a, *a]
            proxies:
              - name: Bomb
                type: trojan
                server: example.com
                port: 443
                extra: *b
        """.trimIndent()
        val bombRes = runCatching { SubscriptionParser.parseSubscription(yamlBomb.toByteArray(Charsets.UTF_8)) }
        assertTrue(bombRes.isFailure)
    }

    @Test
    fun sanitizesXhttpExtraAndBlocksNonHttpsOrPrivateSubscriptionUrls() {
        val withSockopt = """vless://uuid@x.example.com:443?type=xhttp&security=tls&extra=%7B%22noGRPCHeader%22%3Atrue%2C%22sockopt%22%3A%7B%22mark%22%3A1%7D%7D#xh"""
        val p = UriParser.parseUri(withSockopt)
        val extraObj = p.transport.extra as JsonObject
        assertTrue("sockopt" !in extraObj)
        assertEquals(true, extraObj["noGRPCHeader"]!!.jsonPrimitive.boolean)

        val withLoopbackDl = """vless://uuid@x.example.com:443?type=xhttp&security=tls&extra=%7B%22downloadSettings%22%3A%7B%22address%22%3A%22127.0.0.1%22%7D%7D#xh2"""
        assertTrue(runCatching { UriParser.parseUri(withLoopbackDl) }.isFailure)

        val httpRes = runCatching {
            kotlinx.coroutines.runBlocking { SubscriptionParser.fetchSubscription("http://example.com/sub") }
        }
        assertTrue(httpRes.isFailure)

        val lanRes = runCatching {
            kotlinx.coroutines.runBlocking { SubscriptionParser.fetchSubscription("https://192.168.1.1/sub") }
        }
        assertTrue(lanRes.isFailure)
    }
}
