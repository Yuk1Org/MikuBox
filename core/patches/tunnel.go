package tunnel

import (
	"context"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"

	"github.com/metacubex/mihomo/common/atomic"
	N "github.com/metacubex/mihomo/common/net"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/component/loopback"
	"github.com/metacubex/mihomo/component/nat"
	"github.com/metacubex/mihomo/component/process"
	"github.com/metacubex/mihomo/component/proxydialer"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/component/slowdown"
	"github.com/metacubex/mihomo/component/sniffer"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/constant/features"
	P "github.com/metacubex/mihomo/constant/provider"
	icontext "github.com/metacubex/mihomo/context"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel/statistic"

	"golang.org/x/exp/slices"
)

const (
	queueCapacity  = 64  // chan capacity tcpQueue and udpQueue
	senderCapacity = 128 // chan capacity of PacketSender
)

var (
	status        = atomic.NewInt32Enum(Suspend)
	udpInit       sync.Once
	udpQueues     []chan C.PacketAdapter
	natTable      = nat.New()
	rules         []C.Rule
	listeners     = make(map[string]C.InboundListener)
	subRules      map[string][]C.Rule
	proxies       = make(map[string]C.Proxy)
	providers     map[string]P.ProxyProvider
	ruleProviders map[string]P.RuleProvider
	configMux     sync.RWMutex

	// for compatibility, lazy init
	tcpQueue  chan C.ConnContext
	tcpInOnce sync.Once
	udpQueue  chan C.PacketAdapter
	udpInOnce sync.Once

	// Outbound Rule
	mode = atomic.NewInt32Enum(Rule)

	// default timeout for UDP session
	udpTimeout = 60 * time.Second

	findProcessMode = atomic.NewInt32Enum(process.FindProcessStrict)

	snifferDispatcher *sniffer.Dispatcher
	sniffingEnable    = false

	ruleUpdateCallback = utils.NewCallback[P.RuleProvider]()
)

type tunnel struct{}

var Tunnel = tunnel{}
var _ C.Tunnel = Tunnel
var _ P.Tunnel = Tunnel
var _ proxydialer.Tunnel = Tunnel

func (t tunnel) HandleTCPConn(conn net.Conn, metadata *C.Metadata) {
	connCtx := icontext.NewConnContext(conn, metadata)
	handleTCPConn(connCtx)
}

func initUDP() {
	numUDPWorkers := 4
	if num := runtime.GOMAXPROCS(0); num > numUDPWorkers {
		numUDPWorkers = num
	}

	udpQueues = make([]chan C.PacketAdapter, numUDPWorkers)
	for i := 0; i < numUDPWorkers; i++ {
		queue := make(chan C.PacketAdapter, queueCapacity)
		udpQueues[i] = queue
		go processUDP(queue)
	}
}

func (t tunnel) HandleUDPPacket(packet C.UDPPacket, metadata *C.Metadata) {
	udpInit.Do(initUDP)

	packetAdapter := C.NewPacketAdapter(packet, metadata)
	key := packetAdapter.Key()

	hash := utils.MapHash(key)
	queueNo := uint(hash) % uint(len(udpQueues))

	select {
	case udpQueues[queueNo] <- packetAdapter:
	default:
		packet.Drop()
	}
}

func (t tunnel) NatTable() C.NatTable {
	return natTable
}

func (t tunnel) Proxies() map[string]C.Proxy {
	return Proxies()
}

func (t tunnel) Providers() map[string]P.ProxyProvider {
	return Providers()
}

func (t tunnel) RuleProviders() map[string]P.RuleProvider {
	return RuleProviders()
}

func (t tunnel) RuleUpdateCallback() *utils.Callback[P.RuleProvider] {
	return ruleUpdateCallback
}

type sessionState struct {
	ctx    context.Context
	cancel context.CancelFunc

	mu     sync.Mutex
	count  int64
	sealed bool
	closed bool
	done   chan struct{}
}

func newSessionState() *sessionState {
	ctx, cancel := context.WithCancel(context.Background())
	return &sessionState{
		ctx:    ctx,
		cancel: cancel,
		done:   make(chan struct{}),
	}
}

