package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/netip"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"time"

	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/common/utils"
	"github.com/metacubex/mihomo/common/yaml"
	"github.com/metacubex/mihomo/component/profile/cachefile"
	"github.com/metacubex/mihomo/component/resolver"
	"github.com/metacubex/mihomo/component/sniffer"
	"github.com/metacubex/mihomo/config"
	constant "github.com/metacubex/mihomo/constant"
	provider "github.com/metacubex/mihomo/constant/provider"
	"github.com/metacubex/mihomo/dns"
	"github.com/metacubex/mihomo/hub"
	"github.com/metacubex/mihomo/hub/executor"
	"github.com/metacubex/mihomo/hub/route"
	"github.com/metacubex/mihomo/listener"
	listenerconfig "github.com/metacubex/mihomo/listener/config"
	"github.com/metacubex/mihomo/listener/inner"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/ntp/ntp"
	"github.com/metacubex/mihomo/tunnel"
	"github.com/metacubex/mihomo/tunnel/statistic"
	tun "github.com/metacubex/sing-tun"
)

var core = struct {
	sync.Mutex
	running         bool
	lastErr         string
	groupOrder      []string
	effective       map[string]any
	pendingTun      *listenerconfig.Tun
	controllerAddrs []string
}{}

var delayState = struct {
	mu     sync.Mutex
	ctx    context.Context
	cancel context.CancelFunc
	wg     sync.WaitGroup
}{}

func startDelaySession() {
	delayState.mu.Lock()
	if delayState.cancel != nil {
		delayState.cancel()
	}
	delayState.ctx, delayState.cancel = context.WithCancel(context.Background())
	delayState.mu.Unlock()
}

func stopAndDrainDelaySession() {
	delayState.mu.Lock()
	cancel := delayState.cancel
	delayState.ctx = nil
	delayState.cancel = nil
	delayState.mu.Unlock()
	if cancel != nil {
		cancel()
	}
	delayState.wg.Wait()
}

// bridgeRevision identifies the compiled bridge in exported diagnostics; bump
// it whenever the native side changes so a log proves which build produced it.
const bridgeRevision = "2026-12-28.1"

// Prepare the complete VPN configuration before Android installs catch-all routes.
const deferredTunFD = -2

// MihomoStart initializes the Alpha core in-process. The Android app owns the
// VPN interface and passes its already-open descriptor to Mihomo's TUN inbound.
//
//export MihomoStart
func MihomoStart(configText *C.char, homeDir *C.char, tunFD C.int, dnsOverride *C.char, overridesJson *C.char) C.int {
	core.Lock()
	defer core.Unlock()

	if core.running {
		shutdownCore()
		core.running = false
	}

	order, err := start(C.GoString(configText), C.GoString(homeDir), int(tunFD), C.GoString(dnsOverride), C.GoString(overridesJson))
	if err != nil {
		shutdownCore()
		core.lastErr = err.Error()
		core.groupOrder = nil
		coreLog.close()
		return 1
	}

	core.lastErr = ""
	core.groupOrder = order
	core.running = true
	return 0
}

// MihomoStop closes listeners before Android closes its ParcelFileDescriptor.
//
//export MihomoStop
func MihomoStop() {
	core.Lock()
	defer core.Unlock()
	started := time.Now()
	log.Infoln("[Stop] closing traffic sampler and listeners")
	shutdownCore()
	core.running = false
	log.Infoln("[Stop] done elapsedMs=%d", time.Since(started).Milliseconds())
	coreLog.close()
}

// MihomoAttachTun adopts a descriptor only after providers, DNS and routing are ready.
//
//export MihomoAttachTun
func MihomoAttachTun(fd C.int) C.int {
	core.Lock()
	defer core.Unlock()
	if err := attachTun(int(fd)); err != nil {
		core.lastErr = err.Error()
		shutdownCore()
		core.running = false
		coreLog.close()
		return 1
	}
	return 0
}

func attachTun(fd int) error {
	if !core.running || core.pendingTun == nil || fd < 0 {
		return errors.New("VPN core is not prepared for a TUN descriptor")
	}
	started := time.Now()
	conf := *core.pendingTun
	core.pendingTun = nil
	conf.FileDescriptor = fd
	listener.ReCreateTun(conf, tunnel.Tunnel)
	if !listener.LastTunConf.Enable {
		log.Errorln("[TUN] listener failed to start fd=%d elapsedMs=%d", fd, time.Since(started).Milliseconds())
		return errors.New("TUN listener failed to start, see the core log")
	}
	log.Infoln("[TUN] attached fd=%d mtu=%d stack=%s elapsedMs=%d", fd, conf.MTU, conf.Stack, time.Since(started).Milliseconds())
	return nil
}

const proxyCloseTimeout = 500 * time.Millisecond

