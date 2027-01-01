// SPDX-License-Identifier: GPL-3.0-or-later
package corecommon

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"time"
)

// DefaultProbeURLs are globally anycast HTTPS 204 endpoints used to measure true
// end-to-end RTT through the entire proxy chain (Client -> Entry VPS -> Exit IP -> Internet).
var DefaultProbeURLs = []string{
	"https://cp.cloudflare.com/generate_204",
	"https://www.gstatic.com/generate_204",
}

// ProbeResult is serialized to JSON for CoreProbeDelay / CoreProbeActiveDelay.
type ProbeResult struct {
	OK        bool   `json:"ok"`
	LatencyMs int64  `json:"latency_ms"`
	Error     string `json:"error,omitempty"`
}

// MarshalProbeResult encodes a probe result into compact JSON.
func MarshalProbeResult(ok bool, latencyMs int64, errMsg string) string {
	b, err := json.Marshal(ProbeResult{
		OK:        ok,
		LatencyMs: latencyMs,
		Error:     errMsg,
	})
	if err != nil {
		return `{"ok":false,"latency_ms":0,"error":"marshal probe result failed"}`
	}
	return string(b)
}

// DialFunc dials a TCP stream to addr ("host:port") through the proxy tunnel.
type DialFunc func(ctx context.Context, network, addr string) (net.Conn, error)

// MeasureProxyHTTPDelay sends HTTPS/HTTP 204 probes through dialFn so latency
// always traverses the complete proxy chain to the final exit IP.
//
// When unifiedDelay is true, Request 1 establishes the tunnel + TLS handshake
// and Request 2 reuses the warmed keep-alive TLS stream to measure steady-state 1-RTT.
func MeasureProxyHTTPDelay(
	ctx context.Context,
	dialFn DialFunc,
	probeURLs []string,
	unifiedDelay bool,
) (int64, error) {
	if dialFn == nil {
		return 0, errors.New("nil proxy dialer")
	}
	urls := probeURLs
	if len(urls) == 0 {
		urls = DefaultProbeURLs
	}

	tr := &http.Transport{
		DialContext:           dialFn,
		DisableKeepAlives:     false,
		DisableCompression:    true,
		ForceAttemptHTTP2:     false,
		TLSNextProto:          make(map[string]func(authority string, c *tls.Conn) http.RoundTripper),
		MaxIdleConns:          4,
		MaxIdleConnsPerHost:   2,
		TLSHandshakeTimeout:   5 * time.Second,
		ResponseHeaderTimeout: 6 * time.Second,
	}
	defer tr.CloseIdleConnections()

	client := &http.Client{
		Transport: tr,
		CheckRedirect: func(*http.Request, []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}

	doRequest := func(reqCtx context.Context, targetURL string) (int64, error) {
		req, err := http.NewRequestWithContext(reqCtx, http.MethodGet, targetURL, nil)
		if err != nil {
			return 0, err
		}
		req.Header.Set("User-Agent", "enpguard-ping/1.0")
		req.Header.Set("Connection", "keep-alive")

		start := time.Now()
		resp, err := client.Do(req)
		if err != nil {
			return 0, err
		}
		_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
		_ = resp.Body.Close()

		elapsed := time.Since(start).Milliseconds()
		if elapsed < 1 {
			elapsed = 1
		}
		if resp.StatusCode < 200 || resp.StatusCode >= 400 {
			return 0, fmt.Errorf("probe %s returned HTTP %d", targetURL, resp.StatusCode)
		}
		return elapsed, nil
	}

	var lastErr error
	for _, targetURL := range urls {
		c1, cancel1 := context.WithTimeout(ctx, 7*time.Second)
		firstMs, err := doRequest(c1, targetURL)
		cancel1()
		if err != nil {
			lastErr = err
			if ctx.Err() != nil {
				break
			}
			continue
		}

		if !unifiedDelay {
			return firstMs, nil
		}

		c2, cancel2 := context.WithTimeout(ctx, 5*time.Second)
		secondMs, err2 := doRequest(c2, targetURL)
		cancel2()
		if err2 == nil {
			return secondMs, nil
		}
		return firstMs, nil
	}

	if lastErr == nil {
		lastErr = errors.New("proxy probe failed")
	}
	return 0, lastErr
}