func (s *sessionState) addTask() {
	s.mu.Lock()
	s.count++
	s.mu.Unlock()
}

func (s *sessionState) doneTask() {
	s.mu.Lock()
	s.count--
	if s.count == 0 && s.sealed && !s.closed {
		s.closed = true
		close(s.done)
	}
	s.mu.Unlock()
}

func (s *sessionState) seal() {
	s.mu.Lock()
	s.sealed = true
	if s.count == 0 && !s.closed {
		s.closed = true
		close(s.done)
	}
	s.mu.Unlock()
}

func (s *sessionState) isDone() bool {
	select {
	case <-s.done:
		return true
	default:
		return false
	}
}

var (
	sessionMu        sync.Mutex
	activeSession    *sessionState
	drainingSessions []*sessionState
)

func detachActiveSessionLocked() {
	if activeSession != nil {
		s := activeSession
		activeSession = nil
		s.cancel()
		s.seal()
		drainingSessions = append(drainingSessions, s)
	}
	// Prune already-completed draining sessions to avoid unbounded growth across restarts.
	n := 0
	for _, s := range drainingSessions {
		if !s.isDone() {
			drainingSessions[n] = s
			n++
		}
	}
	for i := n; i < len(drainingSessions); i++ {
		drainingSessions[i] = nil
	}
	drainingSessions = drainingSessions[:n]
}

func OnSuspend() {
	sessionMu.Lock()
	status.Store(Suspend)
	detachActiveSessionLocked()
	sessionMu.Unlock()
	closeActiveSenders()
}

func OnInnerLoading() {
	sessionMu.Lock()
	status.Store(Inner)
	detachActiveSessionLocked()
	activeSession = newSessionState()
	sessionMu.Unlock()
}

func OnRunning() {
	sessionMu.Lock()
	status.Store(Running)
	detachActiveSessionLocked()
	activeSession = newSessionState()
	sessionMu.Unlock()
}

// currentSessionContext returns the cancellable root context for the active
// running tunnel session. OnSuspend/OnInnerLoading cancel it immediately so
// in-flight TCP/UDP dials abort instead of outliving core shutdown.
func currentSessionContext() context.Context {
	sessionMu.Lock()
	defer sessionMu.Unlock()
	if activeSession == nil {
		return context.Background()
	}
	return activeSession.ctx
}

func beginDialSession(metadataType C.Type) (*sessionState, bool) {
	sessionMu.Lock()
	defer sessionMu.Unlock()
	st := status.Load()
	if st != Running && !(st == Inner && metadataType == C.INNER) {
		return nil, false
	}
	if activeSession == nil {
		activeSession = newSessionState()
	}
	s := activeSession
	s.addTask()
	return s, true
}

// DrainSessions waits for detached TCP/UDP session dial handlers to finish.
func DrainSessions(timeout time.Duration) bool {
	return drainSessions(timeout)
}

func (t tunnel) DrainSessions(timeout time.Duration) bool {
	return drainSessions(timeout)
}

func drainSessions(timeout time.Duration) bool {
	sessionMu.Lock()
	sessions := append([]*sessionState(nil), drainingSessions...)
	sessionMu.Unlock()
	if len(sessions) == 0 {
		return true
	}

	var timer *time.Timer
	var timeoutCh <-chan time.Time
	if timeout > 0 {
		timer = time.NewTimer(timeout)
		defer timer.Stop()
		timeoutCh = timer.C
	}
	for _, s := range sessions {
		if timeout <= 0 {
			if !s.isDone() {
				return false
			}
			continue
		}
		select {
		case <-s.done:
		case <-timeoutCh:
			return false
		}
	}

	sessionMu.Lock()
	n := 0
	for _, s := range drainingSessions {
		if !s.isDone() {
			drainingSessions[n] = s
			n++
		}
	}
	for i := n; i < len(drainingSessions); i++ {
		drainingSessions[i] = nil
	}
	drainingSessions = drainingSessions[:n]
	sessionMu.Unlock()
	return true
}

var activeSenders sync.Map // map[string]C.PacketSender

