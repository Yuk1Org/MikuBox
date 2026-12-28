package inner

import (
	"errors"
	"net"
	"sync"

	N "github.com/metacubex/mihomo/common/net"
	C "github.com/metacubex/mihomo/constant"
)

var (
	tunnelMu sync.RWMutex
	tunnel   C.Tunnel
)

func New(t C.Tunnel) {
	tunnelMu.Lock()
	tunnel = t
	tunnelMu.Unlock()
}

func GetTunnel() C.Tunnel {
	tunnelMu.RLock()
	t := tunnel
	tunnelMu.RUnlock()
	return t
}

func HandleTcp(tunnel C.Tunnel, address string, proxy string) (conn net.Conn, err error) {
	if tunnel == nil {
		return nil, errors.New("tunnel uninitialized")
	}
	// executor Parsed
	conn1, conn2 := N.Pipe()

	metadata := &C.Metadata{}
	metadata.NetWork = C.TCP
	metadata.Type = C.INNER
	metadata.DNSMode = C.DNSNormal
	metadata.Process = C.MihomoName
	if proxy != "" {
		metadata.SpecialProxy = proxy
	}
	if err = metadata.SetRemoteAddress(address); err != nil {
		return nil, err
	}

	go tunnel.HandleTCPConn(conn2, metadata)
	return conn1, nil
}
