package main

/*
#include <stdlib.h>
typedef char* (*package_resolver)(int, const char*, int, const char*, int, int);
static inline char* resolve_package(void* fn, int protocol, const char* src, int sp, const char* dst, int dp, int uid) {
    return ((package_resolver)fn)(protocol, src, sp, dst, dp, uid);
}
*/
import "C"

import (
	"net"
	"net/netip"
	"strconv"
	"strings"
	"unsafe"

	"github.com/metacubex/mihomo/component/process"
	constant "github.com/metacubex/mihomo/constant"
)

type packageLookupFn func(protocol int, src string, sp int, dst string, dp int, uid int) (string, bool)

//export MihomoSetProcessResolver
func MihomoSetProcessResolver(callback unsafe.Pointer) {
	process.DefaultPackageNameResolver = func(metadata *constant.Metadata) (string, error) {
		if callback == nil {
			return "", process.ErrPlatformNotSupport
		}
		return resolvePackageWith(metadata, func(protocol int, source string, sp int, destination string, dp int, uid int) (string, bool) {
			src, dst := C.CString(source), C.CString(destination)
			defer C.free(unsafe.Pointer(src))
			defer C.free(unsafe.Pointer(dst))
			result := C.resolve_package(callback, C.int(protocol), src, C.int(sp), dst, C.int(dp), C.int(uid))
			if result == nil {
				return "", false
			}
			defer C.free(unsafe.Pointer(result))
			return C.GoString(result), true
		})
	}
}

func resolvePackageWith(metadata *constant.Metadata, lookup packageLookupFn) (string, error) {
	if metadata == nil || !metadata.SrcIP.IsValid() {
		return "", process.ErrNotFound
	}
	destination, destinationPort, ok := socketDestination(metadata)
	if !ok {
		return "", process.ErrNotFound
	}
	protocol := 6
	if metadata.NetWork == constant.UDP {
		protocol = 17
	}
	raw, found := lookup(protocol, metadata.SrcIP.Unmap().String(), int(metadata.SrcPort), destination, destinationPort, int(metadata.Uid))
	if !found {
		return "", process.ErrNotFound
	}
	parts := strings.SplitN(raw, "\n", 2)
	if len(parts) != 2 || parts[1] == "" {
		return "", process.ErrNotFound
	}
	uid, err := strconv.ParseUint(parts[0], 10, 32)
	if err != nil {
		return "", err
	}
	metadata.Uid = uint32(uid)
	return parts[1], nil
}

// Use the socket destination before Fake-IP resolution clears/replaces DstIP.
func socketDestination(metadata *constant.Metadata) (string, int, bool) {
	if metadata == nil {
		return "", 0, false
	}
	if metadata.RawDstAddr != nil {
		if host, port, err := net.SplitHostPort(metadata.RawDstAddr.String()); err == nil {
			if addr, err := netip.ParseAddr(host); err == nil && addr.IsValid() {
				if number, err := strconv.Atoi(port); err == nil {
					return addr.Unmap().String(), number, true
				}
			}
		}
	}
	if !metadata.DstIP.IsValid() {
		return "", 0, false
	}
	return metadata.DstIP.Unmap().String(), int(metadata.DstPort), true
}