func closeActiveSenders() {
	activeSenders.Range(func(key, value any) bool {
		if s, ok := value.(C.PacketSender); ok && s != nil {
			s.Close()
		}
		activeSenders.CompareAndDelete(key, value)
		if natKey, ok := key.(string); ok {
			if sender, ok := value.(C.PacketSender); ok {
				natTable.CompareAndDelete(natKey, sender)
			}
		}
		return true
	})
}

func Status() TunnelStatus {
	return status.Load()
}

func SetSniffing(b bool) {
	configMux.Lock()
	if snifferDispatcher.Enable() {
		sniffingEnable = b
	}
	configMux.Unlock()
}

func IsSniffing() bool {
	configMux.RLock()
	enabled := sniffingEnable
	configMux.RUnlock()
	return enabled
}

func currentSniffer() *sniffer.Dispatcher {
	configMux.RLock()
	enabled := sniffingEnable
	sd := snifferDispatcher
	configMux.RUnlock()
	if !enabled || !sd.Enable() {
		return nil
	}
	return sd
}

// TCPIn return fan-in queue
// Deprecated: using Tunnel instead
func TCPIn() chan<- C.ConnContext {
	tcpInOnce.Do(func() {
		tcpQueue = make(chan C.ConnContext, queueCapacity)
		go func() {
			for connCtx := range tcpQueue {
				go handleTCPConn(connCtx)
			}
		}()
	})
	return tcpQueue
}

// UDPIn return fan-in udp queue
// Deprecated: using Tunnel instead
func UDPIn() chan<- C.PacketAdapter {
	udpInOnce.Do(func() {
		udpQueue = make(chan C.PacketAdapter, queueCapacity)
		go func() {
			for packet := range udpQueue {
				Tunnel.HandleUDPPacket(packet, packet.Metadata())
			}
		}()
	})
	return udpQueue
}

// NatTable return nat table
func NatTable() C.NatTable {
	return natTable
}

// Rules return all rules
func Rules() []C.Rule {
	configMux.RLock()
	r := rules
	configMux.RUnlock()
	return r
}

func Listeners() map[string]C.InboundListener {
	configMux.RLock()
	l := listeners
	configMux.RUnlock()
	return l
}

// UpdateRules handle update rules
func UpdateRules(newRules []C.Rule, newSubRule map[string][]C.Rule, rp map[string]P.RuleProvider) {
	configMux.Lock()
	rules = newRules
	ruleProviders = rp
	subRules = newSubRule
	configMux.Unlock()
}

// Proxies return all proxies
func Proxies() map[string]C.Proxy {
	configMux.RLock()
	p := proxies
	configMux.RUnlock()
	return p
}

// Providers return all compatible providers
func Providers() map[string]P.ProxyProvider {
	configMux.RLock()
	p := providers
	configMux.RUnlock()
	return p
}

// RuleProviders return all loaded rule providers
func RuleProviders() map[string]P.RuleProvider {
	configMux.RLock()
	rp := ruleProviders
	configMux.RUnlock()
	return rp
}

// UpdateProxies handle update proxies
func UpdateProxies(newProxies map[string]C.Proxy, newProviders map[string]P.ProxyProvider) {
	configMux.Lock()
	proxies = newProxies
	providers = newProviders
	configMux.Unlock()
}

func UpdateListeners(newListeners map[string]C.InboundListener) {
	configMux.Lock()
	defer configMux.Unlock()
	listeners = newListeners
}

func UpdateSniffer(dispatcher *sniffer.Dispatcher) {
	configMux.Lock()
	snifferDispatcher = dispatcher
	sniffingEnable = dispatcher.Enable()
	configMux.Unlock()
}

// Mode return current mode
func Mode() TunnelMode {
	return mode.Load()
}

// SetMode change the mode of tunnel
func SetMode(m TunnelMode) {
	mode.Store(m)
}

func FindProcessMode() process.FindProcessMode {
	return findProcessMode.Load()
}

// SetFindProcessMode replace SetAlwaysFindProcess
// always find process info if legacyAlways = true or mode.Always() = true, may be increase many memory
func SetFindProcessMode(mode process.FindProcessMode) {
	findProcessMode.Store(mode)
}

