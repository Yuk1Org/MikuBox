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
	"testing"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/nat"
	constant "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/dns"
	LC "github.com/metacubex/mihomo/listener/config"
	lhttp "github.com/metacubex/mihomo/listener/http"
	"github.com/metacubex/mihomo/listener/mixed"
	"github.com/metacubex/mihomo/listener/redir"
	"github.com/metacubex/mihomo/listener/socks"
	"github.com/metacubex/mihomo/tunnel"
	mdns "github.com/miekg/dns"
)

func TestRound5DNSResolverShutdownNoNilRetPanic(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched dns/resolver.go")
	}

	t.Run("caller_path", func(t *testing.T) {
		client := newBlockingDNSClient()
		r := dns.NewResolverFromClient(client)
		q := new(mdns.Msg)
		q.SetQuestion("r5-caller-blocked.example.", mdns.TypeA)

		errCh := make(chan error, 1)
		go func() {
			_, err := r.ExchangeContext(context.Background(), q)
			errCh <- err
		}()
		select {
		case <-client.entered:
		case <-time.After(2 * time.Second):
			t.Fatal("singleflight upstream exchange never started")
		}
		// Shutdown sets the resolver flag while the upstream exchange is still
		// blocked; releasing it forces the singleflight function to complete
		// after shutdown was observed.
		r.Shutdown()
		close(client.release)

		select {
		case err := <-errCh:
			if err == nil {
				t.Fatal("expected ExchangeContext error after shutdown")
			}
		case <-time.After(2 * time.Second):
			t.Fatal("ExchangeContext did not return after shutdown")
		}
	})

	t.Run("monitor_helper", func(t *testing.T) {
		if os.Getenv("ROUND5_MONITOR_HELPER") != "1" {
			t.Skip("invoked in subprocess by monitor_goroutine_path")
		}
		// Deterministically drive the canceled-context monitor goroutine: the
		// caller uses an already-canceled context so ExchangeContext hands off
		// to the monitor goroutine, then the singleflight function starts after
		// Shutdown has set the flag and returns a shutdown/canceled result with
		// no message. Unpatched code panics reading result.Val.Opcode here.
		prev := runtime.GOMAXPROCS(1)
		defer runtime.GOMAXPROCS(prev)
		for i := 0; i < 50; i++ {
			client := newBlockingDNSClient()
			r := dns.NewResolverFromClient(client)
			q := new(mdns.Msg)
			q.SetQuestion(fmt.Sprintf("r5-mon-%d.example.", i), mdns.TypeA)
			ctx, cancel := context.WithCancel(context.Background())
			cancel()
			done := make(chan struct{})
			go func() {
				_, _ = r.ExchangeContext(ctx, q)
				close(done)
			}()
			<-done
			r.Shutdown()
			close(client.release)
			r.Shutdown()
		}
	})

	t.Run("monitor_goroutine_path", func(t *testing.T) {
		cmd := exec.Command(os.Args[0], "-test.run=^TestRound5DNSResolverShutdownNoNilRetPanic/monitor_helper$")
		cmd.Env = append(os.Environ(), "ROUND5_MONITOR_HELPER=1")
		out, err := cmd.CombinedOutput()
		if err != nil {
			t.Fatalf("monitor goroutine helper crashed: %v\n%s", err, string(out))
		}
	})
}

