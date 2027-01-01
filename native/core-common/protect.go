// SPDX-License-Identifier: GPL-3.0-or-later
package corecommon

import (
	"errors"
	"fmt"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// ProtectFunc protects a raw socket fd (via VpnService.protect) before connect().
type ProtectFunc func(fd int) error

var (
	protectMu       sync.RWMutex
	protectSockName string
	protectFallback ProtectFunc
	protectReady    atomic.Bool
)

// ConfigureProtect registers the abstract UDS name (without leading NUL) served by :vpn
// and/or an optional direct callback fallback (used in tests).
func ConfigureProtect(abstractSockName string, fallback ProtectFunc) {
	protectMu.Lock()
	protectSockName = abstractSockName
	protectFallback = fallback
	protectReady.Store(abstractSockName != "" || fallback != nil)
	protectMu.Unlock()
}

// ClearProtect resets the active protection endpoint on core stop.
func ClearProtect() {
	protectMu.Lock()
	protectSockName = ""
	protectFallback = nil
	protectReady.Store(false)
	protectMu.Unlock()
}

// ProtectFd sends targetFd to :vpn's ProtectSocketServer over abstract UDS (@<name>)
// using SCM_RIGHTS so VpnService.protect() marks the socket outside the VPN tunnel.
func ProtectFd(targetFd int) error {
	if targetFd < 0 {
		return fmt.Errorf("invalid socket fd: %d", targetFd)
	}
	protectMu.RLock()
	sockName := protectSockName
	fb := protectFallback
	protectMu.RUnlock()

	if sockName != "" {
		return sendFdAbstractUnix(sockName, targetFd)
	}
	if fb != nil {
		return fb(targetFd)
	}
	return errors.New("protect socket not configured")
}

// DialControl returns a net.Dialer.Control / socket hook function that protects
// every non-loopback outbound TCP/UDP socket prior to connect/bind.
func DialControl(network, address string, rawConn syscall.RawConn) error {
	if isLoopbackTarget(address) {
		return nil
	}
	if !protectReady.Load() {
		return nil
	}

	var protectErr error
	ctrlErr := rawConn.Control(func(fd uintptr) {
		protectErr = ProtectFd(int(fd))
	})
	if ctrlErr != nil {
		return ctrlErr
	}
	return protectErr
}

func isLoopbackTarget(address string) bool {
	if address == "" {
		return false
	}
	host := address
	if h, _, err := net.SplitHostPort(address); err == nil {
		host = h
	}
	if ip, err := netip.ParseAddr(host); err == nil {
		return ip.IsLoopback()
	}
	return host == "localhost"
}

func sendFdAbstractUnix(abstractName string, targetFd int) error {
	sockFd, err := unix.Socket(unix.AF_UNIX, unix.SOCK_STREAM|unix.SOCK_CLOEXEC, 0)
	if err != nil {
		return fmt.Errorf("protect unix socket: %w", err)
	}
	defer unix.Close(sockFd)

	tv := unix.NsecToTimeval((3 * time.Second).Nanoseconds())
	_ = unix.SetsockoptTimeval(sockFd, unix.SOL_SOCKET, unix.SO_SNDTIMEO, &tv)
	_ = unix.SetsockoptTimeval(sockFd, unix.SOL_SOCKET, unix.SO_RCVTIMEO, &tv)

	// Leading NUL byte selects Linux/Android abstract namespace (@<abstractName>).
	addr := &unix.SockaddrUnix{Name: "\x00" + abstractName}
	if err := unix.Connect(sockFd, addr); err != nil {
		return fmt.Errorf("connect @%s: %w", abstractName, err)
	}

	oob := unix.UnixRights(targetFd)
	if err := unix.Sendmsg(sockFd, []byte{0x01}, oob, nil, 0); err != nil {
		return fmt.Errorf("sendmsg SCM_RIGHTS fd=%d: %w", targetFd, err)
	}

	var ack [1]byte
	n, err := unix.Read(sockFd, ack[:])
	if err != nil {
		return fmt.Errorf("read protect ack: %w", err)
	}
	if n != 1 || ack[0] != 0x00 {
		return fmt.Errorf("VpnService.protect rejected fd=%d (ack=0x%02x)", targetFd, ack[0])
	}
	return nil
}
