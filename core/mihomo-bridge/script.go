package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"bytes"
	"encoding/json"
	"fmt"
	"reflect"
	"strconv"
	"time"

	"github.com/dop251/goja"
	"github.com/metacubex/mihomo/common/yaml"
)

// normalizeForJSON converts map[any]any (which YAML allows for non-string keys)
// into map[string]any so encoding/json can serialize arbitrary profiles cleanly.
func normalizeForJSON(v any) any {
	switch typed := v.(type) {
	case map[string]any:
		out := make(map[string]any, len(typed))
		for k, val := range typed {
			out[k] = normalizeForJSON(val)
		}
		return out
	case map[any]any:
		out := make(map[string]any, len(typed))
		for k, val := range typed {
			out[fmt.Sprint(k)] = normalizeForJSON(val)
		}
		return out
	case []any:
		out := make([]any, len(typed))
		for i, val := range typed {
			out[i] = normalizeForJSON(val)
		}
		return out
	default:
		return v
	}
}

// decodeJSONWithInts decodes a JSON object while preserving exact integer
// numbers as int64 instead of float64 so YAML serialization never rewrites
// unquoted numeric proxy credentials (e.g. password: 12345678) into scientific
// notation ("1.2345678E+07").
func decodeJSONWithInts(data []byte, dst *map[string]any) error {
	dec := json.NewDecoder(bytes.NewReader(data))
	dec.UseNumber()
	if err := dec.Decode(dst); err != nil {
		return err
	}
	if *dst != nil {
		*dst = normalizeJSONNumbers(*dst).(map[string]any)
	}
	return nil
}

func normalizeJSONNumbers(v any) any {
	switch typed := v.(type) {
	case map[string]any:
		for k, val := range typed {
			typed[k] = normalizeJSONNumbers(val)
		}
		return typed
	case []any:
		for i, val := range typed {
			typed[i] = normalizeJSONNumbers(val)
		}
		return typed
	case json.Number:
		if i64, err := typed.Int64(); err == nil {
			return i64
		}
		if f64, err := typed.Float64(); err == nil {
			return f64
		}
		return typed.String()
	default:
		return v
	}
}

func formatJSValue(stringFn goja.Callable, val goja.Value) string {
	if val == nil || goja.IsUndefined(val) {
		return "undefined"
	}
	if goja.IsNull(val) {
		return "null"
	}
	if stringFn != nil {
		if strVal, err := stringFn(goja.Undefined(), val); err == nil && strVal != nil && !goja.IsUndefined(strVal) {
			return strVal.String()
		}
	}
	return "unprintable rejection"
}

