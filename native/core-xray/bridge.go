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
	"strconv"
	"strings"
	"sync"
	"time"
	"unsafe"

	corecommon "org.enpguard/core-common"

	"github.com/xtls/xray-core/common/log"
	xnet "github.com/xtls/xray-core/common/net"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/features/stats"
	"github.com/xtls/xray-core/infra/conf/serial"
	_ "github.com/xtls/xray-core/main/distro/all"
	"github.com/xtls/xray-core/transport/internet"
)

var (
	stateMu           sync.Mutex
	instance          *core.Instance
	lastConfigPayload string
	baseTx            uint64
	baseRx            uint64
	logCbMu           sync.RWMutex
	logCb             C.enp_log_cb
	hooksRegOnce      sync.Once
)

type bridgeLogHandler struct{}

func (bridgeLogHandler) Handle(msg log.Message) {
	if msg == nil {
		return
	}
	text := strings.TrimSpace(msg.String())
	if text == "" {
		return
	}
	emitLog(2, text)
}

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
		_ = internet.RegisterDialerController(corecommon.DialControl)
		_ = internet.RegisterListenerController(corecommon.DialControl)
		log.RegisterHandler(bridgeLogHandler{})
	})
}

func readInstanceTraffic(inst *core.Instance) (uint64, uint64) {
	if inst == nil {
		return 0, 0
	}
	var tx, rx uint64
	if feat := inst.GetFeature(stats.ManagerType()); feat != nil {
		if mgr, ok := feat.(stats.Manager); ok {
			if c := mgr.GetCounter("outbound>>>proxy>>>traffic>>>uplink"); c != nil {
				if v := c.Value(); v > 0 {
					tx = uint64(v)
				}
			}
			if c := mgr.GetCounter("outbound>>>proxy>>>traffic>>>downlink"); c != nil {
				if v := c.Value(); v > 0 {
					rx = uint64(v)
				}
			}
		}
	}
	return tx, rx
}

func xrayDialFunc(inst *core.Instance) corecommon.DialFunc {
	return func(ctx context.Context, _ string, addr string) (net.Conn, error) {
		host, portStr, err := net.SplitHostPort(addr)
		if err != nil {
			return nil, err
		}
		portNum, err := strconv.Atoi(portStr)
		if err != nil || portNum <= 0 || portNum > 65535 {
			return nil, fmt.Errorf("invalid port %q", portStr)
		}
		dest := xnet.TCPDestination(xnet.ParseAddress(host), xnet.Port(portNum))
		return core.Dial(ctx, inst, dest)
	}
}

//export CoreSetLogCallback
func CoreSetLogCallback(cb C.enp_log_cb) {
	logCbMu.Lock()
	logCb = cb
	logCbMu.Unlock()
}

//export CoreStart
func CoreStart(
	configPayload *C.char,
	tunFd C.int,
	protectSockName *C.char,
	bootstrapDnsCsv *C.char,
	workDir *C.char,
) *C.char {
	_ = tunFd // Xray receives TUN packets via hev-socks5-tunnel on loopback SOCKS5.
	_ = workDir

	registerGlobalHooks()

	stateMu.Lock()
	defer stateMu.Unlock()

	if instance != nil {
		return C.CString("xray core is already running")
	}

	cfgStr := C.GoString(configPayload)
	if strings.TrimSpace(cfgStr) == "" {
		return C.CString("xray config payload is empty")
	}

	sockName := C.GoString(protectSockName)
	bootstrap := C.GoString(bootstrapDnsCsv)
	corecommon.ConfigureProtect(sockName, nil)
	corecommon.ConfigureBootstrapResolver(bootstrap)

	pbConfig, err := serial.LoadJSONConfig(strings.NewReader(cfgStr))
	if err != nil {
		corecommon.ClearProtect()
		return C.CString(fmt.Sprintf("xray parse config: %v", err))
	}

	inst, err := core.New(pbConfig)
	if err != nil {
		corecommon.ClearProtect()
		return C.CString(fmt.Sprintf("xray create instance: %v", err))
	}

	if err := inst.Start(); err != nil {
		_ = inst.Close()
		corecommon.ClearProtect()
		return C.CString(fmt.Sprintf("xray start instance: %v", err))
	}

	instance = inst
	lastConfigPayload = cfgStr
	baseTx = 0
	baseRx = 0
	emitLog(2, "xray-core started in-process")
	return nil
}

//export CoreStop
func CoreStop() *C.char {
	stateMu.Lock()
	defer stateMu.Unlock()

	if instance == nil {
		lastConfigPayload = ""
		baseTx = 0
		baseRx = 0
		corecommon.ClearProtect()
		return nil
	}

	err := instance.Close()
	instance = nil
	lastConfigPayload = ""
	baseTx = 0
	baseRx = 0
	corecommon.ClearProtect()
	emitLog(2, "xray-core stopped")

	if err != nil {
		return C.CString(fmt.Sprintf("xray close: %v", err))
	}
	return nil
}

