# enpguard-android

Android VPN client (`minSdk 26` / `targetSdk 35`) powered by isolated **`xray-core`** and **`mihomo`** native engines over standard Android `VpnService` (no root required), featuring a Material 3 Jetpack Compose UI matching the companion [**enpguard-desktop**](https://github.com/enp3s8/enpguard-desktop) Linux client.

## Process Isolation Architecture

- **`:app`** — Material 3 Jetpack Compose UI (EN/RU), URI & subscription parser (VLESS, Hysteria2, Trojan, TUIC, WireGuard, Clash/Mihomo YAML), QR scanner (CameraX + ZXing), Device Protected Storage (`profiles.json` compatible with `enpguard-desktop` / `vpn-daemon`), config generators, and 11-service geo-unlock diagnostics (pure Kotlin, zero Go runtime overhead).
- **`:vpn`** — `EnpGuardVpnService` (`VpnService` + `ForegroundService` with `specialUse`), owns original `tunFd`, FakeIP DNS (`198.18.0.0/15`, TUN `172.19.0.1/30`), IPv6 leak blocking (`::/0`), Always-on/Lockdown, `NetworkMonitor`, fail-closed worker restart backoff, and abstract UDS `@enpguard_protect_<uuid>` (`SO_PEERCRED` UID verified).
- **`:core_xray`** — `XrayWorkerService`, loads `libxray_bridge.so` + `libhev_socks5_tunnel.so` + `libxray_jni.so` (1 Go runtime) connected via ephemeral per-session authenticated loopback SOCKS5.
- **`:core_mihomo`** — `MihomoWorkerService`, loads `libmihomo_bridge.so` (direct `tun.file-descriptor`, `dns.respect-rules: true`) + `libmihomo_jni.so` (1 Go runtime).

## Build & Verification

### 1. Build Native Libraries (16 KB Page-Aligned)
```bash
./native/build-native.sh
```
Builds `libxray_bridge.so`, `libhev_socks5_tunnel.so`, and `libmihomo_bridge.so` (`netgo,with_gvisor,cmfa,with_low_memory,no_tailscale,no_zerotier,no_easytier,no_fake_tcp`) for `arm64-v8a` and `x86_64`, verifying `0x4000` `PT_LOAD` alignment via `llvm-readelf`.

### 2. Run Unit Tests
```bash
(cd native/core-common && go test -v ./...)
./gradlew :core-model:test :core-parser:test :core-configgen:test :core-storage:testDebugUnitTest :vpn-service:testDebugUnitTest :core-diagnostics:testDebugUnitTest
```

### 3. Build APKs
- **Debug (`arm64-v8a`, `x86_64`):**
  ```bash
  ./gradlew :app:assembleDebug
  ```
- **Release (`arm64-v8a` only, R8 minified & resource-shrunk):**
  Copy `keystore.properties.example` to `keystore.properties` (gitignored) or export `KEYSTORE_FILE`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`, then run:
  ```bash
  ./gradlew :app:assembleRelease
  ```
  Unsigned output (when signing env/properties are omitted): `app/build/outputs/apk/release/app-release-unsigned.apk` (sign with `apksigner` using V2+V3 signing before installing).

## License & Third-Party Notices

**enpguard-android** is licensed under the **GNU General Public License v3.0 or later (GPL-3.0-or-later)** — see [LICENSE](LICENSE).

Third-party components and license compatibility:
- **xray-core** (`github.com/xtls/xray-core`) — licensed under the **Mozilla Public License 2.0 (MPL-2.0)**. Under MPL-2.0 Section 3.3, combining MPL-2.0 modules in a GNU GPLv3 Larger Work is permitted while MPL-covered files remain available under MPL-2.0.
- **mihomo** (`github.com/metacubex/mihomo`) — licensed under **GNU GPLv3**.
- **hev-socks5-tunnel** (`native/hev-socks5-tunnel`) — licensed under **MIT** (bundling lwIP under BSD-3-Clause, libyaml and hev-task-system under MIT).
- **AndroidX / Jetpack Compose / CameraX / ZXing / OkHttp / SnakeYAML Engine** — licensed under **Apache-2.0** (compatible with GNU GPLv3).
