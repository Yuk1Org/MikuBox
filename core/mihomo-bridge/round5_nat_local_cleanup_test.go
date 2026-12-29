package main

import (
	"sync"
	"testing"

	"github.com/metacubex/mihomo/component/nat"
	C "github.com/metacubex/mihomo/constant"
)

type q1LocalConnOwner struct {
	noopSender
	identity byte
}

// These public NatTable tests use real loopback UDP sockets. The vertical
// HandleUDPPacket test separately verifies suspend and old-reader teardown.
func TestQ1NatLocalConnOwnership(t *testing.T) {
	if !hasOverlayBuild() {
		t.Skip("requires NAT lifecycle overlay")
	}
	for _, compare := range []bool{false, true} {
		name := "delete"
		if compare {
			name = "compare_and_delete"
		}
		t.Run(name, func(t *testing.T) {
			table := nat.New()
			owner := &q1LocalConnOwner{}
			table.GetOrCreate("source", func() C.PacketSender { return owner })
			conn := newQ1LocalUDPConn(t)
			if !table.AddForLocalConn("source", "remote", conn) {
				t.Fatal("add failed")
			}
			assertQ1LocalUDPAlive(t, conn)
			if compare {
				if table.CompareAndDelete("source", &q1LocalConnOwner{}) {
					t.Fatal("non-owner removed entry")
				}
				assertQ1LocalUDPAlive(t, conn)
				if !table.CompareAndDelete("source", owner) {
					t.Fatal("owner could not remove entry")
				}
			} else {
				table.Delete("source")
			}
			assertQ1LocalUDPClosed(t, conn)
			rejected := newQ1LocalUDPConn(t)
			if table.AddForLocalConn("source", "late", rejected) {
				t.Fatal("add to missing entry succeeded")
			}
			assertQ1LocalUDPClosed(t, rejected)
		})
	}
	t.Run("replace_local_conn", func(t *testing.T) {
		table := nat.New()
		defer table.Delete("source")
		table.GetOrCreate("source", func() C.PacketSender { return &q1LocalConnOwner{} })
		oldConn, newConn := newQ1LocalUDPConn(t), newQ1LocalUDPConn(t)
		if !table.AddForLocalConn("source", "remote", oldConn) || !table.AddForLocalConn("source", "remote", newConn) {
			t.Fatal("local socket replacement failed")
		}
		assertQ1LocalUDPClosed(t, oldConn)
		assertQ1LocalUDPAlive(t, newConn)
	})
	t.Run("add_races_detach", func(t *testing.T) {
		for i := 0; i < 64; i++ {
			table := nat.New()
			a, b := &q1LocalConnOwner{}, &q1LocalConnOwner{}
			table.GetOrCreate("source", func() C.PacketSender { return a })
			oldConn := newQ1LocalUDPConn(t)
			start := make(chan struct{})
			var done sync.WaitGroup
			done.Add(2)
			go func() { defer done.Done(); <-start; table.AddForLocalConn("source", "remote", oldConn) }()
			go func() { defer done.Done(); <-start; table.CompareAndDelete("source", a) }()
			close(start)
			done.Wait()
			assertQ1LocalUDPClosed(t, oldConn)
			table.GetOrCreate("source", func() C.PacketSender { return b })
			newConn := newQ1LocalUDPConn(t)
			if !table.AddForLocalConn("source", "remote", newConn) {
				t.Fatal("replacement add failed")
			}
			if table.CompareAndDelete("source", a) {
				t.Fatal("old owner removed replacement")
			}
			if table.GetForLocalConn("source", "remote") != newConn {
				t.Fatal("replacement points at retired socket")
			}
			assertQ1LocalUDPAlive(t, newConn)
			table.Delete("source")
			assertQ1LocalUDPClosed(t, newConn)
		}
	})
}
