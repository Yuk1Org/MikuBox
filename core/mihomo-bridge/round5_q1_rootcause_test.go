package main

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"sync"
	"sync/atomic"
	"syscall"
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/ca"
	"github.com/metacubex/mihomo/component/nat"
	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/dns"
	"github.com/metacubex/mihomo/listener/anytls"
	lauth "github.com/metacubex/mihomo/listener/auth"
	LC "github.com/metacubex/mihomo/listener/config"
	lhttp "github.com/metacubex/mihomo/listener/http"
	"github.com/metacubex/mihomo/listener/hysteria2_realm"
	"github.com/metacubex/mihomo/listener/mixed"
	"github.com/metacubex/mihomo/listener/redir"
	"github.com/metacubex/mihomo/listener/shadowquic"
	"github.com/metacubex/mihomo/listener/shadowsocks"
	"github.com/metacubex/mihomo/listener/sing_hysteria2"
	"github.com/metacubex/mihomo/listener/sing_shadowsocks"
	"github.com/metacubex/mihomo/listener/sing_vless"
	"github.com/metacubex/mihomo/listener/sing_vmess"
	"github.com/metacubex/mihomo/listener/snell"
	"github.com/metacubex/mihomo/listener/socks"
	"github.com/metacubex/mihomo/listener/sudoku"
	"github.com/metacubex/mihomo/listener/tproxy"
	"github.com/metacubex/mihomo/listener/trojan"
	"github.com/metacubex/mihomo/listener/trusttunnel"
	"github.com/metacubex/mihomo/listener/tuic"
	ltunnel "github.com/metacubex/mihomo/listener/tunnel"
	sscore "github.com/metacubex/mihomo/transport/shadowsocks/core"
	"github.com/metacubex/mihomo/tunnel"
	mdns "github.com/miekg/dns"
)

// ---------------------------------------------------------------------------
// Q1-1 & Q1-5: stale UDP session teardown must not evict a newer session's NAT
// entry on the success/handleUDPToLocal teardown path, not only the dial-error
// path.
// ---------------------------------------------------------------------------

// controllablePacketConn is a real constant.PacketConn whose WaitReadFrom
// stays parked until releaseRead is called, even after Close marks the conn
// closed. That lets a test deterministically model a suspended session whose
// handleUDPToLocal goroutine has not yet run its deferred teardown when a
// newer session installs itself for the same NAT key.
type controllablePacketConn struct {
	closed      chan struct{}
	closeOnce   sync.Once
	unblock     chan struct{}
	unblockOnce sync.Once
	enteredWait chan struct{}
	enterOnce   sync.Once
	remote      string
}

func newControllablePacketConn(remote string) *controllablePacketConn {
	return &controllablePacketConn{
		closed:      make(chan struct{}),
		unblock:     make(chan struct{}),
		enteredWait: make(chan struct{}),
		remote:      remote,
	}
}

func (c *controllablePacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	select {
	case <-c.closed:
		return 0, nil, net.ErrClosed
	default:
		return 0, nil, net.ErrClosed
	}
}

func (c *controllablePacketConn) WriteTo(p []byte, _ net.Addr) (int, error) {
	select {
	case <-c.closed:
		return 0, net.ErrClosed
	default:
		return len(p), nil
	}
}

func (c *controllablePacketConn) Close() error {
	c.closeOnce.Do(func() { close(c.closed) })
	return nil
}

// releaseRead lets a closed (or open) WaitReadFrom return ErrClosed.
func (c *controllablePacketConn) releaseRead() {
	c.unblockOnce.Do(func() { close(c.unblock) })
}

func (c *controllablePacketConn) LocalAddr() net.Addr {
	return &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 0}
}

func (c *controllablePacketConn) SetDeadline(time.Time) error      { return nil }
func (c *controllablePacketConn) SetReadDeadline(time.Time) error  { return nil }
func (c *controllablePacketConn) SetWriteDeadline(time.Time) error { return nil }

func (c *controllablePacketConn) WaitReadFrom() ([]byte, func(), net.Addr, error) {
	c.enterOnce.Do(func() { close(c.enteredWait) })
	<-c.unblock
	<-c.closed
	return nil, nil, nil, net.ErrClosed
}

func (c *controllablePacketConn) Chains() constant.Chain               { return nil }
func (c *controllablePacketConn) ProviderChains() constant.Chain       { return nil }
func (c *controllablePacketConn) AppendToChains(constant.ProxyAdapter) {}
func (c *controllablePacketConn) RemoteDestination() string            { return c.remote }
func (c *controllablePacketConn) ResolveUDP(context.Context, *constant.Metadata) error {
	return nil
}

// scriptedUDPAdapter hands out one controllablePacketConn per ListenPacketContext
// call so the test can observe each session's teardown.
type scriptedUDPAdapter struct {
	*outbound.Base
	mu    sync.Mutex
	conns []*controllablePacketConn
	ready chan *controllablePacketConn
}

func (a *scriptedUDPAdapter) DialContext(context.Context, *constant.Metadata) (constant.Conn, error) {
	return nil, errors.New("unsupported")
}

func (a *scriptedUDPAdapter) ListenPacketContext(_ context.Context, _ *constant.Metadata) (constant.PacketConn, error) {
	pc := newControllablePacketConn("8.8.8.8:53")
	a.mu.Lock()
	a.conns = append(a.conns, pc)
	a.mu.Unlock()
	select {
	case a.ready <- pc:
	default:
	}
	return pc, nil
}