func isHandle(t C.Type) bool {
	status := status.Load()
	return status == Running || (status == Inner && t == C.INNER)
}

func fixMetadata(metadata *C.Metadata) {
	// first unmap dstIP
	metadata.DstIP = metadata.DstIP.Unmap()
	// handle IP string on host
	if ip, err := netip.ParseAddr(metadata.Host); err == nil {
		metadata.DstIP = ip.Unmap()
		metadata.Host = ""
	}
}

func needLookupIP(metadata *C.Metadata) bool {
	return resolver.MappingEnabled() && metadata.Host == "" && metadata.DstIP.IsValid()
}

func preHandleMetadata(metadata *C.Metadata) error {
	// preprocess enhanced-mode metadata
	if needLookupIP(metadata) {
		host, exist := resolver.FindHostByIP(metadata.DstIP)
		if exist {
			metadata.Host = host
			metadata.DNSMode = C.DNSMapping
			if resolver.IsFakeIP(metadata.DstIP) {
				// only clear dstIP if it is confirmed to be a fake IP
				metadata.DstIP = netip.Addr{}
				metadata.DNSMode = C.DNSFakeIP
			} else if node, ok := resolver.DefaultHosts.Search(host, false); ok {
				// redir-host should lookup the hosts
				metadata.DstIP, _ = node.RandIP()
			} else if node != nil && node.IsDomain {
				metadata.Host = node.Domain
			}
		} else if resolver.IsFakeIP(metadata.DstIP) {
			return fmt.Errorf("fake DNS record %s missing", metadata.DstIP)
		}
	} else if node, ok := resolver.DefaultHosts.Search(metadata.Host, true); ok {
		// try use domain mapping
		metadata.Host = node.Domain
	}

	return nil
}

func resolveMetadata(metadata *C.Metadata) (proxy C.Proxy, rule C.Rule, err error) {
	return resolveMetadataWithContext(context.Background(), metadata)
}

func resolveMetadataWithContext(sessionCtx context.Context, metadata *C.Metadata) (proxy C.Proxy, rule C.Rule, err error) {
	if sessionCtx == nil {
		sessionCtx = context.Background()
	}
	if err = sessionCtx.Err(); err != nil {
		return nil, nil, err
	}
	if metadata.SpecialProxy != "" {
		var exist bool
		proxy, exist = Proxies()[metadata.SpecialProxy]
		if !exist {
			err = fmt.Errorf("proxy %s not found", metadata.SpecialProxy)
		}
		return
	}
	var (
		resolved             bool
		attemptProcessLookup = metadata.Type != C.INNER
	)

	if node, ok := resolver.DefaultHosts.Search(metadata.Host, false); ok {
		metadata.DstIP, _ = node.RandIP()
		resolved = true
	}

	helper := C.RuleMatchHelper{
		ResolveIP: func() {
			if !resolved && metadata.Host != "" && !metadata.Resolved() {
				if sessionCtx.Err() != nil {
					resolved = true
					return
				}
				ctx, cancel := context.WithTimeout(sessionCtx, resolver.DefaultDNSTimeout)
				defer cancel()
				ip, err := resolver.ResolveIP(ctx, metadata.Host)
				if err != nil {
					log.Debugln("[DNS] resolve %s error: %s", metadata.Host, err.Error())
				} else {
					log.Debugln("[DNS] %s --> %s", metadata.Host, ip.String())
					metadata.DstIP = ip
				}
				resolved = true
			}
		},
		FindProcess: func() {
			if attemptProcessLookup {
				attemptProcessLookup = false
				if !features.CMFA {
					// normal check for process
					uid, path, err := process.FindProcessName(metadata.NetWork.String(), metadata.SrcIP, int(metadata.SrcPort))
					if err != nil {
						log.Debugln("[Process] find process error for %s: %v", metadata.String(), err)
					} else {
						metadata.Process = filepath.Base(path)
						metadata.ProcessPath = path
						metadata.Uid = uid

						if pkg, err := process.FindPackageName(metadata); err == nil { // for android (not CMFA) package names
							metadata.Process = pkg
						}
					}
				} else {
					// check package names
					pkg, err := process.FindPackageName(metadata)
					if err != nil {
						log.Debugln("[Process] find process error for %s: %v", metadata.String(), err)
					} else {
						metadata.Process = pkg
					}
				}
			}
		},
		CheckPassRule: func(adapterName string) bool {
			adapter, ok := Proxies()[adapterName]
			if !ok {
				return false
			}
			for a := adapter; a != nil; a = a.Unwrap(metadata, false) {
				if a.Type() == C.PassRule {
					return true
				}
			}
			return false
		},
	}

	switch FindProcessMode() {
	case process.FindProcessAlways:
		helper.FindProcess()
		helper.FindProcess = nil
	case process.FindProcessOff:
		helper.FindProcess = nil
	}

	switch mode.Load() {
	case Direct:
		proxy = Proxies()["DIRECT"]
	case Global:
		proxy = Proxies()["GLOBAL"]
	// Rule
	default:
		proxy, rule, err = matchWithContext(sessionCtx, metadata, helper)
	}
	return
}

