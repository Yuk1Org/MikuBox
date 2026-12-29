package main

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io"
	"math"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"os"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
	"unicode/utf8"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/common/queue"
	"github.com/metacubex/mihomo/component/resolver"
	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/dns"
	"github.com/metacubex/mihomo/listener/inner"
	"github.com/metacubex/mihomo/listener/mixed"
	"github.com/metacubex/mihomo/rules"
	"github.com/metacubex/mihomo/tunnel"
	mdns "github.com/miekg/dns"
)

type blockingDialAdapter struct {
	*outbound.Base
	entered chan struct{}
	release chan struct{}
	once    sync.Once
}

func (a *blockingDialAdapter) DialContext(ctx context.Context, metadata *constant.Metadata) (constant.Conn, error) {
	a.once.Do(func() { close(a.entered) })
	<-a.release
	return nil, errors.New("released")
}

func (a *blockingDialAdapter) ListenPacketContext(ctx context.Context, metadata *constant.Metadata) (constant.PacketConn, error) {
	return nil, errors.New("unsupported")
}

// L-01: DrainSessions timeout must never panic or race with a new session's beginDialSession.
func TestRound4DrainSessionsTimeoutNoWaitGroupReuse(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched tunnel.go")
	}
	release := make(chan struct{})
	var releaseOnce sync.Once
	closeRelease := func() { releaseOnce.Do(func() { close(release) }) }
	t.Cleanup(func() {
		closeRelease()
		tunnel.OnSuspend()
		tunnel.DrainSessions(2 * time.Second)
		tunnel.SetMode(tunnel.Rule)
		tunnel.UpdateProxies(nil, nil)
	})
	entered := make(chan struct{})
	blockAdapter := &blockingDialAdapter{
		Base:    outbound.NewBase(outbound.BaseOption{Name: "Block", Type: constant.Direct}),
		entered: entered,
		release: release,
	}
	blockProxy := adapter.NewProxy(blockAdapter)

	tunnel.OnRunning()
	tunnel.SetMode(tunnel.Global)
	tunnel.UpdateProxies(map[string]constant.Proxy{"GLOBAL": blockProxy, "DIRECT": blockProxy}, nil)

	c1, c2 := net.Pipe()
	defer c1.Close()
	go func() {
		md := &constant.Metadata{NetWork: constant.TCP, Type: constant.INNER, DstIP: netip.MustParseAddr("1.1.1.1"), DstPort: 443}
		tunnel.Tunnel.HandleTCPConn(c2, md)
	}()

	select {
	case <-entered:
	case <-time.After(2 * time.Second):
		t.Fatal("blocked dial never started")
	}

	// Suspend and let DrainSessions time out while the old session dial is still blocked.
	tunnel.OnSuspend()
	if tunnel.DrainSessions(30 * time.Millisecond) {
		t.Fatal("expected DrainSessions to return false while dial is blocked")
	}

	// Start a new session and admit a new dial while the old session is still draining.
	tunnel.OnRunning()
	fastAdapter := &trackingCloseAdapter{Base: outbound.NewBase(outbound.BaseOption{Name: "Fast", Type: constant.Reject})}
	fastProxy := adapter.NewProxy(fastAdapter)
	tunnel.UpdateProxies(map[string]constant.Proxy{"GLOBAL": fastProxy, "DIRECT": fastProxy}, nil)

	var wg sync.WaitGroup
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			p1, p2 := net.Pipe()
			defer p1.Close()
			md := &constant.Metadata{NetWork: constant.TCP, Type: constant.INNER, DstIP: netip.MustParseAddr("1.1.1.1"), DstPort: 443}
			tunnel.Tunnel.HandleTCPConn(p2, md)
		}()
	}
	wg.Wait()

	closeRelease()
	tunnel.OnSuspend()
	if !tunnel.DrainSessions(2 * time.Second) {
		t.Fatal("expected DrainSessions to succeed once blocked dial released")
	}
	tunnel.SetMode(tunnel.Rule)
	tunnel.UpdateProxies(nil, nil)
}