func TestQ1TunnelUDPTeardownPreservesNewNatEntry(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched tunnel.go, connection.go and nat/table.go")
	}

	t.Cleanup(func() {
		tunnel.OnSuspend()
		tunnel.DrainSessions(2 * time.Second)
		tunnel.SetMode(tunnel.Rule)
		tunnel.UpdateProxies(nil, nil)
	})

	udpAdapter := &scriptedUDPAdapter{
		Base:  outbound.NewBase(outbound.BaseOption{Name: "ScriptedUDP", Type: constant.Direct, UDP: true}),
		ready: make(chan *controllablePacketConn, 4),
	}
	proxy := adapter.NewProxy(udpAdapter)

	const srcPort = 45791
	key := fmt.Sprintf("127.0.0.1:%d", srcPort)
	newMD := func() *constant.Metadata {
		return &constant.Metadata{
			NetWork: constant.UDP,
			Type:    constant.INNER,
			SrcIP:   netip.MustParseAddr("127.0.0.1"),
			SrcPort: srcPort,
			DstIP:   netip.MustParseAddr("8.8.8.8"),
			DstPort: 53,
		}
	}
	newPkt := func() *dummyUDPPacket {
		return &dummyUDPPacket{data: []byte("q"), src: &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: srcPort}}
	}

	tunnel.OnRunning()
	tunnel.SetMode(tunnel.Global)
	tunnel.UpdateProxies(map[string]constant.Proxy{"GLOBAL": proxy, "DIRECT": proxy}, nil)

	// Sender A: first packet for the source key dials successfully and starts
	// handleUDPToLocal against the controllable packet conn. The conn's
	// WaitReadFrom stays parked until releaseRead is called later, so its
	// deferred natTable teardown cannot run before we let it.
	tunnel.Tunnel.HandleUDPPacket(newPkt(), newMD())
	var firstConn *controllablePacketConn
	select {
	case firstConn = <-udpAdapter.ready:
	case <-time.After(3 * time.Second):
		t.Fatal("first UDP dial never completed")
	}
	defer firstConn.releaseRead()
	// Wait until handleUDPToLocal has actually parked in WaitReadFrom so that
	// the later Close -> defer ordering is deterministic.
	select {
	case <-firstConn.enteredWait:
	case <-time.After(3 * time.Second):
		t.Fatal("first handleUDPToLocal never reached WaitReadFrom")
	}
	senderA, ok := tunnel.NatTable().GetOrCreate(key, func() constant.PacketSender { return &noopSender{} })
	if !ok {
		t.Fatal("first session did not install a NAT entry")
	}
	localA := newQ1LocalUDPConn(t)
	if !tunnel.NatTable().AddForLocalConn(key, "local-A", localA) {
		t.Fatal("could not register A's local connection")
	}
	assertQ1LocalUDPAlive(t, localA)

	// Suspend: closes the active session and deletes key from the NAT table,
	// but the old handleUDPToLocal goroutine remains parked in WaitReadFrom.
	tunnel.OnSuspend()
	if _, still := tunnel.NatTable().GetOrCreate(key, func() constant.PacketSender { return &noopSender{} }); still {
		t.Fatal("OnSuspend did not clear the NAT entry")
	}
	tunnel.NatTable().Delete(key)

	// Resume and send a real second packet for the same source key; it must
	// become the new NAT table owner.
	tunnel.OnRunning()
	tunnel.Tunnel.HandleUDPPacket(newPkt(), newMD())
	var secondConn *controllablePacketConn
	select {
	case secondConn = <-udpAdapter.ready:
	case <-time.After(3 * time.Second):
		t.Fatal("second UDP dial never completed after resume")
	}
	defer secondConn.releaseRead()
	deadline := time.Now().Add(2 * time.Second)
	var senderB constant.PacketSender
	for {
		candidate, loaded := tunnel.NatTable().GetOrCreate(key, func() constant.PacketSender { return &noopSender{} })
		if loaded && candidate != senderA {
			senderB = candidate
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("second HandleUDPPacket did not install a new NAT sender")
		}
		time.Sleep(5 * time.Millisecond)
	}

	localB := newQ1LocalUDPConn(t)
	if !tunnel.NatTable().AddForLocalConn(key, "local-B", localB) {
		t.Fatal("could not register B's local connection")
	}
	assertQ1LocalUDPAlive(t, localB)

	// Let the old session A's handleUDPToLocal return from WaitReadFrom. The
	// deferred teardown must CompareAndDelete and leave sender B in place.
	firstConn.releaseRead()
	deadline = time.Now().Add(2 * time.Second)
	for !tunnel.DrainSessions(50 * time.Millisecond) {
		if time.Now().After(deadline) {
			t.Fatal("old session did not drain after releasing handleUDPToLocal")
		}
	}

	after, stillLoaded := tunnel.NatTable().GetOrCreate(key, func() constant.PacketSender { return &noopSender{} })
	if !stillLoaded {
		t.Fatalf("stale handleUDPToLocal teardown deleted NAT entry for %s", key)
	}
	if after != senderB {
		t.Fatalf("NAT entry owner changed after stale teardown: got %T %p want %p", after, after, senderB)
	}
	assertQ1LocalUDPAlive(t, localB)

	secondConn.releaseRead()
	assertQ1LocalUDPClosed(t, localA)
	_ = secondConn.Close()
	// Ordinary reader teardown must release B's socket too.
	deadline = time.Now().Add(2 * time.Second)
	for {
		if err := localB.SetReadDeadline(time.Now()); errors.Is(err, net.ErrClosed) {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("ordinary UDP teardown leaked B's local socket")
		}
		time.Sleep(5 * time.Millisecond)
	}
	assertQ1LocalUDPClosed(t, localB)
	tunnel.NatTable().Delete(key)
}

func newQ1LocalUDPConn(t *testing.T) *net.UDPConn {
	t.Helper()
	c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = c.Close() })
	return c
}

func assertQ1LocalUDPAlive(t *testing.T, c *net.UDPConn) {
	t.Helper()
	peer := newQ1LocalUDPConn(t)
	_ = c.SetDeadline(time.Now().Add(time.Second))
	_ = peer.SetDeadline(time.Now().Add(time.Second))
	if _, err := peer.WriteToUDP([]byte("to-local"), c.LocalAddr().(*net.UDPAddr)); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 32)
	n, addr, err := c.ReadFromUDP(buf)
	if err != nil || string(buf[:n]) != "to-local" {
		t.Fatalf("local UDP socket lost receive capability: %q, %v", buf[:n], err)
	}
	if _, err = c.WriteToUDP([]byte("from-local"), addr); err != nil {
		t.Fatalf("local UDP socket lost send capability: %v", err)
	}
	n, _, err = peer.ReadFromUDP(buf)
	if err != nil || string(buf[:n]) != "from-local" {
		t.Fatalf("local UDP reply missing: %q, %v", buf[:n], err)
	}
	_ = peer.Close()
}