func TestRound5ScriptPrototypeAndFakeByteLengthBlocked(t *testing.T) {
	// M-02: Object.getPrototypeOf / Reflect.getPrototypeOf / __proto__ must not leak raw constructors.
	protoScript := `function main() {
		const ctors = [ArrayBuffer, Int8Array, Uint8Array, Uint8ClampedArray, Int16Array, Uint16Array, Int32Array, Uint32Array, Float32Array, Float64Array];
		for (let i = 0; i < ctors.length; i++) {
			const C = ctors[i];
			if (Object.getPrototypeOf(C) !== Function.prototype) throw new Error('bad getPrototypeOf ' + i);
			if (Reflect.getPrototypeOf(C) !== Function.prototype) throw new Error('bad Reflect.getPrototypeOf ' + i);
			if (C.__proto__ !== Function.prototype) throw new Error('bad __proto__ ' + i);
		}
		const ab = new ArrayBuffer(16);
		const u8 = new Uint8Array(ab);
		if (!(ab instanceof ArrayBuffer)) throw new Error('ArrayBuffer instanceof broken');
		if (!(u8 instanceof Uint8Array)) throw new Error('Uint8Array instanceof broken');
		if (!ArrayBuffer.isView(u8)) throw new Error('ArrayBuffer.isView(u8) broken');
		if (ArrayBuffer.isView({})) throw new Error('ArrayBuffer.isView({}) broken');
		if (Uint8Array.BYTES_PER_ELEMENT !== 1) throw new Error('u8 bpe');
		if (Float64Array.BYTES_PER_ELEMENT !== 8) throw new Error('f64 bpe');
		const fromArr = Uint8Array.from([4, 5, 6]);
		const ofArr = Uint8Array.of(7, 8);
		const copied = new Uint8Array(new Uint8Array([1, 2, 3]));
		// Ensure %TypedArray%.prototype.constructor cannot allocate directly.
		const taBase = Object.getPrototypeOf(Uint8Array.prototype).constructor;
		let taBaseBlocked = false;
		try { new taBase(32 * 1024 * 1024); } catch (_) { taBaseBlocked = true; }
		return {
			from: [fromArr[0], fromArr[1], fromArr[2]],
			of: [ofArr[0], ofArr[1]],
			copied: [copied[0], copied[1], copied[2]],
			taBaseBlocked: taBaseBlocked
		};
	}`
	res, err := evaluateScript(map[string]any{}, protoScript, time.Second)
	if err != nil {
		t.Fatalf("prototype check script failed: %v", err)
	}
	if res["taBaseBlocked"] != true {
		t.Fatalf("expected TypedArray base constructor to be non-allocating, got %#v", res)
	}

	// M-02 bypass attempt must fail.
	for _, script := range []string{
		`function main() { const Raw = Object.getPrototypeOf(ArrayBuffer); return { n: new Raw(32 * 1024 * 1024).byteLength }; }`,
		`function main() { const Raw = Reflect.getPrototypeOf(Uint8Array); return { n: new Raw(32 * 1024 * 1024).byteLength }; }`,
		`function main() { const Raw = Float64Array.__proto__; return { n: new Raw(4 * 1024 * 1024).byteLength }; }`,
	} {
		if _, err := evaluateScript(map[string]any{}, script, time.Second); err == nil {
			t.Fatalf("expected prototype bypass to fail: %s", script)
		}
	}

	// M-03: fake byteLength objects and cross-width typed array copies must be bounded.
	for _, script := range []string{
		`function main() { return { n: new Uint8Array({ byteLength: 0, length: 32 * 1024 * 1024 }).byteLength }; }`,
		`function main() { return { n: new Float64Array({ byteLength: 0, length: 32 * 1024 * 1024 }).byteLength }; }`,
		`function main() { return { n: new Float64Array(new Uint8Array(200000)).byteLength }; }`,
		`function main() { return { n: Uint8Array.from({ byteLength: 0, length: 32 * 1024 * 1024 }).byteLength }; }`,
		`function main() {
			const fake = Object.create(ArrayBuffer.prototype);
			Object.defineProperty(fake, 'byteLength', { get() { return 0; } });
			fake.length = 32 * 1024 * 1024;
			return { n: new Uint8Array(fake).byteLength };
		}`,
	} {
		if _, err := evaluateScript(map[string]any{}, script, time.Second); err == nil {
			t.Fatalf("expected fake byteLength/cross-width bypass to fail: %s", script)
		}
	}
}