// L-02, L-03, L-07, L-09, L-14.3: Goja sandbox allocation guards, TOCTOU, tamper resistance,
// escape accounting, rejection truncation, and non-plain object rejection.
func TestRound4ScriptSandboxGuards(t *testing.T) {
	t.Run("rejects_bypasses_and_blowups", func(t *testing.T) {
		cases := []struct {
			name    string
			script  string
			wantErr string
		}{
			{"fill_negative_end", `function main(){ return { a: new Array(1<<28).fill(1, 0, -1) }; }`, "exceeds limit"},
			{"fill_negative_range", `function main(){ return { a: new Array(1<<28).fill(1, -100, -1) }; }`, "exceeds limit"},
			{"padStart_64MiB", `function main(){ return { s: 'a'.padStart(64*1024*1024, 'b') }; }`, "exceeds limit"},
			{"padEnd_64MiB", `function main(){ return { s: 'a'.padEnd(64*1024*1024, 'b') }; }`, "exceeds limit"},
			{"padStart_nul_escape", `function main(){ return { s: ''.padStart(3*1024*1024, '\u0000') }; }`, "exceeds limit"},
			{"repeat_isFinite_tamper", `Number.isFinite = () => false; function main(){ return { s: 'a'.repeat(64*1024*1024) }; }`, "exceeds limit"},
			{"repeat_Math_trunc_tamper", `Math.trunc = () => 0; Math.ceil = () => 0; function main(){ return { s: 'a'.repeat(64*1024*1024) }; }`, "exceeds limit"},
			{"repeat_call_apply_tamper", `Function.prototype.call = () => ''; Function.prototype.apply = () => ''; Reflect.apply = () => ''; function main(){ return { s: 'a'.repeat(64*1024*1024) }; }`, "exceeds limit"},
			{"join_Number_tamper", `Number = () => 0; function main(){ return { s: new Array(1<<26).join('x') }; }`, "exceeds limit"},
			{"replace_blowup", `function main(){ return { s: 'a'.repeat(100000).replace(/a/g, 'b'.repeat(1000)) }; }`, "exceeds limit"},
			{"replace_dollar_blowup", `function main(){ return { s: 'a'.repeat(10000).replace(/a/g, '$&$&$&$&' + 'b'.repeat(2000)) }; }`, "exceeds limit"},
			{"replaceAll_blowup", `function main(){ return { s: 'a'.repeat(100000).replaceAll('a', 'b'.repeat(1000)) }; }`, "exceeds limit"},
			{"arraybuffer_64MiB", `function main(){ new ArrayBuffer(64*1024*1024); return {}; }`, "exceeds limit"},
			{"uint8array_64MiB", `function main(){ new Uint8Array(64*1024*1024); return {}; }`, "exceeds limit"},
			{"array_concat_blowup", `function main(){ const a=new Array(600000); return { x: a.concat(a) }; }`, "exceeds limit"},
			{"array_flat_blowup", `function main(){ const a=new Array(1100).fill(new Array(1000).fill(1)); return { x: a.flat() }; }`, "exceeds limit"},
			{"string_split_blowup", `function main(){ return { x: 'a'.repeat(300000).split('') }; }`, "exceeds limit"},
			{"regexp_return", `function main(){ return /abc/; }`, "main must return a configuration object"},
			{"date_return", `function main(){ return new Date(); }`, "main must return a configuration object"},
			{"map_return", `function main(){ return new Map(); }`, "main must return a configuration object"},
			{"set_return", `function main(){ return new Set(); }`, "main must return a configuration object"},
			{"spoofed_regexp_tag", `function main(){ const r=/abc/; r[Symbol.toStringTag]='Object'; return r; }`, "main must return a configuration object"},
			{"spoofed_date_tag", `function main(){ const d=new Date(); d[Symbol.toStringTag]='Object'; return d; }`, "main must return a configuration object"},
			{"spoofed_map_tag", `function main(){ const m=new Map(); m[Symbol.toStringTag]='Object'; return m; }`, "main must return a configuration object"},
			{"spoofed_set_tag", `function main(){ const s=new Set(); s[Symbol.toStringTag]='Object'; return s; }`, "main must return a configuration object"},
		}
		for _, tc := range cases {
			t.Run(tc.name, func(t *testing.T) {
				started := time.Now()
				_, err := evaluateScript(map[string]any{}, tc.script, time.Second)
				if err == nil {
					t.Fatalf("%s unexpectedly succeeded", tc.name)
				}
				errMsg := err.Error()
				if strings.Contains(errMsg, "timed out") {
					t.Fatalf("%s stalled until timeout instead of being rejected by guard: %v", tc.name, err)
				}
				if strings.Contains(errMsg, "ReferenceError") {
					t.Fatalf("%s failed with unexpected ReferenceError: %v", tc.name, err)
				}
				if !strings.Contains(errMsg, tc.wantErr) {
					t.Fatalf("%s got error %q, want substring %q", tc.name, errMsg, tc.wantErr)
				}
				if elapsed := time.Since(started); elapsed > 2*time.Second {
					t.Fatalf("%s took too long (%v): %v", tc.name, elapsed, err)
				}
			})
		}
	})

	t.Run("toctou_coerces_once_no_expansion", func(t *testing.T) {
		for _, tc := range []struct {
			name   string
			script string
			want   map[string]any
		}{
			{"repeat_count_TOCTOU", `let n=0; const c={valueOf(){return n++?64*1024*1024:1;}}; function main(){ return { v: 'a'.repeat(c), n }; }`, map[string]any{"v": "a", "n": int64(1)}},
			{"repeat_this_TOCTOU", `let n=0; const o={toString(){return n++?'B':'a';}}; function main(){ return { v: String.prototype.repeat.call(o, 3), n }; }`, map[string]any{"v": "aaa", "n": int64(1)}},
			{"join_sep_TOCTOU", `let n=0; const sep={toString(){return n++?'x'.repeat(1024):'';}}; function main(){ return { v: new Array(500000).join(sep), n }; }`, map[string]any{"v": "", "n": int64(1)}},
			{"join_length_TOCTOU", `let n=0; const o={get length(){return n++?1<<26:1;},0:'x'}; function main(){ return { v: Array.prototype.join.call(o, 'y'), n }; }`, map[string]any{"v": "x", "n": int64(1)}},
			{"uint8array_TOCTOU", `let n=0; const c={get length(){return n++?64*1024*1024:1;},0:7}; function main(){ const u=new Uint8Array(c); return { v: u.length, n, e0: u[0] }; }`, map[string]any{"v": int64(1), "n": int64(1), "e0": int64(7)}},
			{"uint8array_from_TOCTOU", `let n=0; const c={get length(){return n++?64*1024*1024:1;},0:9}; function main(){ const u=Uint8Array.from(c); return { v: u.length, n, e0: u[0] }; }`, map[string]any{"v": int64(1), "n": int64(1), "e0": int64(9)}},
		} {
			t.Run(tc.name, func(t *testing.T) {
				res, err := evaluateScript(map[string]any{}, tc.script, 2*time.Second)
				if err != nil {
					t.Fatalf("%s unexpected error: %v", tc.name, err)
				}
				for k, wantVal := range tc.want {
					if res[k] != wantVal {
						t.Fatalf("%s[%q] got %#v, want %#v (full=%#v)", tc.name, k, res[k], wantVal, res)
					}
				}
			})
		}
	})

	t.Run("legitimate_operations_work", func(t *testing.T) {
		script := `function main(c) {
			const arr = [1, 2, 3, 4];
			arr.fill(9, -2, -1);
			const buf = new ArrayBuffer(16);
			const u8 = new Uint8Array(buf);
			u8[0] = 42;
			return {
				mode: 'rule',
				filled: arr,
				joined: ['a', 'b', 'c'].join('-'),
				padded: '7'.padStart(3, '0') + ':' + 'x'.padEnd(3, '.'),
				replaced: 'foo bar foo'.replace(/foo/g, '$&-1').replaceAll('bar', 'baz'),
				split: 'a,b,c'.split(','),
				concat: [1, 2].concat([3], 4),
				flat: [1, [2, [3]]].flat(2),
				rep: 'ab'.repeat(3),
				u80: u8[0],
				emoji: '😀'.repeat(2),
			};
		}`
		res, err := evaluateScript(map[string]any{}, script, time.Second)
		if err != nil {
			t.Fatalf("legitimate script failed: %v", err)
		}
		if res["joined"] != "a-b-c" || res["padded"] != "007:x.." || res["replaced"] != "foo-1 baz foo-1" || res["rep"] != "ababab" || res["u80"] != int64(42) || res["emoji"] != "😀😀" {
			t.Fatalf("unexpected legitimate result: %#v", res)
		}
		filled := res["filled"].([]any)
		if filled[2] != int64(9) || filled[3] != int64(4) {
			t.Fatalf("negative fill indices mismatch: %#v", filled)
		}
	})

	t.Run("utf8_escape_budget_accurate_and_fast", func(t *testing.T) {
		for _, tc := range []struct {
			name    string
			script  string
			wantErr string
		}{
			// Exact boundary strings pass __guardedRepeat and fail inside __budgetReplacer once JSON key/quotes are counted.
			{"nul_3M", `function main(){ return { pad: "\u0000".repeat(2796202) }; }`, "script output exceeds 16 MiB"},
			{"surrogate_3M", `function main(){ return { pad: "\ud800".repeat(2796202) }; }`, "script output exceeds 16 MiB"},
			{"nul_budget_replacer", `function main(){ const s = "\u0000".repeat(2000000); return { a: s, b: s }; }`, "script output exceeds 16 MiB"},
			// Use 2.79M \u0000 chars (16,740,000 JSON bytes, leaves ~37 KiB) plus a 2,500-element numeric array
			// (< __MAX_ARRAY_ELEMS=1<<20) so __guardedRepeat and __guardedFill succeed in ~0.25s and
			// __budgetReplacer's number branch triggers (2,500 * 17 = 42,500 > 37,196 bytes).
			{"primitive_array_nums", `function main(){ return { pad: "\u0000".repeat(2790000), nums: new Array(2500).fill(9007199254740991) }; }`, "script output exceeds 16 MiB"},
		} {
			t.Run(tc.name, func(t *testing.T) {
				started := time.Now()
				_, err := evaluateScript(map[string]any{}, tc.script, 2*time.Second)
				if err == nil {
					t.Fatalf("%s expected budget error", tc.name)
				}
				errMsg := err.Error()
				if strings.Contains(errMsg, "timed out") {
					t.Fatalf("%s timed out instead of hitting budget guard: %v", tc.name, err)
				}
				if strings.Contains(errMsg, "ReferenceError") {
					t.Fatalf("%s failed with unexpected ReferenceError: %v", tc.name, err)
				}
				if !strings.Contains(errMsg, tc.wantErr) {
					t.Fatalf("%s got error %q, want substring %q", tc.name, errMsg, tc.wantErr)
				}
				if time.Since(started) > 1500*time.Millisecond {
					t.Fatalf("%s took too long: %v (%v)", tc.name, time.Since(started), err)
				}
			})
		}
	})

	t.Run("rejected_promise_truncated_utf8_safe", func(t *testing.T) {
		script := `function main(){ return Promise.reject('é'.repeat(5000)); }`
		_, err := evaluateScript(map[string]any{}, script, time.Second)
		if err == nil {
			t.Fatal("expected rejection error")
		}
		if len(err.Error()) > maxRejectionErrorBytes+128 {
			t.Fatalf("rejection error not truncated: len=%d", len(err.Error()))
		}
		if !utf8.ValidString(err.Error()) {
			t.Fatalf("truncated rejection error is not valid UTF-8")
		}
		if !strings.Contains(err.Error(), "(truncated)") {
			t.Fatalf("expected truncation marker, got len=%d", len(err.Error()))
		}
	})
}

