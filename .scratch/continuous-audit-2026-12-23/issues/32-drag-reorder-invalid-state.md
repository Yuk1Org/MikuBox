# 32: Reject drag reorder when group state cannot persist raw order

Type: task
Status: resolved
Blocked by: none

## What to build

`MainRecyclerAdapter.onItemMove()` forwarded drag positions straight to
`MainViewModel.swapServer()`. The view model swapped the raw subscription list
by those visible positions, then the adapter always swapped its own rows and
reported the move as handled. On the all-servers tab (`subscriptionId == ""`)
the raw write was skipped while the UI still pretended to reorder; in sorted,
filtered, or pinned views the visible row index did not match raw storage, so a
drag could persist a different order than the one the user saw.

Make the drag contract explicit: an adapter is bound to one group, and the view
model accepts a move only when the visible list is exactly the group's raw list
and no search, sort, pin, or ungrouped-tab state prevents persisting it. The
touch callback must propagate the adapter's real acceptance result.

## Acceptance criteria

- [x] Dragging on the all-servers tab is rejected and neither adapter rows nor storage change.
- [x] Dragging in sorted or filtered mode is rejected without changing raw order.
- [x] A drag from one group adapter writes only that group's storage and cache, leaving other groups untouched.
- [x] A pinned entry in another group does not disable dragging in the current unpinned group.
- [x] Dragging within a pinned group is rejected instead of swapping visible positions against raw indices.
- [x] `SimpleItemTouchHelperCallback.onMove()` rejects `NO_POSITION` and returns `onItemMove()`'s actual result.

## Answer

- RED: `UiFeedbackAndWeatherTest.draggingAllServerTabDoesNotPretendToReorderWhenNoGroupIsSelected`
  failed with `Dragging must be rejected when the all-servers tab cannot persist an order` (`/tmp/ticket-32-red7.log`).
- GREEN: the targeted drag test passed after routing the explicit group id and
  visible GUID snapshot through `MainViewModel.swapServer()` (`/tmp/ticket-32-green1.log`).
- The state-isolation regressions cover sorted, filtered, cross-group, and
  pinned-group drags, plus the callback's `NO_POSITION` guard.