func TestRound5ScriptNativeEntrypointsBounded(t *testing.T) {
	cases := []struct {
		name   string
		script string
	}{
		{"RegExp_Symbol_replace", `function main() { return { n: /a/g[Symbol.replace]('a'.repeat(50000), 'b'.repeat(1000)).length }; }`},
		{"RegExp_Symbol_replace_dollar", `function main() { return { n: /a/g[Symbol.replace]('a'.repeat(10000), '$&$&$&$&' + 'b'.repeat(2000)).length }; }`},
		{"RegExp_Symbol_split", `function main() { return { n: /a/[Symbol.split]('a'.repeat(400000)).length }; }`},
		{"RegExp_Symbol_match", `function main() { return { n: /a/g[Symbol.match]('a'.repeat(400000)).length }; }`},
		{"String_match_global", `function main() { return { n: 'a'.repeat(400000).match(/a/g).length }; }`},
		{"RegExp_match_custom_exec_bytes", `function main() {
			const chunk = 'x'.repeat(10000);
			const rx = { global: true, exec() { return [chunk]; } };
			return { n: RegExp.prototype[Symbol.match].call(rx, '').length };
		}`},
		{"TypedArray_join_sep", `function main() { return { n: new Uint8Array(200000).join('x'.repeat(150)).length }; }`},
		{"TypedArray_join_float64_exact", `function main() { return { n: new Float64Array(100000).fill(-1.2345678901234567e+200).join('x'.repeat(145)).length }; }`},
		{"Array_from_arraylike", `function main() { return { n: Array.from({ length: 2000000 }).length }; }`},
		{"Array_from_array", `function main() { return { n: Array.from(new Array(2000000)).length }; }`},
		{"Array_from_string", `function main() { return { n: Array.from('a'.repeat(2000000)).length }; }`},
		{"Array_from_iterable", `function main() {
			const it = { [Symbol.iterator]() { return { next() { return { value: 0, done: false }; } }; } };
			return { n: Array.from(it).length };
		}`},
		{"Array_slice", `function main() { return { n: new Array(2000000).slice().length }; }`},
		{"Array_flatMap_len", `function main() { return { n: new Array(2000000).flatMap(x => x).length }; }`},
		{"Array_flatMap_expand", `function main() { return { n: [1, 2, 3].flatMap(() => new Array(500000)).length }; }`},
		{"JSON_parse_2M_array", `function main() { return { n: JSON.parse('[' + '0,'.repeat(2000000) + '0]').length }; }`},
		{"JSON_parse_depth_129", `function main() { return { ok: !!JSON.parse('['.repeat(128 + 1) + ']'.repeat(128 + 1)) }; }`},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			timeout := 2 * time.Second
			if tc.name == "Array_from_iterable" || tc.name == "RegExp_Symbol_match" || tc.name == "String_match_global" {
				// High-count JS callback/iterator loops run slower under -race; allow time for the RangeError guard to fire.
				timeout = 10 * time.Second
			}
			started := time.Now()
			_, err := evaluateScript(map[string]any{}, tc.script, timeout)
			if err == nil {
				t.Fatalf("expected %s to be rejected", tc.name)
			}
			if strings.Contains(err.Error(), "timed out") {
				t.Fatalf("%s timed out instead of hitting limit guard: %v (elapsed=%v)", tc.name, err, time.Since(started))
			}
		})
	}

	// Ensure spoofed global=false on a real global RegExp cannot bypass match guard.
	spoofedGlobal := `function main() {
		const rx = /a/g;
		Object.defineProperty(rx, 'global', { value: false });
		const r = 'aaa'.match(rx);
		return { len: r.length };
	}`
	res, err := evaluateScript(map[string]any{}, spoofedGlobal, time.Second)
	if err != nil || res["len"] != int64(1) {
		t.Fatalf("spoofed global=false match unexpected result: res=%#v err=%v", res, err)
	}

	// Legitimate override operations + JSON.parse boundary (depth 128 and brackets in string).
	legit := `function main(c) {
		const parsed = JSON.parse('{"a":"' + '['.repeat(200) + '","items":[1,2,3]}');
		const deep = JSON.parse('['.repeat(128) + ']'.repeat(128));
		const filtered = c.proxies.filter(p => p.name.match(/^hk-/i)).slice(0, 2);
		const names = Array.from(filtered, p => p.name.replace(/^hk-/i, 'HK_'));
		const flat = names.flatMap(n => n.split('_'));
		const sparse = []; sparse.length = 2000000;
		const sliced = sparse.slice(1999998);
		const emoji = '😀'.match(/(?:)/gu);
		const taJoin = new Uint8Array([1, 2, 3]).join('-');
		return {
			...c,
			parsedItems: parsed.items,
			deepOk: Array.isArray(deep),
			names: names,
			flat: flat,
			slicedLen: sliced.length,
			emojiMatches: emoji.length,
			taJoin: taJoin,
		};
	}`
	raw := map[string]any{
		"proxies": []any{
			map[string]any{"name": "hk-1"},
			map[string]any{"name": "us-1"},
			map[string]any{"name": "hk-2"},
		},
	}
	res, err = evaluateScript(raw, legit, time.Second)
	if err != nil {
		t.Fatalf("legitimate override script failed: %v", err)
	}
	if res["deepOk"] != true || res["taJoin"] != "1-2-3" || res["slicedLen"] != int64(2) || res["emojiMatches"] != int64(2) {
		t.Fatalf("unexpected legitimate script result: %#v", res)
	}
}

