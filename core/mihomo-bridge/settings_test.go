package main

import (
	"bufio"
	"context"
	"crypto/tls"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/tunnel"
)

const tlsHTTPOKResponse = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"

func TestTLSVerificationControlsRealProxyHandshake(t *testing.T) {
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodConnect {
			t.Error("expected CONNECT")
			return
		}
		conn, rw, err := w.(http.Hijacker).Hijack()
		if err != nil {
			return
		}
		defer conn.Close()
		conn.SetDeadline(time.Now().Add(4 * time.Second))
		fmt.Fprint(rw, "HTTP/1.1 200 Connection Established\r\n\r\n")
		rw.Flush()
		if _, err := http.ReadRequest(bufio.NewReader(rw)); err != nil {
			return
		}
		fmt.Fprint(rw, tlsHTTPOKResponse)
		rw.Flush()
	}))
	defer server.Close()
	_, directPort, _ := net.SplitHostPort(server.Listener.Addr().String())

	certServer := httptest.NewTLSServer(http.NotFoundHandler())
	cert := certServer.TLS.Certificates[0]
	certServer.Close()
	socksListener, err := tls.Listen("tcp", "127.0.0.1:0", &tls.Config{Certificates: []tls.Certificate{cert}})
	if err != nil {
		t.Fatal(err)
	}
	defer socksListener.Close()
	go serveTLSHTTPOverSocks5(socksListener)
	_, socksPort, _ := net.SplitHostPort(socksListener.Addr().String())

	provider := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		fmt.Fprintf(w, "proxies:\n  - {name: ProviderTLS, type: socks5, server: 127.0.0.1, port: %s, tls: true, skip-cert-verify: true, udp: true}\n  - {name: ProviderNoUDP, type: socks5, server: 127.0.0.1, port: %s, tls: true, skip-cert-verify: true, udp: false}\n", socksPort, socksPort)
	}))
	defer provider.Close()

	for _, verify := range []bool{false, true} {
		t.Run(fmt.Sprintf("verify=%t", verify), func(t *testing.T) {
			listener, err := net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			inbound := listener.Addr().(*net.TCPAddr).Port
			listener.Close()
			config := fmt.Sprintf(`mixed-port: %d
proxies:
  - {name: TLS, type: http, server: 127.0.0.1, port: %s, tls: true, skip-cert-verify: true}
proxy-providers:
  remote:
    type: http
    url: '%s'
    path: ./remote.yaml
    override:
      udp: true
      tfo: true
proxy-groups:
  - {name: Provider, type: select, default-selected: ProviderTLS, use: [remote]}
rules:
  - DOMAIN,direct.invalid,TLS
  - DOMAIN,provider.invalid,Provider
`, inbound, directPort, provider.URL)
			if _, err := start(config, t.TempDir(), -1, "", fmt.Sprintf(`{"miku-tls-verify":%t,"tcp-concurrent":true,"unified-delay":true,"find-process-mode":"always","geodata-loader":"memconservative"}`, verify)); err != nil {
				t.Fatal(err)
			}
			t.Cleanup(shutdownCore)
			general := executor.GetGeneral()
			if !general.TCPConcurrent || !general.UnifiedDelay || general.FindProcessMode.String() != "always" || general.GeodataLoader != "memconservative" {
				t.Fatalf("settings not applied to live core: %+v", general)
			}
			proxies := tunnel.Providers()["remote"].Proxies()
			if len(proxies) != 2 {
				t.Fatalf("provider nodes not loaded: %+v", proxies)
			}
			byName := map[string]int{}
			for i, proxy := range proxies {
				byName[proxy.Name()] = i
			}
			for _, name := range []string{"ProviderTLS", "ProviderNoUDP"} {
				idx, ok := byName[name]
				if !ok {
					t.Fatalf("provider node %s missing: %+v", name, proxies)
				}
				if !proxies[idx].SupportUDP() || !proxies[idx].ProxyInfo().TFO {
					t.Fatalf("provider override lost unrelated fields for %s: udp=%t tfo=%t", name, proxies[idx].SupportUDP(), proxies[idx].ProxyInfo().TFO)
				}
			}
			proxyURL, _ := url.Parse("http://127.0.0.1:" + strconv.Itoa(inbound))
			for _, target := range []struct{ name, host string }{{"direct", "direct.invalid"}, {"provider", "provider.invalid"}} {
				transport := &http.Transport{Proxy: http.ProxyURL(proxyURL), DisableKeepAlives: true}
				client := &http.Client{Transport: transport, Timeout: 3 * time.Second}
				response, requestErr := client.Get("http://" + target.host + "/")
				if !verify {
					if requestErr != nil {
						t.Fatalf("%s TLS proxy failed: %v", target.name, requestErr)
					}
					body, _ := io.ReadAll(response.Body)
					response.Body.Close()
					if string(body) != "ok" {
						t.Errorf("%s TLS proxy did not carry traffic: %q", target.name, body)
					}
				} else {
					if requestErr == nil {
						status := response.StatusCode
						response.Body.Close()
						if status != http.StatusBadGateway {
							t.Errorf("%s untrusted certificate expected error or 502, got HTTP %d", target.name, status)
						}
					}
					// Note: upstream tunnel.retry() keeps retrying TLS x509 errors until the HTTP client's
					// deadline expires, so directly dial the live proxy to assert the exact TLS/certificate error.
					var liveProxy constant.Proxy
					if target.name == "direct" {
						liveProxy = tunnel.Proxies()["TLS"]
					} else {
						liveProxy = proxies[byName["ProviderTLS"]]
					}
					if liveProxy == nil {
						t.Fatalf("%s live proxy missing", target.name)
					}
					dialCtx, dialCancel := context.WithTimeout(context.Background(), 2*time.Second)
					c, dialErr := liveProxy.DialContext(dialCtx, &constant.Metadata{NetWork: constant.TCP, Host: target.host, DstPort: 80})
					dialCancel()
					if c != nil {
						_ = c.Close()
					}
					if dialErr == nil || (!strings.Contains(strings.ToLower(dialErr.Error()), "certificate") && !strings.Contains(strings.ToLower(dialErr.Error()), "x509")) {
						t.Errorf("%s verify=true expected TLS/certificate error, got conn=%v err=%v", target.name, c != nil, dialErr)
					}
				}
				transport.CloseIdleConnections()
			}
		})
	}
}

