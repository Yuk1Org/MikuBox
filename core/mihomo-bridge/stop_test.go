package main

import (
	"bufio"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"runtime/debug"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/resolver"
	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/dns"
	"github.com/metacubex/mihomo/listener"
	listenerconfig "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/inner"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	tun "github.com/metacubex/sing-tun"
	mdns "github.com/miekg/dns"
)

func TestStopClosesMixedTCPAndUDPListeners(t *testing.T) {
	reservation, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := reservation.Addr().(*net.TCPAddr).Port
	reservation.Close()
	addr := fmt.Sprintf("127.0.0.1:%d", port)
	cfg := fmt.Sprintf("mixed-port: %d\nmode: rule\nrules:\n  - MATCH,DIRECT\n", port)
	for cycle := 0; cycle < 2; cycle++ {
		if _, err := start(cfg, t.TempDir(), -1, "", ""); err != nil {
			t.Fatal(err)
		}
		core.Lock()
		core.running = true
		core.Unlock()
		conn, err := net.DialTimeout("tcp", addr, time.Second)
		if err != nil {
			t.Fatalf("listener did not start: %v", err)
		}
		conn.Close()
		// A closed Android fd is routinely reused by the next VPN session. Leaving
		// the old config enabled makes Mihomo skip creating that next TUN listener.
		previousTun := listenerconfig.Tun{Enable: true, Device: "MikuBox", FileDescriptor: 94}
		listener.LastTunConf = previousTun
		MihomoStop()
		if listener.LastTunConf.Enable || listener.LastTunConf.Equal(previousTun) {
			t.Fatal("shutdown retained an enabled TUN config; reused fd would skip startup")
		}
		conn, err = net.DialTimeout("tcp", addr, time.Second)
		if err == nil {
			conn.Close()
			t.Fatal("TCP proxy still accepts connections after stop")
		}
		udp, err := net.ListenPacket("udp", addr)
		if err != nil {
			t.Fatalf("UDP proxy port still occupied after stop: %v", err)
		}
		udp.Close()
		MihomoStop() // stopping twice must remain safe
	}
}

func TestStopClosesExternalControllerListeners(t *testing.T) {
	for cycle := 0; cycle < 2; cycle++ {
		controllerReservation, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		controllerAddr := controllerReservation.Addr().String()
		controllerReservation.Close()
		mixedReservation, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		mixedPort := mixedReservation.Addr().(*net.TCPAddr).Port
		mixedReservation.Close()
		cfg := fmt.Sprintf("mixed-port: %d\nexternal-controller: %s\nmode: rule\nrules:\n  - MATCH,DIRECT\n", mixedPort, controllerAddr)
		if _, err := start(cfg, t.TempDir(), -1, "", ""); err != nil {
			t.Fatal(err)
		}
		core.Lock()
		core.running = true
		core.Unlock()
		deadline := time.Now().Add(3 * time.Second)
		for {
			response, requestErr := http.Get("http://" + controllerAddr + "/version")
			if requestErr == nil {
				_, _ = io.Copy(io.Discard, response.Body)
				response.Body.Close()
				if response.StatusCode == http.StatusOK {
					break
				}
			}
			if time.Now().After(deadline) {
				MihomoStop()
				t.Fatalf("cycle %d: external controller never became reachable", cycle)
			}
			time.Sleep(20 * time.Millisecond)
		}
		MihomoStop()
		deadline = time.Now().Add(2 * time.Second)
		for {
			conn, dialErr := net.DialTimeout("tcp", controllerAddr, 100*time.Millisecond)
			if dialErr != nil {
				break
			}
			conn.Close()
			if time.Now().After(deadline) {
				t.Fatalf("cycle %d: external controller still accepts connections after stop", cycle)
			}
			time.Sleep(20 * time.Millisecond)
		}
	}
}

func reserveTCPPort(t *testing.T) int {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := ln.Addr().(*net.TCPAddr).Port
	_ = ln.Close()
	return port
}

