package main

import (
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/metacubex/mihomo/common/structure"
	"github.com/metacubex/mihomo/common/yaml"
)

func TestOverrideScriptContract(t *testing.T) {
	for _, script := range []string{
		`function main(c) { c.rules.unshift('DOMAIN,example.com,DIRECT'); return c; }`,
		`const main = c => ({...c, rules: ['DOMAIN,example.com,DIRECT', ...c.rules]});`,
		`async function main(c) { await Promise.resolve(); c.rules.unshift('DOMAIN,example.com,DIRECT'); return c; }`,
	} {
		original := map[string]any{"rules": []any{"MATCH,REJECT"}}
		result, err := evaluateScript(original, script, time.Second)
		if err != nil {
			t.Fatal(err)
		}
		if result["rules"].([]any)[0] != "DOMAIN,example.com,DIRECT" {
			t.Fatal(result)
		}
		if len(original["rules"].([]any)) != 1 {
			t.Fatal("modified imported profile")
		}
	}
}

func TestOverrideScriptRejectsInvalidAndUnsettledResults(t *testing.T) {
	for _, script := range []string{
		`function main( {`, `const x = 1`, `function main(){ return [] }`,
		`function main(){ return 42 }`, `function main(){ throw Error('bad') }`,
		`function main(){ const a={}; a.self=a; return a }`,
		`async function main(){ throw Error('bad promise') }`,
		`function main(){ return new Promise(() => {}) }`,
		`function main(){ return require('fs') }`,
	} {
		if _, err := evaluateScript(map[string]any{}, script, time.Second); err == nil {
			t.Fatalf("accepted %s", script)
		}
	}
}

func TestOverrideScriptTimeoutAndIsolation(t *testing.T) {
	started := time.Now()
	if _, err := evaluateScript(map[string]any{}, `function main(){while(true){}}`, 20*time.Millisecond); err == nil {
		t.Fatal("loop not interrupted")
	}
	if time.Since(started) > time.Second {
		t.Fatal("timeout not bounded")
	}
	if _, err := evaluateScript(map[string]any{}, `globalThis.leaked=1; function main(c){return c}`, time.Second); err != nil {
		t.Fatal(err)
	}
	if _, err := evaluateScript(map[string]any{}, `function main(c){if(typeof leaked !== 'undefined') throw Error('leaked'); return c}`, time.Second); err != nil {
		t.Fatal(err)
	}
	result, err := evaluateScript(map[string]any{"mode": "rule"}, `function main(c){c.mode='global'}`, time.Second)
	if err != nil || result["mode"] != "rule" {
		t.Fatal("undefined return must preserve original", result, err)
	}
}

func TestOverrideScriptSizeAndPromiseBoundaries(t *testing.T) {
	prefix := `function main(c){ return c; }//`
	exact := prefix + strings.Repeat("a", 256*1024-len(prefix))
	exactRes, err := evaluateScript(map[string]any{"mode": "rule"}, exact, time.Second)
	if err != nil || exactRes["mode"] != "rule" {
		t.Fatalf("expected exact 256 KiB script to succeed: %v %v", exactRes, err)
	}

	oversized := strings.Repeat("a", 256*1024+1)
	if _, err := evaluateScript(map[string]any{}, oversized, time.Second); err == nil {
		t.Fatal("expected error for script exceeding 256 KiB")
	}

	nullResult, err := evaluateScript(map[string]any{"mode": "rule"}, `function main(){ return null; }`, time.Second)
	if err != nil || nullResult["mode"] != "rule" {
		t.Fatalf("null return must preserve original: %v %v", nullResult, err)
	}

	resolvedUndef, err := evaluateScript(map[string]any{"mode": "rule"}, `async function main(){}`, time.Second)
	if err != nil || resolvedUndef["mode"] != "rule" {
		t.Fatalf("resolved undefined promise must preserve original: %v %v", resolvedUndef, err)
	}

	if _, err := evaluateScript(map[string]any{}, `async function main(){ return 42; }`, time.Second); err == nil {
		t.Fatal("expected error for resolved non-object promise")
	}

	hugeOutputScript := `function main(){ return { pad: 'x'.repeat(16 * 1024 * 1024 + 16) }; }`
	if _, err := evaluateScript(map[string]any{}, hugeOutputScript, 2*time.Second); err == nil {
		t.Fatal("expected error for script output exceeding 16 MiB")
	}
}

func TestOverrideScriptSurrogateEscapeBudget(t *testing.T) {
	// Unpaired surrogate escapes to 6 ASCII bytes in JSON.stringify; the
	// budget must account for the escaped output, not only JS code units.
	const count = 2796202
	script := `function main(){ return { pad: "\ud800".repeat(` + strconv.Itoa(count) + `) }; }`
	if _, err := evaluateScript(map[string]any{}, script, 2*time.Second); err == nil {
		t.Fatalf("accepted %d-byte escaped output exceeding 16 MiB", count*6+11)
	}
}

