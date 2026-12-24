package main

import (
	"fmt"
	"io"
	"net"
	"net/http"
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