func TestRound5ScriptErrorTruncationAndPlainObjectCheck(t *testing.T) {
	maxAllowed := maxRejectionErrorBytes + len("override script: ") + len("... (truncated)")

	// M-05: thrown Error, compile-stage error, and result error must all be truncated
	// when produced through the public evaluateScript entrypoint.
	longIdent := strings.Repeat("c", 10000)
	errCases := []struct {
		name      string
		script    string
		wantTrunc bool
	}{
		{"compile_dup_let", "function main(){ let " + longIdent + "=1; let " + longIdent + "=2; return {}; }", true},
		{"thrown_8M_error", `function main() { throw new Error('x'.repeat(8 * 1024 * 1024)); }`, true},
		{"result_toJSON_huge_error", `function main() { return { toJSON() { throw new Error('z'.repeat(100000)); } }; }`, true},
		// Float64Array.from on a primitive string falls through to the native
		// builtin, which throws a TypeError embedding the huge string; that
		// native error path must also be truncated.
		{"typed_array_from_1M_string", `function main() { Float64Array.from('1'.repeat(1024 * 1024)); return {}; }`, true},
	}
	for _, tc := range errCases {
		t.Run(tc.name, func(t *testing.T) {
			_, err := evaluateScript(map[string]any{}, tc.script, 2*time.Second)
			if err == nil {
				t.Fatalf("expected error for %s", tc.name)
			}
			if len(err.Error()) > maxAllowed {
				t.Fatalf("%s error not truncated: len=%d > max=%d", tc.name, len(err.Error()), maxAllowed)
			}
			if tc.wantTrunc && !strings.Contains(err.Error(), "... (truncated)") {
				t.Fatalf("%s error missing truncation marker: %q", tc.name, err.Error()[:min(len(err.Error()), 120)])
			}
			if !tc.wantTrunc && strings.Contains(err.Error(), "... (truncated)") {
				t.Fatalf("%s unexpectedly produced a truncated error: %v", tc.name, err)
			}
		})
	}

	// M-06: non-plain builtins with spoofed Symbol.toStringTag (and even Object.setPrototypeOf) must be rejected.
	nonPlainCtors := []struct {
		name      string
		expr      string
		reprotoOK bool
	}{
		{"ArrayBuffer", `new ArrayBuffer(2)`, true},
		{"DataView", `new DataView(new ArrayBuffer(2))`, true},
		{"Uint8Array", `new Uint8Array(2)`, true},
		{"WeakMap", `new WeakMap()`, true},
		{"WeakSet", `new WeakSet()`, true},
		{"Error", `new Error('boom')`, false},
		{"Date", `new Date()`, true},
		{"RegExp", `/abc/`, true},
		{"Map", `new Map()`, true},
		{"Set", `new Set()`, true},
	}
	for _, tc := range nonPlainCtors {
		t.Run("toStringTag_"+tc.name, func(t *testing.T) {
			script := fmt.Sprintf(`function main() {
				const x = %s;
				Object.defineProperty(x, Symbol.toStringTag, { value: 'Object', configurable: true });
				x.mode = 'global';
				return x;
			}`, tc.expr)
			if _, err := evaluateScript(map[string]any{}, script, time.Second); err == nil {
				t.Fatalf("accepted non-plain %s with spoofed Symbol.toStringTag", tc.name)
			}
			if tc.reprotoOK {
				reprotoScript := fmt.Sprintf(`function main() {
					const x = %s;
					Object.setPrototypeOf(x, Object.prototype);
					Object.defineProperty(x, Symbol.toStringTag, { value: 'Object', configurable: true });
					x.mode = 'global';
					return x;
				}`, tc.expr)
				if _, err := evaluateScript(map[string]any{}, reprotoScript, time.Second); err == nil {
					t.Fatalf("accepted brand-checked %s with Object.setPrototypeOf + Symbol.toStringTag", tc.name)
				}
			}
		})
	}

	// Null-prototype and plain objects remain accepted.
	for _, script := range []string{
		`function main() { const o = Object.create(null); o.mode = 'global'; return o; }`,
		`function main() { return { mode: 'global' }; }`,
	} {
		res, err := evaluateScript(map[string]any{}, script, time.Second)
		if err != nil || res["mode"] != "global" {
			t.Fatalf("plain object rejected: res=%#v err=%v", res, err)
		}
	}
}

