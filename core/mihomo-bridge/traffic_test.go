package main

import (
	"encoding/json"
	"testing"
	"time"

	"github.com/gofrs/uuid/v5"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/tunnel/statistic"
)

type stubTracker struct {
	C.Connection
	id   string
	info *statistic.TrackerInfo
}

func (s *stubTracker) ID() string                   { return s.id }
func (s *stubTracker) Close() error                 { return nil }
func (s *stubTracker) Info() *statistic.TrackerInfo { return s.info }

func TestTrafficSamplerFoldsDeltasClampsResetsAndPrunesClosedConnections(t *testing.T) {
	stopTrafficSampler()
	t.Cleanup(stopTrafficSampler)

	id := uuid.Must(uuid.NewV4())
	info := &statistic.TrackerInfo{
		UUID:  id,
		Chain: C.Chain{"NodeA", "PROXY"},
	}
	info.UploadTotal.Store(100)
	info.DownloadTotal.Store(250)
	tracker := &stubTracker{id: id.String(), info: info}
	statistic.DefaultManager.Join(tracker)
	t.Cleanup(func() { statistic.DefaultManager.Leave(tracker) })

	startTrafficSampler()
	waitForTraffic := func(check func(map[string]proxyTraffic) bool, msg string) {
		t.Helper()
		deadline := time.Now().Add(3 * time.Second)
		for time.Now().Before(deadline) {
			var got map[string]proxyTraffic
			if err := json.Unmarshal([]byte(trafficByProxy()), &got); err == nil && check(got) {
				return
			}
			time.Sleep(50 * time.Millisecond)
		}
		t.Fatalf("%s; last=%s", msg, trafficByProxy())
	}

	waitForTraffic(func(got map[string]proxyTraffic) bool {
		return got["NodeA"].Upload == 100 && got["NodeA"].Download == 250 &&
			got["PROXY"].Upload == 100 && got["PROXY"].Download == 250
	}, "expected initial traffic sample (100,250)")

	// Increment counters: only delta (50, 150) should be folded.
	info.UploadTotal.Store(150)
	info.DownloadTotal.Store(400)
	waitForTraffic(func(got map[string]proxyTraffic) bool {
		return got["NodeA"].Upload == 150 && got["NodeA"].Download == 400 &&
			got["PROXY"].Upload == 150 && got["PROXY"].Download == 400
	}, "expected folded traffic delta totals (150,400)")

	// Counter drops below previous value: delta must clamp to 0 instead of subtracting.
	info.UploadTotal.Store(20)
	info.DownloadTotal.Store(10)
	time.Sleep(trafficSampleInterval + 150*time.Millisecond)
	var afterReset map[string]proxyTraffic
	if err := json.Unmarshal([]byte(trafficByProxy()), &afterReset); err != nil {
		t.Fatalf("unmarshal trafficByProxy: %v", err)
	}
	for _, name := range []string{"NodeA", "PROXY"} {
		if afterReset[name].Upload != 150 || afterReset[name].Download != 400 {
			t.Fatalf("%s expected clamped totals (150,400), got %+v", name, afterReset[name])
		}
	}

	// Removing the tracker must prune it from lastSeen on the next tick.
	statistic.DefaultManager.Leave(tracker)
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		sampler.mu.Lock()
		remaining := len(sampler.lastSeen)
		sampler.mu.Unlock()
		if remaining == 0 {
			return
		}
		time.Sleep(50 * time.Millisecond)
	}
	t.Fatal("expected closed connection to be pruned from lastSeen by sampler ticker")
}
