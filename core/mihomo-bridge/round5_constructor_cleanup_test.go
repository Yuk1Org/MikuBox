package main

import (
	"context"
	"encoding/base64"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"reflect"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/metacubex/mihomo/component/nat"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/listener/anytls"
	LC "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/shadowsocks"
	"github.com/metacubex/mihomo/listener/sing_shadowsocks"
	"github.com/metacubex/mihomo/listener/sing_vless"
	"github.com/metacubex/mihomo/listener/sing_vmess"
	"github.com/metacubex/mihomo/listener/trojan"
)

// Each case gets a process because both constructor defers and already-running
// accept/handler goroutines can panic. No recover hides a production failure.
func TestQ1ConstructorCleanup(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires production listener overlays")
	}
	for _, protocol := range []string{"anytls", "vless", "vmess", "trojan", "shadowsocks"} {
		scenarios := []string{"config_error", "occupied_first", "occupied_second", "accepted_before_failure", "success_two"}
		if protocol != "vmess" {
			scenarios = append(scenarios, "missing_security")
		}
		if protocol != "anytls" {
			scenarios = append(scenarios, "websocket_before_failure")
		}
		if protocol == "anytls" {
			scenarios = append(scenarios, "invalid_padding")
		}
		if protocol == "vless" {
			scenarios = append(scenarios, "invalid_decryption", "decryption_second_failure")
		}
		if protocol == "vmess" {
			scenarios = append(scenarios, "mkcp_occupied_first", "mkcp_occupied_second", "default_publication")
		}
		if protocol == "shadowsocks" {
			scenarios = []string{"tcp_conflict_first", "tcp_conflict_second", "udp_conflict_second", "success_two"}
		}
		for _, scenario := range scenarios {
			t.Run(protocol+"/"+scenario, func(t *testing.T) {
				ctx, cancel := context.WithTimeout(context.Background(), 15*time.Second)
				defer cancel()
				cmd := exec.CommandContext(ctx, os.Args[0], "-test.run=^TestQ1ConstructorCleanupHelper$", "-test.v", "-test.timeout=12s")
				cmd.Env = append(os.Environ(), "R5RC05_CONSTRUCTOR_CASE="+protocol+"/"+scenario, "GORACE=atexit_sleep_ms=0")
				output, err := cmd.CombinedOutput()
				if err != nil || strings.Contains(string(output), "panic") {
					t.Fatalf("public constructor child failed: %v (context: %v)\n%s", err, ctx.Err(), output)
				}
				t.Log(strings.TrimSpace(string(output)))
			})
		}
	}
}

type constructorSocket struct {
	net.Listener
	pc                                   net.PacketConn
	addr, network, scenario              string
	entered, accepted, terminal, release chan struct{}
	enterOnce, acceptOnce, endOnce       sync.Once
	releaseOnce                          sync.Once
	closes                               atomic.Int32
}

func (s *constructorSocket) unblock() { s.releaseOnce.Do(func() { close(s.release) }) }

func (s *constructorSocket) Accept() (net.Conn, error) {
	s.enterOnce.Do(func() { close(s.entered) })
	c, err := s.Listener.Accept()
	if err != nil {
		s.endOnce.Do(func() { close(s.terminal) })
		// Ensure the error branch runs after New has assigned its nil result.
		<-s.release
	} else {
		s.acceptOnce.Do(func() { close(s.accepted) })
		if s.scenario == "accepted_before_failure" {
			<-s.release
		}
		if s.scenario == "websocket_before_failure" {
			c = &constructorReadGate{Conn: c, socket: s}
		}
	}
	return c, err
}

func (s *constructorSocket) Close() error {
	s.closes.Add(1)
	return s.Listener.Close()
}

type constructorReadGate struct {
	net.Conn
	socket *constructorSocket
}

func (c *constructorReadGate) Read(p []byte) (int, error) {
	<-c.socket.release
	return c.Conn.Read(p)
}

type constructorPacketSocket struct{ socket *constructorSocket }