func TestRound5ScriptESSpecAndSparseJoin(t *testing.T) {
	script := `function main() {
		const repNegHalf = 'abc'.repeat(-0.5);
		const repNaN = 'abc'.repeat(NaN);
		let repInfThrew = false;
		try { ''.repeat(Infinity); } catch (e) { repInfThrew = e instanceof RangeError; }
		let repNegThrew = false;
		try { 'abc'.repeat(-1); } catch (e) { repNegThrew = e instanceof RangeError; }

		const a = [];
		a.length = 1100000;
		a.fill(7, 1099998, 1100000);

		const parent = ['inherited'];
		const child = Object.create(parent);
		child.length = 1;
		const joinedInherited = child.join(',');

		const nonEnum = [];
		Object.defineProperty(nonEnum, 0, { value: 'hidden', enumerable: false });
		nonEnum.length = 1;
		const joinedNonEnum = nonEnum.join(',');

		const bigParent = [];
		Object.defineProperty(bigParent, 20000, { value: 'bigHidden', enumerable: false });
		const bigChild = Object.create(bigParent);
		bigChild.length = 20001;
		const joinedBigInherited = bigChild.join('');

		const s1 = new Uint8Array(new Set([1, 2, 3]));
		const s2 = Uint8Array.from(new Set([4, 5, 6]));
		const s3 = Uint8Array.from(new Set([4, 5, 6]), x => x * 2);

		// Replacement template compilation edge cases ($$, $&, pre/post match, $1/$01/$12/$0, $<name>, $<a$&>, replaceAll non-global).
		const repDollar = 'xab'.replace(/a/, "$$-$&-$` + "`" + `-$'");
		const repCaps = 'xy'.replace(/(x)/, '$1|$01|$12|$0|$09');
		const repGroup = 'ab'.replace(/(?<first>a)/, '$<first>:$<missing>');
		const repNoGroup = 'ab'.replace(/a/, '$<x$&>');
		let replaceAllNonGlobalThrew = false;
		try { 'aaa'.replaceAll(/a/, 'b'); } catch (e) { replaceAllNonGlobalThrew = e instanceof TypeError; }
		const replaceAllGlobal = 'aaa'.replaceAll(/a/g, 'b');

		return {
			repNegHalf: repNegHalf,
			repNaN: repNaN,
			repInfThrew: repInfThrew,
			repNegThrew: repNegThrew,
			fillLen: a.length,
			fillA: a[1099998],
			fillB: a[1099999],
			joinedInherited: joinedInherited,
			joinedNonEnum: joinedNonEnum,
			joinedBigInherited: joinedBigInherited,
			s1: [s1[0], s1[1], s1[2]],
			s2: [s2[0], s2[1], s2[2]],
			s3: [s3[0], s3[1], s3[2]],
			repDollar: repDollar,
			repCaps: repCaps,
			repGroup: repGroup,
			repNoGroup: repNoGroup,
			replaceAllNonGlobalThrew: replaceAllNonGlobalThrew,
			replaceAllGlobal: replaceAllGlobal,
		};
	}`
	res, err := evaluateScript(map[string]any{}, script, 2*time.Second)
	if err != nil {
		t.Fatalf("ES spec script failed: %v", err)
	}
	if res["repNegHalf"] != "" || res["repNaN"] != "" || res["repInfThrew"] != true || res["repNegThrew"] != true {
		t.Fatalf("repeat ES spec mismatch: %#v", res)
	}
	if res["fillLen"] != int64(1100000) || res["fillA"] != int64(7) || res["fillB"] != int64(7) {
		t.Fatalf("fill ES spec mismatch: %#v", res)
	}
	if res["joinedInherited"] != "inherited" || res["joinedNonEnum"] != "hidden" || res["joinedBigInherited"] != "bigHidden" {
		t.Fatalf("join inherited/non-enumerable mismatch: %#v", res)
	}
	if res["repDollar"] != "x$-a-x-bb" || res["repCaps"] != "x|x|x2|$0|$09y" || res["repGroup"] != "a:b" || res["repNoGroup"] != "$<xa>b" || res["replaceAllNonGlobalThrew"] != true || res["replaceAllGlobal"] != "bbb" {
		t.Fatalf("replacement compilation ES spec mismatch: %#v", res)
	}
	s1 := res["s1"].([]any)
	s2 := res["s2"].([]any)
	s3 := res["s3"].([]any)
	if s1[0] != int64(1) || s1[2] != int64(3) || s2[0] != int64(4) || s2[2] != int64(6) || s3[0] != int64(8) || s3[2] != int64(12) {
		t.Fatalf("Set TypedArray conversion mismatch: s1=%#v s2=%#v s3=%#v", s1, s2, s3)
	}

	// Sparse new Array(16777216).join('') must be rejected by the array join
	// length guard itself, not by the script timeout or a wall-clock budget.
	_, err = evaluateScript(map[string]any{}, `function main() { return { j: new Array(16777216).join('') }; }`, 2*time.Second)
	if err == nil {
		t.Fatal("expected new Array(16777216).join('') to be rejected")
	}
	if !strings.Contains(err.Error(), "script array join exceeds limit") || strings.Contains(err.Error(), "timed out") {
		t.Fatalf("sparse 16M join not rejected by join length guard: %v", err)
	}

	// Oversized iterable passed to TypedArray constructor must be capped.
	iterScript := `function main() {
		const it = { [Symbol.iterator]() { return { next() { return { value: 1, done: false }; } }; } };
		return { n: new Float64Array(it).length };
	}`
	if _, err := evaluateScript(map[string]any{}, iterScript, 2*time.Second); err == nil {
		t.Fatal("expected oversized iterable in Float64Array constructor to fail")
	}
}