func assertQ1LocalUDPClosed(t *testing.T, c *net.UDPConn) {
	t.Helper()
	if _, err := c.WriteToUDP([]byte("closed"), c.LocalAddr().(*net.UDPAddr)); !errors.Is(err, net.ErrClosed) {
		t.Fatalf("retired NAT local socket remained open: %v", err)
	}
	rebound, err := net.ListenUDP("udp4", c.LocalAddr().(*net.UDPAddr))
	if err != nil {
		t.Fatalf("retired NAT local UDP socket could not rebind %s: %v", c.LocalAddr(), err)
	}
	_ = rebound.Close()
}

// ---------------------------------------------------------------------------
// Q1-2 & Q1-4: every compiled inbound listener must synchronize its closed
// flag and close a bound socket on a post-Listen constructor error. Tests dial
// while closing so the accept/read loop actually races the Close write.
// ---------------------------------------------------------------------------

type listenerHandle interface {
	Close() error
}

type multiAddrCloser struct{ l constant.MultiAddrListener }

func (m *multiAddrCloser) Close() error { return m.l.Close() }

func inboundListenConfig() constant.InboundListenConfig {
	return outboundInboundListenConfig{}
}

// recordingInboundLC records the bound address so tests can verify socket
// cleanup/rebinding even for listeners that do not expose Address().
type recordingInboundLC struct {
	mu      sync.Mutex
	ln      net.Listener
	pc      net.PacketConn
	addr    string
	network string
}

func (c *recordingInboundLC) Listen(ctx context.Context, network, address string) (net.Listener, error) {
	var lc net.ListenConfig
	ln, err := lc.Listen(ctx, network, address)
	if err != nil {
		return nil, err
	}
	c.mu.Lock()
	c.ln = ln
	c.addr = ln.Addr().String()
	c.network = network
	c.mu.Unlock()
	return ln, nil
}

func (c *recordingInboundLC) ListenPacket(ctx context.Context, network, address string) (net.PacketConn, error) {
	var lc net.ListenConfig
	pc, err := lc.ListenPacket(ctx, network, address)
	if err != nil {
		return nil, err
	}
	c.mu.Lock()
	c.pc = pc
	c.addr = pc.LocalAddr().String()
	c.network = network
	c.mu.Unlock()
	return pc, nil
}

func (c *recordingInboundLC) boundAddr() string {
	c.mu.Lock()
	defer c.mu.Unlock()
	return c.addr
}

type outboundInboundListenConfig struct{}

func (outboundInboundListenConfig) Listen(ctx context.Context, network, address string) (net.Listener, error) {
	var lc net.ListenConfig
	return lc.Listen(ctx, network, address)
}

func (outboundInboundListenConfig) ListenPacket(ctx context.Context, network, address string) (net.PacketConn, error) {
	var lc net.ListenConfig
	return lc.ListenPacket(ctx, network, address)
}

func listenerAddress(ln listenerHandle) string {
	type addrGetter interface{ Address() string }
	type addrListGetter interface{ AddrList() []net.Addr }
	type localAddrGetter interface{ LocalAddr() net.Addr }
	if g, ok := ln.(addrGetter); ok {
		if a := g.Address(); a != "" {
			return a
		}
	}
	if g, ok := ln.(addrListGetter); ok {
		if list := g.AddrList(); len(list) > 0 && list[0] != nil {
			return list[0].String()
		}
	}
	if g, ok := ln.(localAddrGetter); ok {
		return g.LocalAddr().String()
	}
	return ""
}

func assertPortRebindable(t *testing.T, name, network, addr string) {
	t.Helper()
	host, port, err := net.SplitHostPort(addr)
	if err != nil || host == "" || port == "" || port == "0" {
		t.Fatalf("%s did not expose a real bound address: %q (%v)", name, addr, err)
	}
	if network == "udp" {
		pc, err := net.ListenPacket("udp", addr)
		if err != nil {
			time.Sleep(10 * time.Millisecond)
			pc, err = net.ListenPacket("udp", addr)
			if err != nil {
				t.Fatalf("%s leaked bound UDP socket %s after Close: %v", name, addr, err)
			}
		}
		_ = pc.Close()
		return
	}
	ln, err := net.Listen("tcp", addr)
	if err != nil {
		time.Sleep(10 * time.Millisecond)
		ln, err = net.Listen("tcp", addr)
		if err != nil {
			t.Fatalf("%s leaked bound socket %s after Close: %v", name, addr, err)
		}
	}
	_ = ln.Close()
}

