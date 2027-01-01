# Native Core Bridges (Stage 2)

This directory will host the independent native build units:

- `core-common/` — shared Go helpers: abstract UDS `@enpguard_protect_<uuid>` (`SCM_RIGHTS`), `net.DefaultResolver` override via `ProtectFd`, `golang.org/x/crypto/x509roots/fallback`, `debug.SetMemoryLimit`.
- `core-xray/` — isolated `go.mod` for `xray-core` -> `libxray_bridge.so`.
- `core-mihomo/` — isolated `go.mod` for `MetaCubeX/mihomo` -> `libmihomo_bridge.so`.
- `hev-socks5-tunnel/` — C/lwIP TUN-to-SOCKS5 dataplane for `xray-core` -> `libhev_socks5_tunnel.so`.
- `build-native.sh` — cross-compilation script for `arm64-v8a` (release) and `x86_64` (debug) with `-tags netgo` and `-Wl,-z,max-page-size=16384`.