// Upstream Shutdown is intended for process exit and only cleans up TUN.
// An embedded core must also suspend admission, close providers and proxies,
// release listeners and DNS transports, and tear down live connections.
func shutdownCore() {
	started := time.Now()

	// Stop admitting new TCP/UDP/inner connections before tearing anything down.
	tunnel.OnSuspend()
	inner.New(nil)
	core.pendingTun = nil
	core.effective = nil
	stopTrafficSampler()
	stopAndDrainDelaySession()

	// Snapshot active providers, rule providers, and proxies before clearing
	// tunnel state. Closing providers first cancels health-check and fetcher
	// contexts immediately so no background dials start during teardown.
	proxyMap := tunnel.Proxies()
	proxyProviders := collectUniqueProxyProviders(tunnel.Providers(), proxyMap)
	ruleProviders := tunnel.RuleProviders()
	proxiesToClose := collectUniqueProxies(proxyMap, proxyProviders)
	closedProviders := closeProviders(proxyProviders, ruleProviders)

	// ReCreateServer is the route package's public reload entry point: with an
	// empty config it closes every previously started HTTP, TLS, unix and pipe
	// controller listener. Wait for configured TCP endpoints to stop accepting
	// so MihomoStop's caller observes a closed port before Android tears down.
	controllerAddrs := append([]string(nil), core.controllerAddrs...)
	core.controllerAddrs = nil
	route.ReCreateServer(&route.Config{})
	waitForControllerClose(controllerAddrs)
	listener.ReCreateHTTP(0, tunnel.Tunnel)
	listener.ReCreateSocks(0, tunnel.Tunnel)
	listener.ReCreateRedir(0, tunnel.Tunnel)
	listener.ReCreateTProxy(0, tunnel.Tunnel)
	listener.ReCreateMixed(0, tunnel.Tunnel)
	listener.ReCreateShadowSocks("", tunnel.Tunnel)
	listener.ReCreateVmess("", tunnel.Tunnel)
	listener.ReCreateTuic(listenerconfig.TuicServer{}, tunnel.Tunnel)
	listener.PatchTunnel(nil, tunnel.Tunnel)
	listener.PatchInboundListeners(nil, tunnel.Tunnel, true)
	tunnel.UpdateListeners(nil)
	dns.ReCreateServer("", nil, nil)
	// Cleanup closes the device but retains LastTunConf. Android may reuse the
	// same fd on reconnect, causing ReCreateTun to skip opening the new device.
	listener.ReCreateTun(listenerconfig.Tun{}, tunnel.Tunnel)
	ntp.ReCreateNTPService("", 0, "", nil, false)

	// Close live connections right after listeners/providers stop so active
	// TCP relays and UDP NAT sessions unwind before proxy transports close.
	closedConns := closeTrackedConnections()

	// Abort and drain in-flight session dials (OnSuspend cancelled their root
	// context in patched builds) before routing tables and resolver globals are
	// cleared underneath them.
	closedConns += drainInflightDials()

	// Close outbound proxy adapters (e.g. gRPC, SingMux, QUIC, WireGuard) so
	// pooled sockets do not linger until GC finalizers run.
	closeProxies(proxiesToClose)

	// Clear tunnel routing tables so no stale references remain across runs.
	tunnel.UpdateProxies(nil, nil)
	tunnel.UpdateRules(nil, nil, nil)
	tunnel.UpdateSniffer(&sniffer.Dispatcher{})

	// Run upstream shutdown while DefaultHostMapper is still populated so
	// StoreFakePoolState() persists fake-IP mappings before we clear resolvers.
	executor.Shutdown()

	// Synchronously reset DNS transports/caches and clear all resolver globals.
	resetAndClearResolvers()

	// Final sweep for any connection whose dial finished during teardown.
	closedConns += closeTrackedConnections()

	log.Infoln("[Stop] closed connections=%d providers=%d elapsedMs=%d",
		closedConns, closedProviders, time.Since(started).Milliseconds())
}

func isNilInterfaceValue(v any) bool {
	if v == nil {
		return true
	}
	rv := reflect.ValueOf(v)
	switch rv.Kind() {
	case reflect.Pointer, reflect.Interface, reflect.Map, reflect.Slice, reflect.Chan, reflect.Func:
		return rv.IsNil()
	default:
		return false
	}
}

func collectUniqueProxyProviders(
	providerMap map[string]provider.ProxyProvider,
	proxyMap map[string]constant.Proxy,
) []provider.ProxyProvider {
	type providerHolder interface {
		Providers() []provider.ProxyProvider
	}
	var result []provider.ProxyProvider
	seenPtrs := make(map[uintptr]struct{}, len(providerMap))
	add := func(pd provider.ProxyProvider) {
		if isNilInterfaceValue(pd) {
			return
		}
		rv := reflect.ValueOf(pd)
		if rv.Kind() == reflect.Pointer {
			ptr := rv.Pointer()
			if _, ok := seenPtrs[ptr]; ok {
				return
			}
			seenPtrs[ptr] = struct{}{}
		}
		result = append(result, pd)
	}
	for _, pd := range providerMap {
		add(pd)
	}
	for _, p := range proxyMap {
		if isNilInterfaceValue(p) {
			continue
		}
		if holder, ok := p.Adapter().(providerHolder); ok {
			for _, pd := range holder.Providers() {
				add(pd)
			}
		}
	}
	return result
}

func collectUniqueProxies(
	proxyMap map[string]constant.Proxy,
	providers []provider.ProxyProvider,
) []constant.Proxy {
	var result []constant.Proxy
	seenPtrs := make(map[uintptr]struct{}, len(proxyMap))
	add := func(p constant.Proxy) {
		if isNilInterfaceValue(p) {
			return
		}
		rv := reflect.ValueOf(p)
		if rv.Kind() == reflect.Pointer {
			ptr := rv.Pointer()
			if _, ok := seenPtrs[ptr]; ok {
				return
			}
			seenPtrs[ptr] = struct{}{}
		}
		result = append(result, p)
	}
	for _, p := range proxyMap {
		add(p)
	}
	for _, pd := range providers {
		if isNilInterfaceValue(pd) {
			continue
		}
		for _, p := range pd.Proxies() {
			add(p)
		}
	}
	return result
}

