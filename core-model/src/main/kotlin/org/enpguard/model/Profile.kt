// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Target proxy engine executing a profile.
 * JSON values match desktop vpn-daemon ("xray", "mihomo").
 */
@Serializable
enum class Engine {
    @SerialName("xray")
    XRAY,

    @SerialName("mihomo")
    MIHOMO,
}

/**
 * Proxy protocol of an imported profile.
 * JSON values match desktop vpn-daemon verbatim.
 */
@Serializable
enum class Protocol {
    @SerialName("vless")
    VLESS,

    @SerialName("hysteria2")
    HYSTERIA2,

    @SerialName("trojan")
    TROJAN,

    @SerialName("tuic")
    TUIC,

    @SerialName("wireguard")
    WIREGUARD,

    @SerialName("mihomo-raw")
    MIHOMO_RAW,
}

@Serializable
data class Transport(
    val type: String = "",
    val path: String = "",
    val host: String = "",
    @SerialName("service_name")
    val serviceName: String = "",
    val mode: String = "",
    val authority: String = "",
    val extra: JsonElement? = null,
)

@Serializable
data class Security(
    val type: String = "",
    val sni: String = "",
    val alpn: List<String> = emptyList(),
    val fingerprint: String = "",
    val insecure: Boolean = false,
    @SerialName("public_key")
    val publicKey: String = "",
    @SerialName("short_id")
    val shortId: String = "",
    @SerialName("spider_x")
    val spiderX: String = "",
    @SerialName("mldsa65_verify")
    val mldsa65Verify: String = "",
)

@Serializable
data class Hysteria2Opts(
    val ports: String = "",
    val obfs: String = "",
    @SerialName("obfs_password")
    val obfsPassword: String = "",
    @SerialName("up_mbps")
    val upMbps: Int = 0,
    @SerialName("down_mbps")
    val downMbps: Int = 0,
    @SerialName("pin_sha256")
    val pinSha256: String = "",
)

@Serializable
data class TUICOpts(
    @SerialName("congestion_control")
    val congestionControl: String = "",
    @SerialName("udp_relay_mode")
    val udpRelayMode: String = "",
    @SerialName("reduce_rtt")
    val reduceRtt: Boolean = false,
    @SerialName("disable_sni")
    val disableSni: Boolean = false,
)

@Serializable
data class WireGuardOpts(
    @SerialName("private_key")
    val privateKey: String = "",
    @SerialName("public_key")
    val publicKey: String = "",
    @SerialName("pre_shared_key")
    val preSharedKey: String = "",
    val address: List<String> = emptyList(),
    val reserved: List<Int> = emptyList(),
    val mtu: Int = 0,
)

/**
 * Imported proxy profile.
 * Serialized format is 100% compatible with desktop vpn-daemon profiles.json.
 */
@Serializable
data class Profile(
    val id: String = "",
    val name: String = "",
    val protocol: Protocol,
    val engine: Engine,
    val server: String,
    val port: Int,
    val uuid: String = "",
    val password: String = "",
    val flow: String = "",
    val encryption: String = "",
    val transport: Transport = Transport(),
    val security: Security = Security(),
    val hysteria2: Hysteria2Opts? = null,
    val tuic: TUICOpts? = null,
    val wireguard: WireGuardOpts? = null,
    val raw: JsonObject? = null,
    @SerialName("source_uri")
    val sourceUri: String = "",
    val subscription: String = "",
    @SerialName("created_at")
    val createdAt: String = "",
) {
    fun summary(): ProfileSummary = ProfileSummary(
        id = id,
        name = name,
        protocol = protocol,
        engine = engine,
        server = server,
        port = port,
    )
}

@Serializable
data class ProfileSummary(
    val id: String,
    val name: String,
    val protocol: Protocol,
    val engine: Engine,
    val server: String,
    val port: Int,
)

/**
 * Top-level wrapper for profiles.json matching desktop vpn-daemon diskState.
 */
@Serializable
data class ProfilesDiskState(
    val profiles: List<Profile>,
)