func serveTLSHTTPOverSocks5(listener net.Listener) {
	for {
		conn, err := listener.Accept()
		if err != nil {
			return
		}
		go func(conn net.Conn) {
			defer conn.Close()
			conn.SetDeadline(time.Now().Add(4 * time.Second))
			reader := bufio.NewReader(conn)
			header := make([]byte, 2)
			if _, err := io.ReadFull(reader, header); err != nil || header[0] != 5 {
				return
			}
			if _, err := io.CopyN(io.Discard, reader, int64(header[1])); err != nil {
				return
			}
			if _, err := conn.Write([]byte{5, 0}); err != nil {
				return
			}
			request := make([]byte, 4)
			if _, err := io.ReadFull(reader, request); err != nil || request[0] != 5 || request[1] != 1 {
				return
			}
			var addrLen int64
			switch request[3] {
			case 1:
				addrLen = 4
			case 4:
				addrLen = 16
			case 3:
				length, err := reader.ReadByte()
				if err != nil {
					return
				}
				addrLen = int64(length)
			default:
				return
			}
			if _, err := io.CopyN(io.Discard, reader, addrLen+2); err != nil {
				return
			}
			if _, err := conn.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0}); err != nil {
				return
			}
			if _, err := http.ReadRequest(reader); err != nil {
				return
			}
			fmt.Fprint(conn, tlsHTTPOKResponse)
		}(conn)
	}
}

