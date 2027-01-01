// SPDX-License-Identifier: GPL-3.0-or-later
package main

/*
#include <stdlib.h>
#include <stdint.h>

typedef void (*enp_log_cb)(int level, const char* msg);

static inline void invoke_log_cb(enp_log_cb cb, int level, const char* msg) {
    if (cb != NULL) {
        cb(level, msg);
    }
}
*/
import "C"

import (
	"context"
	"fmt"
	"net"
	"os"
	"strings"
	"sync"
	"time"
	"unsafe"

	"go.yaml.in/yaml/v3"
	"golang.org/x/sys/unix"

	corecommon "org.enpguard/core-common"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/component/dialer"
	"github.com/metacubex/mihomo/component/iface"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/listener"
	LC "github.com/metacubex/mihomo/listener/config"
	mlog "github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

var (
	stateMu           sync.Mutex
	running           bool
	lastConfigPayload string
	logCbMu           sync.RWMutex
	logCb             C.enp_log_cb
	hooksRegOnce      sync.Once
)

func emitLog(level int, line string) {
	logCbMu.RLock()
	cb := logCb
	logCbMu.RUnlock()
	if cb == nil {
		return
	}
	cLine := C.CString(line)
	C.invoke_log_cb(cb, C.int(level), cLine)
	C.free(unsafe.Pointer(cLine))
}

func registerGlobalHooks() {
	hooksRegOnce.Do(func() {
		corecommon.TuneAndroidGC(64)
		dialer.DefaultSocketHook = corecommon.DialControl

		sub := mlog.Subscribe()
		go func() {
			for ev := range sub {
				lvl := 2
				switch ev.LogLevel {
				case mlog.DEBUG:
					lvl = 1
				case mlog.INFO:
					lvl = 2
				case mlog.WARNING:
					lvl = 3
				case mlog.ERROR:
					lvl = 4
				}
				emitLog(lvl, ev.Payload)
			}
		}()
	})
}

func mihomoDialFunc(proxy constant.Proxy) corecommon.DialFunc {
	return func(ctx context.Context, _ string, addr string) (net.Conn, error) {
		var meta constant.Metadata
		if err := meta.SetRemoteAddress(addr); err != nil {
			return nil, err
		}
		meta.NetWork = constant.TCP
		meta.Type = constant.HTTP
		return proxy.DialContext(ctx, &meta)
	}
}

//export CoreSetLogCallback
func CoreSetLogCallback(cb C.enp_log_cb) {
	logCbMu.Lock()
	logCb = cb
	logCbMu.Unlock()
}

// CoreStart takes exclusive ownership of tunFd (already detached from ParcelFileDescriptor).
// Ownership contract (zero double-close):
//   - If parsing/validation fails before ApplyConfig hands tunFd to sing-tun, CoreStart closes tunFd.
//   - Once ApplyConfig passes tunFd to sing-tun (os.NewFile), sing-tun owns tunFd exclusively
//     and closes it once during CoreStop() -> listener.ReCreateTun(Enable:false) / Shutdown().
//
//export CoreStart
func CoreStart(
	configPayload *C.char,
	tunFd C.int,
	protectSockName *C.char,
	bootstrapDnsCsv *C.char,
	workDir *C.char,
) *C.char {
	registerGlobalHooks()

	stateMu.Lock()
	defer stateMu.Unlock()

	rawFd := int(tunFd)
	closeRawFdOnce := func() {
		if rawFd >= 0 {
			_ = unix.Close(rawFd)
			rawFd = -1
		}
	}

	if running {
		closeRawFdOnce()
		return C.CString("mihomo core is already running")
	}

	cfgStr := C.GoString(configPayload)
	if strings.TrimSpace(cfgStr) == "" {
		closeRawFdOnce()
		return C.CString("mihomo config payload is empty")
	}

	wDir := strings.TrimSpace(C.GoString(workDir))
	if wDir != "" {
		_ = os.MkdirAll(wDir, 0o700)
		constant.SetHomeDir(wDir)
	}

	sockName := C.GoString(protectSockName)
	bootstrap := C.GoString(bootstrapDnsCsv)
	corecommon.ConfigureProtect(sockName, nil)
	corecommon.ConfigureBootstrapResolver(bootstrap)

	cfg, err := executor.ParseWithBytes([]byte(cfgStr))
	if err != nil {
		corecommon.ClearProtect()
		closeRawFdOnce()
		return C.CString(fmt.Sprintf("mihomo parse config: %v", err))
	}

	if rawFd > 0 {
		// Ensure non-blocking mode before sing-tun wraps rawFd with os.NewFile (Go netpoller).
		_ = unix.SetNonblock(rawFd, true)
		cfg.General.Tun.Enable = true
		cfg.General.Tun.FileDescriptor = rawFd
		cfg.General.Tun.AutoRoute = false
		cfg.General.Tun.AutoDetectInterface = false
	}

	// Reset cached LastTunConf before applying so reused numeric fd values always recreate TUN.
	listener.ReCreateTun(LC.Tun{Enable: false}, tunnel.Tunnel)
	if statistic.DefaultManager != nil {
		statistic.DefaultManager.ResetStatistic()
	}

	// Ownership of rawFd transfers into sing-tun's NativeTun (os.NewFile) inside ApplyConfig.
	hadTunFd := rawFd > 0
	rawFd = -1
	executor.ApplyConfig(cfg, true)

	if hadTunFd && !listener.LastTunConf.Enable {
		executor.Shutdown()
		corecommon.ClearProtect()
		return C.CString("mihomo failed to initialize TUN listener on provided file descriptor")
	}

	running = true
	lastConfigPayload = cfgStr
	emitLog(2, "mihomo started in-process with direct TUN fd")
	return nil
}

//export CoreStop
func CoreStop() *C.char {
	stateMu.Lock()
	defer stateMu.Unlock()

	if !running {
		lastConfigPayload = ""
		corecommon.ClearProtect()
		return nil
	}

	// Explicitly disable TUN first so LastTunConf resets to Enable=false and NativeTun.Close()
	// closes the single owned tunFd cleanly.
	listener.ReCreateTun(LC.Tun{Enable: false}, tunnel.Tunnel)
	executor.Shutdown()
	running = false
	lastConfigPayload = ""
	corecommon.ClearProtect()
	emitLog(2, "mihomo stopped")
	return nil
}

//export CoreIsRunning
func CoreIsRunning() C.int {
	stateMu.Lock()
	defer stateMu.Unlock()
	if running {
		return 1
	}
	return 0
}

//export CoreGetStats
func CoreGetStats() *C.char {
	stateMu.Lock()
	isRun := running
	stateMu.Unlock()

	if !isRun || statistic.DefaultManager == nil {
		return C.CString(corecommon.MarshalStats(0, 0, 0))
	}

	snap := statistic.DefaultManager.Snapshot()
	var tx, rx uint64
	if snap.UploadTotal > 0 {
		tx = uint64(snap.UploadTotal)
	}
	if snap.DownloadTotal > 0 {
		rx = uint64(snap.DownloadTotal)
	}
	return C.CString(corecommon.MarshalStats(tx, rx, len(snap.Connections)))
}

//export CoreNotifyNetworkChanged
func CoreNotifyNetworkChanged() {
	stateMu.Lock()
	defer stateMu.Unlock()

	if !running {
		return
	}

	iface.FlushCache()
	resolver.ClearCache()
	resolver.ResetConnection()

	if statistic.DefaultManager != nil {
		statistic.DefaultManager.Range(func(c statistic.Tracker) bool {
			_ = c.Close()
			return true
		})
	}

	// Rebuild outbound proxy instances (Hysteria2 QUIC, TUIC QUIC, WireGuard UDP, Trojan TLS)
	// without touching sing-tun / tunFd so persistent sockets bound to the lost Wi-Fi interface
	// are closed immediately and re-established cleanly over mobile data.
	if lastConfigPayload != "" {
		if cfg, err := executor.ParseWithBytes([]byte(lastConfigPayload)); err == nil {
			oldProxies := tunnel.Proxies()
			tunnel.UpdateProxies(cfg.Proxies, cfg.Providers)
			for _, p := range oldProxies {
				if p != nil {
					_ = p.Close()
				}
			}
			emitLog(2, "mihomo flushed interface/DNS cache and rebuilt outbound transport on network change")
			return
		} else {
			emitLog(3, fmt.Sprintf("mihomo proxy rebuild on network change failed: %v", err))
		}
	}

	emitLog(2, "mihomo flushed interface/DNS cache and reset stale connections on network change")
}

//export CoreProbeActiveDelay
func CoreProbeActiveDelay(unifiedDelay C.int, timeoutMs C.int) *C.char {
	stateMu.Lock()
	isRun := running
	stateMu.Unlock()

	if !isRun {
		return C.CString(corecommon.MarshalProbeResult(false, 0, "mihomo core is not running"))
	}

	proxies := tunnel.Proxies()
	proxy := proxies["proxy"]
	if proxy == nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, "active mihomo proxy outbound not found"))
	}

	dur := time.Duration(timeoutMs) * time.Millisecond
	if dur <= 0 {
		dur = 12 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	defer cancel()

	ms, err := corecommon.MeasureProxyHTTPDelay(ctx, mihomoDialFunc(proxy), nil, unifiedDelay != 0)
	if err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, err.Error()))
	}
	return C.CString(corecommon.MarshalProbeResult(true, ms, ""))
}