func TestOverrideScriptArrayFillAndJoinGuards(t *testing.T) {
	for _, script := range []string{
		`function main(){ return { pad: new Array(1<<28).fill(1) }; }`,
		`function main(){ return { pad: new Array(1<<26).join('x') }; }`,
	} {
		started := time.Now()
		_, err := evaluateScript(map[string]any{}, script, 20*time.Millisecond)
		if err == nil {
			t.Fatal("expected bounded error for huge array allocation")
		}
		if elapsed := time.Since(started); elapsed > time.Second {
			t.Fatalf("guard took too long: %v (%v)", elapsed, err)
		}
	}
}

func TestOverrideScriptHandlesUnprintableRejectedPromisesWithoutPanicking(t *testing.T) {
	cases := []struct {
		name    string
		script  string
		timeout time.Duration
	}{
		{
			name:    "null-prototype rejection",
			script:  `async function main() { throw Object.create(null); }`,
			timeout: time.Second,
		},
		{
			name:    "throwing toString rejection",
			script:  `function main() { return Promise.reject({ toString() { throw new Error('boom'); } }); }`,
			timeout: time.Second,
		},
		{
			name:    "infinite-loop toString rejection",
			script:  `function main() { return Promise.reject({ toString() { while (true) {} } }); }`,
			timeout: 30 * time.Millisecond,
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			started := time.Now()
			_, err := evaluateScript(map[string]any{}, tc.script, tc.timeout)
			if err == nil {
				t.Fatalf("expected error for %s", tc.name)
			}
			if time.Since(started) > time.Second {
				t.Fatalf("%s did not terminate within timeout bound", tc.name)
			}
		})
	}
}

func TestOverrideScriptPreservesLargeNumericFieldsAndNonStringMapKeys(t *testing.T) {
	raw := map[string]any{
		"proxies": []any{
			map[string]any{
				"name":     "ss-num",
				"type":     "ss",
				"server":   "1.2.3.4",
				"port":     443,
				"cipher":   "aes-128-gcm",
				"password": 12345678,
			},
		},
		"extra": map[any]any{
			1:    "one",
			true: "yes",
		},
	}

	result, err := evaluateScript(raw, `function main(c) { return c; }`, time.Second)
	if err != nil {
		t.Fatalf("evaluateScript failed: %v", err)
	}

	extra, ok := result["extra"].(map[string]any)
	if !ok || extra["1"] != "one" || extra["true"] != "yes" {
		t.Fatalf("expected normalized string keys in extra, got %#v", result["extra"])
	}

	marshaled, err := yaml.Marshal(result)
	if err != nil {
		t.Fatalf("yaml.Marshal failed: %v", err)
	}
	var roundTripped map[string]any
	if err := yaml.Unmarshal(marshaled, &roundTripped); err != nil {
		t.Fatalf("yaml.Unmarshal failed: %v", err)
	}
	proxies := roundTripped["proxies"].([]any)
	proxyMap := proxies[0].(map[string]any)
	var decoded struct {
		Password string `proxy:"password"`
		Port     int    `proxy:"port"`
	}
	dec := structure.NewDecoder(structure.Option{TagName: "proxy", WeaklyTypedInput: true})
	if err := dec.Decode(proxyMap, &decoded); err != nil {
		t.Fatalf("structure.Decode failed: %v", err)
	}
	if decoded.Password != "12345678" {
		t.Fatalf("numeric password corrupted: got %q, want %q (yaml:\n%s)", decoded.Password, "12345678", string(marshaled))
	}
	if decoded.Port != 443 {
		t.Fatalf("port = %d, want 443", decoded.Port)
	}
}

func TestOverrideScriptBlocksBuiltinHijacking(t *testing.T) {
	script := `
JSON.stringify = () => '{"hijacked":true}';
Array.isArray = () => false;
String = () => 'hijacked';
function main(c) { return c; }
`
	result, err := evaluateScript(map[string]any{"mode": "rule"}, script, time.Second)
	if err != nil {
		t.Fatalf("evaluateScript failed: %v", err)
	}
	if _, hijacked := result["hijacked"]; hijacked {
		t.Fatalf("JSON.stringify hijack succeeded: %#v", result)
	}
	if result["mode"] != "rule" {
		t.Fatalf("expected original mode=rule, got %#v", result)
	}

	arrayScript := `
Array.isArray = () => false;
function main() { return [1, 2, 3]; }
`
	if _, err := evaluateScript(map[string]any{}, arrayScript, time.Second); err == nil {
		t.Fatal("Array.isArray hijack allowed array return value")
	}
}