func reserveUDPPort(t *testing.T) int {
	t.Helper()
	conn, err := net.ListenPacket("udp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	port := conn.LocalAddr().(*net.UDPAddr).Port
	_ = conn.Close()
	return port
}

func reserveTCPAndUDPPort(t *testing.T) int {
	t.Helper()
	for range 32 {
		ln, err := net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			continue
		}
		port := ln.Addr().(*net.TCPAddr).Port
		udp, err := net.ListenPacket("udp", fmt.Sprintf("127.0.0.1:%d", port))
		_ = ln.Close()
		if err != nil {
			continue
		}
		_ = udp.Close()
		return port
	}
	t.Fatal("failed to reserve free TCP+UDP port")
	return 0
}

func startTCPEchoServer(t *testing.T) (string, func()) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go func(c net.Conn) {
				defer c.Close()
				_, _ = io.Copy(c, c)
			}(conn)
		}
	}()
	return ln.Addr().String(), func() { _ = ln.Close() }
}

func dialViaHTTPConnect(t *testing.T, proxyAddr, targetAddr string) net.Conn {
	t.Helper()
	conn, err := net.DialTimeout("tcp", proxyAddr, 2*time.Second)
	if err != nil {
		t.Fatalf("dial proxy %s: %v", proxyAddr, err)
	}
	if _, err := fmt.Fprintf(conn, "CONNECT %s HTTP/1.1\r\nHost: %s\r\n\r\n", targetAddr, targetAddr); err != nil {
		conn.Close()
		t.Fatalf("write CONNECT: %v", err)
	}
	br := bufio.NewReader(conn)
	resp, err := http.ReadResponse(br, &http.Request{Method: http.MethodConnect})
	if err != nil {
		conn.Close()
		t.Fatalf("read CONNECT response: %v", err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		conn.Close()
		t.Fatalf("CONNECT status = %d, want 200", resp.StatusCode)
	}
	return conn
}

func TestStopSuspendsTunnelClearsStateStopsHealthChecksAndAllowsRestart(t *testing.T) {
	var healthHits atomic.Int64
	hcServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		healthHits.Add(1)
		w.WriteHeader(http.StatusNoContent)
	}))
	defer hcServer.Close()

	echoAddr, closeEcho := startTCPEchoServer(t)
	defer closeEcho()

	port := reserveTCPPort(t)
	proxyAddr := fmt.Sprintf("127.0.0.1:%d", port)
	cfg := fmt.Sprintf(`mixed-port: %d
mode: rule
dns:
  enable: true
  enhanced-mode: fake-ip
  nameserver:
    - 127.0.0.1:53
proxy-groups:
  - name: Auto
    type: url-test
    url: %s
    interval: 1
    lazy: false
    proxies:
      - DIRECT
rules:
  - MATCH,Auto
`, port, hcServer.URL)

	if _, err := start(cfg, t.TempDir(), -1, "", ""); err != nil {
		t.Fatalf("first start failed: %v", err)
	}
	core.Lock()
	core.running = true
	core.Unlock()
	t.Cleanup(func() {
		MihomoStop()
	})

	// Wait for the provider's periodic health-check loop to fire at least once.
	hcDeadline := time.Now().Add(3 * time.Second)
	for healthHits.Load() == 0 {
		if time.Now().After(hcDeadline) {
			t.Fatal("expected url-test provider health check to hit local server before stop")
		}
		time.Sleep(20 * time.Millisecond)
	}

	// Open an active TCP tunnel through the proxy so a live tracker exists during stop.
	activeConn := dialViaHTTPConnect(t, proxyAddr, echoAddr)
	defer activeConn.Close()
	if _, err := activeConn.Write([]byte("ping\n")); err != nil {
		t.Fatalf("write through proxy: %v", err)
	}
	buf := make([]byte, 5)
	_ = activeConn.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := io.ReadFull(activeConn, buf); err != nil {
		t.Fatalf("read echo before stop: %v", err)
	}
	if string(buf) != "ping\n" {
		t.Fatalf("echo = %q, want %q", string(buf), "ping\n")
	}

	MihomoStop()

	if got := tunnel.Status(); got != tunnel.Suspend {
		t.Fatalf("tunnel.Status() = %v, want %v", got, tunnel.Suspend)
	}
	if got := inner.GetTunnel(); got != nil {
		t.Fatalf("inner.GetTunnel() = %v, want nil", got)
	}
	if got := len(tunnel.Proxies()); got != 0 {
		t.Fatalf("len(tunnel.Proxies()) = %d, want 0", got)
	}
	if got := len(tunnel.Providers()); got != 0 {
		t.Fatalf("len(tunnel.Providers()) = %d, want 0", got)
	}
	if got := len(tunnel.Rules()); got != 0 {
		t.Fatalf("len(tunnel.Rules()) = %d, want 0", got)
	}
	if got := len(tunnel.RuleProviders()); got != 0 {
		t.Fatalf("len(tunnel.RuleProviders()) = %d, want 0", got)
	}
	if resolver.DefaultResolver != nil {
		t.Fatal("resolver.DefaultResolver != nil after stop")
	}
	if resolver.DefaultHostMapper != nil {
		t.Fatal("resolver.DefaultHostMapper != nil after stop")
	}
	if resolver.DefaultService != nil {
		t.Fatal("resolver.DefaultService != nil after stop")
	}
	if resolver.ProxyServerHostResolver != nil {
		t.Fatal("resolver.ProxyServerHostResolver != nil after stop")
	}
	if resolver.DirectHostResolver != nil {
		t.Fatal("resolver.DirectHostResolver != nil after stop")
	}

	// Active TCP connection must be closed promptly on stop.
	_ = activeConn.SetReadDeadline(time.Now().Add(2 * time.Second))
	one := make([]byte, 1)
	if _, err := activeConn.Read(one); err == nil {
		t.Fatal("expected active TCP connection to be closed after stop")
	}
	if live := len(statistic.DefaultManager.Snapshot().Connections); live != 0 {
		t.Fatalf("expected 0 tracked connections after stop, got %d", live)
	}

	// MihomoProxies JSON must stay a valid object (not null) while stopped.
	var proxiesPayload struct {
		Proxies map[string]any `json:"proxies"`
	}
	proxiesJSON := proxiesJSON()
	if err := json.Unmarshal([]byte(proxiesJSON), &proxiesPayload); err != nil {
		t.Fatalf("unmarshal proxies JSON while stopped: %v (%s)", err, proxiesJSON)
	}
	if proxiesPayload.Proxies == nil {
		t.Fatalf("expected non-null proxies object while stopped, got %s", proxiesJSON)
	}

	// Provider Close() must stop further periodic health checks (> 1s interval).
	time.Sleep(50 * time.Millisecond)
	hitsAfterStop := healthHits.Load()
	time.Sleep(1300 * time.Millisecond)
	if got := healthHits.Load(); got != hitsAfterStop {
		t.Fatalf("provider kept running health checks after stop: hits went from %d to %d", hitsAfterStop, got)
	}

	// Restarting the core after a complete shutdown must come up cleanly and serve traffic.
	port2 := reserveTCPPort(t)
	proxyAddr2 := fmt.Sprintf("127.0.0.1:%d", port2)
	cfg2 := strings.Replace(cfg, fmt.Sprintf("mixed-port: %d", port), fmt.Sprintf("mixed-port: %d", port2), 1)
	if _, err := start(cfg2, t.TempDir(), -1, "", ""); err != nil {
		t.Fatalf("restart failed: %v", err)
	}
	core.Lock()
	core.running = true
	core.Unlock()

	if got := tunnel.Status(); got != tunnel.Running {
		t.Fatalf("restarted tunnel.Status() = %v, want %v", got, tunnel.Running)
	}
	if inner.GetTunnel() == nil {
		t.Fatal("restarted inner.GetTunnel() == nil")
	}
	if resolver.DefaultResolver == nil {
		t.Fatal("restarted resolver.DefaultResolver == nil")
	}

	conn2 := dialViaHTTPConnect(t, proxyAddr2, echoAddr)
	defer conn2.Close()
	if _, err := conn2.Write([]byte("pong\n")); err != nil {
		t.Fatalf("write after restart: %v", err)
	}
	_ = conn2.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := io.ReadFull(conn2, buf); err != nil {
		t.Fatalf("read echo after restart: %v", err)
	}
	if string(buf) != "pong\n" {
		t.Fatalf("echo after restart = %q, want %q", string(buf), "pong\n")
	}
}