func closeProviders(
	proxyProviders []provider.ProxyProvider,
	ruleProviders map[string]provider.RuleProvider,
) int {
	closed := 0
	for _, pd := range proxyProviders {
		if closer, ok := pd.(io.Closer); ok {
			_ = closer.Close()
			closed++
		}
	}
	seenRulePtrs := make(map[uintptr]struct{}, len(ruleProviders))
	for _, rp := range ruleProviders {
		if isNilInterfaceValue(rp) {
			continue
		}
		rv := reflect.ValueOf(rp)
		if rv.Kind() == reflect.Pointer {
			ptr := rv.Pointer()
			if _, ok := seenRulePtrs[ptr]; ok {
				continue
			}
			seenRulePtrs[ptr] = struct{}{}
		}
		if closer, ok := rp.(io.Closer); ok {
			_ = closer.Close()
			closed++
		}
	}
	return closed
}

func closeProxies(proxies []constant.Proxy) {
	if len(proxies) == 0 {
		return
	}
	var wg sync.WaitGroup
	for _, proxy := range proxies {
		if isNilInterfaceValue(proxy) {
			continue
		}
		wg.Add(1)
		go func(p constant.Proxy) {
			defer wg.Done()
			_ = p.Close()
		}(proxy)
	}
	done := make(chan struct{})
	go func() {
		wg.Wait()
		close(done)
	}()
	timer := time.NewTimer(proxyCloseTimeout)
	defer timer.Stop()
	select {
	case <-done:
	case <-timer.C:
		log.Warnln("[Stop] timed out waiting for %d proxies to close", len(proxies))
	}
}

func closeTrackedConnections() int {
	closed := 0
	statistic.DefaultManager.Range(func(tracker statistic.Tracker) bool {
		if tracker != nil {
			_ = tracker.Close()
			closed++
		}
		return true
	})
	return closed
}

// drainInflightDials closes any connections that completed dialing during
// teardown and waits (bounded) for in-flight TCP/UDP session handlers to exit
// before tunnel tables and resolver globals are torn down.
func drainInflightDials() int {
	const drainTimeout = 2 * time.Second
	deadline := time.Now().Add(drainTimeout)
	closed := 0
	for {
		closed += closeTrackedConnections()
		if closer, ok := any(tunnel.Tunnel).(interface{ DrainSessions(time.Duration) bool }); ok {
			remaining := time.Until(deadline)
			if remaining <= 0 {
				break
			}
			if closer.DrainSessions(remaining) {
				break
			}
		} else {
			break
		}
	}
	closed += closeTrackedConnections()
	return closed
}

func resetAndClearResolvers() {
	defaultResolver := resolver.DefaultResolver
	proxyResolver := resolver.ProxyServerHostResolver
	directResolver := resolver.DirectHostResolver

	type shutdownable interface{ Shutdown() }
	var composite *dns.Resolvers
	if rs, ok := defaultResolver.(dns.Resolvers); ok {
		composite = &rs
	}
	shutdown := func(r resolver.Resolver) {
		if s, ok := r.(shutdownable); ok {
			s.Shutdown()
		}
	}
	// Cancel and drain background DNS fetches before clearing global resolver
	// references so in-flight batchExchange/dialer lookups cannot race on nil writes.
	if !isNilInterfaceValue(defaultResolver) {
		shutdown(defaultResolver)
	}
	if !isNilInterfaceValue(proxyResolver) && proxyResolver != defaultResolver &&
		(composite == nil || (proxyResolver != composite.ProxyResolver && proxyResolver != composite.Resolver)) {
		shutdown(proxyResolver)
	}
	if !isNilInterfaceValue(directResolver) && directResolver != defaultResolver && directResolver != proxyResolver &&
		(composite == nil || (directResolver != composite.DirectResolver && directResolver != composite.Resolver)) {
		shutdown(directResolver)
	}

	resolver.DefaultResolver = nil
	resolver.DefaultHostMapper = nil
	resolver.DefaultService = nil
	resolver.ProxyServerHostResolver = nil
	resolver.DirectHostResolver = nil

	if !isNilInterfaceValue(defaultResolver) {
		defaultResolver.ResetConnection()
		defaultResolver.ClearCache()
	}
	if !isNilInterfaceValue(proxyResolver) && proxyResolver != defaultResolver &&
		(composite == nil || (proxyResolver != composite.ProxyResolver && proxyResolver != composite.Resolver)) {
		proxyResolver.ResetConnection()
		proxyResolver.ClearCache()
	}
	if !isNilInterfaceValue(directResolver) && directResolver != defaultResolver && directResolver != proxyResolver &&
		(composite == nil || (directResolver != composite.DirectResolver && directResolver != composite.Resolver)) {
		directResolver.ResetConnection()
		directResolver.ClearCache()
	}
}