// processUDP starts a loop to handle udp packet
func processUDP(queue chan C.PacketAdapter) {
	for conn := range queue {
		handleUDPConn(conn)
	}
}

func handleUDPConn(packet C.PacketAdapter) {
	if !isHandle(packet.Metadata().Type) {
		packet.Drop()
		return
	}

	metadata := packet.Metadata()
	if !metadata.Valid() {
		packet.Drop()
		log.Warnln("[Metadata] not valid: %#v", metadata)
		return
	}
	fixMetadata(metadata) // fix some metadata not set via metadata.SetRemoteAddr or metadata.SetRemoteAddress

	if err := preHandleMetadata(metadata.Clone()); err != nil { // precheck without modify metadata
		packet.Drop()
		log.Debugln("[Metadata PreHandle] error: %s", err)
		return
	}

	key := packet.Key()
	sess, inSession := beginDialSession(packet.Metadata().Type)
	if !inSession {
		packet.Drop()
		return
	}
	dialCtx := sess.ctx
	sender, loaded := natTable.GetOrCreate(key, func() C.PacketSender {
		created := newPacketSender()
		if sd := currentSniffer(); sd != nil {
			return sd.UDPSniff(packet, created)
		}
		return created
	})
	if !loaded {
		activeSenders.Store(key, sender)
		dial := func() (C.PacketConn, C.WriteBackProxy, error) {
			originMetadata := metadata  // save origin metadata
			metadata = metadata.Clone() // don't modify PacketAdapter's metadata

			if err := sender.DoSniff(metadata); err != nil {
				log.Warnln("[UDP] DoSniff error: %s", err.Error())
				return nil, nil, err
			}

			_ = preHandleMetadata(metadata) // error was pre-checked

			proxy, rule, err := resolveMetadataWithContext(dialCtx, metadata)
			if err != nil {
				log.Warnln("[UDP] Parse metadata failed: %s", err.Error())
				return nil, nil, err
			}
			if proxy == nil {
				err = errors.New("no matching proxy available")
				log.Warnln("[UDP] Parse metadata failed: %s", err.Error())
				return nil, nil, err
			}

			dialMetadata := metadata.Pure()
			ctx, cancel := context.WithTimeout(dialCtx, C.DefaultUDPTimeout)
			defer cancel()
			rawPc, err := retry(ctx, func(ctx context.Context) (C.PacketConn, error) {
				return proxy.ListenPacketContext(ctx, dialMetadata)
			}, func(err error) {
				logMetadataErr(metadata, rule, proxy, err)
			})
			if err != nil {
				return nil, nil, err
			}
			logMetadata(metadata, rule, rawPc)

			pc := statistic.NewUDPTracker(rawPc, statistic.DefaultManager, metadata, rule, 0, 0, true)
			if dialCtx.Err() != nil {
				_ = pc.Close()
				return nil, nil, dialCtx.Err()
			}

			sender.AddMapping(originMetadata, dialMetadata)
			oAddrPort := dialMetadata.AddrPort()
			writeBackProxy := nat.NewWriteBackProxy(packet)

			sess.addTask()
			go func() {
				defer sess.doneTask()
				handleSessionUDPToLocal(dialCtx, writeBackProxy, pc, sender, key, oAddrPort)
			}()
			return pc, writeBackProxy, nil
		}

		go func() {
			defer sess.doneTask()
			pc, wb, err := dial()
			if err != nil {
				activeSenders.CompareAndDelete(key, sender)
				sender.Close()
				natTable.CompareAndDelete(key, sender)
				return
			}
			if dialCtx.Err() != nil {
				activeSenders.CompareAndDelete(key, sender)
				_ = pc.Close()
				sender.Close()
				natTable.CompareAndDelete(key, sender)
				return
			}
			// Track sender.Process in the session so DrainSessions waits for any
			// in-flight Direct.ResolveUDP / DNS lookup before resolver globals clear.
			sess.addTask()
			go func() {
				defer func() {
					activeSenders.CompareAndDelete(key, sender)
					_ = pc.Close()
					sender.Close()
					sess.doneTask()
				}()
				sender.Process(pc, wb)
			}()
		}()
	} else {
		sess.doneTask()
	}
	sender.Send(packet) // nonblocking
}