type slowCancelResolver struct {
	started    chan struct{}
	canceled   chan struct{}
	once       sync.Once
	cancelOnce sync.Once
}

func (r *slowCancelResolver) LookupIP(ctx context.Context, host string) ([]netip.Addr, error) {
	r.once.Do(func() { close(r.started) })
	select {
	case <-ctx.Done():
		r.cancelOnce.Do(func() { close(r.canceled) })
		return nil, ctx.Err()
	case <-time.After(3 * time.Second):
		return []netip.Addr{netip.MustParseAddr("93.184.216.34")}, nil
	}
}
func (r *slowCancelResolver) LookupIPv4(ctx context.Context, host string) ([]netip.Addr, error) {
	return r.LookupIP(ctx, host)
}
func (r *slowCancelResolver) LookupIPv6(ctx context.Context, host string) ([]netip.Addr, error) {
	return nil, resolver.ErrIPv6Disabled
}
func (r *slowCancelResolver) ResolveECH(context.Context, string) ([]byte, error) { return nil, nil }
func (r *slowCancelResolver) ExchangeContext(context.Context, *mdns.Msg) (*mdns.Msg, error) {
	return nil, nil
}
func (r *slowCancelResolver) Invalid() bool    { return true }
func (r *slowCancelResolver) ClearCache()      {}
func (r *slowCancelResolver) ResetConnection() {}

// L-04: match() must propagate session cancellation to ResolveIP and must not hold
// configMux.RLock across ResolveIP lookups.
func TestRound4MatchResolveIPHonorsSessionCancelAndReleasesConfigLock(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched tunnel.go")
	}
	prevDefault := resolver.DefaultResolver
	prevDisableIPv6 := resolver.DisableIPv6
	t.Cleanup(func() {
		resolver.DefaultResolver = prevDefault
		resolver.DisableIPv6 = prevDisableIPv6
		tunnel.SetMode(tunnel.Rule)
	})
	t.Cleanup(shutdownCore)

	sr := &slowCancelResolver{started: make(chan struct{}), canceled: make(chan struct{})}
	resolver.DefaultResolver = sr
	resolver.DisableIPv6 = true

	ipRule, err := rules.ParseRule("IP-CIDR", "93.184.216.34/32", "DIRECT", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	rejectAdapter := &trackingCloseAdapter{Base: outbound.NewBase(outbound.BaseOption{Name: "DIRECT", Type: constant.Reject})}
	directProxy := adapter.NewProxy(rejectAdapter)

	tunnel.OnRunning()
	tunnel.SetMode(tunnel.Rule)
	tunnel.UpdateProxies(map[string]constant.Proxy{"DIRECT": directProxy}, nil)
	tunnel.UpdateRules([]constant.Rule{ipRule}, nil, nil)

	c1, c2 := net.Pipe()
	defer c1.Close()
	go func() {
		md := &constant.Metadata{NetWork: constant.TCP, Type: constant.INNER, Host: "example.com", DstPort: 443}
		tunnel.Tunnel.HandleTCPConn(c2, md)
	}()

	select {
	case <-sr.started:
	case <-time.After(2 * time.Second):
		t.Fatal("ResolveIP never started")
	}

	// Prove configMux.RLock() is NOT held while ResolveIP is blocked.
	updateDone := make(chan struct{})
	updateStarted := time.Now()
	go func() {
		defer close(updateDone)
		tunnel.UpdateRules(nil, nil, nil)
	}()
	select {
	case <-updateDone:
		if elapsed := time.Since(updateStarted); elapsed > 300*time.Millisecond {
			t.Fatalf("tunnel.UpdateRules stalled %v while ResolveIP blocked; configMux.RLock was held", elapsed)
		}
	case <-time.After(300 * time.Millisecond):
		t.Fatal("tunnel.UpdateRules blocked >300ms while ResolveIP blocked; configMux.RLock was held")
	}

	started := time.Now()
	shutdownCore()
	if elapsed := time.Since(started); elapsed > 500*time.Millisecond {
		t.Fatalf("shutdownCore stalled %v; ResolveIP did not cancel promptly or configMux.RLock was held", elapsed)
	}
	select {
	case <-sr.canceled:
	case <-time.After(500 * time.Millisecond):
		t.Fatal("ResolveIP did not observe ctx cancellation")
	}
}

