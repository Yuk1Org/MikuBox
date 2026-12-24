package main

import (
	"encoding/json"
	"testing"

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
	sampler.mu.Lock()
	sampler.byProxy = map[string]*proxyTraffic{}
	sampler.lastSeen = map[string][2]int64{}
	sampler.mu.Unlock()
	t.Cleanup(func() {
		sampler.mu.Lock()
		sampler.byProxy = nil
		sampler.lastSeen = nil
		sampler.mu.Unlock()
	})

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

	sampleTraffic()
	// Increment counters: only delta (50, 150) should be folded.
	info.UploadTotal.Store(150)
	info.DownloadTotal.Store(400)
	sampleTraffic()
	// Counter drops below previous value: delta must clamp to 0 instead of subtracting.
	info.UploadTotal.Store(20)
	info.DownloadTotal.Store(10)
	sampleTraffic()

	var got map[string]proxyTraffic
	if err := json.Unmarshal([]byte(trafficByProxy()), &got); err != nil {
		t.Fatalf("unmarshal trafficByProxy: %v", err)
	}
	for _, name := range []string{"NodeA", "PROXY"} {
		if got[name].Upload != 150 || got[name].Download != 400 {
			t.Fatalf("%s expected (150,400), got %+v", name, got[name])
		}
	}

	// Removing the tracker must prune it from lastSeen on the next pass.
	statistic.DefaultManager.Leave(tracker)
	sampleTraffic()
	sampler.mu.Lock()
	remaining := len(sampler.lastSeen)
	sampler.mu.Unlock()
	if remaining != 0 {
		t.Fatalf("expected closed connection to be pruned from lastSeen, got %d", remaining)
	}
}
