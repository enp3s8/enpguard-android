# enpguard-android

A no-root Android VPN client (`minSdk 26` / `targetSdk 35`) built on isolated **Xray-core** and **Mihomo** native engines with a **Material 3** Jetpack Compose interface matching the companion [**enpguard-desktop**](https://github.com/enp3s8/enpguard-desktop) Linux client.

All routing runs through Android's standard `VpnService` API with process separation: the UI, VPN service, Xray runtime, and Mihomo runtime each live in their own Android process so switching engines never drops your TUN interface or leaks traffic.

## Download

Prebuilt signed APKs (`arm64-v8a`, 16 KB page-aligned for Android 15+) are available on the [**Releases**](https://github.com/enp3s8/enpguard-android/releases/latest) page.

- Verify the downloaded APK against the `SHA256SUMS.txt` attached to each release.
- **Release signing certificate SHA-256:** `ea238fcc401aca0ad92c839c7066398b746a773a53de8197a732bad2c5f0a8e0`

## Highlights

- **Material 3 UI (Dark & Light, EN / RU)** — centerpiece connect button with live session traffic graph, single-tap node switching, and Quick Settings tile.
- **Multi-Protocol & Subscriptions** — VLESS (Vision / Reality / XHTTP / WS / gRPC / HTTPUpgrade via Xray), Hysteria2, Trojan, TUIC, WireGuard, Base64/plain subscriptions, Clash/Mihomo YAML subscriptions, QR scanner (camera + gallery), and desktop-compatible `profiles.json` import/export.
- **Leak Protection & Resilience** — unified FakeIP DNS (`198.18.0.0/15`, TUN `172.19.0.1/30`), IPv6 capture and blocking by default (`::/0`), Always-on VPN & Lockdown Mode support, Direct Boot auto-connect, Wi-Fi ↔ cellular handover recovery, and fail-closed auto-restart backoff.
- **Routing & Diagnostics** — `Rule` / `Global` / `Direct` modes, custom bypass domains and CIDRs, per-app split tunneling, end-to-end proxy latency probing (Unified Delay), 11-service regional unlock check, and live log viewer.

## Process Isolation Architecture

- **`:app`** — Jetpack Compose UI, URI/subscription/QR parsers, config generators, storage, and diagnostics (pure Kotlin, zero Go runtime overhead).
- **`:vpn`** — `EnpGuardVpnService` (`VpnService` + `specialUse` foreground service), owns the TUN file descriptor, tracks physical networks (`NetworkMonitor`), and exposes an abstract Unix socket `@enpguard_protect_<uuid>` (kernel `SO_PEERCRED` UID verified) for `VpnService.protect()`.
- **`:core_xray`** — `XrayWorkerService`, hosting `libxray_bridge.so`, `libhev_socks5_tunnel.so`, and `libxray_jni.so` over an ephemeral per-session authenticated loopback SOCKS5 link.
- **`:core_mihomo`** — `MihomoWorkerService`, hosting `libmihomo_bridge.so` and `libmihomo_jni.so` directly on the passed `tun.file-descriptor`.

## Build from Source

### 1. Build Native Libraries (16 KB Page-Aligned)

Requires Android NDK `27.3.13750724` and Go 1.26+:

```bash
./native/build-native.sh
# Or build arm64-v8a only (for release):
./native/build-native.sh arm64-v8a
```

Builds `libxray_bridge.so`, `libhev_socks5_tunnel.so`, and `libmihomo_bridge.so` and verifies `0x4000` (16 KB) `PT_LOAD` ELF alignment via `llvm-readelf`.

### 2. Run Unit Tests

```bash
(cd native/core-common && go test -v ./...)
./gradlew :core-model:test :core-parser:test :core-configgen:test :core-storage:testDebugUnitTest :vpn-service:testDebugUnitTest :core-diagnostics:testDebugUnitTest
```

### 3. Build APKs

- **Debug (`arm64-v8a` + `x86_64`):**
  ```bash
  ./gradlew :app:assembleDebug
  ```
- **Release (`arm64-v8a`, R8 minified & resource-shrunk):**
  Copy `keystore.properties.example` to `keystore.properties` (gitignored) or export `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD`, then run:
  ```bash
  ./gradlew :app:assembleRelease
  ```
  If no signing config is provided, Gradle produces `app/build/outputs/apk/release/app-release-unsigned.apk` (sign with `apksigner` using V2+V3 before installing).

## License & Third-Party Notices

**enpguard-android** is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)** — see [LICENSE](LICENSE).

- **Xray-core** (`github.com/xtls/xray-core`) — **Mozilla Public License 2.0 (MPL-2.0)**. Compatible with GNU GPLv3 under MPL-2.0 Section 3.3 (Larger Work); MPL-covered files remain available under MPL-2.0.
- **Mihomo** (`github.com/metacubex/mihomo`) — **GNU GPLv3**.
- **hev-socks5-tunnel** (`native/hev-socks5-tunnel`) — **MIT** (with lwIP under BSD-3-Clause, libyaml and hev-task-system under MIT).
- **AndroidX / Jetpack Compose / CameraX / ZXing / OkHttp / SnakeYAML Engine** — **Apache-2.0**.