type staticUDPServer struct {
	pc      net.PacketConn
	addr    string
	entered chan struct{}
	once    sync.Once
	done    chan struct{}
}

func startSlowUDPServer(t *testing.T) *staticUDPServer {
	t.Helper()
	pc, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	s := &staticUDPServer{pc: pc, addr: pc.LocalAddr().String(), entered: make(chan struct{}), done: make(chan struct{})}
	go func() {
		defer close(s.done)
		buf := make([]byte, 1500)
		for {
			_, _, err := pc.ReadFrom(buf)
			if err != nil {
				return
			}
			s.once.Do(func() { close(s.entered) })
			// Intentionally drop so DNS lookups stall until cancelled.
		}
	}()
	t.Cleanup(func() {
		_ = pc.Close()
		<-s.done
	})
	return s
}

type dummyUDPPacket struct {
	data []byte
	src  net.Addr
}

func (p *dummyUDPPacket) Data() []byte                                 { return p.data }
func (p *dummyUDPPacket) WriteBack(b []byte, addr net.Addr) (int, error) { return len(b), nil }
func (p *dummyUDPPacket) Drop()                                        {}
func (p *dummyUDPPacket) LocalAddr() net.Addr                          { return p.src }

// L-05: UDP sender.Process + Direct.ResolveUDP + dns.batchExchange racing with shutdownCore
// must complete with zero data races under -race.
func TestRound4UDPProcessShutdownResolverRaceFree(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched tunnel.go and dns/resolver.go")
	}
	prevDefault := resolver.DefaultResolver
	prevProxy := resolver.ProxyServerHostResolver
	prevDirect := resolver.DirectHostResolver
	t.Cleanup(func() {
		resolver.DefaultResolver = prevDefault
		resolver.ProxyServerHostResolver = prevProxy
		resolver.DirectHostResolver = prevDirect
		tunnel.SetMode(tunnel.Rule)
	})
	t.Cleanup(shutdownCore)

	srv := startSlowUDPServer(t)
	rs := dns.NewResolver(dns.Config{
		Main:    []dns.NameServer{{Net: "udp", Addr: srv.addr}},
		Default: []dns.NameServer{{Net: "udp", Addr: srv.addr}},
	})
	directProxy := adapter.NewProxy(outbound.NewDirect())

	resolver.DefaultResolver = rs
	resolver.ProxyServerHostResolver = rs.Resolver
	resolver.DirectHostResolver = rs.Resolver
	tunnel.OnRunning()
	tunnel.SetMode(tunnel.Direct)
	tunnel.UpdateProxies(map[string]constant.Proxy{"DIRECT": directProxy}, nil)

	for i := 0; i < 4; i++ {
		md := &constant.Metadata{
			NetWork: constant.UDP,
			Type:    constant.INNER,
			SrcIP:   netip.MustParseAddr("127.0.0.1"),
			SrcPort: uint16(40000 + i),
			Host:    fmt.Sprintf("slow-%d.example.invalid", i),
			DstPort: 53,
		}
		pkt := &dummyUDPPacket{data: []byte("hi"), src: &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 40000 + i}}
		tunnel.Tunnel.HandleUDPPacket(pkt, md)
	}
	select {
	case <-srv.entered:
	case <-time.After(2 * time.Second):
		t.Fatal("slow UDP DNS server never received a query from dns.batchExchange")
	}

	started := time.Now()
	shutdownCore()
	if elapsed := time.Since(started); elapsed > 1500*time.Millisecond {
		t.Fatalf("shutdownCore took too long: %v", elapsed)
	}
	if resolver.DefaultResolver != nil || resolver.ProxyServerHostResolver != nil || resolver.DirectHostResolver != nil {
		t.Fatal("resolver globals not cleared after shutdownCore")
	}
	tunnel.SetMode(tunnel.Rule)
}

