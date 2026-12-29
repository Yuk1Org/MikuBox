package main

/*
#include <stdlib.h>
*/
import "C"

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
	"strconv"
	"sync/atomic"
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

func scriptError(prefix string, err error) error {
	return fmt.Errorf("%s: %s", prefix, truncateUTF8(err.Error(), maxRejectionErrorBytes))
}

const (
	maxJSONParseElems = 1 << 18 // 262,144 containers/elements
	maxJSONParseDepth = 128
)

// validateJSONParseInput bounds size, nesting depth, and container/element count
// before delegating to Goja's uninterruptible native JSON.parse.
func validateJSONParseInput(s string, maxBytes, maxElems, maxDepth int) error {
	if len(s) > maxBytes {
		return fmt.Errorf("script JSON.parse input exceeds limit")
	}
	inString := false
	escaped := false
	depth := 0
	elems := 0
	for i := 0; i < len(s); i++ {
		c := s[i]
		if inString {
			if escaped {
				escaped = false
			} else if c == '\\' {
				escaped = true
			} else if c == '"' {
				inString = false
			}
			continue
		}
		switch c {
		case '"':
			inString = true
		case '{', '[':
			depth++
			if depth > maxDepth {
				return fmt.Errorf("script JSON.parse nesting exceeds limit")
			}
			elems++
			if elems > maxElems {
				return fmt.Errorf("script JSON.parse element count exceeds limit")
			}
		case '}', ']':
			if depth > 0 {
				depth--
			}
		case ',':
			elems++
			if elems > maxElems {
				return fmt.Errorf("script JSON.parse element count exceeds limit")
			}
		}
	}
	return nil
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
	if n == 0 {
		return 0
	}
	// Every non-ASCII UTF-16 code unit (or surrogate pair) encodes to strictly
	// more UTF-8 bytes than UTF-16 code units, so len(raw) == n iff s is pure
	// 7-bit ASCII. Scanning raw bytes avoids per-character interface dispatch.
	if raw := s.String(); len(raw) == n {
		total := 0
		for i := 0; i < n; i++ {
			c := raw[i]
			switch {
			case c == '"' || c == '\\' || c == '\b' || c == '\f' || c == '\n' || c == '\r' || c == '\t':
				total += 2
			case c < 0x20:
				total += 6
			default:
				total += 1
			}
			if total > limit {
				return total
			}
		}
		return total
	}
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
			retErr = fmt.Errorf("override panic: %s", truncateUTF8(fmt.Sprint(r), maxRejectionErrorBytes))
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
	var interrupted atomic.Bool
	timer := time.AfterFunc(timeout, func() {
		interrupted.Store(true)
		vm.Interrupt("script timed out")
	})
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
	rangeErrCtor := vm.Get("RangeError")
	guardInitVal, err := vm.RunScript("script-guards.js", `(function(__jsonLen, __validateJSON, __collectIterableGo, __isOrdinaryArray) {
"use strict";
const __call0 = Function.prototype.call;
const __apply0 = Function.prototype.apply;
const __bind = Function.prototype.bind;
const __call = __call0.call(__bind, __call0, __call0);
const __apply = __call0.call(__bind, __call0, __apply0);
const __nativeStringify = JSON.stringify;
const __nativeJSONParse = JSON.parse;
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
const __nativeArrayFrom = Array.from;
const __nativeArrayFlatMap = Array.prototype.flatMap;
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
const __RegExp = RegExp;
const __RangeError = RangeError;
const __TypeError = TypeError;
const __Array = Array;
const __isArray = Array.isArray;
const __objCreate = Object.create;
const __objKeys = Object.keys;
const __getOwnPropNames = Object.getOwnPropertyNames;
const __defineProperty = Object.defineProperty;
const __getOwnPropDesc = Object.getOwnPropertyDescriptor;
const __hasOwnProperty = Object.prototype.hasOwnProperty;
const __arrayProto = Array.prototype;
const __arraySpecies = typeof Symbol === 'function' ? Symbol.species : undefined;
const __arraySpeciesDesc = __arraySpecies === undefined ? undefined : __getOwnPropDesc(__Array, __arraySpecies);
const __getPrototypeOf = Object.getPrototypeOf;
const __objProto = Object.prototype;
const __objToString = Object.prototype.toString;
const __symbolIsConcatSpreadable = (typeof Symbol === 'function' && Symbol.isConcatSpreadable) || null;
const __symbolIterator = (typeof Symbol === 'function' && Symbol.iterator) || null;
const __symbolReplace = (typeof Symbol === 'function' && Symbol.replace) || null;
const __symbolSplit = (typeof Symbol === 'function' && Symbol.split) || null;
const __symbolMatch = (typeof Symbol === 'function' && Symbol.match) || null;
const __nativeArrayIter = __symbolIterator !== null ? Array.prototype[__symbolIterator] : null;
const __nativeRegExpReplace = __symbolReplace !== null ? RegExp.prototype[__symbolReplace] : null;
const __nativeRegExpSplit = __symbolSplit !== null ? RegExp.prototype[__symbolSplit] : null;
const __nativeRegExpMatch = __symbolMatch !== null ? RegExp.prototype[__symbolMatch] : null;
const __dateGetTime = Date.prototype.getTime;
const __regexpExec = RegExp.prototype.exec;
const __regexpGlobalDesc = __getOwnPropDesc(RegExp.prototype, 'global');
const __regexpGlobalGet = __regexpGlobalDesc && typeof __regexpGlobalDesc.get === 'function' ? __regexpGlobalDesc.get : null;
const __mapHas = typeof Map === 'function' ? Map.prototype.has : null;
const __setHas = typeof Set === 'function' ? Set.prototype.has : null;
const __weakMapHas = typeof WeakMap === 'function' ? WeakMap.prototype.has : null;
const __weakSetHas = typeof WeakSet === 'function' ? WeakSet.prototype.has : null;
const __errorProto = typeof Error === 'function' ? Error.prototype : null;
const __abByteLenDesc = typeof ArrayBuffer === 'function' ? __getOwnPropDesc(ArrayBuffer.prototype, 'byteLength') : null;
const __abByteLenGet = __abByteLenDesc && typeof __abByteLenDesc.get === 'function' ? __abByteLenDesc.get : null;
const __sabByteLenDesc = typeof SharedArrayBuffer === 'function' ? __getOwnPropDesc(SharedArrayBuffer.prototype, 'byteLength') : null;
const __sabByteLenGet = __sabByteLenDesc && typeof __sabByteLenDesc.get === 'function' ? __sabByteLenDesc.get : null;
const __taProto = typeof Uint8Array === 'function' ? __getPrototypeOf(Uint8Array.prototype) : null;
const __taByteLenDesc = __taProto ? __getOwnPropDesc(__taProto, 'byteLength') : null;
const __taByteLenGet = __taByteLenDesc && typeof __taByteLenDesc.get === 'function' ? __taByteLenDesc.get : null;
const __taLengthDesc = __taProto ? __getOwnPropDesc(__taProto, 'length') : null;
const __taLengthGet = __taLengthDesc && typeof __taLengthDesc.get === 'function' ? __taLengthDesc.get : null;
const __nativeTypedArrayJoin = __taProto && typeof __taProto.join === 'function' ? __taProto.join : null;
const __dvByteLenDesc = typeof DataView === 'function' ? __getOwnPropDesc(DataView.prototype, 'byteLength') : null;
const __dvByteLenGet = __dvByteLenDesc && typeof __dvByteLenDesc.get === 'function' ? __dvByteLenDesc.get : null;
const __MAX_OUT = `+strconv.Itoa(maxOutputBytes)+`;
const __MAX_BUDGET = __MAX_OUT;
const __MAX_ARRAY_ELEMS = 1 << 20;
const __MAX_SPLIT_ELEMS = 262144;
const __MAX_BUFFER_BYTES = 1 << 20;
const __MAX_SAFE_INT = 9007199254740991;
let __budget = __MAX_BUDGET;

const __getArrayBufferByteLength = function(v) {
    if (__abByteLenGet !== null) {
        try { return __call(__abByteLenGet, v); } catch (_) {}
    }
    if (__sabByteLenGet !== null) {
        try { return __call(__sabByteLenGet, v); } catch (_) {}
    }
    return -1;
};

const __getTypedArrayByteLength = function(v) {
    if (__taByteLenGet !== null) {
        try { return __call(__taByteLenGet, v); } catch (_) {}
    }
    return -1;
};

const __isDataView = function(v) {
    if (__dvByteLenGet !== null) {
        try { __call(__dvByteLenGet, v); return true; } catch (_) {}
    }
    return false;
};

const __isError = function(v) {
    if (__errorProto === null) return false;
    let p = v;
    while (p !== null && p !== undefined) {
        p = __getPrototypeOf(p);
        if (p === __errorProto) return true;
    }
    return false;
};

const __collectIterable = function(iterable, iterMethod, maxElems, errMsg) {
    return __collectIterableGo(iterable, iterMethod, maxElems, errMsg);
};

const __isRegExp = function(v) {
    if (v === null || typeof v !== 'object') return false;
    if (__regexpGlobalGet !== null) {
        try { __call(__regexpGlobalGet, v); return true; } catch (_) {}
    }
    return false;
};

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
    const n = __toIntegerOrInfinity(count);
    if (n < 0 || !__isFinite(n)) {
        throw new __RangeError('Invalid count value');
    }
    if (n === 0 || s.length === 0) {
        return '';
    }
    if (n > __MAX_BUDGET || s.length > __MAX_BUDGET || s.length > __MAX_BUDGET / n) {
        throw new __RangeError('script string allocation exceeds limit');
    }
    const unit = __jsonLen(s, __MAX_BUDGET);
    if (unit > __MAX_BUDGET / n) {
        throw new __RangeError('script string allocation exceeds limit');
    }
    return __call(__nativeRepeat, s, n);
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
        } else if (next === '`+"`"+`') {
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

const __compileReplacement = function(repStr) {
    const rlen = repStr.length;
    const tokens = [];
    let staticLen = 0;
    let matchRefs = 0;
    let simpleMatchOnly = true;
    let lit = '';
    let i = 0;
    const flushLit = function() {
        if (lit.length > 0) {
            tokens[tokens.length] = { t: 0, s: lit };
            staticLen += lit.length;
            lit = '';
        }
    };
    while (i < rlen) {
        const nextDollar = __call(__nativeIndexOf, repStr, '$', i);
        if (nextDollar === -1) {
            lit += __call(__nativeStrSlice, repStr, i);
            break;
        }
        if (nextDollar > i) {
            lit += __call(__nativeStrSlice, repStr, i, nextDollar);
            i = nextDollar;
        }
        if (i + 1 >= rlen) {
            lit += '$';
            break;
        }
        const next = repStr[i + 1];
        if (next === '$') {
            lit += '$';
            i += 2;
        } else if (next === '&') {
            flushLit();
            tokens[tokens.length] = { t: 1 };
            matchRefs++;
            i += 2;
        } else if (next === '`+"`"+`') {
            flushLit();
            tokens[tokens.length] = { t: 2 };
            simpleMatchOnly = false;
            i += 2;
        } else if (next === "'") {
            flushLit();
            tokens[tokens.length] = { t: 3 };
            simpleMatchOnly = false;
            i += 2;
        } else if (next >= '0' && next <= '9') {
            flushLit();
            const d1 = next.charCodeAt(0) - 48;
            let d2 = -1;
            let c2 = '';
            let step = 2;
            if (i + 2 < rlen) {
                const ch2 = repStr[i + 2];
                if (ch2 >= '0' && ch2 <= '9') {
                    d2 = ch2.charCodeAt(0) - 48;
                    c2 = ch2;
                    step = 3;
                }
            }
            tokens[tokens.length] = { t: 4, d1: d1, d2: d2, c1: next, c2: c2 };
            simpleMatchOnly = false;
            i += step;
        } else if (next === '<') {
            const close = __call(__nativeIndexOf, repStr, '>', i + 2);
            if (close !== -1) {
                const name = __call(__nativeStrSlice, repStr, i + 2, close);
                if (__call(__nativeIndexOf, name, '$') !== -1) {
                    return null;
                }
                flushLit();
                tokens[tokens.length] = { t: 5, name: name, raw: '$<' + name + '>' };
                simpleMatchOnly = false;
                i = close + 1;
            } else {
                lit += '$';
                i++;
            }
        } else {
            lit += '$';
            i++;
        }
    }
    flushLit();
    return { tokens: tokens, staticLen: staticLen, matchRefs: matchRefs, simpleMatchOnly: simpleMatchOnly };
};

const __makeReplacementCallback = function(repStr, totalRef) {
    const compiled = __compileReplacement(repStr);
    if (compiled === null) {
        return function() {
            return __expandReplacement(repStr, arguments, totalRef);
        };
    }
    const tokens = compiled.tokens;
    const tlen = tokens.length;
    const staticLen = compiled.staticLen;
    if (compiled.simpleMatchOnly) {
        const matchRefs = compiled.matchRefs;
        if (matchRefs === 0) {
            const constantOut = tlen === 0 ? '' : tokens[0].s;
            const constLen = constantOut.length;
            return function(match) {
                const mlen = __String(match).length;
                totalRef.total += constLen - mlen;
                if (totalRef.total > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                return constantOut;
            };
        }
        return function(match) {
            const m = __String(match);
            const mlen = m.length;
            const nextTotal = totalRef.total + staticLen + (matchRefs - 1) * mlen;
            if (nextTotal > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            totalRef.total = nextTotal;
            let out = '';
            for (let k = 0; k < tlen; k++) {
                const tok = tokens[k];
                out += tok.t === 0 ? tok.s : m;
            }
            return out;
        };
    }
    return function() {
        const args = arguments;
        const last = args[args.length - 1];
        const hasGroups = last !== null && typeof last === 'object';
        const whole = __String(hasGroups ? args[args.length - 2] : args[args.length - 1]);
        const offset = __Number(hasGroups ? args[args.length - 3] : args[args.length - 2]);
        const groups = hasGroups ? last : undefined;
        const match = __String(args[0]);
        const mlen = match.length;
        const capEnd = hasGroups ? args.length - 3 : args.length - 2;
        if (totalRef.total - mlen + staticLen > __MAX_BUDGET) {
            throw new __RangeError('script string replace exceeds limit');
        }
        let out = '';
        for (let k = 0; k < tlen; k++) {
            const tok = tokens[k];
            const tt = tok.t;
            let piece;
            if (tt === 0) {
                piece = tok.s;
            } else if (tt === 1) {
                piece = match;
            } else if (tt === 2) {
                if (totalRef.total - mlen + out.length + offset > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                piece = __call(__nativeStrSlice, whole, 0, offset);
            } else if (tt === 3) {
                const tailStart = offset + mlen;
                const tailLen = __max(0, whole.length - tailStart);
                if (totalRef.total - mlen + out.length + tailLen > __MAX_BUDGET) {
                    throw new __RangeError('script string replace exceeds limit');
                }
                piece = __call(__nativeStrSlice, whole, tailStart);
            } else if (tt === 4) {
                const two = tok.d2 >= 0 ? tok.d1 * 10 + tok.d2 : -1;
                if (two >= 1 && two < capEnd) {
                    piece = args[two] === undefined ? '' : __String(args[two]);
                } else if (tok.d1 >= 1 && tok.d1 < capEnd) {
                    const cap = args[tok.d1] === undefined ? '' : __String(args[tok.d1]);
                    piece = tok.d2 >= 0 ? cap + tok.c2 : cap;
                } else {
                    piece = tok.d2 >= 0 ? '$' + tok.c1 + tok.c2 : '$' + tok.c1;
                }
            } else {
                if (groups === undefined) {
                    piece = tok.raw;
                } else {
                    const gval = groups[tok.name];
                    piece = gval === undefined ? '' : __String(gval);
                }
            }
            if (totalRef.total - mlen + out.length + piece.length > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            out += piece;
        }
        totalRef.total += out.length - mlen;
        if (totalRef.total > __MAX_BUDGET) {
            throw new __RangeError('script string replace exceeds limit');
        }
        return out;
    };
};

const __makeGuardedReplace = function(nativeReplace, isAll, name) {
    return function(searchValue, replaceValue) {
        if (this === null || this === undefined) {
            throw new __TypeError('String.prototype.' + name + ' called on null or undefined');
        }
        if (searchValue !== null && searchValue !== undefined && __symbolReplace !== null) {
            const replacer = searchValue[__symbolReplace];
            if (replacer === __guardedRegExpReplace) {
                if (isAll) {
                    const isRx = __symbolMatch !== null ? searchValue[__symbolMatch] : undefined;
                    const treatedAsRegExp = isRx !== undefined ? !!isRx : __isRegExp(searchValue);
                    if (treatedAsRegExp) {
                        const flags = searchValue.flags;
                        if (flags === null || flags === undefined || __call(__nativeIndexOf, __String(flags), 'g') === -1) {
                            throw new __TypeError('String.prototype.replaceAll called with a non-global RegExp argument');
                        }
                    }
                }
                return __call(__guardedRegExpReplace, searchValue, this, replaceValue);
            }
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
        return __call(nativeReplace, s, searchValue, __makeReplacementCallback(repStr, totalRef));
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

const __guardedRegExpReplace = function(str, replaceValue) {
    if (this === null || typeof this !== 'object') {
        throw new __TypeError('RegExp.prototype[Symbol.replace] called on non-object');
    }
    const s = __String(str);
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
        return __call(__nativeRegExpReplace, this, s, wrappedFn);
    }
    const repStr = __String(replaceValue);
    if (repStr.length > __MAX_BUDGET) {
        throw new __RangeError('script string replace exceeds limit');
    }
    const hasDollar = __call(__nativeIndexOf, repStr, '$') !== -1;
    if (!hasDollar) {
        const wrappedNoDollar = function(match) {
            const mlen = __String(match).length;
            totalRef.total += repStr.length - mlen;
            if (totalRef.total > __MAX_BUDGET) {
                throw new __RangeError('script string replace exceeds limit');
            }
            return repStr;
        };
        return __call(__nativeRegExpReplace, this, s, wrappedNoDollar);
    }
    return __call(__nativeRegExpReplace, this, s, __makeReplacementCallback(repStr, totalRef));
};

const __guardedRegExpSplit = function(str, limit) {
    if (this === null || typeof this !== 'object') {
        throw new __TypeError('RegExp.prototype[Symbol.split] called on non-object');
    }
    const s = __String(str);
    const lim = limit === undefined ? __MAX_SPLIT_ELEMS + 1 : (__Number(limit) >>> 0);
    if (lim === 0) {
        return [];
    }
    const effectiveLimit = __min(lim, __MAX_SPLIT_ELEMS + 1);
    const out = __call(__nativeRegExpSplit, this, s, effectiveLimit);
    if (out.length > __MAX_SPLIT_ELEMS) {
        throw new __RangeError('script string split exceeds limit');
    }
    return out;
};

const __guardedRegExpMatch = function(str) {
    if (this === null || typeof this !== 'object') {
        throw new __TypeError('RegExp.prototype[Symbol.match] called on non-object');
    }
    const s = __String(str);
    const global = !!this.global;
    if (!global) {
        let realGlobal = false;
        if (__regexpGlobalGet !== null) {
            try { realGlobal = __call(__regexpGlobalGet, this) === true; } catch (_) {}
        }
        if (realGlobal) {
            const execFn = this.exec;
            const res = typeof execFn === 'function' ? __call(execFn, this, s) : __call(__regexpExec, this, s);
            if (typeof res !== 'object') {
                throw new __TypeError('RegExp exec method returned something other than an Object or null');
            }
            return res;
        }
        return __call(__nativeRegExpMatch, this, s);
    }
    const fullUnicode = !!this.unicode;
    const execFn = this.exec;
    const customExec = typeof execFn === 'function' && execFn !== __regexpExec;
    let isRealRegExp = false;
    let realGlobal = false;
    if (__regexpGlobalGet !== null) {
        try { realGlobal = __call(__regexpGlobalGet, this) === true; isRealRegExp = true; } catch (_) {}
    }
    this.lastIndex = 0;
    const tmp = __objCreate(null);
    let n = 0;
    let totalBytes = 0;
    if (isRealRegExp && realGlobal && !customExec && __nativeRegExpReplace !== null) {
        __call(__nativeRegExpReplace, this, s, function(matchStr) {
            if (n >= __MAX_SPLIT_ELEMS) {
                throw new __RangeError('script match exceeds limit');
            }
            totalBytes += matchStr.length;
            if (totalBytes > __MAX_OUT) {
                throw new __RangeError('script match exceeds limit');
            }
            tmp[n] = matchStr;
            n++;
            return '';
        });
        if (n === 0) return null;
        tmp.length = n;
        return __call(__nativeArraySlice, tmp, 0, n);
    }
    while (true) {
        const res = customExec ? __call(execFn, this, s) : __call(__regexpExec, this, s);
        if (res === null || res === undefined) {
            if (n === 0) return null;
            tmp.length = n;
            return __call(__nativeArraySlice, tmp, 0, n);
        }
        if (typeof res !== 'object') {
            throw new __TypeError('RegExp exec method returned something other than an Object or null');
        }
        const matchStr = __String(res[0]);
        if (n >= __MAX_SPLIT_ELEMS) {
            throw new __RangeError('script match exceeds limit');
        }
        totalBytes += matchStr.length;
        if (totalBytes > __MAX_OUT) {
            throw new __RangeError('script match exceeds limit');
        }
        tmp[n] = matchStr;
        if (matchStr === '') {
            const thisIndex = __toLength(this.lastIndex);
            let nextIndex = thisIndex + 1;
            if (fullUnicode && thisIndex < s.length) {
                const first = s.charCodeAt(thisIndex);
                if (first >= 0xD800 && first <= 0xDBFF && thisIndex + 1 < s.length) {
                    const second = s.charCodeAt(thisIndex + 1);
                    if (second >= 0xDC00 && second <= 0xDFFF) {
                        nextIndex = thisIndex + 2;
                    }
                }
            }
            this.lastIndex = nextIndex;
        }
        n++;
    }
};

const __guardedStrMatch = function(regexp) {
    if (this === null || this === undefined) {
        throw new __TypeError('String.prototype.match called on null or undefined');
    }
    if (regexp !== undefined && regexp !== null && __symbolMatch !== null) {
        const matcher = regexp[__symbolMatch];
        if (matcher !== undefined) {
            return __call(matcher, regexp, this);
        }
    }
    const s = __String(this);
    const rx = new __RegExp(regexp);
    return __call(__guardedRegExpMatch, rx, s);
};

const __guardedTypedArrayJoin = function(separator) {
    const taLen = __call(__taLengthGet, this);
    if (taLen > __MAX_ARRAY_ELEMS || taLen > __MAX_OUT) {
        throw new __RangeError('script typed array join exceeds limit');
    }
    const sep = separator === undefined ? ',' : __String(separator);
    if (taLen > 1 && sep.length > __MAX_OUT / (taLen - 1)) {
        throw new __RangeError('script typed array join exceeds limit');
    }
    const sepTotal = taLen > 1 ? sep.length * (taLen - 1) : 0;
    if (sepTotal + taLen > __MAX_OUT) {
        throw new __RangeError('script typed array join exceeds limit');
    }
    if (taLen > 0 && sepTotal + taLen * 25 > __MAX_OUT) {
        let total = sepTotal;
        for (let i = 0; i < taLen; i++) {
            total += __String(this[i]).length;
            if (total > __MAX_OUT) {
                throw new __RangeError('script typed array join exceeds limit');
            }
        }
    }
    return __call(__nativeTypedArrayJoin, this, sep);
};

const __guardedArrayFrom = function(items, mapFn, thisArg) {
    if (items === null || items === undefined) {
        throw new __TypeError('Cannot convert undefined or null to object');
    }
    const mapping = mapFn !== undefined;
    if (mapping && typeof mapFn !== 'function') {
        throw new __TypeError('mapFn is not a function');
    }
    if (typeof items === 'string' && items.length > __MAX_ARRAY_ELEMS) {
        throw new __RangeError('script array allocation exceeds limit');
    }
    const iterMethod = __symbolIterator !== null ? items[__symbolIterator] : undefined;
    if (iterMethod !== undefined && iterMethod !== null) {
        if (iterMethod === __nativeArrayIter && __isArray(items) && items.length > __MAX_ARRAY_ELEMS) {
            throw new __RangeError('script array allocation exceeds limit');
        }
        const collected = __collectIterable(items, iterMethod, __MAX_ARRAY_ELEMS, 'script array allocation exceeds limit');
        if (!mapping && (this === __Array || this === undefined)) return collected;
        if (arguments.length === 1) return __call(__nativeArrayFrom, this, collected);
        if (arguments.length === 2) return __call(__nativeArrayFrom, this, collected, mapFn);
        return __call(__nativeArrayFrom, this, collected, mapFn, thisArg);
    }
    const len = __toLength(items.length);
    if (len > __MAX_ARRAY_ELEMS) {
        throw new __RangeError('script array allocation exceeds limit');
    }
    const tmp = __objCreate(null);
    for (let i = 0; i < len; i++) {
        tmp[i] = items[i];
    }
    tmp.length = len;
    const copy = __call(__nativeArraySlice, tmp, 0, len);
    if (!mapping && (this === __Array || this === undefined)) return copy;
    if (arguments.length === 1) return __call(__nativeArrayFrom, this, copy);
    if (arguments.length === 2) return __call(__nativeArrayFrom, this, copy, mapFn);
    return __call(__nativeArrayFrom, this, copy, mapFn, thisArg);
};

const __guardedArraySlice = function(start, end) {
    if (this === null || this === undefined) {
        throw new __TypeError('Array.prototype.slice called on null or undefined');
    }
    const len = __toLength(this.length);
    const relStart = __toIntegerOrInfinity(start);
    const k = relStart < 0 ? __max(len + relStart, 0) : __min(relStart, len);
    const relEnd = end === undefined ? len : __toIntegerOrInfinity(end);
    const final = relEnd < 0 ? __max(len + relEnd, 0) : __min(relEnd, len);
    const count = __max(final - k, 0);
    if (count > __MAX_ARRAY_ELEMS) {
        throw new __RangeError('script array allocation exceeds limit');
    }
    return __call(__nativeArraySlice, this, k, final);
};

const __guardedFlatMap = function(callback, thisArg) {
    if (this === null || this === undefined) {
        throw new __TypeError('Array.prototype.flatMap called on null or undefined');
    }
    if (typeof callback !== 'function') {
        throw new __TypeError('flatMap callback is not a function');
    }
    const len = __toLength(this.length);
    if (len > __MAX_ARRAY_ELEMS) {
        throw new __RangeError('script array allocation exceeds limit');
    }
    const self = this;
    const snap = __call(__nativeArraySlice, self, 0, len);
    let n = 0;
    const wrapped = function(v, i) {
        const elem = __call(callback, thisArg, v, i, self);
        if (__isArray(elem)) {
            const subLen = __toLength(elem.length);
            if (subLen > __MAX_ARRAY_ELEMS || n + subLen > __MAX_ARRAY_ELEMS) {
                throw new __RangeError('script array allocation exceeds limit');
            }
            n += subLen;
            return __call(__nativeArraySlice, elem, 0, subLen);
        }
        n += 1;
        if (n > __MAX_ARRAY_ELEMS) {
            throw new __RangeError('script array allocation exceeds limit');
        }
        return elem;
    };
    return __call(__nativeArrayFlatMap, snap, wrapped);
};

const __guardedJSONParse = function(text, reviver) {
    const s = __String(text);
    if (s.length > __MAX_OUT) {
        throw new __RangeError('script JSON.parse input exceeds limit');
    }
    const errMsg = __validateJSON(s);
    if (errMsg) {
        throw new __RangeError(errMsg);
    }
    if (arguments.length >= 2) {
        return __call(__nativeJSONParse, this, s, reviver);
    }
    return __call(__nativeJSONParse, this, s);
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
    if (count > __MAX_ARRAY_ELEMS) {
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
    if (len > __MAX_ARRAY_ELEMS || len > __MAX_OUT) {
        throw new __RangeError('script array join exceeds limit');
    }
    const sep = separator === undefined ? ',' : __String(separator);
    if (len > 1 && sep.length > __MAX_OUT / (len - 1)) {
        throw new __RangeError('script array join exceeds limit');
    }
    if (len === 0) {
        return '';
    }
    if (len <= 16384) {
        let total = len > 1 ? sep.length * (len - 1) : 0;
        let out = '';
        for (let i = 0; i < len; i++) {
            if (i > 0) out += sep;
            const v = this[i];
            if (v !== null && v !== undefined) {
                const sv = __String(v);
                total += sv.length;
                if (total > __MAX_OUT) {
                    throw new __RangeError('script array join exceeds limit');
                }
                out += sv;
            }
        }
        return out;
    }
    // For large arrays (<= __MAX_ARRAY_ELEMS), walk own + inherited property
    // names (including non-enumerable) to skip sparse holes quickly.
    const seen = __objCreate(null);
    const indices = [];
    let totalNames = 0;
    let protoDepth = 0;
    let obj = this;
    while (obj !== null && obj !== undefined) {
        protoDepth++;
        if (protoDepth > 64) {
            throw new __RangeError('script array join prototype chain too deep');
        }
        const names = __getOwnPropNames(obj);
        totalNames += names.length;
        if (totalNames > __MAX_ARRAY_ELEMS * 2) {
            throw new __RangeError('script array join exceeds limit');
        }
        for (let ni = 0; ni < names.length; ni++) {
            const k = names[ni];
            if (k in seen) continue;
            seen[k] = true;
            const idx = __Number(k);
            if (__isFinite(idx) && idx >= 0 && idx < len && __floor(idx) === idx && __String(idx) === k) {
                indices[indices.length] = idx;
            }
        }
        obj = __getPrototypeOf(obj);
    }
    __call(__nativeSort, indices, function(a, b) { return a - b; });
    let total = len > 1 ? sep.length * (len - 1) : 0;
    const vals = [];
    for (let j = 0; j < indices.length; j++) {
        const v = this[indices[j]];
        if (v === null || v === undefined) {
            vals[j] = '';
        } else {
            const sv = __String(v);
            total += sv.length;
            if (total > __MAX_OUT) {
                throw new __RangeError('script array join exceeds limit');
            }
            vals[j] = sv;
        }
    }
    if (sep.length === 0) {
        return __call(__nativeJoin, vals, '');
    }
    const parts = [];
    let pos = 0;
    for (let j = 0; j < indices.length; j++) {
        const idx = indices[j];
        if (idx > pos) {
            parts[parts.length] = __call(__nativeRepeat, sep, idx - pos);
        }
        parts[parts.length] = vals[j];
        pos = idx;
    }
    if (len - 1 > pos) {
        parts[parts.length] = __call(__nativeRepeat, sep, len - 1 - pos);
    }
    return __call(__nativeJoin, parts, '');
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
    // Pre-count only a prefix with no possible user-code execution: ordinary
    // arrays, the original species, and dense own data properties. In that
    // case repeated leaves can be counted once without reading a getter twice
    // or confusing sparse holes with output. Other inputs use the normal walk.
    const species = __arraySpecies === undefined ? undefined : __getOwnPropDesc(__Array, __arraySpecies);
    const ctor = __getOwnPropDesc(__arrayProto, 'constructor');
    const speciesGetter = species && __getOwnPropDesc(species, 'get');
    const originalGetter = __arraySpeciesDesc && __getOwnPropDesc(__arraySpeciesDesc, 'get');
    const ctorValue = ctor && __getOwnPropDesc(ctor, 'value');
    if (maxDepth === 1 && __isOrdinaryArray(this) &&
        ctorValue && ctorValue.value === __Array && speciesGetter && originalGetter &&
        speciesGetter.value === originalGetter.value) {
        const keys = __objKeys(this);
        const leaves = __objCreate(null);
        const lengths = __objCreate(null);
        let leafCount = 0;
        let projected = 0;
        for (let ki = 0; ki < keys.length; ki++) {
            const idx = __Number(keys[ki]);
            if (!__isFinite(idx) || idx < 0 || idx >= len || __floor(idx) !== idx || __String(idx) !== keys[ki]) continue;
            const desc = __getOwnPropDesc(this, keys[ki]);
            if (!desc || !__call(__hasOwnProperty, desc, 'value') || !__isOrdinaryArray(desc.value)) break;
            const leaf = desc.value;
            if (__getPrototypeOf(leaf) !== __arrayProto || __getOwnPropDesc(leaf, 'constructor')) break;
            let count = -1;
            for (let ci = 0; ci < leafCount; ci++) {
                if (leaves[ci] === leaf) { count = lengths[ci]; break; }
            }
            if (count < 0) {
                // Keep this optional optimization bounded even for many
                // distinct leaves. It cannot make the normal walk quadratic.
                if (leafCount === 32) break;
                const leafLen = __getOwnPropDesc(leaf, 'length').value;
                if (leafLen > __MAX_ARRAY_ELEMS) break;
                const own = __getOwnPropNames(leaf);
                count = 0;
                let dataOnly = true;
                for (let li = 0; li < own.length; li++) {
                    const n = __Number(own[li]);
                    if (!__isFinite(n) || n < 0 || n >= leafLen || __floor(n) !== n || __String(n) !== own[li]) continue;
                    const prop = __getOwnPropDesc(leaf, own[li]);
                    if (!prop || !__call(__hasOwnProperty, prop, 'value')) { dataOnly = false; break; }
                    count++;
                }
                if (!dataOnly || count !== leafLen) break;
                leaves[leafCount] = leaf;
                lengths[leafCount] = count;
                leafCount++;
            }
            projected += count;
            if (projected > __MAX_ARRAY_ELEMS) {
                throw new __RangeError('script array allocation exceeds limit');
            }
        }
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
__defineSafe(String.prototype, 'match', __guardedStrMatch);
if (__symbolReplace !== null && __nativeRegExpReplace !== null) {
    __defineSafe(RegExp.prototype, __symbolReplace, __guardedRegExpReplace);
}
if (__symbolSplit !== null && __nativeRegExpSplit !== null) {
    __defineSafe(RegExp.prototype, __symbolSplit, __guardedRegExpSplit);
}
if (__symbolMatch !== null && __nativeRegExpMatch !== null) {
    __defineSafe(RegExp.prototype, __symbolMatch, __guardedRegExpMatch);
}
if (__taProto !== null && __nativeTypedArrayJoin !== null) {
    __defineSafe(__taProto, 'join', __guardedTypedArrayJoin);
}
if (typeof __nativeArrayFrom === 'function') {
    __defineSafe(Array, 'from', __guardedArrayFrom);
}
__defineSafe(Array.prototype, 'slice', __guardedArraySlice);
if (typeof __nativeArrayFlatMap === 'function') {
    __defineSafe(Array.prototype, 'flatMap', __guardedFlatMap);
}
if (typeof __nativeJSONParse === 'function') {
    __defineSafe(JSON, 'parse', __guardedJSONParse);
}
__defineSafe(Array.prototype, 'fill', __guardedFill);
__defineSafe(Array.prototype, 'join', __guardedJoin);
__defineSafe(Array.prototype, 'concat', __guardedConcat);
__defineSafe(Array.prototype, 'flat', __guardedFlat);

const __wrapBufferCtor = function(name) {
    const Native = globalThis[name];
    if (typeof Native !== 'function') return;
    const nativeIsView = typeof Native.isView === 'function' ? Native.isView : null;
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
        __defineProperty(Wrapped, 'prototype', { value: Native.prototype, writable: false, enumerable: false, configurable: false });
        __defineProperty(Native.prototype, 'constructor', { value: Wrapped, writable: true, enumerable: false, configurable: true });
        if (nativeIsView !== null) {
            __defineSafe(Wrapped, 'isView', function(arg) {
                return __call(nativeIsView, Native, arg);
            });
        }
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
    const maxElems = __floor(__MAX_BUFFER_BYTES / bpe);
    const Wrapped = function(arg, byteOffset, length) {
        if (!new.target) {
            throw new __TypeError("Constructor " + name + " requires 'new'");
        }
        if (arg === null || typeof arg !== 'object') {
            const n = __toIntegerOrInfinity(arg);
            if (n < 0 || !__isFinite(n)) {
                throw new __RangeError('Invalid typed array length');
            }
            if (n > maxElems) {
                throw new __RangeError('script buffer allocation exceeds limit');
            }
            return new Native(n);
        }
        const abLen = __getArrayBufferByteLength(arg);
        if (abLen >= 0) {
            if (abLen > __MAX_BUFFER_BYTES) {
                throw new __RangeError('script buffer allocation exceeds limit');
            }
            if (arguments.length === 1) return new Native(arg);
            if (arguments.length === 2) return new Native(arg, byteOffset);
            return new Native(arg, byteOffset, length);
        }
        const taLen = __getTypedArrayByteLength(arg);
        if (taLen >= 0) {
            const tElemLen = __taLengthGet !== null ? __call(__taLengthGet, arg) : taLen;
            if (taLen > __MAX_BUFFER_BYTES || tElemLen > maxElems) {
                throw new __RangeError('script buffer allocation exceeds limit');
            }
            return new Native(arg);
        }
        const iterMethod = __symbolIterator !== null ? arg[__symbolIterator] : undefined;
        if (iterMethod !== undefined && iterMethod !== null) {
            if (iterMethod === __nativeArrayIter && __isArray(arg) && arg.length > maxElems) {
                throw new __RangeError('script buffer allocation exceeds limit');
            }
            const items = __collectIterable(arg, iterMethod, maxElems, 'script buffer allocation exceeds limit');
            return new Native(items);
        }
        const alen = __toLength(arg.length);
        if (alen > maxElems) {
            throw new __RangeError('script buffer allocation exceeds limit');
        }
        const tmp = __objCreate(null);
        for (let i = 0; i < alen; i++) {
            tmp[i] = arg[i];
        }
        tmp.length = alen;
        return new Native(__call(__nativeArraySlice, tmp, 0, alen));
    };
    const nativeFrom = Native.from;
    const nativeOf = Native.of;
    try {
        __defineProperty(Wrapped, 'BYTES_PER_ELEMENT', { value: bpe, writable: false, enumerable: false, configurable: false });
        __defineProperty(Wrapped, 'prototype', { value: Native.prototype, writable: false, enumerable: false, configurable: false });
        __defineProperty(Native.prototype, 'constructor', { value: Wrapped, writable: true, enumerable: false, configurable: true });
        if (typeof nativeFrom === 'function') {
            __defineSafe(Wrapped, 'from', function(source, mapFn, thisArg) {
                if (mapFn !== undefined && typeof mapFn !== 'function') {
                    throw new __TypeError('mapFn is not a function');
                }
                if (source !== null && typeof source === 'object') {
                    const iterMethod = __symbolIterator !== null ? source[__symbolIterator] : undefined;
                    let copy;
                    if (iterMethod !== undefined && iterMethod !== null) {
                        if (iterMethod === __nativeArrayIter && __isArray(source) && source.length > maxElems) {
                            throw new __RangeError('script buffer allocation exceeds limit');
                        }
                        copy = __collectIterable(source, iterMethod, maxElems, 'script buffer allocation exceeds limit');
                    } else {
                        const slen = __toLength(source.length);
                        if (slen > maxElems) {
                            throw new __RangeError('script buffer allocation exceeds limit');
                        }
                        const tmp = __objCreate(null);
                        for (let i = 0; i < slen; i++) {
                            tmp[i] = source[i];
                        }
                        tmp.length = slen;
                        copy = __call(__nativeArraySlice, tmp, 0, slen);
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
                if (arguments.length > maxElems) {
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
    if (__weakMapHas !== null) {
        try { __call(__weakMapHas, value, undefined); return true; } catch (_) {}
    }
    if (__weakSetHas !== null) {
        try { __call(__weakSetHas, value, undefined); return true; } catch (_) {}
    }
    if (__getArrayBufferByteLength(value) >= 0) return true;
    if (__isDataView(value)) return true;
    if (__getTypedArrayByteLength(value) >= 0) return true;
    if (__isError(value)) return true;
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
            if (__isArray(value) && value.length > __MAX_BUDGET / 2) {
                throw new __RangeError('script array output exceeds limit');
            }
            __budget -= 2;
            if (__budget < 0) throw new __RangeError('script output exceeds 16 MiB');
        }
        return value;
    };
}
return function(value) {
    if (value === null || typeof value !== 'object') {
        throw new __TypeError('main must return a configuration object');
    }
    const proto = __getPrototypeOf(value);
    if ((proto !== null && proto !== __objProto) || __call(__objToString, value) !== '[object Object]' || __isNonPlainBuiltin(value)) {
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
	validateJSONFn := vm.ToValue(func(call goja.FunctionCall) goja.Value {
		arg := call.Argument(0)
		if arg == nil || goja.IsUndefined(arg) || goja.IsNull(arg) {
			return vm.ToValue("")
		}
		if err := validateJSONParseInput(arg.String(), maxOutputBytes, maxJSONParseElems, maxJSONParseDepth); err != nil {
			return vm.ToValue(err.Error())
		}
		return vm.ToValue("")
	})
	rethrowGojaErr := func(err error) {
		var ie *goja.InterruptedError
		if errors.As(err, &ie) {
			panic(ie)
		}
		var ex *goja.Exception
		if errors.As(err, &ex) {
			panic(ex)
		}
		panic(vm.NewGoError(err))
	}
	collectIterableFn := vm.ToValue(func(call goja.FunctionCall) goja.Value {
		iterable := call.Argument(0)
		iterMethod := call.Argument(1)
		maxElems := int(call.Argument(2).ToInteger())
		errMsg := call.Argument(3).String()
		iterFn, ok := goja.AssertFunction(iterMethod)
		if !ok {
			panic(vm.NewTypeError("object is not iterable"))
		}
		iterator, err := iterFn(iterable)
		if err != nil {
			rethrowGojaErr(err)
		}
		iterObj, ok := iterator.(*goja.Object)
		if !ok {
			panic(vm.NewTypeError("iterator must be an object"))
		}
		nextVal := iterObj.Get("next")
		nextFn, ok := goja.AssertFunction(nextVal)
		if !ok {
			panic(vm.NewTypeError("iterator.next is not a function"))
		}
		vals := make([]any, 0, 64)
		for {
			if interrupted.Load() {
				if _, ierr := vm.RunString("void 0"); ierr != nil {
					rethrowGojaErr(ierr)
				}
			}
			stepVal, err := nextFn(iterObj)
			if err != nil {
				rethrowGojaErr(err)
			}
			stepObj, ok := stepVal.(*goja.Object)
			if !ok {
				panic(vm.NewTypeError("iterator result is not an object"))
			}
			if done := stepObj.Get("done"); done != nil && done.ToBoolean() {
				break
			}
			if len(vals) >= maxElems {
				func() {
					defer func() { _ = recover() }()
					if retVal := iterObj.Get("return"); retVal != nil && !goja.IsUndefined(retVal) && !goja.IsNull(retVal) {
						if retFn, ok := goja.AssertFunction(retVal); ok {
							_, _ = retFn(iterObj)
						}
					}
				}()
				if rangeErr, rerr := vm.New(rangeErrCtor, vm.ToValue(errMsg)); rerr == nil && rangeErr != nil {
					panic(rangeErr)
				}
				panic(vm.NewTypeError(errMsg))
			}
			v := stepObj.Get("value")
			if v == nil {
				v = goja.Undefined()
			}
			vals = append(vals, v)
		}
		return vm.NewArray(vals...)
	})
	arrayExportType := reflect.TypeOf([]any{})
	isOrdinaryArrayFn := vm.ToValue(func(value goja.Value) bool {
		object, ok := value.(*goja.Object)
		// ExportType is public metadata; unlike Export it does not read array
		// elements or invoke Proxy traps. Proxies have the distinct goja.Proxy type.
		return ok && object.ExportType() == arrayExportType
	})
	safeStringifyVal, err := guardInitFn(goja.Undefined(), jsonLenFn, validateJSONFn, collectIterableFn, isOrdinaryArrayFn)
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
		return nil, scriptError("override init", err)
	}
	if _, err = vm.RunString(`const console = Object.freeze({log(){},info(){},warn(){},error(){},debug(){}}); const __config = JSON.parse(__inputJSON); if (!__config['proxy-providers']) __config['proxy-providers'] = {};`); err != nil {
		return nil, scriptError("override init", err)
	}
	if _, err = vm.RunScript("override.js", source); err != nil {
		return nil, scriptError("override script", err)
	}
	value, err := vm.RunString(`main(__config)`)
	if err != nil {
		return nil, scriptError("override main", err)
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
		return nil, scriptError("override result", err)
	}
	if isArrVal.ToBoolean() {
		return nil, fmt.Errorf("override result: main must return a configuration object")
	}
	strVal, err := jsonStringify(goja.Undefined(), value)
	if err != nil {
		return nil, scriptError("override result", err)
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