// TestQ1SiblingListenersCloseRaceAndSocketCleanup drives Close() concurrently
// with each listener's accept/read goroutine across every compiled inbound
// listener. The fast-error listener makes the accept/read loop spin on the
// closed flag while Close() writes it, so under -race a plain bool closed flag
// trips the detector (the overlay makes it atomic.Bool). The bound socket from
// the real constructors must also be rebindable after Close.
func TestQ1SiblingListenersCloseRaceAndSocketCleanup(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched listeners")
	}

	testTunnel := &discardInboundTunnel{table: nat.New()}
	cert, key, _, err := ca.NewRandomTLSKeyPair(ca.KeyPairTypeP256)
	if err != nil {
		t.Fatalf("generate TLS keypair: %v", err)
	}

	type raceEntry struct {
		name   string
		create func(lc constant.InboundListenConfig) (listenerHandle, error)
	}

	fastLC := func() *fastErrorListenConfig { return &fastErrorListenConfig{} }

	raceEntries := []raceEntry{
		{"mixed", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return mixed.NewWithConfig(LC.AuthServer{Enable: true, Listen: "127.0.0.1:0", AuthStore: lauth.NewAuthStore(nil)}, lc, testTunnel)
		}},
		{"http", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return lhttp.NewWithConfig(LC.AuthServer{Enable: true, Listen: "127.0.0.1:0", AuthStore: lauth.NewAuthStore(nil)}, lc, testTunnel)
		}},
		{"socks_tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return socks.NewWithConfig(LC.AuthServer{Enable: true, Listen: "127.0.0.1:0", AuthStore: lauth.NewAuthStore(nil)}, lc, testTunnel)
		}},
		{"socks_udp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return socks.NewUDPWithConfig(LC.AuthServer{Enable: true, Listen: "127.0.0.1:0"}, lc, testTunnel)
		}},
		{"tunnel_tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return ltunnel.New("127.0.0.1:0", "1.1.1.1:53", "", lc, testTunnel)
		}},
		{"tunnel_udp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return ltunnel.NewUDP("127.0.0.1:0", "1.1.1.1:53", "", lc, testTunnel)
		}},
		{"shadowsocks_tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return shadowsocks.New(LC.ShadowsocksServer{Listen: "127.0.0.1:0", Cipher: "AES-128-GCM", Password: "test-password"}, lc, testTunnel)
		}},
		{"shadowsocks_udp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			cipher, err := sscore.PickCipher("AES-128-GCM", nil, "test-password")
			if err != nil {
				return nil, err
			}
			return shadowsocks.NewUDP("127.0.0.1:0", lc, cipher, testTunnel)
		}},
		{"sing_shadowsocks", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			l, err := sing_shadowsocks.New(LC.ShadowsocksServer{Listen: "127.0.0.1:0", Cipher: "AEAD_AES_128_GCM", Password: "test-password"}, lc, testTunnel)
			if err != nil {
				return nil, err
			}
			return &multiAddrCloser{l: l}, nil
		}},
		{"sing_vless", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sing_vless.New(LC.VlessServer{Listen: "127.0.0.1:0", AllowInsecure: true, Users: []LC.VlessUser{{Username: "u", UUID: "11111111-1111-1111-1111-111111111111"}}}, lc, testTunnel)
		}},
		{"sing_vmess", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sing_vmess.New(LC.VmessServer{Listen: "127.0.0.1:0", Users: []LC.VmessUser{{Username: "u", UUID: "11111111-1111-1111-1111-111111111111"}}}, lc, testTunnel)
		}},
		{"sing_hysteria2", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sing_hysteria2.New(LC.Hysteria2Server{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"u": "p"}}, lc, testTunnel)
		}},
		{"anytls", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return anytls.New(LC.AnyTLSServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key}, lc, testTunnel)
		}},
		{"trojan", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return trojan.New(LC.TrojanServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key}, lc, testTunnel)
		}},
		{"tuic", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return tuic.New(LC.TuicServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"11111111-1111-1111-1111-111111111111": "p"}}, lc, testTunnel)
		}},
		{"trusttunnel", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return trusttunnel.New(LC.TrustTunnelServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"u": "p"}, Network: []string{"tcp"}}, lc, testTunnel)
		}},
		{"shadowquic", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return shadowquic.New(LC.ShadowQuicServer{Listen: "127.0.0.1:0", Users: []LC.ShadowQuicUser{{Username: "u", Password: "p"}}, JLSUpstream: LC.ShadowQuicJLSUpstream{Addr: "127.0.0.1:443"}}, lc, testTunnel)
		}},
		{"hysteria2_realm", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return hysteria2_realm.New(LC.Hysteria2RealmServer{Listen: "127.0.0.1:0", Token: "t", RealmNamePattern: "^[a-z0-9-]+$", Certificate: cert, PrivateKey: key}, lc, testTunnel)
		}},
		{"snell", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			l, err := snell.New(LC.SnellServer{Listen: "127.0.0.1:0", Psk: "test-psk"}, lc, testTunnel)
			if err != nil {
				return nil, err
			}
			return &multiAddrCloser{l: l}, nil
		}},
		{"sudoku", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sudoku.New(LC.SudokuServer{Listen: "127.0.0.1:0", Key: "0123456789abcdef"}, lc, testTunnel)
		}},
	}

	for _, tc := range raceEntries {
		t.Run("race_"+tc.name, func(t *testing.T) {
			// The fast-error listen config keeps the accept/read loop spinning
			// on the closed flag. A plain bool `closed` (reverted overlay) races
			// with Close() and trips -race deterministically. After Close, the
			// loop must also terminate (calls stop growing) rather than spin on
			// ErrClosed forever.
			for iter := 0; iter < 4; iter++ {
				lc := fastLC()
				ln, err := tc.create(lc)
				if err != nil {
					t.Fatalf("create failed: %v", err)
				}
				// Give the accept/read goroutines time to enter their loops.
				time.Sleep(200 * time.Microsecond)
				_ = ln.Close()

				deadline := time.Now().Add(100 * time.Millisecond)
				var atClose int64
				for {
					atClose = lc.acceptCalls.Load() + lc.readCalls.Load()
					time.Sleep(5 * time.Millisecond)
					if lc.acceptCalls.Load()+lc.readCalls.Load() == atClose {
						break
					}
					if time.Now().After(deadline) {
						t.Fatalf("%s accept/read loop did not exit after Close (still spinning)", tc.name)
					}
				}
				// Confirm no growth over another window.
				time.Sleep(10 * time.Millisecond)
				if got := lc.acceptCalls.Load() + lc.readCalls.Load(); got != atClose {
					t.Fatalf("%s accept/read loop still running after Close: calls %d -> %d", tc.name, atClose, got)
				}
			}
		})
	}

	// In addition to the deterministic race probe, use real TCP/UDP sockets.
	// Observe traffic and the final closed read through InboundListenConfig,
	// then require every constructor's goroutines to return to its baseline.
	for _, tc := range raceEntries {
		t.Run("lifecycle_"+tc.name, func(t *testing.T) {
			baseline := runtime.NumGoroutine()
			lc := &observedInboundLC{}
			ln, err := tc.create(lc)
			if err != nil {
				t.Fatalf("create: %v", err)
			}
			t.Cleanup(func() { _ = ln.Close() })
			if len(lc.sockets) == 0 {
				t.Fatal("constructor did not bind through InboundListenConfig")
			}
			for _, socket := range lc.sockets {
				conn, err := net.DialTimeout(socket.network, socket.addr, time.Second)
				if err != nil {
					t.Fatalf("dial %s %s: %v", socket.network, socket.addr, err)
				}
				_, err = conn.Write([]byte("invalid inbound probe\r\n"))
				_ = conn.Close()
				if err != nil {
					t.Fatalf("send probe: %v", err)
				}
				select {
				case <-socket.received:
				case <-time.After(2 * time.Second):
					t.Fatalf("%s did not accept/read real %s traffic", tc.name, socket.network)
				}
				select {
				case <-socket.readingAgain:
				case <-time.After(2 * time.Second):
					t.Fatalf("%s did not resume accept/read after the probe", tc.name)
				}
				socket.closing.Store(true)
			}
			_ = ln.Close()
			for _, socket := range lc.sockets {
				select {
				case <-socket.closedRead:
				case <-time.After(2 * time.Second):
					t.Fatalf("%s accept/read did not return after Close", tc.name)
				}
				assertPortRebindable(t, tc.name, socket.network, socket.addr)
			}
			deadline := time.Now().Add(3 * time.Second)
			for runtime.NumGoroutine() > baseline {
				if time.Now().After(deadline) {
					stacks := make([]byte, 128*1024)
					n := runtime.Stack(stacks, true)
					t.Fatalf("%s goroutines did not return to baseline %d: got %d\n%s", tc.name, baseline, runtime.NumGoroutine(), stacks[:n])
				}
				time.Sleep(5 * time.Millisecond)
			}
			t.Logf("%s: real traffic observed, closed reads returned, %d ports rebound, goroutines baseline=%d after=%d", tc.name, len(lc.sockets), baseline, runtime.NumGoroutine())
		})
	}

	// Socket cleanup: real constructors that bind a port and then close must
	// release the bound socket so the port can be rebound immediately.
	socketEntries := []struct {
		name    string
		network string
		create  func(lc constant.InboundListenConfig) (listenerHandle, error)
	}{
		{"mixed", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return mixed.New("127.0.0.1:0", testTunnel)
		}},
		{"http", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return lhttp.New("127.0.0.1:0", testTunnel)
		}},
		{"socks_tcp", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return socks.New("127.0.0.1:0", testTunnel)
		}},
		{"socks_udp", "udp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return socks.NewUDP("127.0.0.1:0", testTunnel)
		}},
		{"tunnel_tcp", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return ltunnel.New("127.0.0.1:0", "1.1.1.1:53", "", lc, testTunnel)
		}},
		{"tunnel_udp", "udp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return ltunnel.NewUDP("127.0.0.1:0", "1.1.1.1:53", "", lc, testTunnel)
		}},
		{"shadowsocks_tcp", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return shadowsocks.New(LC.ShadowsocksServer{Listen: "127.0.0.1:0", Cipher: "AES-128-GCM", Password: "test-password"}, lc, testTunnel)
		}},
		{"shadowsocks_udp", "udp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			cipher, err := sscore.PickCipher("AES-128-GCM", nil, "test-password")
			if err != nil {
				return nil, err
			}
			return shadowsocks.NewUDP("127.0.0.1:0", lc, cipher, testTunnel)
		}},
		{"sing_shadowsocks", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			l, err := sing_shadowsocks.New(LC.ShadowsocksServer{Listen: "127.0.0.1:0", Cipher: "AEAD_AES_128_GCM", Password: "test-password"}, lc, testTunnel)
			if err != nil {
				return nil, err
			}
			return &multiAddrCloser{l: l}, nil
		}},
		{"sing_vless", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sing_vless.New(LC.VlessServer{Listen: "127.0.0.1:0", AllowInsecure: true, Users: []LC.VlessUser{{Username: "u", UUID: "11111111-1111-1111-1111-111111111111"}}}, lc, testTunnel)
		}},
		{"sing_vmess", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sing_vmess.New(LC.VmessServer{Listen: "127.0.0.1:0", Users: []LC.VmessUser{{Username: "u", UUID: "11111111-1111-1111-1111-111111111111"}}}, lc, testTunnel)
		}},
		{"sing_hysteria2", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sing_hysteria2.New(LC.Hysteria2Server{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"u": "p"}}, lc, testTunnel)
		}},
		{"anytls", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return anytls.New(LC.AnyTLSServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key}, lc, testTunnel)
		}},
		{"trojan", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return trojan.New(LC.TrojanServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key}, lc, testTunnel)
		}},
		{"tuic", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return tuic.New(LC.TuicServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"11111111-1111-1111-1111-111111111111": "p"}}, lc, testTunnel)
		}},
		{"trusttunnel", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return trusttunnel.New(LC.TrustTunnelServer{Listen: "127.0.0.1:0", Certificate: cert, PrivateKey: key, Users: map[string]string{"u": "p"}, Network: []string{"tcp"}}, lc, testTunnel)
		}},
		{"shadowquic", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return shadowquic.New(LC.ShadowQuicServer{Listen: "127.0.0.1:0", Users: []LC.ShadowQuicUser{{Username: "u", Password: "p"}}, JLSUpstream: LC.ShadowQuicJLSUpstream{Addr: "127.0.0.1:443"}}, lc, testTunnel)
		}},
		{"hysteria2_realm", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return hysteria2_realm.New(LC.Hysteria2RealmServer{Listen: "127.0.0.1:0", Token: "t", RealmNamePattern: "^[a-z0-9-]+$", Certificate: cert, PrivateKey: key}, lc, testTunnel)
		}},
		{"snell", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			l, err := snell.New(LC.SnellServer{Listen: "127.0.0.1:0", Psk: "test-psk"}, lc, testTunnel)
			if err != nil {
				return nil, err
			}
			return &multiAddrCloser{l: l}, nil
		}},
		{"sudoku", "tcp", func(lc constant.InboundListenConfig) (listenerHandle, error) {
			return sudoku.New(LC.SudokuServer{Listen: "127.0.0.1:0", Key: "0123456789abcdef"}, lc, testTunnel)
		}},
	}
	for _, tc := range socketEntries {
		t.Run("socket_cleanup_"+tc.name, func(t *testing.T) {
			rlc := &recordingInboundLC{}
			ln, err := tc.create(rlc)
			if err != nil {
				t.Fatalf("create failed: %v", err)
			}
			addr := rlc.boundAddr()
			if addr == "" {
				addr = listenerAddress(ln)
			}
			if err := ln.Close(); err != nil {
				t.Logf("%s Close returned %v", tc.name, err)
			}
			if addr == "" {
				t.Fatal("listener did not record a bound address")
			}
			network := tc.network
			if rlc.network != "" {
				network = rlc.network
			}
			assertPortRebindable(t, tc.name, network, addr)
		})
	}
}