// L-06: miku-tls-verify: true must apply deterministically even when overrides also
// supplies proxies and proxy-providers.
func TestRound4OverridesTLSVerifyDeterministic(t *testing.T) {
	t.Cleanup(shutdownCore)
	tlsSrv := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
	}))
	defer tlsSrv.Close()
	_, tlsPort, err := net.SplitHostPort(tlsSrv.Listener.Addr().String())
	if err != nil {
		t.Fatal(err)
	}

	cfg := "mode: rule\nrules:\n  - MATCH,DIRECT\n"
	overrides := fmt.Sprintf(`{
		"miku-tls-verify": true,
		"proxies": [
			{"name": "TLSNode", "type": "http", "server": "127.0.0.1", "port": %s, "tls": true, "skip-cert-verify": true}
		],
		"proxy-providers": {
			"p1": {"type": "inline", "payload": [{"name": "PNode", "type": "http", "server": "127.0.0.1", "port": %s, "tls": true, "skip-cert-verify": true}]}
		}
	}`, tlsPort, tlsPort)
	for trial := 0; trial < 30; trial++ {
		if _, err := start(cfg, t.TempDir(), -1, "", overrides); err != nil {
			t.Fatalf("trial %d start failed: %v", trial, err)
		}
		proxy := tunnel.Proxies()["TLSNode"]
		if proxy == nil {
			shutdownCore()
			t.Fatalf("trial %d: TLSNode missing", trial)
		}
		ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
		conn, err := proxy.DialContext(ctx, &constant.Metadata{NetWork: constant.TCP, Host: "example.invalid", DstPort: 443})
		cancel()
		if conn != nil {
			_ = conn.Close()
		}
		if err == nil || !strings.Contains(strings.ToLower(err.Error()), "certificate") {
			shutdownCore()
			t.Fatalf("trial %d: TLSNode expected certificate verification error, got conn=%v err=%v", trial, conn != nil, err)
		}
		prov := tunnel.Providers()["p1"]
		if prov == nil || len(prov.Proxies()) != 1 {
			shutdownCore()
			t.Fatalf("trial %d: provider p1 node missing", trial)
		}
		ctx2, cancel2 := context.WithTimeout(context.Background(), 2*time.Second)
		pConn, pErr := prov.Proxies()[0].DialContext(ctx2, &constant.Metadata{NetWork: constant.TCP, Host: "example.invalid", DstPort: 443})
		cancel2()
		if pConn != nil {
			_ = pConn.Close()
		}
		if pErr == nil || !strings.Contains(strings.ToLower(pErr.Error()), "certificate") {
			shutdownCore()
			t.Fatalf("trial %d: PNode expected certificate verification error, got conn=%v err=%v", trial, pConn != nil, pErr)
		}
		shutdownCore()
	}
}

// L-10 & L-13: symlink safety, 0600 mode, single oversized write cap, UTF-8 validity, and timezone clamp.
func TestRound4CoreLogSecurityAndTimezoneClamp(t *testing.T) {
	prevLoc := coreLogLoc.Load()
	t.Cleanup(func() { coreLogLoc.Store(prevLoc) })

	dir := t.TempDir()
	victim := filepath.Join(dir, "victim.txt")
	if err := os.WriteFile(victim, []byte("do-not-truncate-12345"), 0o600); err != nil {
		t.Fatal(err)
	}
	logPath := filepath.Join(dir, "core.log")
	tmpPath := filepath.Join(dir, ".core.log.new")
	if err := os.Symlink(victim, tmpPath); err != nil {
		t.Fatal(err)
	}

	var lg rotatingCoreLog
	if err := lg.open(logPath); err != nil {
		t.Fatalf("open failed: %v", err)
	}
	t.Cleanup(lg.close)

	gotVictim, err := os.ReadFile(victim)
	if err != nil {
		t.Fatal(err)
	}
	if string(gotVictim) != "do-not-truncate-12345" {
		t.Fatalf("temp symlink victim was modified: %q", string(gotVictim))
	}

	info, err := os.Lstat(logPath)
	if err != nil {
		t.Fatal(err)
	}
	if perm := info.Mode().Perm(); perm != 0o600 {
		t.Fatalf("core.log perm = %#o, want 0600", perm)
	}
	if info.Mode()&os.ModeSymlink != 0 {
		t.Fatalf("core.log should be a regular file, not a symlink")
	}

	// core.log itself being a symlink must never truncate or overwrite the target on open or rotation.
	victim2 := filepath.Join(dir, "victim2.txt")
	if err := os.WriteFile(victim2, []byte("do-not-touch-core-target"), 0o600); err != nil {
		t.Fatal(err)
	}
	symLogDir := t.TempDir()
	symLogPath := filepath.Join(symLogDir, "core.log")
	if err := os.Symlink(victim2, symLogPath); err != nil {
		t.Fatal(err)
	}
	var lgSym rotatingCoreLog
	if err := lgSym.open(symLogPath); err != nil {
		t.Fatalf("open over core.log symlink failed: %v", err)
	}
	t.Cleanup(lgSym.close)
	lgSym.write([]byte("hello\n"))
	symInfo, err := os.Lstat(symLogPath)
	if err != nil {
		t.Fatal(err)
	}
	if symInfo.Mode()&os.ModeSymlink != 0 || symInfo.Mode().Perm() != 0o600 {
		t.Fatalf("core.log after open over symlink mode = %v, want regular 0600", symInfo.Mode())
	}
	// Replace active core.log with a symlink before size-triggered rotation.
	if err := os.Remove(symLogPath); err != nil {
		t.Fatal(err)
	}
	if err := os.Symlink(victim2, symLogPath); err != nil {
		t.Fatal(err)
	}
	lgSym.write(bytes.Repeat([]byte("r"), coreLogMaxBytes))
	gotVictim2, err := os.ReadFile(victim2)
	if err != nil {
		t.Fatal(err)
	}
	if string(gotVictim2) != "do-not-touch-core-target" {
		t.Fatalf("core.log symlink victim was modified: %q", string(gotVictim2))
	}

	// 3-byte UTF-8 rune ensures truncation lands mid-rune and must back up to a rune boundary.
	oversized := bytes.Repeat([]byte("中"), 250*1024)
	lg.write(oversized)
	data, err := os.ReadFile(logPath)
	if err != nil {
		t.Fatal(err)
	}
	if int64(len(data)) > coreLogMaxBytes {
		t.Fatalf("oversized write exceeded coreLogMaxBytes: got %d > %d", len(data), coreLogMaxBytes)
	}
	if !utf8.Valid(data) {
		t.Fatal("truncated oversized log write is not valid UTF-8")
	}
	if !bytes.HasSuffix(data, []byte("... (truncated)\n")) {
		t.Fatalf("oversized write missing truncation suffix, len=%d", len(data))
	}

	if got := formatTimezoneOffsetName(math.MinInt); got != "UTC-18:00" {
		t.Fatalf("formatTimezoneOffsetName(MinInt) = %q, want UTC-18:00", got)
	}
	if got := formatTimezoneOffsetName(math.MaxInt); got != "UTC+18:00" {
		t.Fatalf("formatTimezoneOffsetName(MaxInt) = %q, want UTC+18:00", got)
	}
	sampleTime := time.Date(2026, 12, 24, 12, 0, 0, 0, time.UTC)
	for _, tc := range []struct {
		input      int
		wantName   string
		wantOffset int
	}{
		{math.MinInt, "UTC-18:00", -18 * 3600},
		{-19 * 3600, "UTC-18:00", -18 * 3600},
		{0, "UTC", 0},
		{19 * 3600, "UTC+18:00", 18 * 3600},
		{math.MaxInt, "UTC+18:00", 18 * 3600},
	} {
		setCoreLogTimezoneOffset(tc.input)
		gotName, gotOffset := sampleTime.In(coreLogLocation()).Zone()
		if gotName != tc.wantName || gotOffset != tc.wantOffset {
			t.Fatalf("setCoreLogTimezoneOffset(%d) -> (%q, %d), want (%q, %d)", tc.input, gotName, gotOffset, tc.wantName, tc.wantOffset)
		}
	}
}