// Scripts see JSON data only: no filesystem, network, Java or Go objects.
// A fresh runtime for every evaluation prevents cross-profile state leakage.
func evaluateScript(raw map[string]any, source string, timeout time.Duration) (res map[string]any, retErr error) {
	defer func() {
		if r := recover(); r != nil {
			res = nil
			retErr = fmt.Errorf("override panic: %v", r)
		}
	}()

	if len(source) > 256*1024 {
		return nil, fmt.Errorf("script exceeds 256 KiB")
	}
	input, err := json.Marshal(normalizeForJSON(raw))
	if err != nil {
		return nil, err
	}
	const maxOutputBytes = 16 * 1024 * 1024
	vm := goja.New()
	vm.SetMaxCallStackSize(256)
	timer := time.AfterFunc(timeout, func() { vm.Interrupt("script timed out") })
	defer timer.Stop()

	// Capture pristine builtins and install budget guards before user code runs.
	// Goja's native JSON.stringify / String.prototype.repeat do not check
	// vm.Interrupt while executing in Go, so bound their work inside JS before
	// native buffers are allocated. References stay in JS closures and Go
	// variables, so user code reassigning JSON.stringify cannot hijack them.
	arrayIsArray, ok := goja.AssertFunction(vm.Get("Array").ToObject(vm).Get("isArray"))
	if !ok {
		return nil, fmt.Errorf("override runtime missing Array.isArray")
	}
	safeStringifyVal, err := vm.RunScript("script-guards.js", `(function() {
"use strict";
const __nativeStringify = JSON.stringify;
const __nativeRepeat = String.prototype.repeat;
const __nativeFill = Array.prototype.fill;
const __nativeJoin = Array.prototype.join;
const __MAX_OUT = `+strconv.Itoa(maxOutputBytes)+`;
const __MAX_BUDGET = __MAX_OUT;
let __budget = __MAX_BUDGET;
const __utf8Len = function(str) {
    let bytes = 0;
    for (let i = 0; i < str.length; i++) {
        const code = str.charCodeAt(i);
        bytes += code < 0x80 ? 1 : code < 0x800 ? 2 : code < 0x10000 ? 3 : 8;
    }
    return bytes;
};
const __guardedRepeat = function(count) {
    const n = Number(count);
    const s = String(this);
    if (Number.isFinite(n) && n > 0 && s.length > 0 && __utf8Len(s) * Math.ceil(n) > __MAX_BUDGET) {
        throw new RangeError('script string allocation exceeds limit');
    }
    return __nativeRepeat.apply(this, arguments);
};
try {
    Object.defineProperty(String.prototype, 'repeat', {
        value: __guardedRepeat, writable: true, configurable: true,
    });
} catch (_) {}
const __guardedFill = function(value, start, end) {
    const len = Number(this.length);
    const s = Number.isFinite(start) ? Math.trunc(start) : 0;
    const e = Number.isFinite(end) ? Math.trunc(end) : len;
    const count = Math.max(0, Math.min(len, e) - Math.max(0, s));
    if (count > __MAX_OUT) throw new RangeError('script array allocation exceeds limit');
    return __nativeFill.apply(this, arguments);
};
const __guardedJoin = function(separator) {
    const len = Number(this.length);
    if (len > __MAX_OUT) throw new RangeError('script array join exceeds limit');
    const sep = separator === undefined ? ',' : String(separator);
    if (sep.length * Math.max(0, len - 1) > __MAX_OUT) {
        throw new RangeError('script array join exceeds limit');
    }
    return __nativeJoin.apply(this, arguments);
};
try {
    Object.defineProperty(Array.prototype, 'fill', {
        value: __guardedFill, writable: true, configurable: true,
    });
    Object.defineProperty(Array.prototype, 'join', {
        value: __guardedJoin, writable: true, configurable: true,
    });
} catch (_) {}
function __budgetReplacer() {
    __budget = __MAX_BUDGET;
    return function(key, value) {
        if (typeof value === 'string') {
            __budget -= __utf8Len(value) + 3;
            if (__budget < 0) throw new RangeError('script output exceeds 16 MiB');
        } else if (typeof key === 'string' && key.length > 0) {
            __budget -= __utf8Len(key) + 3;
            if (__budget < 0) throw new RangeError('script output exceeds 16 MiB');
        }
        return value;
    };
}
return function(value) {
    return __nativeStringify(value, __budgetReplacer());
};
})()`)
	if err != nil {
		return nil, fmt.Errorf("override runtime guard init failed: %v", err)
	}
	jsonStringify, ok := goja.AssertFunction(safeStringifyVal)
	if !ok {
		return nil, fmt.Errorf("override runtime guard is not callable")
	}
	stringFn, _ := goja.AssertFunction(vm.Get("String"))

	// JSON is injected as a string and parsed inside JS, never as a reflected Go map.
	if err = vm.Set("__inputJSON", string(input)); err != nil {
		return nil, err
	}
	if _, err = vm.RunString(`const console = Object.freeze({log(){},info(){},warn(){},error(){},debug(){}}); const __config = JSON.parse(__inputJSON); if (!__config['proxy-providers']) __config['proxy-providers'] = {};`); err != nil {
		return nil, err
	}
	if _, err = vm.RunScript("override.js", source); err != nil {
		return nil, fmt.Errorf("override script: %w", err)
	}
	value, err := vm.RunString(`main(__config)`)
	if err != nil {
		return nil, fmt.Errorf("override main: %w", err)
	}
	if value.ExportType() == reflect.TypeOf((*goja.Promise)(nil)) {
		promise := value.Export().(*goja.Promise)
		switch promise.State() {
		case goja.PromiseStateFulfilled:
			value = promise.Result()
		case goja.PromiseStateRejected:
			return nil, fmt.Errorf("override rejected: %s", formatJSValue(stringFn, promise.Result()))
		default:
			return nil, fmt.Errorf("override returned an unsettled Promise; timers and I/O are unavailable")
		}
	}
	if goja.IsUndefined(value) || goja.IsNull(value) {
		return raw, nil
	}
	if _, ok := value.(*goja.Object); !ok {
		return nil, fmt.Errorf("override result: main must return a configuration object")
	}
	if _, isFunc := goja.AssertFunction(value); isFunc {
		return nil, fmt.Errorf("override result: main must return a configuration object")
	}
	isArrVal, err := arrayIsArray(goja.Undefined(), value)
	if err != nil {
		return nil, fmt.Errorf("override result: %w", err)
	}
	if isArrVal.ToBoolean() {
		return nil, fmt.Errorf("override result: main must return a configuration object")
	}
	strVal, err := jsonStringify(goja.Undefined(), value)
	if err != nil {
		return nil, fmt.Errorf("override result: %w", err)
	}
	if strVal == nil || goja.IsUndefined(strVal) {
		return nil, fmt.Errorf("override result: main must return a configuration object")
	}
	output := strVal.String()
	if len(output) > maxOutputBytes {
		return nil, fmt.Errorf("script output exceeds 16 MiB")
	}
	var result map[string]any
	if err = decodeJSONWithInts([]byte(output), &result); err != nil || result == nil {
		return nil, fmt.Errorf("main must return a JSON configuration object")
	}
	return result, nil
}

//export MihomoEvaluateScript
func MihomoEvaluateScript(configText, source *C.char) *C.char {
	response := map[string]any{}
	var raw map[string]any
	err := yaml.Unmarshal([]byte(C.GoString(configText)), &raw)
	if err == nil {
		if raw == nil {
			raw = map[string]any{}
		}
		var result map[string]any
		result, err = evaluateScript(raw, C.GoString(source), 2*time.Second)
		if err == nil {
			response["config"] = result
		}
	}
	if err != nil {
		response["error"] = err.Error()
	}
	data, _ := json.Marshal(response)
	return C.CString(string(data))
}