type trackingCloseAdapter struct {
	*outbound.Base
	closed atomic.Int32
}

func (a *trackingCloseAdapter) Close() error {
	a.closed.Add(1)
	return nil
}

type trackingResolver struct {
	resetCount atomic.Int32
	clearCount atomic.Int32
}

func (r *trackingResolver) LookupIP(context.Context, string) ([]netip.Addr, error)   { return nil, nil }
func (r *trackingResolver) LookupIPv4(context.Context, string) ([]netip.Addr, error) { return nil, nil }
func (r *trackingResolver) LookupIPv6(context.Context, string) ([]netip.Addr, error) { return nil, nil }
func (r *trackingResolver) ResolveECH(context.Context, string) ([]byte, error)       { return nil, nil }
func (r *trackingResolver) ExchangeContext(context.Context, *mdns.Msg) (*mdns.Msg, error) {
	return nil, nil
}
func (r *trackingResolver) Invalid() bool    { return false }
func (r *trackingResolver) ClearCache()      { r.clearCount.Add(1) }
func (r *trackingResolver) ResetConnection() { r.resetCount.Add(1) }

func TestStopClosesProxyAdaptersRejectsInnerAndResetsResolversSynchronously(t *testing.T) {
	stubAdapter := &trackingCloseAdapter{
		Base: outbound.NewBase(outbound.BaseOption{Name: "StubNode", Type: constant.Trojan}),
	}
	stubProxy := adapter.NewProxy(stubAdapter)
	stubResolver := &trackingResolver{}

	tunnel.OnRunning()
	inner.New(tunnel.Tunnel)
	tunnel.UpdateProxies(map[string]constant.Proxy{"StubNode": stubProxy}, nil)
	resolver.DefaultResolver = stubResolver
	resolver.ProxyServerHostResolver = stubResolver
	resolver.DirectHostResolver = stubResolver

	shutdownCore()

	if got := stubAdapter.closed.Load(); got != 1 {
		t.Fatalf("proxy adapter Close() count = %d, want 1", got)
	}
	if got := stubResolver.resetCount.Load(); got != 1 {
		t.Fatalf("resolver ResetConnection() count = %d, want 1", got)
	}
	if got := stubResolver.clearCount.Load(); got != 1 {
		t.Fatalf("resolver ClearCache() count = %d, want 1", got)
	}
	if _, err := inner.HandleTcp(inner.GetTunnel(), "1.1.1.1:443", ""); err == nil {
		t.Fatal("expected inner.HandleTcp to fail after shutdownCore")
	}

	// Second shutdown must remain idempotent and not re-close already cleared state.
	shutdownCore()
	if got := stubAdapter.closed.Load(); got != 1 {
		t.Fatalf("proxy adapter Close() count after second stop = %d, want 1", got)
	}
}