type recordingListenConfig struct {
	mu   sync.Mutex
	addr string
}

func (r *recordingListenConfig) Listen(ctx context.Context, network, address string) (net.Listener, error) {
	var lc net.ListenConfig
	l, err := lc.Listen(ctx, network, address)
	if err != nil {
		return nil, err
	}
	r.mu.Lock()
	r.addr = l.Addr().String()
	r.mu.Unlock()
	return l, nil
}

func (r *recordingListenConfig) ListenPacket(ctx context.Context, network, address string) (net.PacketConn, error) {
	var lc net.ListenConfig
	return lc.ListenPacket(ctx, network, address)
}

func (r *recordingListenConfig) recordedAddr() string {
	r.mu.Lock()
	defer r.mu.Unlock()
	return r.addr
}

func TestRound5MixedAndSiblingListenersRaceAndSocketCleanup(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched listeners")
	}

	badCfg := LC.AuthServer{
		Enable:         true,
		Listen:         "127.0.0.1:0",
		ClientAuthType: "RequireAndVerifyClientCert",
		ClientAuthCert: "not-a-valid-certificate",
	}

	cleanupCases := []struct {
		name  string
		start func(cfg LC.AuthServer, lc constant.InboundListenConfig) error
	}{
		{"mixed", func(cfg LC.AuthServer, lc constant.InboundListenConfig) error {
			_, err := mixed.NewWithConfig(cfg, lc, tunnel.Tunnel)
			return err
		}},
		{"http", func(cfg LC.AuthServer, lc constant.InboundListenConfig) error {
			_, err := lhttp.NewWithConfig(cfg, lc, tunnel.Tunnel)
			return err
		}},
		{"socks_tcp", func(cfg LC.AuthServer, lc constant.InboundListenConfig) error {
			_, err := socks.NewWithConfig(cfg, lc, tunnel.Tunnel)
			return err
		}},
	}
	for _, tc := range cleanupCases {
		t.Run("socket_cleanup_"+tc.name, func(t *testing.T) {
			rlc := &recordingListenConfig{}
			err := tc.start(badCfg, rlc)
			if err == nil {
				t.Fatalf("%s unexpectedly succeeded with invalid client-auth cert", tc.name)
			}
			addr := rlc.recordedAddr()
			if addr == "" {
				t.Fatalf("%s did not call Listen before failing: %v", tc.name, err)
			}
			rebind, rebindErr := net.Listen("tcp", addr)
			if rebindErr != nil {
				t.Fatalf("%s leaked bound socket %s after error (%v): %v", tc.name, addr, err, rebindErr)
			}
			_ = rebind.Close()
		})
	}

	// Race Close() against real dial/send traffic on every compiled inbound
	// listener. Under -race, a plain bool closed flag read by the accept/read
	// goroutine races the Close write and fails the test; the bound port must
	// also be rebindable after close.
	raceCases := []struct {
		name    string
		network string
		create  func() (interface {
			Close() error
			Address() string
		}, error)
	}{
		{"mixed", "tcp", func() (interface {
			Close() error
			Address() string
		}, error) {
			return mixed.New("127.0.0.1:0", tunnel.Tunnel)
		}},
		{"http", "tcp", func() (interface {
			Close() error
			Address() string
		}, error) {
			return lhttp.New("127.0.0.1:0", tunnel.Tunnel)
		}},
		{"socks_tcp", "tcp", func() (interface {
			Close() error
			Address() string
		}, error) {
			return socks.New("127.0.0.1:0", tunnel.Tunnel)
		}},
		{"socks_udp", "udp", func() (interface {
			Close() error
			Address() string
		}, error) {
			return socks.NewUDP("127.0.0.1:0", tunnel.Tunnel)
		}},
		{"redir_tcp", "tcp", func() (interface {
			Close() error
			Address() string
		}, error) {
			return redir.New("127.0.0.1:0", tunnel.Tunnel)
		}},
	}
	for _, tc := range raceCases {
		t.Run("race_"+tc.name, func(t *testing.T) {
			for iter := 0; iter < 6; iter++ {
				ln, err := tc.create()
				if err != nil {
					t.Fatalf("create failed: %v", err)
				}
				addr := ln.Address()
				var wg sync.WaitGroup
				wg.Add(1)
				go func() {
					defer wg.Done()
					if tc.network == "udp" {
						pc, derr := net.Dial("udp", addr)
						if derr != nil {
							return
						}
						defer pc.Close()
						deadline := time.Now().Add(40 * time.Millisecond)
						for time.Now().Before(deadline) {
							_, _ = pc.Write([]byte("ping"))
							time.Sleep(time.Millisecond)
						}
						return
					}
					deadline := time.Now().Add(40 * time.Millisecond)
					for time.Now().Before(deadline) {
						conn, derr := net.DialTimeout("tcp", addr, 10*time.Millisecond)
						if derr != nil {
							continue
						}
						_, _ = conn.Write([]byte("GET / HTTP/1.1\r\n\r\n"))
						_ = conn.Close()
					}
				}()
				time.Sleep(2 * time.Millisecond)
				_ = ln.Close()
				wg.Wait()
				if tc.network == "udp" {
					pc, rerr := net.ListenPacket("udp", addr)
					if rerr != nil {
						t.Fatalf("%s leaked UDP socket %s after close: %v", tc.name, addr, rerr)
					}
					_ = pc.Close()
				} else {
					rebind, rerr := net.Listen("tcp", addr)
					if rerr != nil {
						t.Fatalf("%s leaked TCP socket %s after close: %v", tc.name, addr, rerr)
					}
					_ = rebind.Close()
				}
			}
		})
	}
}