func waitForCollected(t *testing.T, collected *atomic.Int32, minWant int32, label string) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for collected.Load() < minWant && time.Now().Before(deadline) {
		runtime.GC()
		runtime.Gosched()
	}
	if got := collected.Load(); got < minWant {
		t.Fatalf("%s: expected >= %d collected, got %d", label, minWant, got)
	}
}

// L-11: Queue.Pop zeroes popped slots and compacts backing storage so GC collects entries.
func TestRound4QueuePopReleasesReferences(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched queue.go")
	}
	type payload struct {
		id  int
		buf [1024]byte
	}
	q := queue.New[*payload](16)
	var collected atomic.Int32
	for i := 0; i < 100; i++ {
		p := &payload{id: i}
		runtime.SetFinalizer(p, func(*payload) { collected.Add(1) })
		q.Put(p)
	}
	for i := 0; i < 100; i++ {
		if p := q.Pop(); p == nil || p.id != i {
			t.Fatalf("q.Pop() #%d = %v, want id=%d", i, p, i)
		}
	}
	if q.Len() != 0 {
		t.Fatalf("Len() = %d, want 0", q.Len())
	}
	waitForCollected(t, &collected, 90, "full drain")

	// Verify compaction path when head >= 64 and queue stays non-empty.
	q2 := queue.New[*payload](8)
	var collected2 atomic.Int32
	for i := 0; i < 100; i++ {
		p := &payload{id: i}
		if i < 70 {
			runtime.SetFinalizer(p, func(*payload) { collected2.Add(1) })
		}
		q2.Put(p)
	}
	popVerify := func(count int) {
		for i := 0; i < count; i++ {
			p := q2.Pop()
			if p == nil || p.id != i {
				t.Fatalf("q2.Pop() #%d = %v, want id=%d", i, p, i)
			}
		}
	}
	popVerify(70)
	if q2.Len() != 30 {
		t.Fatalf("Len() after partial pop = %d, want 30", q2.Len())
	}
	copied := q2.Copy()
	if len(copied) != 30 {
		t.Fatalf("len(Copy()) = %d, want 30", len(copied))
	}
	for i, p := range copied {
		if p == nil || p.id != 70+i {
			t.Fatalf("q2.Copy()[%d] = %v, want id=%d", i, p, 70+i)
		}
	}
	waitForCollected(t, &collected2, 65, "partial pop compaction")
	for i := 70; i < 100; i++ {
		p := q2.Pop()
		if p == nil || p.id != i {
			t.Fatalf("q2.Pop() remaining #%d = %v, want id=%d", i, p, i)
		}
	}
	if q2.Len() != 0 {
		t.Fatalf("q2.Len() after draining remaining = %d, want 0", q2.Len())
	}
}

// L-14.2: inner.HandleTcp rejects invalid addresses cleanly without spawning goroutines.
// Note: core/patches/inner_tcp.go calls N.Pipe() only after SetRemoteAddress succeeds,
// and pipe-allocation count itself is not externally observable without internal instrumentation.
func TestRound4InnerHandleTcpInvalidAddress(t *testing.T) {
	before := runtime.NumGoroutine()
	for i := 0; i < 200; i++ {
		conn, err := inner.HandleTcp(tunnel.Tunnel, "not-a-valid-addr", "")
		if conn != nil {
			_ = conn.Close()
			t.Fatalf("iter %d: expected nil conn for invalid address", i)
		}
		var addrErr *net.AddrError
		if err == nil || !errors.As(err, &addrErr) || !strings.Contains(err.Error(), "missing port") {
			t.Fatalf("iter %d: expected net.AddrError (missing port), got %T %v", i, err, err)
		}
	}
	runtime.Gosched()
	if after := runtime.NumGoroutine(); after > before+2 {
		t.Fatalf("goroutines leaked on invalid inner.HandleTcp calls: before=%d after=%d", before, after)
	}
}

type countingDNSClient struct {
	resetCount atomic.Int32
}

func (c *countingDNSClient) ExchangeContext(context.Context, *mdns.Msg) (*mdns.Msg, error) {
	return nil, errors.New("unused")
}
func (c *countingDNSClient) Address() string  { return "counting://test" }
func (c *countingDNSClient) ResetConnection() { c.resetCount.Add(1) }