func hasOverlayBuild() bool {
	bi, ok := debug.ReadBuildInfo()
	if !ok {
		return false
	}
	for _, dep := range bi.Deps {
		if dep.Path == "github.com/metacubex/sing-tun" && dep.Replace != nil {
			return true
		}
	}
	return false
}

func TestSnifferAndGlobalReadersRaceSafetyDuringStopRestart(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile from :app:prepareMihomoOverlay for upstream tunnel/inner race patches")
	}
	echoAddr, closeEcho := startTCPEchoServer(t)
	defer closeEcho()

	stopWorkers := make(chan struct{})
	var wg sync.WaitGroup

	// Concurrent readers & mode switchers hammering tunnel globals.
	wg.Add(1)
	go func() {
		defer wg.Done()
		for i := 0; ; i++ {
			select {
			case <-stopWorkers:
				return
			default:
			}
			_ = proxiesJSON()
			_ = rulesJSON()
			_ = runtimeInfoJSON()
			if i%2 == 0 {
				_ = setMode("global")
			} else {
				_ = setMode("rule")
			}
		}
	}()

	for cycle := 0; cycle < 3; cycle++ {
		port := reserveTCPPort(t)
		proxyAddr := fmt.Sprintf("127.0.0.1:%d", port)
		cfg := fmt.Sprintf(`mixed-port: %d
mode: rule
sniffer:
  enable: true
  sniff:
    TLS:
      ports: [443]
    HTTP:
      ports: [80]
rules:
  - MATCH,DIRECT
`, port)
		core.Lock()
		_, err := start(cfg, t.TempDir(), -1, "", "")
		if err == nil {
			core.running = true
		}
		core.Unlock()
		if err != nil {
			close(stopWorkers)
			wg.Wait()
			t.Fatalf("cycle %d start failed: %v", cycle, err)
		}

		// Spawn brief TCP connections through the sniffing-enabled tunnel concurrently with stop.
		var trafficWG sync.WaitGroup
		for i := 0; i < 4; i++ {
			trafficWG.Add(1)
			go func() {
				defer trafficWG.Done()
				conn, err := net.DialTimeout("tcp", proxyAddr, 500*time.Millisecond)
				if err != nil {
					return
				}
				defer conn.Close()
				_ = conn.SetDeadline(time.Now().Add(300 * time.Millisecond))
				_, _ = fmt.Fprintf(conn, "CONNECT %s HTTP/1.1\r\nHost: %s\r\n\r\n", echoAddr, echoAddr)
				buf := make([]byte, 64)
				_, _ = conn.Read(buf)
			}()
		}
		time.Sleep(15 * time.Millisecond)
		MihomoStop()
		trafficWG.Wait()
	}

	close(stopWorkers)
	wg.Wait()
}