func waitForControllerClose(addrs []string) {
	if len(addrs) == 0 {
		return
	}
	deadline := time.Now().Add(2 * time.Second)
	for {
		allClosed := true
		for _, addr := range addrs {
			conn, err := net.DialTimeout("tcp", addr, 50*time.Millisecond)
			if err == nil {
				conn.Close()
				allClosed = false
			}
		}
		if allClosed || time.Now().After(deadline) {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
}

// MihomoLastError returns the latest startup/configuration failure.
//
//export MihomoLastError
func MihomoLastError() *C.char {
	core.Lock()
	defer core.Unlock()
	return C.CString(core.lastErr)
}

// MihomoVersion exposes the bundled core version for user-agent and diagnostics.
//
//export MihomoVersion
func MihomoVersion() *C.char {
	return C.CString("v" + constant.Version)
}

// MihomoTraffic exposes the core's traffic accounting without requiring an
// HTTP controller to be enabled in a user configuration. The session fields
// count from the moment this core was started, which is what the app shows for
// the current connection; the totals keep growing for the life of the process.
//
//export MihomoTraffic
func MihomoTraffic() *C.char {
	uplink, downlink := statistic.DefaultManager.Now()
	uploadTotal, downloadTotal := statistic.DefaultManager.Total()
	uploadSession, downloadSession := trafficSession()
	payload, _ := json.Marshal(struct {
		Upload          int64 `json:"upload"`
		Download        int64 `json:"download"`
		UploadTotal     int64 `json:"uploadTotal"`
		DownloadTotal   int64 `json:"downloadTotal"`
		UploadSession   int64 `json:"uploadSession"`
		DownloadSession int64 `json:"downloadSession"`
	}{uplink, downlink, uploadTotal, downloadTotal, uploadSession, downloadSession})
	return C.CString(string(payload))
}

// MihomoTrafficByProxy reports the traffic each node and proxy group carried
// during this session, including the groups a connection was routed through, as
// a JSON object keyed by proxy name. Returns "{}" when the core is stopped.
//
//export MihomoTrafficByProxy
func MihomoTrafficByProxy() *C.char {
	return C.CString(trafficByProxy())
}

// MihomoConnections mirrors GET /connections: every connection the core is
// currently carrying, with its source, destination, matched rule, proxy chain
// and byte counters. The app shows this as a live list without having to open a
// controller port. Returns "{}" when the core is stopped.
//
//export MihomoConnections
func MihomoConnections() *C.char {
	payload, err := json.Marshal(statistic.DefaultManager.Snapshot())
	if err != nil {
		return C.CString("{}")
	}
	return C.CString(string(payload))
}

// MihomoCloseConnections drops every live connection, mirroring
// DELETE /connections. Returns 0 on success.
//
//export MihomoCloseConnections
func MihomoCloseConnections() C.int {
	statistic.DefaultManager.Range(func(tracker statistic.Tracker) bool {
		_ = tracker.Close()
		return true
	})
	return 0
}

// MihomoCloseConnection drops one connection by its id, mirroring
// DELETE /connections/{id}. Returns 0 when the connection was found.
//
//export MihomoCloseConnection
func MihomoCloseConnection(id *C.char) C.int {
	tracker := statistic.DefaultManager.Get(C.GoString(id))
	if tracker == nil {
		return 1
	}
	if err := tracker.Close(); err != nil {
		return 1
	}
	return 0
}

// MihomoSetTimezoneOffset sets the fixed UTC offset in seconds used when
// formatting persisted core.log timestamps. On Android CGO builds Go's
// time.Local lacks tzdata and defaults to UTC; passing the device's current
// offset keeps core.log timestamps aligned with logcat's local wall clock.
//
//export MihomoSetTimezoneOffset
func MihomoSetTimezoneOffset(offsetSeconds C.int) {
	setCoreLogTimezoneOffset(int(offsetSeconds))
}

// MihomoProxies mirrors the RESTful controller's GET /proxies, returning every
// proxy and group as JSON so the app can render a node list without opening a
// controller port. Returns {"proxies": {...}} or an empty string on failure.
//
//export MihomoProxies
func MihomoProxies() *C.char {
	return C.CString(proxiesJSON())
}

func snapshotProxies() map[string]constant.Proxy {
	core.Lock()
	proxies := tunnel.Proxies()
	core.Unlock()
	return proxies
}

func snapshotRules() []constant.Rule {
	core.Lock()
	rules := tunnel.Rules()
	core.Unlock()
	return rules
}

func proxiesJSON() string {
	proxies := snapshotProxies()
	if proxies == nil {
		proxies = map[string]constant.Proxy{}
	}
	payload, err := json.Marshal(map[string]any{
		"proxies": proxies,
	})
	if err != nil {
		return ""
	}
	return string(payload)
}

// MihomoSelectProxy points a selector group at one of its members, mirroring
// PUT /proxies/{group}. An empty name clears a pinned node on auto groups
// (url-test/fallback), returning them to automatic selection. Returns 0 on
// success, 1 on failure (see MihomoLastError).
//
//export MihomoSelectProxy
func MihomoSelectProxy(groupName *C.char, proxyName *C.char) C.int {
	if err := selectProxy(C.GoString(groupName), C.GoString(proxyName)); err != nil {
		return 1
	}
	return 0
}

func selectProxy(group, name string) error {
	core.Lock()
	proxy, exist := tunnel.Proxies()[group]
	if !exist {
		err := errors.New("unknown proxy group: " + group)
		core.lastErr = err.Error()
		core.Unlock()
		return err
	}
	selector, ok := proxy.Adapter().(outboundgroup.SelectAble)
	if !ok {
		err := errors.New(group + " is not a selector")
		core.lastErr = err.Error()
		core.Unlock()
		return err
	}
	core.Unlock()

	if name == "" {
		selector.ForceSet("")
		cachefile.Cache().SetSelected(group, "")
		core.Lock()
		core.lastErr = ""
		core.Unlock()
		return nil
	}
	if err := selector.Set(name); err != nil {
		core.Lock()
		core.lastErr = err.Error()
		core.Unlock()
		return err
	}
	cachefile.Cache().SetSelected(group, name)
	core.Lock()
	core.lastErr = ""
	core.Unlock()
	return nil
}

// MihomoGroupOrder returns the proxy-group names in the order the running
// configuration declared them, as a JSON array. The REST proxies map is
// alphabetical, so the app uses this to render groups like the config author
// intended. Returns "[]" before the first start or for group-less configs.
//
//export MihomoGroupOrder
func MihomoGroupOrder() *C.char {
	core.Lock()
	defer core.Unlock()
	order, _ := json.Marshal(core.groupOrder)
	return C.CString(string(order))
}

// MihomoSetMode switches the routing mode of the running core without a
// restart, mirroring the controller's PATCH /configs. "global" sends every
// connection to the GLOBAL selector (its members are all nodes and all proxy
// groups, so an exit can be a node or a whole group), "direct" stops proxying
// altogether and "rule" restores rule matching. Returns 0 on success, 1 on
// failure.
//
// It deliberately takes no core lock: the app switches modes from a tap, and a
// tap that lands while the core is still starting must not wait for it. A mode
// set while the core is stopped is harmlessly overwritten by the next start,
// which applies the configuration's own mode.
//
//export MihomoSetMode
func MihomoSetMode(mode *C.char) C.int {
	if err := setMode(C.GoString(mode)); err != nil {
		return 1
	}
	return 0
}

func setMode(mode string) error {
	var parsed tunnel.TunnelMode
	if err := parsed.UnmarshalText([]byte(strings.TrimSpace(mode))); err != nil {
		log.Warnln("[Mode] rejected: %s", err.Error())
		return err
	}
	tunnel.SetMode(parsed)
	return nil
}

// MihomoRuntimeInfo reports the effective core configuration and build facts
// (stack, MTU, DNS mode, whether gVisor is compiled in, last error) without
// exposing node credentials, so a log export can prove how the core was
// actually configured. Returns a JSON object.
//
//export MihomoRuntimeInfo
func MihomoRuntimeInfo() *C.char {
	return C.CString(runtimeInfoJSON())
}

func runtimeInfoJSON() string {
	core.Lock()
	defer core.Unlock()
	info := map[string]any{
		"bridge_revision": bridgeRevision,
		"with_gvisor":     tun.WithGVisor,
		"running":         core.running,
		"last_error":      core.lastErr,
		// The live routing mode: the app's mode switch has to show what the core
		// is actually doing, not only what the profile asked for.
		"mode": tunnel.Mode().String(),
	}
	for key, value := range core.effective {
		info[key] = value
	}
	payload, _ := json.Marshal(info)
	return string(payload)
}

// MihomoRules mirrors GET /rules, exposing the parsed rule list (type, payload,
// target policy) for a read-only routing viewer. Returns "[]" when stopped.
//
//export MihomoRules
func MihomoRules() *C.char {
	return C.CString(rulesJSON())
}

func rulesJSON() string {
	type ruleInfo struct {
		Type    string `json:"type"`
		Payload string `json:"payload"`
		Target  string `json:"target"`
	}
	rawRules := snapshotRules()
	rules := make([]ruleInfo, 0, len(rawRules))
	for _, raw := range rawRules {
		rules = append(rules, ruleInfo{
			Type:    raw.RuleType().String(),
			Payload: raw.Payload(),
			Target:  raw.Adapter(),
		})
	}
	payload, _ := json.Marshal(rules)
	return string(payload)
}

// MihomoProxyDelay URL-tests a single proxy, mirroring GET /proxies/{name}/delay.
// Returns {"delay": ms} on success or {"error": "..."} on failure/timeout.
//
//export MihomoProxyDelay
func MihomoProxyDelay(proxyName *C.char, testURL *C.char, timeoutMS C.int) *C.char {
	return C.CString(proxyDelayJSON(C.GoString(proxyName), C.GoString(testURL), int(timeoutMS)))
}

func proxyDelayJSON(name, url string, timeoutMS int) string {
	proxy, exist := snapshotProxies()[name]
	if !exist {
		return `{"error":"unknown proxy"}`
	}

	delayState.mu.Lock()
	parentCtx := delayState.ctx
	if parentCtx == nil {
		delayState.mu.Unlock()
		return `{"error":"unknown proxy"}`
	}
	delayState.wg.Add(1)
	delayState.mu.Unlock()
	defer delayState.wg.Done()

	expectedStatus, _ := utils.NewUnsignedRanges[uint16]("")
	ctx, cancel := context.WithTimeout(parentCtx, time.Millisecond*time.Duration(timeoutMS))
	defer cancel()

	delay, err := proxy.URLTest(ctx, url, expectedStatus)
	if err != nil || delay == 0 {
		return `{"error":"timeout"}`
	}
	payload, _ := json.Marshal(map[string]any{"delay": delay})
	return string(payload)
}

//export MihomoProxyEndpoint
func MihomoProxyEndpoint(proxyName *C.char) *C.char {
	return C.CString(proxyEndpointJSON(C.GoString(proxyName)))
}

func proxyEndpointJSON(proxyName string) string {
	proxy := snapshotProxies()[proxyName]
	for i := 0; proxy != nil && i < 32; i++ {
		next := proxy.Unwrap(&constant.Metadata{}, false)
		if next == nil {
			if isNonTcpProbeType(proxy.Type().String()) {
				return `{}`
			}
			payload, _ := json.Marshal(map[string]any{"address": proxy.Addr(), "type": proxy.Type().String()})
			return string(payload)
		}
		proxy = next
	}
	return `{}`
}

func rawProxyEndpointJSON(proxyName string) string {
	proxy := snapshotProxies()[proxyName]
	for i := 0; proxy != nil && i < 32; i++ {
		next := proxy.Unwrap(&constant.Metadata{}, false)
		if next == nil {
			payload, _ := json.Marshal(map[string]any{"address": proxy.Addr(), "type": proxy.Type().String()})
			return string(payload)
		}
		proxy = next
	}
	return `{}`
}

func isNonTcpProbeType(proxyType string) bool {
	switch strings.ToLower(strings.TrimSpace(proxyType)) {
	case "hysteria", "hysteria2", "tuic", "wireguard":
		return true
	default:
		return false
	}
}

// MihomoValidateDns checks that a DNS override block is well-formed YAML that
// unmarshals to a mapping. Returns an empty string when valid (or blank), or a
// human-readable error otherwise, so the editor can reject bad input up front.
//
//export MihomoValidateDns
func MihomoValidateDns(dnsYaml *C.char) *C.char {
	text := strings.TrimSpace(C.GoString(dnsYaml))
	if text == "" {
		return C.CString("")
	}
	dns := map[string]any{}
	if err := yaml.Unmarshal([]byte(text), &dns); err != nil {
		return C.CString(err.Error())
	}
	return C.CString("")
}

func start(configText, homeDir string, tunFD int, dnsOverride, overridesJson string) ([]string, error) {
	startedAt := time.Now()
	core.pendingTun = nil
	vpnMode := tunFD >= 0 || tunFD == deferredTunFD
	constant.SetHomeDir(homeDir)
	// Path.Config() is a bare relative name that the mihomo CLI resolves
	// against its own working directory. Android app processes run with a
	// read-only "/" as cwd, so the initial config.yaml write would fail;
	// resolve it to an absolute path the same way the CLI does.
	constant.SetConfig(filepath.Join(homeDir, "config.yaml"))
	if err := config.Init(homeDir); err != nil {
		return nil, err
	}
	// The persisted core log covers exactly one run and backs log exports.
	setCoreLogFile(filepath.Join(homeDir, "core.log"))
	// Anything the Go runtime writes on its way out - a panic, an abort - lands
	// in this file instead of Android's /dev/null.
	setStderrFile(filepath.Join(homeDir, "core-stderr.log"))
	log.Infoln("[Start] begin vpnMode=%t tunFD=%d configBytes=%d dnsOverrideBytes=%d overridesBytes=%d",
		vpnMode, tunFD, len(configText), len(dnsOverride), len(overridesJson))

	// Keep the user's Mihomo configuration intact, but Android owns these TUN
	// fields because it created the interface and its descriptor.
	raw := map[string]any{}
	if err := yaml.Unmarshal([]byte(configText), &raw); err != nil {
		return nil, err
	}
	if raw == nil {
		raw = map[string]any{}
	}

	// Profile scripts run before UI overrides and Android-owned TUN fields.
	// Abort on error rather than silently connecting with a different routing policy.
	var overrides map[string]any
	if overridesJson != "" {
		if err := decodeJSONWithInts([]byte(overridesJson), &overrides); err != nil {
			return nil, err
		}
		if source, ok := overrides["miku-override-script"].(string); ok && strings.TrimSpace(source) != "" {
			scriptStarted := time.Now()
			var err error
			raw, err = evaluateScript(raw, source, 2*time.Second)
			if err != nil {
				log.Warnln("[Script] failed bytes=%d elapsedMs=%d err=%s", len(source), time.Since(scriptStarted).Milliseconds(), err.Error())
				return nil, err
			}
			log.Debugln("[Script] applied bytes=%d elapsedMs=%d", len(source), time.Since(scriptStarted).Milliseconds())
		}
	}

	// Group selection/pinning is only restored across restarts when the config
	// opts in, so default it on unless the configuration says otherwise.
	if profile, ok := raw["profile"].(map[string]any); ok && profile != nil {
		if _, set := profile["store-selected"]; !set {
			profile["store-selected"] = true
		}
		if _, set := profile["store-fake-ip"]; !set {
			profile["store-fake-ip"] = true
		}
	} else {
		raw["profile"] = map[string]any{"store-selected": true, "store-fake-ip": true}
	}

	// tunnel.Proxies() marshals alphabetically; remember the declared group
	// order so the app can present groups as the config author wrote them.
	order := []string{}
	if groups, ok := raw["proxy-groups"].([]any); ok {
		for _, group := range groups {
			if entry, ok := group.(map[string]any); ok {
				if name, ok := entry["name"].(string); ok && name != "" {
					order = append(order, name)
				}
			}
		}
	}

	if dnsOverride != "" {
		dns := map[string]any{}
		if err := yaml.Unmarshal([]byte(dnsOverride), &dns); err != nil {
			return nil, err
		}
		raw["dns"] = dns
	}

	// App-level overrides. A flat key replaces a top-level setting; "tun" and
	// "dns" carry objects that are merged into those sections, which is how the
	// app offers the same structured knobs the desktop clients do (stack, MTU,
	// fake-ip range, resolvers, filters) without rewriting the profile.
	var android4, android6 []netip.Prefix
	appendSystemDNS := false
	var tlsVerify *bool
	if len(overrides) > 0 {
		log.Debugln("[Overrides] applying %d setting keys", len(overrides))
		for key, value := range overrides {
			switch key {
			case "miku-override-script":
				// Already evaluated above.
			case "miku-append-system-dns":
				appendSystemDNS, _ = value.(bool)
			case "miku-tun-ipv4", "miku-tun-ipv6":
				text, _ := value.(string)
				prefix, err := netip.ParsePrefix(text)
				if err != nil {
					return nil, err
				}
				if key == "miku-tun-ipv4" {
					android4 = []netip.Prefix{prefix}
				} else {
					android6 = []netip.Prefix{prefix}
				}
			case "miku-tls-verify":
				if verify, ok := value.(bool); ok {
					v := verify
					tlsVerify = &v
				}
			case "tun", "dns", "sniffer", "geox-url":
				mergeSection(raw, key, value)
			default:
				raw[key] = value
			}
		}
		if tlsVerify != nil {
			applyTLSVerification(raw, *tlsVerify)
		}
	}

	// Desktop-oriented keys that cannot work on Android or trigger blocking
	// network downloads (AutoDownloadUI). Stripped after dnsOverride and
	// overridesJson so neither a profile nor a user override can re-introduce
	// dns.listen, iptables, unix controller paths, or external-ui auto-downloads.
	if dnsMap, ok := raw["dns"].(map[string]any); ok && dnsMap != nil {
		delete(dnsMap, "listen")
	}
	delete(raw, "external-controller-unix")
	// The core calls os.Exit(2) when a profile asks for iptables together with
	// the TUN ("when tun is enabled, iptables cannot be set automatically"),
	// which an Android app cannot survive: the process would simply vanish with
	// nothing in logcat. The VPN interface owns routing here, so the key is
	// meaningless anyway.
	delete(raw, "iptables")
	delete(raw, "external-ui")
	delete(raw, "external-ui-url")
	delete(raw, "external-ui-name")

	// The app owns the interface itself, so these TUN fields are applied last:
	// nothing a profile or an override says may move the descriptor or the
	// routes Android installed.
	if vpnMode {
		tun, ok := raw["tun"].(map[string]any)
		if !ok || tun == nil {
			tun = map[string]any{}
		}
		tun["enable"] = true
		tun["device"] = "MikuBox"
		if tunFD >= 0 {
			tun["file-descriptor"] = tunFD
		} else {
			delete(tun, "file-descriptor")
		}
		tun["auto-route"] = false
		tun["auto-detect-interface"] = false
		tun["strict-route"] = false
		// Respect an explicit empty list (hijacking disabled). Only supply
		// the safe Android default when neither profile nor UI selected a list.
		if _, exists := tun["dns-hijack"]; !exists {
			tun["dns-hijack"] = []string{"any:53"}
		}
		raw["tun"] = tun

		// A catch-all TUN captures every resolver query, so the core has to own
		// DNS. With it disabled - a profile that turns it off, or none at all -
		// those queries are still hijacked and then never answered, which
		// reaches the user as a connection without internet.
		dns, ok := raw["dns"].(map[string]any)
		if !ok || dns == nil {
			dns = map[string]any{}
		}
		dns["enable"] = true
		// mihomo refuses to start when "respect-rules" is on but no resolver for
		// node hostnames is set, which would otherwise leave the user with a VPN
		// that cannot connect at all. Fill in the usual bootstrap resolvers.
		if rules, _ := dns["respect-rules"].(bool); rules && emptyList(dns["proxy-server-nameserver"]) {
			dns["proxy-server-nameserver"] = []any{"119.29.29.29", "1.1.1.1", "8.8.8.8", "9.9.9.9"}
		}
		raw["dns"] = dns
	} else {
		// Proxy mode is the non-VPN counterpart of UwU's ProxyService.
		raw["tun"] = map[string]any{"enable": false}
		if _, configured := raw["mixed-port"]; !configured {
			raw["mixed-port"] = 7890
		}
	}

	core.effective = effectiveSummary(raw)
	// One line per start so a log export proves what the core was actually given,
	// including everything the app's settings overrode.
	if summary, err := json.Marshal(core.effective); err == nil {
		log.Infoln("[Config] effective: %s", string(summary))
	}

	core.controllerAddrs = controllerAddresses(raw)
	configBytes, err := yaml.Marshal(raw)
	if err != nil {
		core.effective = nil
		return nil, err
	}
	if err := hub.Parse(configBytes, func(cfg *config.Config) {
		if appendSystemDNS {
			cfg.DNS.NameServer = append(cfg.DNS.NameServer, dns.NameServer{Net: "system"})
		}
		if vpnMode && len(android4) > 0 {
			cfg.General.Tun.Inet4Address = android4
			cfg.General.Tun.Inet6Address = android6
		}
		if tunFD == deferredTunFD {
			pending := cfg.General.Tun
			core.pendingTun = &pending
			// Keep VPN-specific DNS/settings, but don't create an interface while
			// ApplyConfig is still loading providers and suspending the tunnel.
			cfg.General.Tun.Enable = false
		}
	}); err != nil {
		core.effective = nil
		return nil, err
	}
	// hub.Parse reports success even when an inbound never came up: the TUN
	// listener logs its failure and disables itself instead of propagating the
	// error, which left the app announcing a healthy connection over a tunnel
	// nothing was reading. LastTunConf only keeps enable set when the listener
	// really started.
	if tunFD >= 0 && !listener.LastTunConf.Enable {
		core.effective = nil
		return nil, errors.New("TUN listener failed to start, see the core log")
	}
	startDelaySession()
	// The sampler measures from here on, so the app can report what this
	// connection consumed and how it was split across nodes and groups.
	startTrafficSampler()
	log.Infoln("[Start] ready vpnMode=%t groups=%d deferredTun=%t elapsedMs=%d",
		vpnMode, len(order), tunFD == deferredTunFD, time.Since(startedAt).Milliseconds())
	return order, nil
}

func controllerAddresses(raw map[string]any) []string {
	var addrs []string
	for _, key := range []string{"external-controller", "external-controller-tls"} {
		addr, ok := raw[key].(string)
		if !ok || strings.TrimSpace(addr) == "" {
			continue
		}
		addr = strings.TrimSpace(addr)
		if _, _, err := net.SplitHostPort(addr); err == nil {
			addrs = append(addrs, addr)
		}
	}
	return addrs
}

// mergeSection merges an app override object into one of the configuration's
// mapping sections, creating the section when the profile does not define it.
func mergeSection(raw map[string]any, name string, value any) {
	incoming, ok := value.(map[string]any)
	if !ok {
		return
	}
	section, ok := raw[name].(map[string]any)
	if !ok || section == nil {
		section = map[string]any{}
	}
	for key, entry := range incoming {
		if _, nested := entry.(map[string]any); nested {
			mergeSection(section, key, entry)
		} else {
			section[key] = entry
		}
	}
	raw[name] = section
}

// emptyList reports whether a config value is an absent or empty list.
func emptyList(value any) bool {
	switch typed := value.(type) {
	case nil:
		return true
	case []any:
		return len(typed) == 0
	case []string:
		return len(typed) == 0
	case string:
		return strings.TrimSpace(typed) == ""
	default:
		return false
	}
}

// effectiveSummary extracts the non-sensitive runtime settings of the config
// the core is about to receive, for log-export diagnostics.
func effectiveSummary(raw map[string]any) map[string]any {
	summary := map[string]any{}
	if tunCfg, ok := raw["tun"].(map[string]any); ok {
		summary["tun_enable"] = tunCfg["enable"]
		summary["tun_stack"] = tunCfg["stack"]
		summary["tun_mtu"] = tunCfg["mtu"]
		summary["tun_udp_timeout"] = tunCfg["udp-timeout"]
		summary["tun_icmp_timeout"] = tunCfg["icmp-timeout"]
		summary["tun_endpoint_nat"] = tunCfg["endpoint-independent-nat"]
		summary["tun_disable_icmp"] = tunCfg["disable-icmp-forwarding"]
		if _, set := tunCfg["dns-hijack"]; set {
			summary["tun_dns_hijack"] = tunCfg["dns-hijack"]
		}
	}
	if dnsCfg, ok := raw["dns"].(map[string]any); ok {
		summary["dns_enable"] = dnsCfg["enable"]
		summary["dns_mode"] = dnsCfg["enhanced-mode"]
		summary["dns_fake_ip_range"] = dnsCfg["fake-ip-range"]
		summary["dns_prefer_h3"] = dnsCfg["prefer-h3"]
		summary["dns_respect_rules"] = dnsCfg["respect-rules"]
		summary["dns_use_hosts"] = dnsCfg["use-hosts"]
		summary["dns_use_system_hosts"] = dnsCfg["use-system-hosts"]
		summary["dns_ipv6"] = dnsCfg["ipv6"]
		summary["dns_cache_algorithm"] = dnsCfg["cache-algorithm"]
		summary["dns_direct_follow_policy"] = dnsCfg["direct-nameserver-follow-policy"]
		for _, key := range []string{"nameserver", "default-nameserver", "proxy-server-nameserver", "direct-nameserver", "fallback", "fake-ip-filter"} {
			if entries, ok := dnsCfg[key].([]any); ok {
				summary["dns_"+strings.ReplaceAll(key, "-", "_")+"_count"] = len(entries)
			}
		}
		if listen, set := dnsCfg["listen"]; set {
			summary["dns_listen"] = listen
		}
	}
	summary["unified_delay"] = raw["unified-delay"]
	summary["tcp_concurrent"] = raw["tcp-concurrent"]
	summary["mode"] = raw["mode"]
	summary["mixed_port"] = raw["mixed-port"]
	summary["ipv6"] = raw["ipv6"]
	summary["allow_lan"] = raw["allow-lan"]
	summary["find_process_mode"] = raw["find-process-mode"]
	summary["geodata_loader"] = raw["geodata-loader"]
	summary["geodata_mode"] = raw["geodata-mode"]
	summary["client_fingerprint"] = raw["global-client-fingerprint"]
	summary["keep_alive_idle"] = raw["keep-alive-idle"]
	summary["keep_alive_interval"] = raw["keep-alive-interval"]
	summary["disable_keep_alive"] = raw["disable-keep-alive"]
	if sniffer, ok := raw["sniffer"].(map[string]any); ok {
		summary["sniffer_enable"] = sniffer["enable"]
		summary["sniffer_override_destination"] = sniffer["override-destination"]
		if protocols, ok := sniffer["sniff"].(map[string]any); ok {
			summary["sniffer_protocols"] = len(protocols)
		}
	}
	if profile, ok := raw["profile"].(map[string]any); ok {
		summary["store_selected"] = profile["store-selected"]
		summary["store_fake_ip"] = profile["store-fake-ip"]
	}
	return summary
}

func main() {}

// A global TLS policy must reach node options and provider overrides; mihomo
// has no top-level skip-cert-verify option. Absent policy preserves the profile.
func applyTLSVerification(raw map[string]any, verify bool) {
	if proxies, ok := raw["proxies"].([]any); ok {
		for _, entry := range proxies {
			if proxy, ok := entry.(map[string]any); ok {
				proxy["skip-cert-verify"] = !verify
			}
		}
	}
	if providers, ok := raw["proxy-providers"].(map[string]any); ok {
		for _, entry := range providers {
			if provider, ok := entry.(map[string]any); ok {
				override, _ := provider["override"].(map[string]any)
				if override == nil {
					override = map[string]any{}
				}
				override["skip-cert-verify"] = !verify
				provider["override"] = override
			}
		}
	}
}