// L-14.5: resetAndClearResolvers resets and clears distinct proxy/direct resolvers even
// when DefaultResolver is a composite dns.Resolvers, clears all globals to nil, and does
// not double-reset composite sub-resolvers.
func TestRound4ResetAndClearResolversComposite(t *testing.T) {
	prevDef := resolver.DefaultResolver
	prevMapper := resolver.DefaultHostMapper
	prevService := resolver.DefaultService
	prevProxy := resolver.ProxyServerHostResolver
	prevDirect := resolver.DirectHostResolver
	t.Cleanup(func() {
		resolver.DefaultResolver = prevDef
		resolver.DefaultHostMapper = prevMapper
		resolver.DefaultService = prevService
		resolver.ProxyServerHostResolver = prevProxy
		resolver.DirectHostResolver = prevDirect
	})

	sepProxy := &trackingResolver{}
	sepDirect := &trackingResolver{}
	rs := dns.NewResolver(dns.Config{})
	resolver.DefaultResolver = rs
	resolver.ProxyServerHostResolver = sepProxy
	resolver.DirectHostResolver = sepDirect

	resetAndClearResolvers()

	if resolver.DefaultResolver != nil || resolver.DefaultHostMapper != nil || resolver.DefaultService != nil ||
		resolver.ProxyServerHostResolver != nil || resolver.DirectHostResolver != nil {
		t.Fatal("expected all resolver globals to be cleared to nil")
	}
	if sepProxy.resetCount.Load() != 1 || sepProxy.clearCount.Load() != 1 {
		t.Fatalf("distinct proxyResolver not reset/cleared: reset=%d clear=%d", sepProxy.resetCount.Load(), sepProxy.clearCount.Load())
	}
	if sepDirect.resetCount.Load() != 1 || sepDirect.clearCount.Load() != 1 {
		t.Fatalf("distinct directResolver not reset/cleared: reset=%d clear=%d", sepDirect.resetCount.Load(), sepDirect.clearCount.Load())
	}

	// Internal composite sub-resolvers aliased by ProxyServerHostResolver/DirectHostResolver
	// must be reset exactly once (no double reset).
	mainClient := &countingDNSClient{}
	proxyClient := &countingDNSClient{}
	directClient := &countingDNSClient{}
	composite := dns.Resolvers{
		Resolver:       dns.NewResolverFromClient(mainClient),
		ProxyResolver:  dns.NewResolverFromClient(proxyClient),
		DirectResolver: dns.NewResolverFromClient(directClient),
	}
	resolver.DefaultResolver = composite
	resolver.ProxyServerHostResolver = composite.ProxyResolver
	resolver.DirectHostResolver = composite.DirectResolver

	resetAndClearResolvers()

	if resolver.DefaultResolver != nil || resolver.DefaultHostMapper != nil || resolver.DefaultService != nil ||
		resolver.ProxyServerHostResolver != nil || resolver.DirectHostResolver != nil {
		t.Fatal("expected all resolver globals to be cleared to nil after composite alias reset")
	}
	if mainClient.resetCount.Load() != 1 || proxyClient.resetCount.Load() != 1 || directClient.resetCount.Load() != 1 {
		t.Fatalf("composite sub-resolver reset counts main=%d proxy=%d direct=%d, want 1/1/1",
			mainClient.resetCount.Load(), proxyClient.resetCount.Load(), directClient.resetCount.Load())
	}
}

type notifyingUDPPacket struct {
	data    []byte
	src     net.Addr
	dropped chan struct{}
	once    sync.Once
}

func (p *notifyingUDPPacket) Data() []byte                                 { return p.data }
func (p *notifyingUDPPacket) WriteBack(b []byte, addr net.Addr) (int, error) { return len(b), nil }
func (p *notifyingUDPPacket) Drop()                                        { p.once.Do(func() { close(p.dropped) }) }
func (p *notifyingUDPPacket) LocalAddr() net.Addr                          { return p.src }

// L-14.7: empty proxies map must not panic in handleTCPConn/handleUDPConn.
func TestRound4TunnelNilProxyDoesNotPanic(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched tunnel.go")
	}
	tunnel.OnRunning()
	tunnel.SetMode(tunnel.Rule)
	tunnel.UpdateProxies(nil, nil)
	tunnel.UpdateRules(nil, nil, nil)
	t.Cleanup(func() {
		tunnel.OnSuspend()
		tunnel.DrainSessions(time.Second)
	})

	c1, c2 := net.Pipe()
	defer c1.Close()
	md := &constant.Metadata{NetWork: constant.TCP, Type: constant.INNER, DstIP: netip.MustParseAddr("1.1.1.1"), DstPort: 443}
	tunnel.Tunnel.HandleTCPConn(c2, md) // must return cleanly, not panic
	_ = c1.SetReadDeadline(time.Now().Add(time.Second))
	buf := make([]byte, 1)
	if _, err := c1.Read(buf); !errors.Is(err, io.EOF) {
		t.Fatalf("expected TCP client conn EOF after nil proxy handling, got %v", err)
	}

	udpMD := &constant.Metadata{
		NetWork: constant.UDP,
		Type:    constant.INNER,
		SrcIP:   netip.MustParseAddr("127.0.0.1"),
		SrcPort: 49123,
		DstIP:   netip.MustParseAddr("1.1.1.1"),
		DstPort: 53,
	}
	pkt := &notifyingUDPPacket{
		data:    []byte("ping"),
		src:     &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 49123},
		dropped: make(chan struct{}),
	}
	natKey := constant.NewPacketAdapter(pkt, udpMD).Key()
	tunnel.Tunnel.HandleUDPPacket(pkt, udpMD)
	select {
	case <-pkt.dropped:
	case <-time.After(2 * time.Second):
		t.Fatal("UDP packet was not dropped after nil proxy handling")
	}
	tunnel.OnSuspend()
	if !tunnel.DrainSessions(2 * time.Second) {
		t.Fatal("UDP nil-proxy session did not drain promptly")
	}
	if _, loaded := tunnel.NatTable().GetOrCreate(natKey, func() constant.PacketSender { return nil }); loaded {
		t.Fatalf("expected NAT entry %q to be cleaned up after nil proxy UDP handling", natKey)
	}
	tunnel.NatTable().Delete(natKey)
}

// Guard core/patches/mixed.go: concurrent Close() and Accept() must be race-free and terminate cleanly.
func TestRound4MixedListenerCloseAcceptRace(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched mixed.go")
	}
	tunnel.OnSuspend()
	t.Cleanup(func() {
		tunnel.OnSuspend()
		tunnel.DrainSessions(time.Second)
	})

	before := runtime.NumGoroutine()
	for i := 0; i < 100; i++ {
		ml, err := mixed.New("127.0.0.1:0", tunnel.Tunnel)
		if err != nil {
			t.Fatalf("iter %d mixed.New failed: %v", i, err)
		}
		addr := ml.Address()
		var wg sync.WaitGroup
		for j := 0; j < 2; j++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				c, err := net.DialTimeout("tcp", addr, 100*time.Millisecond)
				if err == nil {
					_ = c.Close()
				}
			}()
		}
		for j := 0; j < 2; j++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				_ = ml.Close()
			}()
		}
		wg.Wait()
	}

	deadline := time.Now().Add(time.Second)
	for runtime.NumGoroutine() > before+8 && time.Now().Before(deadline) {
		runtime.Gosched()
		time.Sleep(5 * time.Millisecond)
	}
	if after := runtime.NumGoroutine(); after > before+8 {
		t.Fatalf("mixed listener accept goroutines leaked: before=%d after=%d", before, after)
	}
}