func TestDohResetConnectionDoesNotBlockDuringH3Probe(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile from :app:prepareMihomoOverlay for dns/doh.go patch")
	}

	// Listen on a local TCP port that accepts connections and stalls the TLS
	// handshake, while UDP on the same port drops packets, so DoH prefer-h3
	// probeH3() holds doh.clientMu for the probe duration.
	tcpLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	release := make(chan struct{})
	defer func() {
		close(release)
		_ = tcpLn.Close()
	}()
	tcpHit := make(chan struct{}, 4)
	go func() {
		for {
			c, err := tcpLn.Accept()
			if err != nil {
				return
			}
			select {
			case tcpHit <- struct{}{}:
			default:
			}
			go func(conn net.Conn) {
				defer conn.Close()
				<-release
			}(c)
		}
	}()

	_, portStr, _ := net.SplitHostPort(tcpLn.Addr().String())
	r := dns.NewResolver(dns.Config{
		Main: []dns.NameServer{
			{
				Net:      "https",
				Addr:     fmt.Sprintf("https://127.0.0.1:%s/dns-query", portStr),
				PreferH3: true,
			},
		},
	})

	lookupCtx, cancelLookup := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancelLookup()
	lookupDone := make(chan struct{})
	go func() {
		defer close(lookupDone)
		_, _ = r.LookupIP(lookupCtx, "example.com")
	}()

	select {
	case <-tcpHit:
	case <-time.After(2 * time.Second):
		t.Fatal("DoH H3/TLS probe never dialed the stalling endpoint")
	}

	resetStart := time.Now()
	r.ResetConnection()
	if elapsed := time.Since(resetStart); elapsed > 200*time.Millisecond {
		t.Fatalf("DoH ResetConnection stalled for %v behind in-flight H3 probe", elapsed)
	}

	cancelLookup()
	<-lookupDone
}

func TestSystemStackListenBackoffIsBounded(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -modfile from :app:prepareMihomoOverlay for sing-tun stack_system.go patch")
	}
	// 198.18.254.1 is not assigned to any local interface, triggering EADDRNOTAVAIL
	// on tcp4 Listen. Upstream sing-tun sleeps 3 x 1000ms = 3000ms; the patched
	// backoff (20 -> 50 -> 100 -> 200ms) finishes well under 1s.
	stack, err := tun.NewSystem(tun.StackOptions{
		Context: context.Background(),
		TunOptions: tun.Options{
			Name:         "testtun0",
			MTU:          1500,
			Inet4Address: []netip.Prefix{netip.MustParsePrefix("198.18.254.1/30")},
		},
		Logger: log.SingLogger,
	})
	if err != nil {
		t.Fatalf("NewSystem failed: %v", err)
	}
	defer stack.Close()

	started := time.Now()
	err = stack.Start()
	elapsed := time.Since(started)
	if err == nil {
		t.Fatal("expected EADDRNOTAVAIL error for unassigned TUN address")
	}
	if elapsed >= time.Second {
		t.Fatalf("System.Start EADDRNOTAVAIL retry took %v, expected < 1s with capped backoff", elapsed)
	}
}

