package main

import (
	"bufio"
	"crypto/tls"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strconv"
	"testing"
	"time"

	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/tunnel"
)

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
		fmt.Fprint(rw, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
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
					if response != nil {
						response.Body.Close()
						if response.StatusCode == http.StatusOK {
							t.Errorf("%s untrusted certificate was accepted", target.name)
						}
					}
					if requestErr == nil && response == nil {
						t.Errorf("%s untrusted certificate was accepted", target.name)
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
			fmt.Fprint(conn, "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok")
		}(conn)
	}
}
