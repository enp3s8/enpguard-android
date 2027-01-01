// SPDX-License-Identifier: GPL-3.0-or-later
package corecommon

import (
	"context"
	"net"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

func TestMeasureProxyHTTPDelayTracksExitLatencyAndUnifiedDelay(t *testing.T) {
	var hits atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if hits.Add(1) == 1 {
			time.Sleep(100 * time.Millisecond)
		} else {
			time.Sleep(40 * time.Millisecond)
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()

	dialer := &net.Dialer{Timeout: 2 * time.Second}
	ms, err := MeasureProxyHTTPDelay(
		context.Background(),
		dialer.DialContext,
		[]string{srv.URL + "/generate_204"},
		true,
	)
	if err != nil {
		t.Fatalf("MeasureProxyHTTPDelay failed: %v", err)
	}
	if hits.Load() != 2 {
		t.Fatalf("expected 2 requests for unifiedDelay=true, got %d", hits.Load())
	}
	if ms < 30 || ms > 85 {
		t.Fatalf("expected steady-state second request (~40ms), got %dms", ms)
	}
}

func TestMeasureProxyHTTPDelayRejectsErrorStatusAndFallsBack(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/fail" {
			w.WriteHeader(http.StatusBadGateway)
			return
		}
		w.WriteHeader(http.StatusNoContent)
	}))
	defer srv.Close()

	dialer := &net.Dialer{Timeout: 2 * time.Second}
	if _, err := MeasureProxyHTTPDelay(context.Background(), dialer.DialContext, []string{srv.URL + "/fail"}, true); err == nil {
		t.Fatal("expected error for HTTP 502")
	}

	ms, err := MeasureProxyHTTPDelay(
		context.Background(),
		dialer.DialContext,
		[]string{srv.URL + "/fail", srv.URL + "/ok"},
		false,
	)
	if err != nil || ms < 1 {
		t.Fatalf("expected fallback to succeed, got ms=%d err=%v", ms, err)
	}
}
