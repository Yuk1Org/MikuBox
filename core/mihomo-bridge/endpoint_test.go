package main

import (
	"encoding/json"
	"fmt"
	"net"
	"testing"
)

func TestHysteria2ProfileReportsRuntimeTypeToEndpointConsumer(t *testing.T) {
	reservation, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	mixedPort := reservation.Addr().(*net.TCPAddr).Port
	reservation.Close()
	config := fmt.Sprintf(`mixed-port: %d
proxies:
  - name: HY2
    type: hysteria2
    server: 127.0.0.1
    port: 443
    password: test-secret
    skip-cert-verify: true
  - name: TCP
    type: socks5
    server: 127.0.0.1
    port: 1080
rules:
  - MATCH,HY2
`, mixedPort)
	if _, err := start(config, t.TempDir(), -1, "", ""); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(shutdownCore)

	payload := proxyEndpointJSON("HY2")
	if payload != "{}" {
		t.Fatalf("Hysteria2 must not produce a raw TCP probe endpoint, got %s", payload)
	}
	var proxyInfo struct {
		Type string `json:"type"`
	}
	if err := json.Unmarshal([]byte(rawProxyEndpointJSON("HY2")), &proxyInfo); err != nil {
		t.Fatal(err)
	}
	if proxyInfo.Type != "Hysteria2" {
		t.Fatalf("runtime proxy type = %q, want Hysteria2", proxyInfo.Type)
	}

	var tcpInfo struct {
		Address string `json:"address"`
		Type    string `json:"type"`
	}
	if err := json.Unmarshal([]byte(proxyEndpointJSON("TCP")), &tcpInfo); err != nil {
		t.Fatal(err)
	}
	if tcpInfo.Address != "127.0.0.1:1080" || tcpInfo.Type != "Socks5" {
		t.Fatalf("TCP proxy endpoint = %+v, want address=127.0.0.1:1080 type=Socks5", tcpInfo)
	}
}