func handleSessionUDPToLocal(ctx context.Context, writeBack C.WriteBackProxy, pc C.PacketConn, sender C.PacketSender, key string, oAddrPort netip.AddrPort) {
	defer activeSenders.CompareAndDelete(key, sender)
	done := make(chan struct{})
	defer close(done)
	go func() {
		select {
		case <-ctx.Done():
			_ = pc.Close()
			sender.Close()
		case <-done:
		}
	}()
	handleUDPToLocal(writeBack, pc, sender, key, oAddrPort)
}

func handleTCPConn(connCtx C.ConnContext) {
	sess, ok := beginDialSession(connCtx.Metadata().Type)
	if !ok {
		_ = connCtx.Conn().Close()
		return
	}
	defer sess.doneTask()
	sessionContext := sess.ctx

	defer func(conn net.Conn) {
		_ = conn.Close()
	}(connCtx.Conn())

	metadata := connCtx.Metadata()
	if !metadata.Valid() {
		log.Warnln("[Metadata] not valid: %#v", metadata)
		return
	}
	fixMetadata(metadata) // fix some metadata not set via metadata.SetRemoteAddr or metadata.SetRemoteAddress

	preHandleFailed := false
	if err := preHandleMetadata(metadata); err != nil {
		log.Debugln("[Metadata PreHandle] error: %s", err)
		preHandleFailed = true
	}

	conn := connCtx.Conn()
	conn.ResetPeeked() // reset before sniffer
	if sd := currentSniffer(); sd != nil {
		// Try to sniff a domain when `preHandleMetadata` failed, this is usually
		// caused by a "Fake DNS record missing" error when enhanced-mode is fake-ip.
		if sd.TCPSniff(conn, metadata) {
			// we now have a domain name
			preHandleFailed = false
		}
	}

	// If both trials have failed, we can do nothing but give up
	if preHandleFailed {
		log.Debugln("[Metadata PreHandle] failed to sniff a domain for connection %s --> %s, give up",
			metadata.SourceDetail(), metadata.RemoteAddress())
		return
	}

	peekMutex := sync.Mutex{}
	if !conn.Peeked() {
		peekMutex.Lock()
		go func() {
			defer peekMutex.Unlock()
			_ = conn.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
			_, _ = conn.Peek(1)
			_ = conn.SetReadDeadline(time.Time{})
		}()
	}

	proxy, rule, err := resolveMetadataWithContext(sessionContext, metadata)
	if err != nil {
		log.Warnln("[Metadata] parse failed: %s", err.Error())
		return
	}
	if proxy == nil {
		log.Warnln("[Metadata] parse failed: no matching proxy available")
		return
	}

	dialMetadata := metadata
	if len(metadata.Host) > 0 {
		if node, ok := resolver.DefaultHosts.Search(metadata.Host, false); ok {
			if dstIp, _ := node.RandIP(); !resolver.IsFakeIP(dstIp) {
				dialMetadata.DstIP = dstIp
				dialMetadata.DNSMode = C.DNSHosts
				dialMetadata = dialMetadata.Pure()
			}
		}
	}

	var peekBytes []byte
	var peekLen int

	ctx, cancel := context.WithTimeout(sessionContext, C.DefaultTCPTimeout)
	defer cancel()
	remoteConn, err := retry(ctx, func(ctx context.Context) (remoteConn C.Conn, err error) {
		remoteConn, err = proxy.DialContext(ctx, dialMetadata)
		if err != nil {
			return
		}

		if N.NeedHandshake(remoteConn) {
			defer func() {
				if err != nil {
					_ = remoteConn.Close()
					for _, chain := range remoteConn.Chains() {
						if chain == "REJECT" {
							err = nil
							return
						}
					}
					remoteConn = nil
				}
			}()
			peekMutex.Lock()
			defer peekMutex.Unlock()
			peekBytes, _ = conn.Peek(conn.Buffered())
			_, err = remoteConn.Write(peekBytes)
			if err != nil {
				return
			}
			if peekLen = len(peekBytes); peekLen > 0 {
				_, _ = conn.Discard(peekLen)
			}
		}
		return
	}, func(err error) {
		logMetadataErr(metadata, rule, proxy, err)
	})
	if err != nil {
		return
	}
	logMetadata(metadata, rule, remoteConn)

	remoteConn = statistic.NewTCPTracker(remoteConn, statistic.DefaultManager, metadata, rule, int64(peekLen), 0, true)
	defer func(remoteConn C.Conn) {
		_ = remoteConn.Close()
	}(remoteConn)

	_ = conn.SetReadDeadline(time.Now()) // stop unfinished peek
	peekMutex.Lock()
	defer peekMutex.Unlock()
	_ = conn.SetReadDeadline(time.Time{}) // reset
	handleSocket(conn, remoteConn)
}

