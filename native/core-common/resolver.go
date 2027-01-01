// SPDX-License-Identifier: GPL-3.0-or-later
package corecommon

import (
	"context"
	"errors"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

var (
	bootstrapMu         sync.RWMutex
	bootstrapServers    = []string{"1.1.1.1:53", "8.8.8.8:53"}
	bootstrapConfigured atomic.Bool
	bootstrapRR         atomic.Uint64
)

// ConfigureBootstrapResolver overrides net.DefaultResolver for Android builds using -tags netgo.
// Because /etc/resolv.conf does not exist on Android, Go's pure-Go resolver would otherwise
// default to 127.0.0.1:53 and fail. Every bootstrap DNS socket is wrapped in DialControl
// and rotated round-robin across configured servers so retries try alternative upstreams.
func ConfigureBootstrapResolver(bootstrapCsv string) {
	servers := parseBootstrapList(bootstrapCsv)
	bootstrapMu.Lock()
	bootstrapServers = servers
	bootstrapMu.Unlock()

	if !bootstrapConfigured.CompareAndSwap(false, true) {
		return
	}

	dialer := &net.Dialer{
		Timeout: 4 * time.Second,
		Control: DialControl,
	}

	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			bootstrapMu.RLock()
			srvs := append([]string(nil), bootstrapServers...)
			bootstrapMu.RUnlock()

			if len(srvs) == 0 {
				return nil, errors.New("no bootstrap DNS servers configured")
			}

			// Rotate starting server on each dial so UDP retries (where Dial itself
			// succeeds locally even if packets are dropped) actually hit the backup server.
			offset := int(bootstrapRR.Add(1)-1) % len(srvs)
			var lastErr error
			for i := 0; i < len(srvs); i++ {
				srv := srvs[(offset+i)%len(srvs)]
				conn, err := dialer.DialContext(ctx, network, srv)
				if err == nil {
					return conn, nil
				}
				lastErr = err
			}
			return nil, lastErr
		},
	}
}

// EnsureBootstrapResolver initializes net.DefaultResolver if not yet configured,
// and updates the server list when bootstrapCsv is non-empty.
func EnsureBootstrapResolver(bootstrapCsv string) {
	if strings.TrimSpace(bootstrapCsv) != "" || !bootstrapConfigured.Load() {
		ConfigureBootstrapResolver(bootstrapCsv)
	}
}

func parseBootstrapList(csv string) []string {
	var out []string
	for _, raw := range strings.Split(csv, ",") {
		s := strings.TrimSpace(raw)
		if s == "" {
			continue
		}
		if _, _, err := net.SplitHostPort(s); err != nil {
			s = net.JoinHostPort(s, "53")
		}
		out = append(out, s)
	}
	if len(out) == 0 {
		return []string{"1.1.1.1:53", "8.8.8.8:53"}
	}
	return out
}
