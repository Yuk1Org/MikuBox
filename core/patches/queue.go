package queue

import (
	"sync"
)

// Queue is a simple concurrent safe queue
type Queue[T any] struct {
	items []T
	head  int
	lock  sync.RWMutex
}

// Put add the item to the queue.
func (q *Queue[T]) Put(items ...T) {
	if len(items) == 0 {
		return
	}

	q.lock.Lock()
	q.items = append(q.items, items...)
	q.lock.Unlock()
}

// Pop returns the head of items.
func (q *Queue[T]) Pop() (head T) {
	q.lock.Lock()
	if q.head < len(q.items) {
		var zero T
		head = q.items[q.head]
		q.items[q.head] = zero
		q.head++
		if q.head == len(q.items) {
			q.items = q.items[:0]
			q.head = 0
		} else if q.head >= 64 && q.head*2 >= len(q.items) {
			n := copy(q.items, q.items[q.head:])
			for i := n; i < len(q.items); i++ {
				q.items[i] = zero
			}
			q.items = q.items[:n]
			q.head = 0
		}
	}
	q.lock.Unlock()
	return head
}

// Last returns the last of item.
func (q *Queue[T]) Last() (last T) {
	q.lock.RLock()
	if q.head < len(q.items) {
		last = q.items[len(q.items)-1]
	}
	q.lock.RUnlock()
	return last
}

// Copy get the copy of queue.
func (q *Queue[T]) Copy() (items []T) {
	q.lock.RLock()
	items = append(items, q.items[q.head:]...)
	q.lock.RUnlock()
	return items
}

// Len returns the number of items in this queue.
func (q *Queue[T]) Len() int64 {
	q.lock.RLock()
	defer q.lock.RUnlock()

	return int64(len(q.items) - q.head)
}

// New is a constructor for a new concurrent safe queue.
func New[T any](hint int64) *Queue[T] {
	return &Queue[T]{
		items: make([]T, 0, hint),
	}
}