type blockingUDPAdapter struct {
	*outbound.Base
	entered chan struct{}
	release chan struct{}
	once    sync.Once
}

func (a *blockingUDPAdapter) DialContext(ctx context.Context, metadata *constant.Metadata) (constant.Conn, error) {
	return nil, errors.New("unsupported")
}

func (a *blockingUDPAdapter) ListenPacketContext(ctx context.Context, metadata *constant.Metadata) (constant.PacketConn, error) {
	a.once.Do(func() { close(a.entered) })
	<-a.release
	return nil, errors.New("old dial failed")
}

type noopSender struct{}

func (s *noopSender) Send(constant.PacketAdapter)                          {}
func (s *noopSender) Process(constant.PacketConn, constant.WriteBackProxy) {}
func (s *noopSender) DoSniff(*constant.Metadata) error                     { return nil }
func (s *noopSender) Close()                                               {}
func (s *noopSender) AddMapping(*constant.Metadata, *constant.Metadata)    {}
func (s *noopSender) RestoreReadFrom(addr netip.Addr) netip.Addr           { return addr }

func TestRound5TunnelStaleUDPDialPreservesNewNatEntry(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires -overlay/-modfile for patched tunnel.go, connection.go and nat/table.go")
	}

	// Unit check CompareAndDelete directly on nat.Table.
	tbl := nat.New()
	s1 := &noopSender{}
	s2 := &noopSender{}
	got, loaded := tbl.GetOrCreate("k", func() constant.PacketSender { return s1 })
	if loaded || got != s1 {
		t.Fatalf("unexpected GetOrCreate result: got=%v loaded=%v", got, loaded)
	}
	if tbl.CompareAndDelete("k", s2) {
		t.Fatal("CompareAndDelete deleted entry with mismatched sender")
	}
	if !tbl.CompareAndDelete("k", s1) {
		t.Fatal("CompareAndDelete failed to delete entry with matching sender")
	}
	if tbl.CompareAndDelete("k", s1) {
		t.Fatal("CompareAndDelete returned true for missing entry")
	}

	t.Run("dial_error_path", func(t *testing.T) {
		release := make(chan struct{})
		var releaseOnce sync.Once
		closeRelease := func() { releaseOnce.Do(func() { close(release) }) }
		t.Cleanup(func() {
			closeRelease()
			tunnel.OnSuspend()
			tunnel.DrainSessions(2 * time.Second)
			tunnel.SetMode(tunnel.Rule)
			tunnel.UpdateProxies(nil, nil)
		})

		oldEntered := make(chan struct{})
		oldAdapter := &blockingUDPAdapter{
			Base:    outbound.NewBase(outbound.BaseOption{Name: "OldUDP", Type: constant.Direct, UDP: true}),
			entered: oldEntered,
			release: release,
		}
		oldProxy := adapter.NewProxy(oldAdapter)

		const srcPort = 45678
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
		tunnel.UpdateProxies(map[string]constant.Proxy{"GLOBAL": oldProxy, "DIRECT": oldProxy}, nil)
		tunnel.Tunnel.HandleUDPPacket(newPkt(), newMD())

		select {
		case <-oldEntered:
		case <-time.After(2 * time.Second):
			t.Fatal("old UDP dial never started")
		}

		// Suspend and resume, then drive a real second HandleUDPPacket for the
		// same source key. The replacement adapter fails so the entry stays
		// owned by the second session's new sender.
		tunnel.OnSuspend()
		tunnel.OnRunning()
		tunnel.UpdateProxies(map[string]constant.Proxy{"GLOBAL": oldProxy, "DIRECT": oldProxy}, nil)

		// Install the new session's NAT entry directly so the stale dial-error
		// teardown can be isolated from the second dial's outcome.
		newSender := &noopSender{}
		installed, loaded := tunnel.NatTable().GetOrCreate(key, func() constant.PacketSender { return newSender })
		if loaded || installed != newSender {
			t.Fatalf("expected fresh NAT entry for %s: loaded=%v same=%v", key, loaded, installed == newSender)
		}

		closeRelease()
		if !tunnel.DrainSessions(2 * time.Second) {
			t.Fatal("old session did not drain in time")
		}

		after, stillLoaded := tunnel.NatTable().GetOrCreate(key, func() constant.PacketSender { return &noopSender{} })
		if !stillLoaded || after != newSender {
			t.Fatalf("stale UDP dial evicted new NAT entry for %s (stillLoaded=%v same=%v)", key, stillLoaded, after == newSender)
		}
		tunnel.NatTable().Delete(key)
	})

	// The success/teardown half: a first UDP session dials successfully,
	// suspend/resume installs a second real HandleUDPPacket session for the
	// same key, and when the old handleUDPToLocal exits its deferred teardown
	// must not evict the new session's NAT entry.
	//
	// This is covered in depth by
	// TestQ1TunnelUDPTeardownPreservesNewNatEntry; invoke it here as a subtest
	// so this test fails if connection.go's teardown CompareAndDelete is reverted.
	t.Run("success_teardown_path", func(t *testing.T) {
		previous := tunnel.Mode()
		previousStatus := tunnel.Status()
		t.Cleanup(func() {
			tunnel.SetMode(previous)
			if previousStatus == tunnel.Running {
				tunnel.OnRunning()
			}
		})
		TestQ1TunnelUDPTeardownPreservesNewNatEntry(t)
	})
}
