// SPDX-License-Identifier: GPL-3.0-or-later
package corecommon

import (
	"encoding/json"
	"runtime/debug"

	// Embed Mozilla NSS CA root bundle fallback so TLS verification succeeds under -tags netgo
	// even on custom Android ROMs where /system/etc/security/cacerts or APEX cacerts fail to load.
	_ "golang.org/x/crypto/x509roots/fallback"
)

// StatsSnapshot is serialized to JSON for CoreGetStats().
type StatsSnapshot struct {
	TxBytes     uint64 `json:"tx_bytes"`
	RxBytes     uint64 `json:"rx_bytes"`
	ActiveConns int    `json:"active_conns"`
}

// MarshalStats encodes traffic stats into compact JSON.
func MarshalStats(tx, rx uint64, conns int) string {
	b, err := json.Marshal(StatsSnapshot{
		TxBytes:     tx,
		RxBytes:     rx,
		ActiveConns: conns,
	})
	if err != nil {
		return `{"tx_bytes":0,"rx_bytes":0,"active_conns":0}`
	}
	return string(b)
}

// TuneAndroidGC configures conservative Go GC limits suitable for Android background VPN workers
// to stay well below Low Memory Killer (LMK) thresholds.
func TuneAndroidGC(memoryLimitMiB int64) {
	if memoryLimitMiB <= 0 {
		memoryLimitMiB = 64
	}
	debug.SetGCPercent(40)
	debug.SetMemoryLimit(memoryLimitMiB << 20)
}