type probeYamlDoc struct {
	Proxies []map[string]any `yaml:"proxies"`
}

//export CoreProbeDelay
func CoreProbeDelay(
	configPayload *C.char,
	protectSockName *C.char,
	bootstrapDnsCsv *C.char,
	unifiedDelay C.int,
	timeoutMs C.int,
) *C.char {
	registerGlobalHooks()

	cfgStr := strings.TrimSpace(C.GoString(configPayload))
	if cfgStr == "" {
		return C.CString(corecommon.MarshalProbeResult(false, 0, "mihomo probe config is empty"))
	}

	sockName := strings.TrimSpace(C.GoString(protectSockName))
	bootstrap := strings.TrimSpace(C.GoString(bootstrapDnsCsv))

	// Configure protect socket when VPN is active; never clear protect while an active core runs.
	stateMu.Lock()
	isLive := running
	if sockName != "" {
		corecommon.ConfigureProtect(sockName, nil)
	} else if !isLive {
		corecommon.ClearProtect()
	}
	stateMu.Unlock()

	corecommon.EnsureBootstrapResolver(bootstrap)

	var doc probeYamlDoc
	if err := yaml.Unmarshal([]byte(cfgStr), &doc); err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, fmt.Sprintf("mihomo probe parse yaml: %v", err)))
	}
	if len(doc.Proxies) == 0 {
		return C.CString(corecommon.MarshalProbeResult(false, 0, "mihomo probe config contains no proxies"))
	}

	proxy, err := adapter.ParseProxy(doc.Proxies[0])
	if err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, fmt.Sprintf("mihomo probe parse proxy: %v", err)))
	}
	defer func() { _ = proxy.Close() }()

	dur := time.Duration(timeoutMs) * time.Millisecond
	if dur <= 0 {
		dur = 12 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	defer cancel()

	ms, err := corecommon.MeasureProxyHTTPDelay(ctx, mihomoDialFunc(proxy), nil, unifiedDelay != 0)
	if err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, err.Error()))
	}
	return C.CString(corecommon.MarshalProbeResult(true, ms, ""))
}

//export CoreFreeString
func CoreFreeString(ptr *C.char) {
	if ptr != nil {
		C.free(unsafe.Pointer(ptr))
	}
}

func main() {}
