package main

import (
	"fmt"
	"net"
	"testing"
	"time"

	"github.com/metacubex/mihomo/listener"
	listenerconfig "github.com/metacubex/mihomo/listener/config"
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
		core.running = true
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