func (s constructorPacketSocket) ReadFrom(p []byte) (int, net.Addr, error) {
	s.socket.enterOnce.Do(func() { close(s.socket.entered) })
	n, addr, err := s.socket.pc.ReadFrom(p)
	if err != nil {
		s.socket.endOnce.Do(func() { close(s.socket.terminal) })
	}
	return n, addr, err
}
func (s constructorPacketSocket) WriteTo(p []byte, a net.Addr) (int, error) {
	return s.socket.pc.WriteTo(p, a)
}
func (s constructorPacketSocket) Close() error {
	s.socket.closes.Add(1)
	return s.socket.pc.Close()
}
func (s constructorPacketSocket) LocalAddr() net.Addr           { return s.socket.pc.LocalAddr() }
func (s constructorPacketSocket) SetDeadline(t time.Time) error { return s.socket.pc.SetDeadline(t) }
func (s constructorPacketSocket) SetReadDeadline(t time.Time) error {
	return s.socket.pc.SetReadDeadline(t)
}
func (s constructorPacketSocket) SetWriteDeadline(t time.Time) error {
	return s.socket.pc.SetWriteDeadline(t)
}

type constructorListenConfig struct {
	t        *testing.T
	scenario string
	sockets  []*constructorSocket
	bindErr  error
	client   net.Conn
}

func constructorWait(t *testing.T, ch <-chan struct{}, event string) {
	t.Helper()
	select {
	case <-ch:
	case <-time.After(2 * time.Second):
		t.Fatalf("timed out waiting for %s", event)
	}
}

func (c *constructorListenConfig) beforeBind() {
	if len(c.sockets) == 0 {
		return
	}
	s := c.sockets[0]
	constructorWait(c.t, s.entered, "first accept/read")
	if c.scenario == "accepted_before_failure" || c.scenario == "websocket_before_failure" {
		conn, err := net.DialTimeout("tcp", s.addr, time.Second)
		if err != nil {
			c.t.Fatal(err)
		}
		c.client = conn
		c.t.Cleanup(func() { _ = conn.Close() })
		constructorWait(c.t, s.accepted, "real connection accepted")
	}
}

func (c *constructorListenConfig) record(ln net.Listener, pc net.PacketConn, network string) *constructorSocket {
	s := &constructorSocket{Listener: ln, pc: pc, network: network, scenario: c.scenario,
		entered: make(chan struct{}), accepted: make(chan struct{}), terminal: make(chan struct{}), release: make(chan struct{})}
	if ln != nil {
		s.addr = ln.Addr().String()
	} else {
		s.addr = pc.LocalAddr().String()
	}
	c.sockets = append(c.sockets, s)
	c.t.Cleanup(func() {
		s.unblock()
		// Test cleanup bypasses the ownership counter.
		if ln != nil {
			_ = ln.Close()
		} else {
			_ = pc.Close()
		}
	})
	return s
}

func (c *constructorListenConfig) Listen(ctx context.Context, network, address string) (net.Listener, error) {
	c.beforeBind()
	ln, err := (&net.ListenConfig{}).Listen(ctx, network, address)
	if err != nil {
		c.bindErr = err
		return nil, err
	}
	return c.record(ln, nil, network), nil
}

func (c *constructorListenConfig) ListenPacket(ctx context.Context, network, address string) (net.PacketConn, error) {
	c.beforeBind()
	pc, err := (&net.ListenConfig{}).ListenPacket(ctx, network, address)
	if err != nil {
		c.bindErr = err
		return nil, err
	}
	return constructorPacketSocket{c.record(nil, pc, network)}, nil
}

// All constructors are called directly from their exported, overlay-applied
// packages. VMess AlterID deliberately starts the service's background task.
func newConstructorListener(protocol, scenario, address string, lc C.InboundListenConfig) (listenerHandle, error) {
	tunnel := &discardInboundTunnel{table: nat.New()}
	clientAuth := ""
	if scenario == "config_error" {
		clientAuth = "require-any"
	}
	wsPath := ""
	if scenario == "websocket_before_failure" {
		wsPath = "/constructor"
	}
	allowInsecure := scenario != "missing_security"
	switch protocol {
	case "anytls":
		config := LC.AnyTLSServer{Listen: address, AllowInsecure: allowInsecure, ClientAuthType: clientAuth}
		if scenario == "invalid_padding" {
			config.PaddingScheme = "invalid-padding"
		}
		return anytls.New(config, lc, tunnel)
	case "vless":
		config := LC.VlessServer{Listen: address, AllowInsecure: allowInsecure, ClientAuthType: clientAuth, WsPath: wsPath}
		if scenario == "invalid_decryption" {
			config.Decryption = "invalid-decryption"
		}
		if scenario == "decryption_second_failure" {
			// A valid static key with session tickets disabled avoids the
			// dependency's minute-long ticket maintenance sleep in this test.
			config.Decryption = "mlkem768x25519plus.native.0s.AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE"
		}
		return sing_vless.New(config, lc, tunnel)
	case "vmess":
		return sing_vmess.New(LC.VmessServer{Listen: address, ClientAuthType: clientAuth, WsPath: wsPath,
			Users:      []LC.VmessUser{{Username: "test", UUID: "11111111-1111-1111-1111-111111111111", AlterID: 1}},
			MKCPConfig: LC.MKCPConfig{Enable: strings.HasPrefix(scenario, "mkcp_")}}, lc, tunnel)
	case "trojan":
		return trojan.New(LC.TrojanServer{Listen: address, AllowInsecure: allowInsecure, ClientAuthType: clientAuth, WsPath: wsPath}, lc, tunnel)
	default:
		panic("unknown test protocol")
	}
}