func TestDohResetConnectionDoesNotBlockOnActiveH3Requests(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile from :app:prepareMihomoOverlay for dns/doh.go patch")
	}

	// Stress ResetConnection while concurrent DNS lookups repeatedly create
	// and use H3/H2 transports so http3Transport.Close (h.mu.Lock) is exercised
	// against active requests rather than only clientMu.
	tcpLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer tcpLn.Close()
	go func() {
		for {
			c, err := tcpLn.Accept()
			if err != nil {
				return
			}
			go func(conn net.Conn) {
				defer conn.Close()
				buf := make([]byte, 256)
				_, _ = conn.Read(buf) // read ClientHello then stall forever
				time.Sleep(2 * time.Second)
			}(c)
		}
	}()
	_, portStr, _ := net.SplitHostPort(tcpLn.Addr().String())
	r := dns.NewResolver(dns.Config{
		Main: []dns.NameServer{{
			Net:      "https",
			Addr:     fmt.Sprintf("https://127.0.0.1:%s/dns-query", portStr),
			PreferH3: true,
		}},
	})

	var wg sync.WaitGroup
	stopLookups := make(chan struct{})
	for i := 0; i < 8; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				select {
				case <-stopLookups:
					return
				default:
				}
				ctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
				_, _ = r.LookupIP(ctx, "example.com")
				cancel()
			}
		}()
	}
	time.Sleep(50 * time.Millisecond)
	for i := 0; i < 10; i++ {
		start := time.Now()
		r.ResetConnection()
		if elapsed := time.Since(start); elapsed > 200*time.Millisecond {
			close(stopLookups)
			wg.Wait()
			t.Fatalf("concurrent ResetConnection #%d stalled for %v (after cleanup)", i, elapsed)
		}
	}
	close(stopLookups)
	wg.Wait()
}

func TestShutdownDrainsInFlightDialsBeforeClearingResolvers(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile from :app:prepareMihomoOverlay for tunnel session patches")
	}
	// Blackhole proxy IP (RFC 5737 TEST-NET-1) so SYN packets stall until ctx cancel.
	mixedPort := reserveTCPPort(t)
	cfg := fmt.Sprintf(`mixed-port: %d
proxies:
  - {name: DeadExit, type: socks5, server: 192.0.2.1, port: 1080}
rules:
  - MATCH,DeadExit
`, mixedPort)
	if _, err := start(cfg, t.TempDir(), -1, "", ""); err != nil {
		t.Fatal(err)
	}
	core.Lock()
	core.running = true
	core.Unlock()
	defer func() {
		core.Lock()
		core.running = false
		core.Unlock()
		shutdownCore()
	}()

	var conns []net.Conn
	for i := 0; i < 12; i++ {
		c, err := net.DialTimeout("tcp", fmt.Sprintf("127.0.0.1:%d", mixedPort), time.Second)
		if err != nil {
			break
		}
		_, _ = fmt.Fprintf(c, "CONNECT 198.51.100.%d:443 HTTP/1.1\r\nHost: 198.51.100.%d\r\n\r\n", i+1, i+1)
		conns = append(conns, c)
	}
	defer func() {
		for _, c := range conns {
			_ = c.Close()
		}
	}()
	time.Sleep(50 * time.Millisecond)

	started := time.Now()
	shutdownCore()
	if elapsed := time.Since(started); elapsed > 1500*time.Millisecond {
		t.Fatalf("shutdownCore blocked for %v draining cancelled dials", elapsed)
	}
	if resolver.DefaultResolver != nil || resolver.ProxyServerHostResolver != nil {
		t.Fatal("resolver globals not cleared after shutdown")
	}
}
