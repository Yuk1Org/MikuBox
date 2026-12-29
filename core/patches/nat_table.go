package nat

import (
	"net"
	"sync"

	"github.com/metacubex/mihomo/common/xsync"
	C "github.com/metacubex/mihomo/constant"
)

type Table struct {
	mapping xsync.Map[string, *entry]
}

type entry struct {
	PacketSender    C.PacketSender
	LocalUDPConnMap xsync.Map[string, *net.UDPConn]
	LocalLockMap    xsync.Map[string, *sync.Cond]
	localMu         sync.Mutex
	retired         bool
}

func (t *Table) GetOrCreate(key string, maker func() C.PacketSender) (C.PacketSender, bool) {
	item, loaded := t.mapping.LoadOrStoreFn(key, func() *entry {
		return &entry{
			PacketSender: maker(),
		}
	})
	return item.PacketSender, loaded
}

func (t *Table) Delete(key string) {
	t.delete(key, nil, false)
}

func (t *Table) CompareAndDelete(key string, sender C.PacketSender) bool {
	return t.delete(key, sender, true)
}

func (t *Table) delete(key string, sender C.PacketSender, compare bool) bool {
	var removed *entry
	t.mapping.Compute(key, func(oldValue *entry, loaded bool) (*entry, xsync.ComputeOp) {
		if !loaded || (compare && oldValue.PacketSender != sender) {
			return oldValue, xsync.CancelOp
		}
		removed = oldValue
		return nil, xsync.DeleteOp
	})
	if removed == nil {
		return false
	}
	// Drain the detached entry itself. A key lookup here could reach a new
	// session's sockets. Serialize with adds that already loaded this entry.
	removed.localMu.Lock()
	removed.retired = true
	removed.LocalUDPConnMap.Range(func(_ string, conn *net.UDPConn) bool {
		_ = conn.Close()
		return true
	})
	removed.localMu.Unlock()
	return true
}

func (t *Table) GetForLocalConn(lAddr, rAddr string) *net.UDPConn {
	entry, exist := t.getEntry(lAddr)
	if !exist {
		return nil
	}
	item, exist := entry.LocalUDPConnMap.Load(rAddr)
	if !exist {
		return nil
	}
	return item
}

func (t *Table) AddForLocalConn(lAddr, rAddr string, conn *net.UDPConn) bool {
	entry, exist := t.getEntry(lAddr)
	if !exist {
		// TProxy transfers the socket here even when the session disappeared
		// during listenLocalConn; its caller does not otherwise close it.
		_ = conn.Close()
		return false
	}
	entry.localMu.Lock()
	defer entry.localMu.Unlock()
	if entry.retired {
		_ = conn.Close()
		return false
	}
	if old, loaded := entry.LocalUDPConnMap.Load(rAddr); loaded && old != conn {
		_ = old.Close()
	}
	entry.LocalUDPConnMap.Store(rAddr, conn)
	return true
}

func (t *Table) RangeForLocalConn(lAddr string, f func(key string, value *net.UDPConn) bool) {
	entry, exist := t.getEntry(lAddr)
	if !exist {
		return
	}
	entry.LocalUDPConnMap.Range(f)
}

func (t *Table) GetOrCreateLockForLocalConn(lAddr, key string) (*sync.Cond, bool) {
	entry, loaded := t.getEntry(lAddr)
	if !loaded {
		return nil, false
	}
	item, loaded := entry.LocalLockMap.LoadOrStoreFn(key, makeLock)
	return item, loaded
}

func (t *Table) DeleteForLocalConn(lAddr, key string) {
	entry, loaded := t.getEntry(lAddr)
	if !loaded {
		return
	}
	entry.LocalUDPConnMap.Delete(key)
}

func (t *Table) DeleteLockForLocalConn(lAddr, key string) {
	entry, loaded := t.getEntry(lAddr)
	if !loaded {
		return
	}
	entry.LocalLockMap.Delete(key)
}

func (t *Table) getEntry(key string) (*entry, bool) {
	return t.mapping.Load(key)
}

func makeLock() *sync.Cond {
	return sync.NewCond(&sync.Mutex{})
}

// New return *Cache
func New() *Table {
	return &Table{}
}