func constructorQuiescent(t *testing.T, baseline int) {
	t.Helper()
	deadline := time.Now().Add(2 * time.Second)
	for runtime.NumGoroutine() > baseline {
		if time.Now().After(deadline) {
			stacks := make([]byte, 64<<10)
			n := runtime.Stack(stacks, true)
			t.Fatalf("constructor goroutines did not exit: baseline=%d after=%d\n%s", baseline, runtime.NumGoroutine(), stacks[:n])
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Logf("goroutines %d -> %d", baseline, runtime.NumGoroutine())
}

func TestQ1ConstructorCleanupHelper(t *testing.T) {
	name := os.Getenv("R5RC05_CONSTRUCTOR_CASE")
	if name == "" {
		t.Skip("subprocess entrypoint")
	}
	parts := strings.SplitN(name, "/", 2)
	protocol, scenario := parts[0], parts[1]
	if protocol == "shadowsocks" {
		checkShadowsocksConstructor(t, scenario)
		return
	}
	baseline := runtime.NumGoroutine()
	lc := &constructorListenConfig{t: t, scenario: scenario}
	address := "127.0.0.1:0"
	wantBound := 0
	var holder net.Listener
	var packetHolder net.PacketConn
	if strings.Contains(scenario, "occupied_") || strings.Contains(scenario, "before_failure") || scenario == "decryption_second_failure" {
		var occupied string
		var err error
		if strings.HasPrefix(scenario, "mkcp_") {
			packetHolder, err = net.ListenPacket("udp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() { _ = packetHolder.Close() })
			occupied = packetHolder.LocalAddr().String()
		} else {
			holder, err = net.Listen("tcp", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			t.Cleanup(func() { _ = holder.Close() })
			occupied = holder.Addr().String()
		}
		address = occupied
		if !strings.HasSuffix(scenario, "occupied_first") {
			address = "127.0.0.1:0," + occupied
			wantBound = 1
		}
	} else if scenario == "success_two" {
		address += ",127.0.0.1:0"
		wantBound = 2
	} else if scenario == "missing_security" {
		wantBound = 1
	}
	if scenario == "default_publication" {
		checkVMessPublication(t, lc, baseline)
		return
	}
	ln, err := newConstructorListener(protocol, scenario, address, lc)
	if scenario == "success_two" {
		if err != nil || ln == nil || reflect.ValueOf(ln).IsNil() {
			t.Fatalf("valid constructor: %v, %v", ln, err)
		}
		if err := ln.Close(); err != nil {
			t.Fatalf("successful lifecycle Close: %v", err)
		}
	} else {
		if ln != nil && !reflect.ValueOf(ln).IsNil() {
			t.Fatalf("failed constructor returned a listener: %v", ln)
		}
		if err == nil {
			t.Fatal("failed constructor lost its original error")
		}
		if lc.bindErr != nil {
			if err != lc.bindErr || !errors.Is(err, syscall.EADDRINUSE) {
				t.Fatalf("bind error was replaced: got %v, original %v", err, lc.bindErr)
			}
		} else {
			want := "client-auth requires certificate"
			switch scenario {
			case "missing_security":
				want = "disallow using"
			case "invalid_padding":
				want = "incorrect padding scheme format"
			case "invalid_decryption":
				want = "invaild vless decryption value"
			}
			if !strings.Contains(err.Error(), want) {
				t.Fatalf("original configuration error missing: %v (want %q)", err, want)
			}
		}
		t.Logf("nil result, original error: %v", err)
	}
	if len(lc.sockets) != wantBound {
		t.Fatalf("bound %d sockets, want %d", len(lc.sockets), wantBound)
	}
	for _, s := range lc.sockets {
		if got := s.closes.Load(); got != 1 {
			t.Fatalf("%s socket closed %d times, want exactly once", s.network, got)
		}
		// Rebind before releasing any parked accept/handler, so cleanup
		// must have happened synchronously in the constructor/Close.
		assertPortRebindable(t, name, s.network, s.addr)
		s.unblock()
	}
	if lc.client != nil {
		if scenario == "accepted_before_failure" {
			_ = lc.client.SetWriteDeadline(time.Now().Add(time.Second))
			// AnyTLS reaches its receiver's user map only after the hash.
			// A complete invalid hash also exercises that handler capture.
			if _, err := lc.client.Write(make([]byte, 34)); err != nil {
				t.Fatal(err)
			}
		}
		if scenario == "websocket_before_failure" {
			_ = lc.client.SetDeadline(time.Now().Add(time.Second))
			_, err := io.WriteString(lc.client, "GET /constructor HTTP/1.1\r\nHost: localhost\r\nConnection: Upgrade\r\nUpgrade: websocket\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: "+base64.StdEncoding.EncodeToString([]byte("constructor-test"))+"\r\n\r\n")
			if err != nil {
				t.Fatal(err)
			}
			response := make([]byte, 1024)
			n, err := lc.client.Read(response)
			if err != nil || !strings.Contains(string(response[:n]), "101 Switching Protocols") {
				t.Fatalf("websocket handler did not run: %q, %v", response[:n], err)
			}
		}
		_ = lc.client.Close()
	}
	for _, s := range lc.sockets {
		if scenario != "missing_security" {
			constructorWait(t, s.terminal, "terminated accept/read")
		}
	}
	// The previous holder must still receive traffic on the same socket.
	if holder != nil {
		client, err := net.DialTimeout("tcp", holder.Addr().String(), time.Second)
		if err != nil {
			t.Fatalf("original holder no longer owns port: %v", err)
		}
		defer client.Close()
		_ = holder.(*net.TCPListener).SetDeadline(time.Now().Add(time.Second))
		accepted, err := holder.Accept()
		if err != nil {
			t.Fatalf("original holder cannot accept: %v", err)
		}
		_ = accepted.Close()
	}
	if packetHolder != nil {
		client, err := net.DialTimeout("udp", packetHolder.LocalAddr().String(), time.Second)
		if err != nil {
			t.Fatal(err)
		}
		defer client.Close()
		if _, err = client.Write([]byte("owner")); err != nil {
			t.Fatal(err)
		}
		_ = packetHolder.SetReadDeadline(time.Now().Add(time.Second))
		buf := make([]byte, 16)
		if n, _, err := packetHolder.ReadFrom(buf); err != nil || string(buf[:n]) != "owner" {
			t.Fatalf("original UDP holder lost ownership: %q, %v", buf[:n], err)
		}
	}
	constructorQuiescent(t, baseline)
}

func checkVMessPublication(t *testing.T, lc *constructorListenConfig, baseline int) {
	ln, err := newConstructorListener("vmess", "success", "127.0.0.1:0", lc)
	if err != nil {
		t.Fatal(err)
	}
	server, client := net.Pipe()
	observed := &constructorClosedConn{Conn: server, closed: make(chan struct{})}
	_ = client.Close()
	if !sing_vmess.HandleVmess(observed, &discardInboundTunnel{table: nat.New()}) {
		t.Fatal("successful default listener was not published")
	}
	constructorWait(t, observed.closed, "default VMess handler completion")
	if err := ln.Close(); err != nil {
		t.Fatal(err)
	}
	for _, s := range lc.sockets {
		s.unblock()
	}
	constructorQuiescent(t, baseline)
	failed, err := newConstructorListener("vmess", "config_error", "127.0.0.1:0", lc)
	if err == nil || (failed != nil && !reflect.ValueOf(failed).IsNil()) {
		t.Fatalf("bad default constructor: %v, %v", failed, err)
	}
	server, client = net.Pipe()
	defer server.Close()
	defer client.Close()
	if sing_vmess.HandleVmess(server, &discardInboundTunnel{table: nat.New()}) {
		t.Fatal("failed default constructor published a listener")
	}
	constructorQuiescent(t, baseline)
	fmt.Fprintln(os.Stdout, "default listener published on success and cleared on error")
}

// Close is the observable completion of the exported VMess dispatch path.
type constructorClosedConn struct {
	net.Conn
	closed chan struct{}
	once   sync.Once
}

func (c *constructorClosedConn) Close() error {
	err := c.Conn.Close()
	c.once.Do(func() { close(c.closed) })
	return err
}

func checkShadowsocksConstructor(t *testing.T, scenario string) {
	baseline := runtime.NumGoroutine()
	lc := &constructorListenConfig{t: t, scenario: scenario}
	address := "127.0.0.1:0,127.0.0.1:0"
	wantBound := 4
	var holder net.Listener
	var udpHolder net.PacketConn
	if scenario == "udp_conflict_second" {
		var err error
		udpHolder, err = net.ListenPacket("udp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = udpHolder.Close() })
		address = "127.0.0.1:0," + udpHolder.LocalAddr().String()
		wantBound = 2
	} else if scenario != "success_two" {
		var err error
		holder, err = net.Listen("tcp", "127.0.0.1:0")
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = holder.Close() })
		// Verify that TCP alone occupies this port before New binds UDP.
		probe, err := net.ListenPacket("udp", holder.Addr().String())
		if err != nil {
			t.Fatal(err)
		}
		_ = probe.Close()
		address = holder.Addr().String()
		wantBound = 1
		if scenario == "tcp_conflict_second" {
			address = "127.0.0.1:0," + address
			wantBound = 3
		}
	}
	ln, err := sing_shadowsocks.New(LC.ShadowsocksServer{Listen: address, Cipher: "AES-128-GCM", Password: "test-password", Udp: true}, lc, &discardInboundTunnel{table: nat.New()})
	if scenario == "success_two" {
		if err != nil {
			t.Fatal(err)
		}
		if _, ok := ln.(*shadowsocks.Listener); !ok {
			t.Fatalf("public constructor did not use embed fallback: %T", ln)
		}
		if err = ln.Close(); err != nil {
			t.Fatal(err)
		}
	} else {
		if ln != nil && !reflect.ValueOf(ln).IsNil() {
			t.Fatalf("failed SS constructor returned %T", ln)
		}
		if err == nil || err != lc.bindErr || !errors.Is(err, syscall.EADDRINUSE) {
			t.Fatalf("original bind error lost: %v, original %v", err, lc.bindErr)
		}
		t.Logf("embed fallback acquired %d sockets, original error: %v", len(lc.sockets), err)
	}
	if len(lc.sockets) != wantBound {
		t.Fatalf("bound %d sockets, want %d", len(lc.sockets), wantBound)
	}
	if holder != nil && lc.sockets[len(lc.sockets)-1].addr != holder.Addr().String() {
		t.Fatal("UDP did not bind before the TCP conflict")
	}
	for _, s := range lc.sockets {
		if got := s.closes.Load(); got != 1 {
			t.Fatalf("%s socket closed %d times, want exactly once", s.network, got)
		}
		assertPortRebindable(t, scenario, s.network, s.addr)
		s.unblock()
	}
	for _, s := range lc.sockets {
		constructorWait(t, s.terminal, "SS listener loop terminal read")
	}
	if holder != nil {
		client, err := net.DialTimeout("tcp", holder.Addr().String(), time.Second)
		if err != nil {
			t.Fatal(err)
		}
		defer client.Close()
		_ = holder.(*net.TCPListener).SetDeadline(time.Now().Add(time.Second))
		accepted, err := holder.Accept()
		if err != nil {
			t.Fatalf("original TCP holder lost socket: %v", err)
		}
		_ = accepted.Close()
	}
	if udpHolder != nil {
		client, err := net.DialTimeout("udp", udpHolder.LocalAddr().String(), time.Second)
		if err != nil {
			t.Fatal(err)
		}
		defer client.Close()
		_, _ = client.Write([]byte("owner"))
		_ = udpHolder.SetReadDeadline(time.Now().Add(time.Second))
		buf := make([]byte, 16)
		if n, _, err := udpHolder.ReadFrom(buf); err != nil || string(buf[:n]) != "owner" {
			t.Fatalf("original UDP holder lost socket: %v", err)
		}
	}
	constructorQuiescent(t, baseline)
}