type discardInboundTunnel struct{ table constant.NatTable }

func (d *discardInboundTunnel) HandleTCPConn(conn net.Conn, _ *constant.Metadata) { _ = conn.Close() }
func (d *discardInboundTunnel) HandleUDPPacket(packet constant.UDPPacket, _ *constant.Metadata) {
	packet.Drop()
}
func (d *discardInboundTunnel) NatTable() constant.NatTable { return d.table }

// Redir and TProxy own their listen configuration. Exercise their public
// constructors with real traffic, bound addresses and goroutine accounting.
func TestQ1DirectListenersCloseTrafficAndRebind(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires patched listener overlay")
	}
	testTunnel := &discardInboundTunnel{table: nat.New()}
	type entry struct {
		name, network string
		create        func() (listenerHandle, error)
	}
	cases := []entry{{"redir_tcp", "tcp", func() (listenerHandle, error) { return redir.New("127.0.0.1:0", testTunnel) }}}
	if runtime.GOOS == "linux" || runtime.GOOS == "android" {
		cases = append(cases,
			entry{"tproxy_tcp", "tcp", func() (listenerHandle, error) { return tproxy.New("127.0.0.1:0", testTunnel) }},
			entry{"tproxy_udp", "udp", func() (listenerHandle, error) { return tproxy.NewUDP("127.0.0.1:0", testTunnel) }})
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			baseline := runtime.NumGoroutine()
			for iter := 0; iter < 6; iter++ {
				ln, err := tc.create()
				if err != nil {
					if iter == 0 && (tc.name == "tproxy_tcp" || tc.name == "tproxy_udp") && errors.Is(err, syscall.EPERM) {
						t.Skipf("%s requires CAP_NET_ADMIN to set IP_TRANSPARENT; unprivileged runner: %v", tc.name, err)
					}
					t.Fatal(err)
				}
				addr := listenerAddress(ln)
				conn, err := net.DialTimeout(tc.network, addr, time.Second)
				if err != nil {
					_ = ln.Close()
					t.Fatal(err)
				}
				_, err = conn.Write([]byte("invalid inbound probe\r\n"))
				_ = conn.Close()
				if err != nil {
					_ = ln.Close()
					t.Fatal(err)
				}
				_ = ln.Close()
				assertPortRebindable(t, tc.name, tc.network, addr)
			}
			deadline := time.Now().Add(3 * time.Second)
			for runtime.NumGoroutine() > baseline {
				if time.Now().After(deadline) {
					t.Fatalf("%s accept/read goroutines did not exit: baseline=%d after=%d", tc.name, baseline, runtime.NumGoroutine())
				}
				time.Sleep(5 * time.Millisecond)
			}
			t.Logf("%s: 6 traffic/close/rebind cycles, goroutines baseline=%d after=%d", tc.name, baseline, runtime.NumGoroutine())
		})
	}
}