//export CoreIsRunning
func CoreIsRunning() C.int {
	stateMu.Lock()
	defer stateMu.Unlock()
	if instance != nil {
		return 1
	}
	return 0
}

//export CoreGetStats
func CoreGetStats() *C.char {
	stateMu.Lock()
	inst := instance
	accTx, accRx := baseTx, baseRx
	stateMu.Unlock()

	if inst == nil {
		return C.CString(corecommon.MarshalStats(accTx, accRx, 0))
	}

	tx, rx := readInstanceTraffic(inst)
	return C.CString(corecommon.MarshalStats(accTx+tx, accRx+rx, 0))
}

//export CoreNotifyNetworkChanged
func CoreNotifyNetworkChanged() {
	stateMu.Lock()
	defer stateMu.Unlock()

	if instance == nil || lastConfigPayload == "" {
		return
	}

	pbConfig, err := serial.LoadJSONConfig(strings.NewReader(lastConfigPayload))
	if err != nil {
		emitLog(3, fmt.Sprintf("xray network-change reload parse failed: %v", err))
		return
	}
	newInst, err := core.New(pbConfig)
	if err != nil {
		emitLog(3, fmt.Sprintf("xray network-change reload init failed: %v", err))
		return
	}

	// Preserve monotonic traffic counters across seamless transport restart.
	tx, rx := readInstanceTraffic(instance)
	baseTx += tx
	baseRx += rx

	// Closing the old instance immediately terminates all stale outbound TCP/UDP/Mux
	// sockets bound to the previous Wi-Fi/cellular IP and sends RST through loopback SOCKS5
	// to hev-socks5-tunnel so Android apps recover instantly on the new network.
	_ = instance.Close()
	instance = nil

	var startErr error
	for attempt := 0; attempt < 5; attempt++ {
		if startErr = newInst.Start(); startErr == nil {
			instance = newInst
			emitLog(2, "xray-core reset transport cleanly on network change")
			return
		}
		time.Sleep(50 * time.Millisecond)
	}

	_ = newInst.Close()
	emitLog(4, fmt.Sprintf("xray-core restart on network change failed: %v", startErr))
}

//export CoreProbeActiveDelay
func CoreProbeActiveDelay(unifiedDelay C.int, timeoutMs C.int) *C.char {
	stateMu.Lock()
	inst := instance
	stateMu.Unlock()

	if inst == nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, "xray core is not running"))
	}

	dur := time.Duration(timeoutMs) * time.Millisecond
	if dur <= 0 {
		dur = 12 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	defer cancel()

	ms, err := corecommon.MeasureProxyHTTPDelay(ctx, xrayDialFunc(inst), nil, unifiedDelay != 0)
	if err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, err.Error()))
	}
	return C.CString(corecommon.MarshalProbeResult(true, ms, ""))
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
		return C.CString(corecommon.MarshalProbeResult(false, 0, "xray probe config is empty"))
	}

	sockName := strings.TrimSpace(C.GoString(protectSockName))
	bootstrap := strings.TrimSpace(C.GoString(bootstrapDnsCsv))

	// Configure protect socket when VPN is active; never clear protect while an active core runs.
	stateMu.Lock()
	isLive := instance != nil
	if sockName != "" {
		corecommon.ConfigureProtect(sockName, nil)
	} else if !isLive {
		corecommon.ClearProtect()
	}
	stateMu.Unlock()

	corecommon.EnsureBootstrapResolver(bootstrap)

	pbConfig, err := serial.LoadJSONConfig(strings.NewReader(cfgStr))
	if err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, fmt.Sprintf("xray probe parse: %v", err)))
	}
	inst, err := core.New(pbConfig)
	if err != nil {
		return C.CString(corecommon.MarshalProbeResult(false, 0, fmt.Sprintf("xray probe init: %v", err)))
	}
	if err := inst.Start(); err != nil {
		_ = inst.Close()
		return C.CString(corecommon.MarshalProbeResult(false, 0, fmt.Sprintf("xray probe start: %v", err)))
	}
	defer func() { _ = inst.Close() }()

	dur := time.Duration(timeoutMs) * time.Millisecond
	if dur <= 0 {
		dur = 12 * time.Second
	}
	ctx, cancel := context.WithTimeout(context.Background(), dur)
	defer cancel()

	ms, err := corecommon.MeasureProxyHTTPDelay(ctx, xrayDialFunc(inst), nil, unifiedDelay != 0)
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