func logMetadataErr(metadata *C.Metadata, rule C.Rule, proxy C.ProxyAdapter, err error) {
	if rule == nil {
		log.Warnln("[%s] dial %s %s --> %s error: %s", strings.ToUpper(metadata.NetWork.String()), proxy.Name(), metadata.SourceDetail(), metadata.RemoteAddress(), err.Error())
	} else {
		log.Warnln("[%s] dial %s (match %s/%s) %s --> %s error: %s", strings.ToUpper(metadata.NetWork.String()), proxy.Name(), rule.RuleType().String(), rule.Payload(), metadata.SourceDetail(), metadata.RemoteAddress(), err.Error())
	}
}

func logMetadata(metadata *C.Metadata, rule C.Rule, remoteConn C.Connection) {
	switch {
	case metadata.SpecialProxy != "":
		log.Infoln("[%s] %s --> %s using %s", strings.ToUpper(metadata.NetWork.String()), metadata.SourceDetail(), metadata.RemoteAddress(), remoteConn.Chains().String())
	case rule != nil:
		if rule.Payload() != "" {
			log.Infoln("[%s] %s --> %s match %s using %s", strings.ToUpper(metadata.NetWork.String()), metadata.SourceDetail(), metadata.RemoteAddress(), fmt.Sprintf("%s(%s)", rule.RuleType().String(), rule.Payload()), remoteConn.Chains().String())
		} else {
			log.Infoln("[%s] %s --> %s match %s using %s", strings.ToUpper(metadata.NetWork.String()), metadata.SourceDetail(), metadata.RemoteAddress(), rule.RuleType().String(), remoteConn.Chains().String())
		}
	case mode.Load() == Global:
		log.Infoln("[%s] %s --> %s using GLOBAL", strings.ToUpper(metadata.NetWork.String()), metadata.SourceDetail(), metadata.RemoteAddress())
	case mode.Load() == Direct:
		log.Infoln("[%s] %s --> %s using DIRECT", strings.ToUpper(metadata.NetWork.String()), metadata.SourceDetail(), metadata.RemoteAddress())
	default:
		log.Infoln("[%s] %s --> %s doesn't match any rule using %s", strings.ToUpper(metadata.NetWork.String()), metadata.SourceDetail(), metadata.RemoteAddress(), remoteConn.Chains().String())
	}
}