type observedInboundSocket struct {
	network, addr                         string
	received, closedRead, readingAgain    chan struct{}
	receivedOnce, closedOnce, readingOnce sync.Once
	calls                                 atomic.Int64
	closing                               atomic.Bool
}

func (s *observedInboundSocket) begin() {
	if s.calls.Add(1) >= 2 {
		s.readingOnce.Do(func() { close(s.readingAgain) })
	}
}

func (s *observedInboundSocket) observe(err error) {
	if err == nil {
		s.receivedOnce.Do(func() { close(s.received) })
	} else if s.closing.Load() {
		// QUIC shuts its reader down with a read deadline before closing its
		// socket, so both deadline and closed errors are valid terminal reads.
		s.closedOnce.Do(func() { close(s.closedRead) })
	}
}

type observedInboundLC struct{ sockets []*observedInboundSocket }

func (c *observedInboundLC) record(network, addr string) *observedInboundSocket {
	s := &observedInboundSocket{network: network, addr: addr, received: make(chan struct{}), closedRead: make(chan struct{}), readingAgain: make(chan struct{})}
	c.sockets = append(c.sockets, s)
	return s
}

func (c *observedInboundLC) Listen(ctx context.Context, network, addr string) (net.Listener, error) {
	var lc net.ListenConfig
	l, err := lc.Listen(ctx, network, addr)
	if err != nil {
		return nil, err
	}
	return &observedListener{Listener: l, socket: c.record(network, l.Addr().String())}, nil
}

func (c *observedInboundLC) ListenPacket(ctx context.Context, network, addr string) (net.PacketConn, error) {
	var lc net.ListenConfig
	pc, err := lc.ListenPacket(ctx, network, addr)
	if err != nil {
		return nil, err
	}
	return &observedPacketConn{PacketConn: pc, socket: c.record(network, pc.LocalAddr().String())}, nil
}

type observedListener struct {
	net.Listener
	socket *observedInboundSocket
}

func (l *observedListener) Accept() (net.Conn, error) {
	l.socket.begin()
	conn, err := l.Listener.Accept()
	l.socket.observe(err)
	return conn, err
}

type observedPacketConn struct {
	net.PacketConn
	socket *observedInboundSocket
}

func (c *observedPacketConn) ReadFrom(p []byte) (int, net.Addr, error) {
	c.socket.begin()
	n, addr, err := c.PacketConn.ReadFrom(p)
	c.socket.observe(err)
	return n, addr, err
}

// fastErrorListenConfig is an InboundListenConfig that returns a listener/packet
// conn whose Accept/ReadFrom immediately fails with a temporary error, so the
// listener's accept/read loop spins reading its closed flag while Close writes it.
type fastErrorListenConfig struct {
	ln          net.Listener
	pc          net.PacketConn
	acceptCalls atomic.Int64
	readCalls   atomic.Int64
}

func (c *fastErrorListenConfig) Listen(context.Context, string, string) (net.Listener, error) {
	if c.ln == nil {
		c.ln = &fastErrorListener{closed: make(chan struct{}), calls: &c.acceptCalls}
	}
	return c.ln, nil
}

func (c *fastErrorListenConfig) ListenPacket(context.Context, string, string) (net.PacketConn, error) {
	if c.pc == nil {
		c.pc = &fastErrorPacketConn{closed: make(chan struct{}), calls: &c.readCalls}
	}
	return c.pc, nil
}

type fastErrorListener struct {
	closed chan struct{}
	once   sync.Once
	calls  *atomic.Int64
}

func (l *fastErrorListener) Accept() (net.Conn, error) {
	if l.calls != nil {
		l.calls.Add(1)
	}
	select {
	case <-l.closed:
		return nil, net.ErrClosed
	default:
		return nil, errors.New("temporary accept error")
	}
}

func (l *fastErrorListener) Close() error {
	l.once.Do(func() { close(l.closed) })
	return nil
}

func (l *fastErrorListener) Addr() net.Addr {
	return &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 1}
}

type fastErrorPacketConn struct {
	closed chan struct{}
	once   sync.Once
	calls  *atomic.Int64
}

