package main

import (
	"errors"
	"net"
	"net/netip"
	"testing"

	"github.com/metacubex/mihomo/component/process"
	constant "github.com/metacubex/mihomo/constant"
)

func TestResolvePackageSkipsInvalidIPsWithoutCallback(t *testing.T) {
	called := 0
	lookup := func(protocol int, src string, sp int, dst string, dp int, uid int) (string, bool) {
		called++
		return "10042\ncom.example.app", true
	}

	cases := []struct {
		name string
		meta *constant.Metadata
	}{
		{
			name: "domain destination without DstIP",
			meta: &constant.Metadata{
				NetWork: constant.TCP,
				SrcIP:   netip.MustParseAddr("127.0.0.1"),
				SrcPort: 12345,
				Host:    "example.com",
				DstPort: 443,
			},
		},
		{
			name: "invalid source IP",
			meta: &constant.Metadata{
				NetWork: constant.TCP,
				DstIP:   netip.MustParseAddr("1.1.1.1"),
				DstPort: 443,
			},
		},
		{
			name: "domain RawDstAddr with invalid DstIP",
			meta: &constant.Metadata{
				NetWork:    constant.TCP,
				SrcIP:      netip.MustParseAddr("127.0.0.1"),
				SrcPort:    12345,
				RawDstAddr: domainAddr("example.com:443"),
				DstPort:    443,
			},
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			called = 0
			pkg, err := resolvePackageWith(tc.meta, lookup)
			if !errors.Is(err, process.ErrNotFound) || pkg != "" {
				t.Fatalf("got (%q, %v), want (\"\", ErrNotFound)", pkg, err)
			}
			if called != 0 {
				t.Fatalf("callback was invoked %d times for invalid IP metadata", called)
			}
		})
	}
}

func TestResolvePackageUsesValidNumericIPs(t *testing.T) {
	var gotProto int
	var gotSrc, gotDst string
	var gotSP, gotDP int
	meta := &constant.Metadata{
		NetWork:    constant.UDP,
		SrcIP:      netip.MustParseAddr("::ffff:10.0.0.2"),
		SrcPort:    51234,
		RawDstAddr: &net.UDPAddr{IP: net.ParseIP("198.18.0.1"), Port: 53},
		DstPort:    443,
	}
	pkg, err := resolvePackageWith(meta, func(protocol int, src string, sp int, dst string, dp int, uid int) (string, bool) {
		gotProto, gotSrc, gotSP, gotDst, gotDP = protocol, src, sp, dst, dp
		return "10123\ncom.example.dns", true
	})
	if err != nil {
		t.Fatalf("resolvePackageWith failed: %v", err)
	}
	if pkg != "com.example.dns" || meta.Uid != 10123 {
		t.Fatalf("got pkg=%q uid=%d", pkg, meta.Uid)
	}
	if gotProto != 17 || gotSrc != "10.0.0.2" || gotSP != 51234 || gotDst != "198.18.0.1" || gotDP != 53 {
		t.Fatalf("unexpected callback args: proto=%d src=%s:%d dst=%s:%d", gotProto, gotSrc, gotSP, gotDst, gotDP)
	}
}

type domainAddr string

func (d domainAddr) Network() string { return "tcp" }
func (d domainAddr) String() string  { return string(d) }
