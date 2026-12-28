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
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/resolver"
	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/listener"
	listenerconfig "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/inner"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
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