func match(metadata *C.Metadata, helper C.RuleMatchHelper) (C.Proxy, C.Rule, error) {
	return matchWithContext(context.Background(), metadata, helper)
}

func matchWithContext(sessionCtx context.Context, metadata *C.Metadata, helper C.RuleMatchHelper) (C.Proxy, C.Rule, error) {
	// Snapshot immutable rule/proxy table references under RLock so blocking
	// helpers (ResolveIP, FindProcess, rematchProxy.DialContext) never stall
	// UpdateProxies/UpdateRules during shutdown.
	configMux.RLock()
	curRules := rules
	curSubRules := subRules
	curProxies := proxies
	configMux.RUnlock()

	var rematchChain []string
	for {
		if err := sessionCtx.Err(); err != nil {
			return nil, nil, err
		}
		var rematchProxy C.Proxy
		var rematchRule C.Rule
		ruleList := curRules
		if sr, ok := curSubRules[metadata.SpecialRules]; ok {
			log.Debugln("[Rule] use %s rules", metadata.SpecialRules)
			ruleList = sr
		} else {
			log.Debugln("[Rule] use default rules")
		}
	GetRules:
		for _, rule := range ruleList {
			if err := sessionCtx.Err(); err != nil {
				return nil, nil, err
			}
			if matched, ada := rule.Match(metadata, helper); matched {
				adapter, ok := curProxies[ada]
				if !ok {
					continue
				}

				// parse multi-layer nesting
				for adapter := adapter; adapter != nil; adapter = adapter.Unwrap(metadata, false) {
					if adapter.Type() == C.Pass {
						log.Debugln("%s match Pass rule", adapter.Name())
						continue GetRules
					}
					if adapter.Type() == C.Rematch {
						log.Debugln("%s match Rematch rule", adapter.Name())
						rematchProxy = adapter
						rematchRule = rule
						break GetRules
					}
				}

				if metadata.NetWork == C.UDP && !adapter.SupportUDP() {
					log.Debugln("%s UDP is not supported", adapter.Name())
					continue
				}

				return adapter, rule, nil
			}
		}
		if rematchProxy != nil {
			if slices.Contains(rematchChain, rematchProxy.Name()) {
				log.Warnln("[Rule] rematch cycle detected on %s", rematchProxy.Name())
				return rematchProxy, rematchRule, nil
			}
			rematchChain = append(rematchChain, rematchProxy.Name())
			conn, err := rematchProxy.DialContext(sessionCtx, metadata) // not a real connection, just for metadata update
			if conn != nil {
				_ = conn.Close()
			}
			if err != nil {
				log.Warnln("[Rule] rematch proxy %s failed to update metadata: %s", rematchProxy.Name(), err)
				return rematchProxy, rematchRule, nil
			}
			log.Debugln("[Rule] rematch proxy %s update metadata to rematch-name=%q sub-rule=%q", rematchProxy.Name(), metadata.InName, metadata.SpecialRules)
			continue
		}
		return curProxies["DIRECT"], nil, nil
	}
}

func getRules(metadata *C.Metadata) []C.Rule {
	if sr, ok := subRules[metadata.SpecialRules]; ok {
		log.Debugln("[Rule] use %s rules", metadata.SpecialRules)
		return sr
	} else {
		log.Debugln("[Rule] use default rules")
		return rules
	}
}

func shouldStopRetry(err error) bool {
	if errors.Is(err, resolver.ErrIPNotFound) {
		return true
	}
	if errors.Is(err, resolver.ErrIPVersion) {
		return true
	}
	if errors.Is(err, resolver.ErrIPv6Disabled) {
		return true
	}
	if errors.Is(err, loopback.ErrReject) {
		return true
	}
	return false
}

func retry[T any](ctx context.Context, ft func(context.Context) (T, error), fe func(err error)) (t T, err error) {
	s := slowdown.New()
	for i := 0; i < 10; i++ {
		t, err = ft(ctx)
		if err != nil {
			if fe != nil {
				fe(err)
			}
			if shouldStopRetry(err) {
				return
			}
			if s.Wait(ctx) == nil {
				continue
			} else {
				return
			}
		} else {
			break
		}
	}
	return
}