func (c *fastErrorPacketConn) ReadFrom([]byte) (int, net.Addr, error) {
	if c.calls != nil {
		c.calls.Add(1)
	}
	select {
	case <-c.closed:
		return 0, nil, net.ErrClosed
	default:
		return 0, nil, errors.New("temporary read error")
	}
}

func (c *fastErrorPacketConn) WriteTo(b []byte, _ net.Addr) (int, error) { return len(b), nil }
func (c *fastErrorPacketConn) Close() error {
	c.once.Do(func() { close(c.closed) })
	return nil
}
func (c *fastErrorPacketConn) LocalAddr() net.Addr {
	return &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: 1}
}
func (c *fastErrorPacketConn) SetDeadline(time.Time) error      { return nil }
func (c *fastErrorPacketConn) SetReadDeadline(time.Time) error  { return nil }
func (c *fastErrorPacketConn) SetWriteDeadline(time.Time) error { return nil }

// ---------------------------------------------------------------------------
// Q1-3 & Q1-6: resolver shutdown must not produce a nil *D.Msg, and the
// singleflight function must observe shutdown deterministically (blocked
// upstream exchange released after Shutdown).
// ---------------------------------------------------------------------------

type blockingDNSClient struct {
	entered  chan struct{}
	release  chan struct{}
	resolved atomic.Bool
	msg      *mdns.Msg
	err      error
}

func newBlockingDNSClient() *blockingDNSClient {
	return &blockingDNSClient{
		entered: make(chan struct{}, 1),
		release: make(chan struct{}),
	}
}

func (c *blockingDNSClient) ExchangeContext(ctx context.Context, m *mdns.Msg) (*mdns.Msg, error) {
	select {
	case c.entered <- struct{}{}:
	default:
	}
	select {
	case <-c.release:
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	if c.err != nil {
		return nil, c.err
	}
	if c.msg != nil {
		return c.msg, nil
	}
	return nil, errors.New("upstream failed")
}

func (c *blockingDNSClient) Address() string  { return "blocking://test" }
func (c *blockingDNSClient) ResetConnection() {}

type terminalDNSClient struct {
	err   error
	calls chan struct{}
}

func (c *terminalDNSClient) ExchangeContext(context.Context, *mdns.Msg) (*mdns.Msg, error) {
	c.calls <- struct{}{}
	return nil, c.err
}
func (c *terminalDNSClient) Address() string  { return "terminal://test" }
func (c *terminalDNSClient) ResetConnection() {}

func TestQ1DNSCanceledExchangeDoesNotRetry(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires patched DNS overlay")
	}
	for _, tc := range []struct {
		name  string
		err   error
		retry bool
	}{
		{"canceled", context.Canceled, false},
		{"upstream_failure", errors.New("temporary upstream failure"), true},
	} {
		t.Run(tc.name, func(t *testing.T) {
			client := &terminalDNSClient{err: tc.err, calls: make(chan struct{}, 8)}
			rs := dns.NewResolverFromClient(client)
			t.Cleanup(rs.Shutdown)
			q := new(mdns.Msg)
			q.SetQuestion("retry-policy.example.", mdns.TypeTXT)
			msg, err := rs.ExchangeContext(context.Background(), q)
			if msg != nil || !errors.Is(err, tc.err) {
				t.Fatalf("exchange = %v, %v, want nil, %v", msg, err, tc.err)
			}
			<-client.calls // the foreground exchange
			if tc.retry {
				select {
				case <-client.calls:
				case <-time.After(time.Second):
					t.Fatal("retryable upstream failure was not retried")
				}
			} else {
				select {
				case <-client.calls:
					t.Fatal("terminal context.Canceled exchange was retried")
				case <-time.After(100 * time.Millisecond):
				}
			}
		})
	}
}

// TestQ1DNSResolverShutdownReturnsNoNilMessageAndNeverPanics forces the
// singleflight function to observe Shutdown before completing, then asserts
// the caller gets an error, the process doesn't panic, and the resolver kept
// no nil-message retry.
func TestQ1DNSResolverShutdownReturnsNoNilMessageAndNeverPanics(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched dns/resolver.go")
	}

	t.Run("caller_path_blocked_upstream", func(t *testing.T) {
		client := newBlockingDNSClient()
		rs := dns.NewResolverFromClient(client)
		q := new(mdns.Msg)
		q.SetQuestion("blocked-caller.example.", mdns.TypeA)

		done := make(chan error, 1)
		go func() {
			_, err := rs.ExchangeContext(context.Background(), q)
			done <- err
		}()

		select {
		case <-client.entered:
		case <-time.After(2 * time.Second):
			t.Fatal("singleflight upstream exchange never started")
		}

		// Shutdown while the singleflight fetch is in flight; releasing the
		// upstream afterwards makes the singleflight function finish after
		// shutdown was observed, exercising the nil-message retry guard.
		rs.Shutdown()
		close(client.release)

		select {
		case err := <-done:
			if err == nil {
				t.Fatal("expected ExchangeContext error after shutdown")
			}
		case <-time.After(2 * time.Second):
			t.Fatal("caller did not return after shutdown")
		}
	})

	t.Run("monitor_goroutine_path_no_panic", func(t *testing.T) {
		cmd := exec.Command(os.Args[0], "-test.run=^TestQ1DNSResolverShutdownHelper$")
		cmd.Env = append(os.Environ(), "Q1_DNS_HELPER=1")
		out, err := cmd.CombinedOutput()
		if err != nil {
			t.Fatalf("helper subprocess failed (panic on nil result?): %v\n%s", err, string(out))
		}
	})
}

// TestQ1DNSResolverShutdownHelper is launched in a subprocess by the test
// above; it drives the canceled-context monitor goroutine path with a blocked
// upstream and asserts no panic.
func TestQ1DNSResolverShutdownHelper(t *testing.T) {
	if os.Getenv("Q1_DNS_HELPER") != "1" {
		t.Skip("invoked in subprocess")
	}
	client := newBlockingDNSClient()
	rs := dns.NewResolverFromClient(client)
	q := new(mdns.Msg)
	q.SetQuestion("blocked-monitor.example.", mdns.TypeA)

	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		_, _ = rs.ExchangeContext(ctx, q)
	}()

	select {
	case <-client.entered:
	case <-time.After(2 * time.Second):
		t.Fatal("monitor path upstream never started")
	}
	cancel()
	// Caller returns ctx.Err() and hands off to the monitor goroutine.
	select {
	case <-done:
	case <-time.After(2 * time.Second):
		t.Fatal("caller did not return after cancel")
	}
	rs.Shutdown()
	close(client.release)
	time.Sleep(100 * time.Millisecond)
	rs.Shutdown()
}