// Guard core/patches/doh.go and doq.go resetPending coalescing and idempotent Shutdown().
// Note: dns.NewDoHClient / dns.NewDoQClient and (*dnsOverHTTPS).Close() / (*dnsOverQUIC).Close()
// are unexported in github.com/metacubex/mihomo/dns, so package main tests instantiate them via
// dns.NewResolver and verify non-blocking coalesced ResetConnection() plus idempotent Shutdown().
func TestRound4DohResetCoalescingAndClose(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched doh.go and doq.go")
	}

	t.Run("doh_h3_probe_reset_coalescing", func(t *testing.T) {
		var tcpLn net.Listener
		var udpPC net.PacketConn
		var port int
		for range 32 {
			ln, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				continue
			}
			p := ln.Addr().(*net.TCPAddr).Port
			pc, err := net.ListenPacket("udp", fmt.Sprintf("127.0.0.1:%d", p))
			if err != nil {
				_ = ln.Close()
				continue
			}
			tcpLn, udpPC, port = ln, pc, p
			break
		}
		if tcpLn == nil {
			t.Fatal("failed to bind TCP+UDP on the same loopback port")
		}
		release := make(chan struct{})
		var releaseOnce sync.Once
		closeRelease := func() {
			releaseOnce.Do(func() {
				close(release)
				_ = tcpLn.Close()
				_ = udpPC.Close()
			})
		}
		t.Cleanup(closeRelease)

		tcpAccepted := make(chan struct{}, 1)
		go func() {
			for {
				c, err := tcpLn.Accept()
				if err != nil {
					return
				}
				select {
				case tcpAccepted <- struct{}{}:
				default:
				}
				go func(conn net.Conn) {
					defer conn.Close()
					<-release
				}(c)
			}
		}()
		udpReceived := make(chan struct{}, 1)
		go func() {
			buf := make([]byte, 1500)
			for {
				if _, _, err := udpPC.ReadFrom(buf); err != nil {
					return
				}
				select {
				case udpReceived <- struct{}{}:
				default:
				}
			}
		}()

		rs := dns.NewResolver(dns.Config{
			Main: []dns.NameServer{{
				Net:      "https",
				Addr:     fmt.Sprintf("https://127.0.0.1:%d/dns-query", port),
				PreferH3: true,
			}},
		})
		t.Cleanup(rs.Shutdown)

		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		lookupDone := make(chan struct{})
		go func() {
			defer close(lookupDone)
			_, _ = rs.LookupIP(ctx, "example.com")
		}()

		select {
		case <-tcpAccepted:
		case <-time.After(2 * time.Second):
			t.Fatal("DoH H3/TLS probe never dialed the stalling endpoint")
		}
		select {
		case <-udpReceived:
		case <-time.After(2 * time.Second):
			t.Fatal("DoH H3/QUIC probe never sent packet to stalling endpoint")
		}

		before := runtime.NumGoroutine()
		const callers = 64
		var wg sync.WaitGroup
		resetDone := make(chan struct{})
		for i := 0; i < callers; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				rs.ResetConnection()
			}()
		}
		go func() {
			wg.Wait()
			close(resetDone)
		}()
		select {
		case <-resetDone:
		case <-time.After(500 * time.Millisecond):
			t.Fatal("concurrent DoH ResetConnection calls blocked behind H3 probe")
		}
		// Allow caller goroutines to finish returning after wg.Done() while
		// the H3/TLS probe is still blocked on release; any uncoalesced
		// ResetConnection goroutines would stay permanently parked on clientMu.
		var delta int
		deadline := time.Now().Add(250 * time.Millisecond)
		for {
			delta = runtime.NumGoroutine() - before
			if delta <= 8 || time.Now().After(deadline) {
				break
			}
			time.Sleep(5 * time.Millisecond)
		}
		if delta > 8 {
			t.Fatalf("DoH ResetConnection calls were not coalesced: goroutine delta=%d (callers=%d)", delta, callers)
		}

		cancel()
		closeRelease()
		select {
		case <-lookupDone:
		case <-time.After(2 * time.Second):
			t.Fatal("DoH lookup did not exit after cancel")
		}
		rs.Shutdown()
		rs.Shutdown()
		rs.ResetConnection()
	})

	t.Run("doq_reset_coalescing", func(t *testing.T) {
		srv := startSlowUDPServer(t)
		rs := dns.NewResolver(dns.Config{
			Main: []dns.NameServer{{
				Net:  "quic",
				Addr: srv.addr,
			}},
		})
		t.Cleanup(rs.Shutdown)

		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		lookupDone := make(chan struct{})
		go func() {
			defer close(lookupDone)
			_, _ = rs.LookupIP(ctx, "example.com")
		}()

		select {
		case <-srv.entered:
		case <-time.After(2 * time.Second):
			t.Fatal("DoQ dial never reached the stalling UDP endpoint")
		}

		before := runtime.NumGoroutine()
		const callers = 32
		var wg sync.WaitGroup
		resetDone := make(chan struct{})
		for i := 0; i < callers; i++ {
			wg.Add(1)
			go func() {
				defer wg.Done()
				rs.ResetConnection()
			}()
		}
		go func() {
			wg.Wait()
			close(resetDone)
		}()
		select {
		case <-resetDone:
		case <-time.After(500 * time.Millisecond):
			t.Fatal("concurrent DoQ ResetConnection calls blocked behind QUIC dial")
		}
		var delta int
		deadline := time.Now().Add(250 * time.Millisecond)
		for {
			delta = runtime.NumGoroutine() - before
			if delta <= 8 || time.Now().After(deadline) {
				break
			}
			time.Sleep(5 * time.Millisecond)
		}
		if delta > 8 {
			t.Fatalf("DoQ ResetConnection calls were not coalesced: goroutine delta=%d (callers=%d)", delta, callers)
		}

		cancel()
		select {
		case <-lookupDone:
		case <-time.After(2 * time.Second):
			t.Fatal("DoQ lookup did not exit after cancel")
		}
		rs.Shutdown()
		rs.Shutdown()
		rs.ResetConnection()
	})
}
