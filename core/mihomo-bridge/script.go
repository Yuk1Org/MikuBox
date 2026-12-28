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
	"unicode/utf8"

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

const maxRejectionErrorBytes = 4096

func truncateUTF8(s string, maxBytes int) string {
	if len(s) <= maxBytes {
		return s
	}
	cut := maxBytes
	for cut > 0 && !utf8.RuneStart(s[cut]) {
		cut--
	}
	return s[:cut] + "... (truncated)"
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
			return truncateUTF8(strVal.String(), maxRejectionErrorBytes)
		}
	}
	return "unprintable rejection"
}

// jsonEscapedStringBytes counts the exact UTF-8 byte length of s when encoded
// by JSON.stringify (excluding outer quotes), stopping once total exceeds limit.
func jsonEscapedStringBytes(s goja.String, limit int) int {
	n := s.Length()
	total := 0
	for i := 0; i < n; i++ {
		c := s.CharAt(i)
		switch {
		case c == '"' || c == '\\' || c == '\b' || c == '\f' || c == '\n' || c == '\r' || c == '\t':
			total += 2
		case c < 0x20:
			total += 6
		case c < 0x80:
			total += 1
		case c < 0x800:
			total += 2
		case c >= 0xD800 && c <= 0xDBFF:
			if i+1 < n {
				low := s.CharAt(i + 1)
				if low >= 0xDC00 && low <= 0xDFFF {
					total += 4 // valid surrogate pair -> 4-byte UTF-8 rune
					i++
					break
				}
			}
			total += 6 // unpaired high surrogate -> \udxxx
		case c >= 0xDC00 && c <= 0xDFFF:
			total += 6 // unpaired low surrogate -> \udxxx
		default:
			total += 3
		}
		if total > limit {
			return total
		}
	}
	return total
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
	guardInitVal, err := vm.RunScript("script-guards.js", `(function(__jsonLen) {
"use strict";
const __call0 = Function.prototype.call;
const __apply0 = Function.prototype.apply;
const __bind = Function.prototype.bind;
const __call = __call0.call(__bind, __call0, __call0);
const __apply = __call0.call(__bind, __call0, __apply0);
const __nativeStringify = JSON.stringify;
const __nativeRepeat = String.prototype.repeat;
const __nativePadStart = String.prototype.padStart;
const __nativePadEnd = String.prototype.padEnd;
const __nativeReplace = String.prototype.replace;
const __nativeReplaceAll = String.prototype.replaceAll;
const __nativeSplit = String.prototype.split;
const __nativeStrSlice = String.prototype.slice;
const __nativeIndexOf = String.prototype.indexOf;
const __nativeFill = Array.prototype.fill;
const __nativeJoin = Array.prototype.join;
const __nativeArraySlice = Array.prototype.slice;
const __nativePush = Array.prototype.push;
const __nativeSort = Array.prototype.sort;
const __nativeConcat = Array.prototype.concat;
const __nativeFlat = Array.prototype.flat;
const __Number = Number;
const __isFinite = Number.isFinite;
const __isNaN = Number.isNaN;
const __trunc = Math.trunc;
const __floor = Math.floor;
const __ceil = Math.ceil;
const __max = Math.max;
const __min = Math.min;
const __String = String;
const __RangeError = RangeError;
const __TypeError = TypeError;
const __Array = Array;
const __isArray = Array.isArray;
const __objCreate = Object.create;
const __objKeys = Object.keys;
const __defineProperty = Object.defineProperty;
const __getOwnPropDesc = Object.getOwnPropertyDescriptor;
const __setPrototypeOf = Object.setPrototypeOf;
const __objToString = Object.prototype.toString;
const __symbolIsConcatSpreadable = (typeof Symbol === 'function' && Symbol.isConcatSpreadable) || null;
const __dateGetTime = Date.prototype.getTime;
const __regexpExec = RegExp.prototype.exec;
const __mapHas = typeof Map === 'function' ? Map.prototype.has : null;
const __setHas = typeof Set === 'function' ? Set.prototype.has : null;
const __MAX_OUT = `+strconv.Itoa(maxOutputBytes)+`;
const __MAX_BUDGET = __MAX_OUT;
const __MAX_ARRAY_ELEMS = 1 << 20;
const __MAX_SPLIT_ELEMS = 262144;
const __MAX_BUFFER_BYTES = 1 << 20;
const __MAX_SAFE_INT = 9007199254740991;
let __budget = __MAX_BUDGET;

const __toIntegerOrInfinity = function(v) {
    const n = __Number(v);
    if (__isNaN(n) || n === 0) return 0;
    if (!__isFinite(n)) return n;
    return __trunc(n);
};

const __toLength = function(v) {
    const n = __toIntegerOrInfinity(v);
    if (n <= 0) return 0;
    if (n > __MAX_SAFE_INT) return __MAX_SAFE_INT;
    return n;
};

const __guardedRepeat = function(count) {
    if (this === null || this === undefined) {
        throw new __TypeError('String.prototype.repeat called on null or undefined');
    }
    const s = __String(this);
    const n = __Number(count);
    if (__isNaN(n) || n === 0 || s.length === 0) {
        return __call(__nativeRepeat, s, n);
    }
    if (n < 0 || !__isFinite(n)) {
        throw new __RangeError('Invalid count value');
    }
    const k = __trunc(n);
    if (k > 0) {
        if (k > __MAX_BUDGET || s.length > __MAX_BUDGET || s.length > __MAX_BUDGET / k) {
            throw new __RangeError('script string allocation exceeds limit');
        }
        const unit = __jsonLen(s, __MAX_BUDGET);
        if (unit > __MAX_BUDGET / k) {
            throw new __RangeError('script string allocation exceeds limit');
        }
    }
    return __call(__nativeRepeat, s, k);
};

const __makeGuardedPad = function(nativePad, name) {
    return function(maxLength, fillString) {
        if (this === null || this === undefined) {
            throw new __TypeError('String.prototype.' + name + ' called on null or undefined');
        }
        const s = __String(this);
        const target = __toIntegerOrInfinity(maxLength);
        if (target <= s.length) {
            return s;
        }
        if (target > __MAX_BUDGET) {
            throw new __RangeError('script string allocation exceeds limit');
        }
        const fill = fillString === undefined ? ' ' : __String(fillString);
        if (fill.length === 0) {
            return s;
        }
        const padLen = target - s.length;
        const sBytes = __jsonLen(s, __MAX_BUDGET);
        const fullReps = __floor(padLen / fill.length);
        let estBytes = sBytes;
        if (fullReps > 0) {
            const fillBytes = __jsonLen(fill, __MAX_BUDGET);
            if (fillBytes > (__MAX_BUDGET - estBytes) / fullReps) {
                throw new __RangeError('script string allocation exceeds limit');
            }
            estBytes += fullReps * fillBytes;
        }
        const rem = padLen % fill.length;
        if (rem > 0) {
            const tail = __call(__nativeStrSlice, fill, 0, rem);
            estBytes += __jsonLen(tail, __MAX_BUDGET - estBytes + 1);
        }
        if (estBytes > __MAX_BUDGET) {
            throw new __RangeError('script string allocation exceeds limit');
        }
        return __call(nativePad, s, target, fill);
    };
};

const __expandReplacement = function(repStr, args, totalRef) {
    const last = args[args.length - 1];
    const hasGroups = last !== null && typeof last === 'object';
    const whole = __String(hasGroups ? args[args.length - 2] : args[args.length - 1]);
    const offset = __Number(hasGroups ? args[args.length - 3] : args[args.length - 2]);
    const groups = hasGroups ? last : undefined;
    const match = __String(args[0]);
    const capEnd = hasGroups ? args.length - 3 : args.length - 2;
    let out = '';
    const rlen = repStr.length;
    let i = 0;
    while (i < rlen) {
        const nextDollar = __call(__nativeIndexOf, repStr, '$', i);
        if (nextDollar === -1) {
            const tailLen = rlen - i;
            if (totalRef.total - match.length + out.length + tailLen > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += __call(__nativeStrSlice, repStr, i);
            break;
        }
        if (nextDollar > i) {
            const chunkLen = nextDollar - i;
            if (totalRef.total - match.length + out.length + chunkLen > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += __call(__nativeStrSlice, repStr, i, nextDollar);
            i = nextDollar;
        }
        if (i + 1 >= rlen) {
            if (totalRef.total - match.length + out.length + 1 > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += '$';
            break;
        }
        const next = repStr[i + 1];
        if (next === '$') {
            out += '$';
            i += 2;
        } else if (next === '&') {
            if (totalRef.total - match.length + out.length + match.length > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += match;
            i += 2;
        } else if (next === '` + "`" + `') {
            if (totalRef.total - match.length + out.length + offset > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += __call(__nativeStrSlice, whole, 0, offset);
            i += 2;
        } else if (next === "'") {
            const tailStart = offset + match.length;
            const tailLen = __max(0, whole.length - tailStart);
            if (totalRef.total - match.length + out.length + tailLen > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += __call(__nativeStrSlice, whole, tailStart);
            i += 2;
        } else if (next >= '0' && next <= '9') {
            let idx = next.charCodeAt(0) - 48;
            let consumed = 2;
            if (i + 2 < rlen) {
                const d2 = repStr.charCodeAt(i + 2) - 48;
                if (d2 >= 0 && d2 <= 9) {
                    const two = idx * 10 + d2;
                    if (two >= 1 && two < capEnd) {
                        idx = two;
                        consumed = 3;
                    }
                }
            }
            if (idx >= 1 && idx < capEnd) {
                const cap = args[idx] === undefined ? '' : __String(args[idx]);
                if (totalRef.total - match.length + out.length + cap.length > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                out += cap;
                i += consumed;
            } else {
                out += '$';
                i++;
            }
        } else if (next === '<' && groups !== undefined) {
            const close = __call(__nativeIndexOf, repStr, '>', i + 2);
            if (close !== -1) {
                const name = __call(__nativeStrSlice, repStr, i + 2, close);
                const gval = groups[name];
                const gstr = gval === undefined ? '' : __String(gval);
                if (totalRef.total - match.length + out.length + gstr.length > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                out += gstr;
                i = close + 1;
            } else {
                out += '$';
                i++;
            }
        } else {
            out += '$';
            i++;
        }
        if (totalRef.total - match.length + out.length > __MAX_BUDGET) {
            throw new __RangeError('script string replace exceeds limit');
        }
    }
    totalRef.total += out.length - match.length;
    if (totalRef.total > __MAX_BUDGET) {
        throw new __RangeError('script string replace exceeds limit');
    }
    return out;
};

const __makeGuardedReplace = function(nativeReplace, isAll, name) {
    return function(searchValue, replaceValue) {
        if (this === null || this === undefined) {
            throw new __TypeError('String.prototype.' + name + ' called on null or undefined');
        }
        const s = __String(this);
        if (s.length > __MAX_BUDGET) {
            throw new __RangeError('script string replace exceeds limit');
        }
        const totalRef = { total: s.length };
        if (typeof replaceValue === 'function') {
            const wrappedFn = function() {
                const match = __String(arguments[0]);
                const out = __String(__apply(replaceValue, undefined, arguments));
                totalRef.total += out.length - match.length;
                if (totalRef.total > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                return out;
            };
            return __call(nativeReplace, s, searchValue, wrappedFn);
        }
        const repStr = __String(replaceValue);
        if (repStr.length > __MAX_BUDGET) {
            throw new __RangeError('script string replace exceeds limit');
        }
        const hasDollar = __call(__nativeIndexOf, repStr, '$') !== -1;
        if (!isAll && !hasDollar && typeof searchValue === 'string') {
            if (s.length + repStr.length > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            return __call(nativeReplace, s, searchValue, repStr);
        }
        if (!hasDollar) {
            const wrappedNoDollar = function(match) {
                const mlen = __String(match).length;
                totalRef.total += repStr.length - mlen;
                if (totalRef.total > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                return repStr;
            };
            return __call(nativeReplace, s, searchValue, wrappedNoDollar);
        }
        const wrappedStr = function() {
            return __expandReplacement(repStr, arguments, totalRef);
        };
        return __call(nativeReplace, s, searchValue, wrappedStr);
    };
};

const __guardedSplit = function(separator, limit) {
    if (this === null || this === undefined) {
        throw new __TypeError('String.prototype.split called on null or undefined');
    }
    const s = __String(this);
    const lim = limit === undefined ? __MAX_SPLIT_ELEMS + 1 : (__Number(limit) >>> 0);
    if (lim === 0) {
        return [];
    }
    if (typeof separator === 'string' && separator.length === 0) {
        if (__min(s.length, lim) > __MAX_SPLIT_ELEMS) {
            throw new __RangeError('script string split exceeds limit');
        }
    }
    const effectiveLimit = __min(lim, __MAX_SPLIT_ELEMS + 1);
    const out = __call(__nativeSplit, s, separator, effectiveLimit);
    if (out.length > __MAX_SPLIT_ELEMS) {
        throw new __RangeError('script string split exceeds limit');
    }
    return out;
};

const __guardedFill = function(value, start, end) {
    if (this === null || this === undefined) {
        throw new __TypeError('Array.prototype.fill called on null or undefined');
    }
    const len = __toLength(this.length);
    const relStart = __toIntegerOrInfinity(start);
    const relEnd = end === undefined ? len : __toIntegerOrInfinity(end);
    const s = relStart < 0 ? __max(len + relStart, 0) : __min(relStart, len);
    const e = relEnd < 0 ? __max(len + relEnd, 0) : __min(relEnd, len);
    const count = __max(0, e - s);
    if (count > __MAX_ARRAY_ELEMS || e > __MAX_ARRAY_ELEMS) {
        throw new __RangeError('script array allocation exceeds limit');
    }
    // Execute in JS with resolved [s, e) so Proxy/getter receivers cannot swap
    // length after checking and vm.Interrupt stays responsive.
    for (let i = s; i < e; i++) {
        this[i] = value;
    }
    return this;
};

const __guardedJoin = function(separator) {
    if (this === null || this === undefined) {
        throw new __TypeError('Array.prototype.join called on null or undefined');
    }
    const len = __toLength(this.length);
    if (len > __MAX_OUT) {
        throw new __RangeError('script array join exceeds limit');
    }
    const sep = separator === undefined ? ',' : __String(separator);
    if (len > 1 && sep.length > __MAX_OUT / (len - 1)) {
        throw new __RangeError('script array join exceeds limit');
    }
    // Copy own array-index elements once into a null-prototype array-like object
    // to eliminate TOCTOU on Proxy/getter receivers and skip sparse holes quickly.
    const copy = __objCreate(null);
    let total = len > 1 ? sep.length * (len - 1) : 0;
    const keys = __objKeys(this);
    if (keys.length > __MAX_ARRAY_ELEMS) {
        throw new __RangeError('script array join exceeds limit');
    }
    for (let ki = 0; ki < keys.length; ki++) {
        const k = keys[ki];
        const idx = __Number(k);
        if (!__isFinite(idx) || idx < 0 || idx >= len || __floor(idx) !== idx) continue;
        const v = this[k];
        if (v === null || v === undefined) {
            copy[idx] = '';
        } else {
            const sv = __String(v);
            total += sv.length;
            if (total > __MAX_OUT) {
                throw new __RangeError('script array join exceeds limit');
            }
            copy[idx] = sv;
        }
    }
    copy.length = len;
    return __call(__nativeJoin, copy, sep);
};

const __isConcatSpreadable = function(v) {
    if (v === null || typeof v !== 'object') return false;
    if (__symbolIsConcatSpreadable !== null) {
        const flag = v[__symbolIsConcatSpreadable];
        if (flag !== undefined) return !!flag;
    }
    return __isArray(v);
};

const __guardedConcat = function() {
    if (this === null || this === undefined) {
        throw new __TypeError('Array.prototype.concat called on null or undefined');
    }
    // Pre-snapshot and validate total length before copying elements.
    const sources = [this];
    for (let i = 0; i < arguments.length; i++) {
        sources[i + 1] = arguments[i];
    }
    let totalLen = 0;
    const metas = [];
    for (let i = 0; i < sources.length; i++) {
        const item = sources[i];
        if (__isConcatSpreadable(item)) {
            const len = __toLength(item.length);
            totalLen += len;
            if (totalLen > __MAX_ARRAY_ELEMS) {
                throw new __RangeError('script array allocation exceeds limit');
            }
            metas[i] = len;
        } else {
            totalLen += 1;
            if (totalLen > __MAX_ARRAY_ELEMS) {
                throw new __RangeError('script array allocation exceeds limit');
            }
            metas[i] = -1;
        }
    }
    const tmp = __objCreate(null);
    let n = 0;
    for (let i = 0; i < sources.length; i++) {
        const item = sources[i];
        const len = metas[i];
        if (len >= 0) {
            for (let j = 0; j < len; j++) {
                if (j in item) {
                    tmp[n] = item[j];
                }
                n++;
            }
        } else {
            tmp[n] = item;
            n++;
        }
    }
    tmp.length = n;
    return __call(__nativeArraySlice, tmp, 0, n);
};

const __guardedFlat = function(depth) {
    if (this === null || this === undefined) {
        throw new __TypeError('Array.prototype.flat called on null or undefined');
    }
    const len = __toLength(this.length);
    let maxDepth = 1;
    if (depth !== undefined) {
        maxDepth = __toIntegerOrInfinity(depth);
        if (maxDepth < 0) maxDepth = 0;
    }
    const tmp = __objCreate(null);
    const segments = [];
    let segStart = 0;
    let n = 0;
    let visited = 0;
    const flushTmp = function() {
        if (n > segStart) {
            tmp.length = n;
            segments[segments.length] = __call(__nativeArraySlice, tmp, segStart, n);
            segStart = n;
        }
    };
    const flatten = function(src, srcLen, d) {
        const keys = __objKeys(src);
        const klen = keys.length;
        if (klen > __MAX_ARRAY_ELEMS) {
            throw new __RangeError('script array allocation exceeds limit');
        }
        if (d === 0 && klen === srcLen && __isArray(src)) {
            visited += srcLen;
            if (visited > __MAX_ARRAY_ELEMS || n + srcLen > __MAX_ARRAY_ELEMS) {
                throw new __RangeError('script array allocation exceeds limit');
            }
            if (srcLen > 0) {
                flushTmp();
                segments[segments.length] = __call(__nativeArraySlice, src, 0, srcLen);
                n += srcLen;
                segStart = n;
            }
            return;
        }
        const indices = [];
        let prev = -1;
        let needsSort = false;
        for (let ki = 0; ki < klen; ki++) {
            const idx = __Number(keys[ki]);
            if (__isFinite(idx) && idx >= 0 && idx < srcLen && __floor(idx) === idx) {
                if (idx < prev) needsSort = true;
                prev = idx;
                indices[indices.length] = idx;
            }
        }
        if (d === 0 && n + indices.length > __MAX_ARRAY_ELEMS) {
            throw new __RangeError('script array allocation exceeds limit');
        }
        if (needsSort) {
            __call(__nativeSort, indices, function(a, b) { return a - b; });
        }
        for (let j = 0; j < indices.length; j++) {
            visited++;
            if (visited > __MAX_ARRAY_ELEMS) {
                throw new __RangeError('script array allocation exceeds limit');
            }
            const elem = src[indices[j]];
            if (d > 0 && __isArray(elem)) {
                const subLen = __toLength(elem.length);
                flatten(elem, subLen, d - 1);
            } else {
                if (n >= __MAX_ARRAY_ELEMS) {
                    throw new __RangeError('script array allocation exceeds limit');
                }
                tmp[n] = elem;
                n++;
            }
        }
    };
    flatten(this, len, maxDepth);
    flushTmp();
    if (segments.length === 0) return [];
    if (segments.length === 1) return segments[0];
    const out = [];
    for (let si = 0; si < segments.length; si++) {
        __apply(__nativePush, out, segments[si]);
    }
    return out;
};

const __defineSafe = function(target, name, fn) {
    try {
        __defineProperty(target, name, { value: fn, writable: true, configurable: true });
    } catch (_) {}
};

__defineSafe(String.prototype, 'repeat', __guardedRepeat);
__defineSafe(String.prototype, 'padStart', __makeGuardedPad(__nativePadStart, 'padStart'));
__defineSafe(String.prototype, 'padEnd', __makeGuardedPad(__nativePadEnd, 'padEnd'));
__defineSafe(String.prototype, 'replace', __makeGuardedReplace(__nativeReplace, false, 'replace'));
__defineSafe(String.prototype, 'replaceAll', __makeGuardedReplace(__nativeReplaceAll, true, 'replaceAll'));
__defineSafe(String.prototype, 'split', __guardedSplit);
__defineSafe(Array.prototype, 'fill', __guardedFill);
__defineSafe(Array.prototype, 'join', __guardedJoin);
__defineSafe(Array.prototype, 'concat', __guardedConcat);
__defineSafe(Array.prototype, 'flat', __guardedFlat);

const __wrapBufferCtor = function(name) {
    const Native = globalThis[name];
    if (typeof Native !== 'function') return;
    const Wrapped = function(byteLength) {
        if (!new.target) {
            throw new __TypeError("Constructor " + name + " requires 'new'");
        }
        const n = __toIntegerOrInfinity(byteLength);
        if (n < 0 || !__isFinite(n)) {
            throw new __RangeError('Invalid array buffer length');
        }
        if (n > __MAX_BUFFER_BYTES) {
            throw new __RangeError('script buffer allocation exceeds limit');
        }
        return new Native(n);
    };
    try {
        __setPrototypeOf(Wrapped, Native);
        __defineProperty(Wrapped, 'prototype', { value: Native.prototype, writable: false, enumerable: false, configurable: false });
        __defineProperty(Native.prototype, 'constructor', { value: Wrapped, writable: true, enumerable: false, configurable: true });
        __defineProperty(globalThis, name, { value: Wrapped, writable: true, configurable: true });
    } catch (_) {}
};

__wrapBufferCtor('ArrayBuffer');
__wrapBufferCtor('SharedArrayBuffer');

const __typedNames = [
    'Int8Array', 'Uint8Array', 'Uint8ClampedArray',
    'Int16Array', 'Uint16Array', 'Int32Array', 'Uint32Array',
    'Float32Array', 'Float64Array', 'BigInt64Array', 'BigUint64Array',
];
for (let ti = 0; ti < __typedNames.length; ti++) {
    const name = __typedNames[ti];
    const Native = globalThis[name];
    if (typeof Native !== 'function') continue;
    const bpe = Native.BYTES_PER_ELEMENT || 1;
    const Wrapped = function(arg, byteOffset, length) {
        if (!new.target) {
            throw new __TypeError("Constructor " + name + " requires 'new'");
        }
        if (arg === null || typeof arg !== 'object') {
            const n = __toIntegerOrInfinity(arg);
            if (n < 0 || !__isFinite(n)) {
                throw new __RangeError('Invalid typed array length');
            }
            if (n > __MAX_BUFFER_BYTES / bpe) {
                throw new __RangeError('script buffer allocation exceeds limit');
            }
            return new Native(n);
        }
        const blen = arg.byteLength;
        if (typeof blen === 'number') {
            if (blen > __MAX_BUFFER_BYTES) {
                throw new __RangeError('script buffer allocation exceeds limit');
            }
            if (arguments.length === 1) return new Native(arg);
            if (arguments.length === 2) return new Native(arg, byteOffset);
            return new Native(arg, byteOffset, length);
        }
        const alen = __toLength(arg.length);
        if (alen > __MAX_BUFFER_BYTES / bpe) {
            throw new __RangeError('script buffer allocation exceeds limit');
        }
        const copy = [];
        for (let i = 0; i < alen; i++) {
            __defineProperty(copy, i, { value: arg[i], writable: true, enumerable: true, configurable: true });
        }
        return new Native(copy);
    };
    const nativeFrom = Native.from;
    const nativeOf = Native.of;
    try {
        __setPrototypeOf(Wrapped, Native);
        __defineProperty(Wrapped, 'BYTES_PER_ELEMENT', { value: bpe, writable: false, enumerable: false, configurable: false });
        __defineProperty(Wrapped, 'prototype', { value: Native.prototype, writable: false, enumerable: false, configurable: false });
        __defineProperty(Native.prototype, 'constructor', { value: Wrapped, writable: true, enumerable: false, configurable: true });
        if (typeof nativeFrom === 'function') {
            __defineSafe(Wrapped, 'from', function(source, mapFn, thisArg) {
                if (source !== null && typeof source === 'object') {
                    const slen = __toLength(source.length);
                    if (slen > __MAX_BUFFER_BYTES / bpe) {
                        throw new __RangeError('script buffer allocation exceeds limit');
                    }
                    const copy = [];
                    for (let i = 0; i < slen; i++) {
                        __defineProperty(copy, i, { value: source[i], writable: true, enumerable: true, configurable: true });
                    }
                    if (arguments.length === 1) return __call(nativeFrom, Native, copy);
                    if (arguments.length === 2) return __call(nativeFrom, Native, copy, mapFn);
                    return __call(nativeFrom, Native, copy, mapFn, thisArg);
                }
                if (arguments.length === 1) return __call(nativeFrom, Native, source);
                if (arguments.length === 2) return __call(nativeFrom, Native, source, mapFn);
                return __call(nativeFrom, Native, source, mapFn, thisArg);
            });
        }
        if (typeof nativeOf === 'function') {
            __defineSafe(Wrapped, 'of', function() {
                if (arguments.length > __MAX_BUFFER_BYTES / bpe) {
                    throw new __RangeError('script buffer allocation exceeds limit');
                }
                return __apply(nativeOf, Native, arguments);
            });
        }
        __defineProperty(globalThis, name, { value: Wrapped, writable: true, configurable: true });
    } catch (_) {}
}

const __isNonPlainBuiltin = function(value) {
    try { __call(__dateGetTime, value); return true; } catch (_) {}
    try { __call(__regexpExec, value, ''); return true; } catch (_) {}
    if (__mapHas !== null) {
        try { __call(__mapHas, value, undefined); return true; } catch (_) {}
    }
    if (__setHas !== null) {
        try { __call(__setHas, value, undefined); return true; } catch (_) {}
    }
    return false;
};

function __budgetReplacer() {
    __budget = __MAX_BUDGET;
    return function(key, value) {
        if (typeof key === 'string' && key.length > 0) {
            const klen = __jsonLen(key, __budget);
            __budget -= klen + 3;
            if (__budget < 0) throw new __RangeError('script output exceeds 16 MiB');
        }
        if (typeof value === 'string') {
            const vlen = __jsonLen(value, __budget);
            __budget -= vlen + 3;
            if (__budget < 0) throw new __RangeError('script output exceeds 16 MiB');
        } else if (typeof value === 'number' || typeof value === 'boolean') {
            __budget -= __String(value).length + 1;
            if (__budget < 0) throw new __RangeError('script output exceeds 16 MiB');
        } else if (value === null) {
            __budget -= 5;
            if (__budget < 0) throw new __RangeError('script output exceeds 16 MiB');
        } else if (typeof value === 'object') {
            __budget -= 2;
            if (__budget < 0) throw new __RangeError('script output exceeds 16 MiB');
        }
        return value;
    };
}
return function(value) {
    if (__call(__objToString, value) !== '[object Object]' || __isNonPlainBuiltin(value)) {
        throw new __TypeError('main must return a configuration object');
    }
    return __nativeStringify(value, __budgetReplacer());
};
})`)
	if err != nil {
		return nil, fmt.Errorf("override runtime guard init failed: %v", err)
	}
	guardInitFn, ok := goja.AssertFunction(guardInitVal)
	if !ok {
		return nil, fmt.Errorf("override runtime guard init is not callable")
	}
	jsonLenFn := vm.ToValue(func(call goja.FunctionCall) goja.Value {
		arg := call.Argument(0)
		if arg == nil || goja.IsUndefined(arg) || goja.IsNull(arg) {
			return vm.ToValue(0)
		}
		limit := maxOutputBytes
		if len(call.Arguments) > 1 {
			if l := int(call.Argument(1).ToInteger()); l >= 0 && l < limit {
				limit = l
			}
		}
		var s goja.String
		if gs, ok := arg.(goja.String); ok {
			s = gs
		} else if gs, ok := arg.ToString().(goja.String); ok {
			s = gs
		} else {
			return vm.ToValue(0)
		}
		return vm.ToValue(jsonEscapedStringBytes(s, limit))
	})
	safeStringifyVal, err := guardInitFn(goja.Undefined(), jsonLenFn)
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