// ---------------------------------------------------------------------------
// Q1-7: error truncation must be driven through public evaluateScript paths
// for compile, init, main and result failures, and the typed-array case must
// actually hit truncation or not require a truncation marker.
// ---------------------------------------------------------------------------

func TestQ1ScriptErrorTruncationPublicPaths(t *testing.T) {
	maxAllowed := maxRejectionErrorBytes + len("override script: ") + len("... (truncated)")

	long := strings.Repeat("a", 9000)
	cases := []struct {
		name       string
		script     string
		wantPrefix string
		wantTrunc  bool
	}{
		{"compile_dup_let", "function main(){ let " + long + "=1; let " + long + "=2; return {}; }", "override script:", true},
		{"script_syntax_error", "let x = ; function main(){ return {}; }", "override script:", false},
		{"top_level_throw", "throw new Error('" + long + "'); function main(){ return {}; }", "override script:", true},
		{"main_throw", "function main(){ throw new Error('" + long + "'); }", "override main:", true},
		{"result_getter_throw", "function main(){ return { get x(){ throw new Error('" + long + "'); } }; }", "override result:", true},
		{"result_toJSON_huge_error", `function main() { return { toJSON() { throw new Error('z'.repeat(100000)); } }; }`, "override result:", true},
		{"thrown_8M_error", `function main() { throw new Error('x'.repeat(8 * 1024 * 1024)); }`, "override main:", true},
		{"typed_array_from_1M_string", `function main() { Float64Array.from('1'.repeat(1024 * 1024)); return {}; }`, "override main:", false},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			_, err := evaluateScript(map[string]any{}, tc.script, 2*time.Second)
			if err == nil {
				t.Fatalf("expected error for %s", tc.name)
			}
			msg := err.Error()
			if !strings.HasPrefix(msg, tc.wantPrefix) {
				t.Fatalf("%s error prefix mismatch: got %.60q want %q", tc.name, msg, tc.wantPrefix)
			}
			if len(msg) > maxAllowed {
				t.Fatalf("%s error not truncated: len=%d > max=%d", tc.name, len(msg), maxAllowed)
			}
			if tc.wantTrunc && !strings.Contains(msg, "... (truncated)") {
				t.Fatalf("%s error missing truncation marker: %q", tc.name, msg[:min(len(msg), 120)])
			}
		})
	}
}

// ---------------------------------------------------------------------------
// Q1-9: sparse-array join guard must reject with an explicit length-limit
// error, not race a wall-clock deadline.
// ---------------------------------------------------------------------------

func TestQ1SparseJoinRejectsByLimitErrorNotClock(t *testing.T) {
	// The observable contract is the length-guard rejection reason, not a
	// wall-clock budget. Use a short script timeout so a slow guard with a
	// wrong behavior cannot pass by timing out silently.
	_, err := evaluateScript(map[string]any{}, `function main() { return { j: new Array(16777216).join('') }; }`, 2*time.Second)
	if err == nil {
		t.Fatal("expected new Array(16777216).join('') to be rejected")
	}
	msg := err.Error()
	if strings.Contains(msg, "timed out") {
		t.Fatalf("sparse 16M join hit script timeout instead of length guard: %v", err)
	}
	if !strings.Contains(msg, "script array join exceeds limit") {
		t.Fatalf("sparse 16M join error did not report the array join length guard: %q", msg)
	}
}

func TestQ1FlatPreservesAccessorAndSparseSemantics(t *testing.T) {
	result, err := evaluateScript(map[string]any{}, `function main() {
        let reads = 0;
        const a = [];
        Object.defineProperty(a, '0', { enumerable: true, get() { reads++; return [1]; } });
        let metadataReads = 0;
        Object.defineProperty(Object.prototype, 'value', { configurable: true, get() { metadataReads++; return [9]; } });
        const flat = a.flat();
        delete Object.prototype.value;
        const sparse = new Array(11).fill(new Array(100000)).flat();
        let leafReads = 0;
        const leaf = [];
        Object.defineProperty(leaf, '0', { enumerable: true, get() { leafReads++; return 2; } });
        [leaf, leaf].flat();
        let proxyKeys = 0;
        new Proxy([[3]], { ownKeys(target) { proxyKeys++; return Reflect.ownKeys(target); } }).flat();
        let speciesReads = 0;
        Object.defineProperty(Array, Symbol.species, { configurable: true, get() { speciesReads++; return Array; } });
        [[4], [5]].flat();
        return { reads, value: flat[0], length: flat.length, sparseLength: sparse.length, leafReads, proxyKeys, speciesReads, metadataReads };
    }`, 2*time.Second)
	if err != nil {
		t.Fatal(err)
	}
	for key, want := range map[string]int{"reads": 1, "value": 1, "length": 1, "sparseLength": 0, "leafReads": 2, "proxyKeys": 1, "speciesReads": 2, "metadataReads": 0} {
		if fmt.Sprint(result[key]) != fmt.Sprint(want) {
			t.Fatalf("%s = %v, want %d", key, result[key], want)
		}
	}
}

// ---------------------------------------------------------------------------
// Q1-1 (direct): nat.Table.CompareAndDelete identity semantics.
// ---------------------------------------------------------------------------

func TestQ1NatTableCompareAndDeleteIdentity(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched nat/table.go")
	}
	tbl := nat.New()
	s1 := &noopSender{}
	s2 := &noopSender{}
	got, loaded := tbl.GetOrCreate("k", func() constant.PacketSender { return s1 })
	if loaded || got != s1 {
		t.Fatalf("GetOrCreate got=%v loaded=%v", got, loaded)
	}
	if tbl.CompareAndDelete("k", s2) {
		t.Fatal("CompareAndDelete removed an entry owned by another sender")
	}
	if !tbl.CompareAndDelete("k", s1) {
		t.Fatal("CompareAndDelete failed for the owning sender")
	}
	if tbl.CompareAndDelete("k", s1) {
		t.Fatal("CompareAndDelete succeeded on a missing entry")
	}
}