func TestStartStripsDesktopKeysAfterOverridesAndClearsEffectiveOnStopAndError(t *testing.T) {
	var uiHits atomic.Int32
	uiServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		uiHits.Add(1)
		time.Sleep(5 * time.Second)
	}))
	defer uiServer.Close()

	dnsPort := reserveUDPPort(t)
	mixedPort := reserveTCPAndUDPPort(t)
	dnsListenAddr := fmt.Sprintf("127.0.0.1:%d", dnsPort)
	cfg := fmt.Sprintf(`mixed-port: %d
mode: rule
external-ui: ui
external-ui-url: %s/ui.zip
external-ui-name: dashboard
rules:
  - MATCH,DIRECT
`, mixedPort, uiServer.URL)
	dnsOverride := fmt.Sprintf("enable: true\nlisten: %s\nnameserver:\n  - 1.1.1.1\n", dnsListenAddr)
	overridesJSON := fmt.Sprintf(`{"dns":{"listen":"%s"},"external-ui":"ui2","external-ui-url":"%s/ui2.zip","external-ui-name":"dash2","iptables":{"enable":true},"external-controller-unix":"/tmp/mihomo-test.sock"}`, dnsListenAddr, uiServer.URL)

	started := time.Now()
	if _, err := start(cfg, t.TempDir(), -1, dnsOverride, overridesJSON); err != nil {
		t.Fatalf("start failed: %v", err)
	}
	if time.Since(started) > 3*time.Second {
		t.Fatalf("start stalled (likely AutoDownloadUI): %v", time.Since(started))
	}
	core.Lock()
	core.running = true
	dnsListen := core.effective["dns_listen"]
	core.Unlock()
	t.Cleanup(MihomoStop)

	if uiHits.Load() != 0 {
		t.Fatalf("external-ui-url was requested %d times, want 0", uiHits.Load())
	}
	if dnsListen != nil {
		t.Fatalf("dns_listen leaked into effective config: %#v", dnsListen)
	}
	// Verify dns.listen port was never bound.
	udpConn, err := net.ListenPacket("udp", dnsListenAddr)
	if err != nil {
		t.Fatalf("dns.listen port %s was bound despite sanitization: %v", dnsListenAddr, err)
	}
	_ = udpConn.Close()

	MihomoStop()
	var info map[string]any
	if err := json.Unmarshal([]byte(runtimeInfoJSON()), &info); err != nil {
		t.Fatal(err)
	}
	if _, hasMode := info["mixed_port"]; hasMode {
		t.Fatalf("expected core.effective to be cleared after MihomoStop, got %#v", info)
	}

	// Failed start must also leave core.effective cleared.
	if _, err := start("proxies:\n  - {name: bad, type: ss, server: 1.2.3.4, port: 443, cipher: nonexistent-cipher, password: x}\n", t.TempDir(), -1, "", ""); err == nil {
		t.Fatal("expected invalid cipher config to fail")
	}
	core.Lock()
	eff := core.effective
	core.Unlock()
	if eff != nil {
		t.Fatalf("expected core.effective == nil after failed start, got %#v", eff)
	}
}

func TestSelectProxyDoesNotHoldCoreLockDuringFallbackURLTest(t *testing.T) {
	// Stalling TCP server accepts the connection and holds it open so Fallback.Set's
	// synchronous URLTest blocks in network I/O instead of returning immediately.
	stallingLn, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	releaseStall := make(chan struct{})
	var closeOnce sync.Once
	closeStall := func() {
		closeOnce.Do(func() {
			close(releaseStall)
			_ = stallingLn.Close()
		})
	}
	defer closeStall()
	accepted := make(chan struct{}, 4)
	go func() {
		for {
			conn, err := stallingLn.Accept()
			if err != nil {
				return
			}
			select {
			case accepted <- struct{}{}:
			default:
			}
			go func(c net.Conn) {
				defer c.Close()
				<-releaseStall
			}(conn)
		}
	}()

	_, stallPort, _ := net.SplitHostPort(stallingLn.Addr().String())
	mixedPort := reserveTCPPort(t)
	cfg := fmt.Sprintf(`mixed-port: %d
mode: rule
proxies:
  - {name: Stalling, type: http, server: 127.0.0.1, port: %s}
proxy-groups:
  - name: FB
    type: fallback
    url: http://127.0.0.1:%s/generate_204
    interval: 600
    lazy: true
    proxies:
      - Stalling
      - DIRECT
rules:
  - MATCH,FB
`, mixedPort, stallPort, stallPort)

	if _, err := start(cfg, t.TempDir(), -1, "", ""); err != nil {
		t.Fatalf("start failed: %v", err)
	}
	core.Lock()
	core.running = true
	core.Unlock()
	t.Cleanup(MihomoStop)

	selectDone := make(chan error, 1)
	go func() {
		selectDone <- selectProxy("FB", "Stalling")
	}()

	select {
	case <-accepted:
	case <-time.After(2 * time.Second):
		t.Fatal("Fallback.Set never dialed the stalling proxy")
	}

	// core.Lock() must NOT be held while Fallback.Set is blocked in URLTest.
	infoStarted := time.Now()
	_ = runtimeInfoJSON()
	if elapsed := time.Since(infoStarted); elapsed > 500*time.Millisecond {
		t.Fatalf("runtimeInfoJSON blocked %v waiting on Fallback.Set", elapsed)
	}

	stopStarted := time.Now()
	MihomoStop()
	if elapsed := time.Since(stopStarted); elapsed > 2*time.Second {
		t.Fatalf("MihomoStop blocked %v waiting on Fallback.Set", elapsed)
	}

	// Unblock the stalling listener and wait for the background selectProxy goroutine to exit.
	closeStall()
	select {
	case <-selectDone:
	case <-time.After(2 * time.Second):
		t.Fatal("selectProxy goroutine did not exit after listener closed")
	}
}
