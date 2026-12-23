# 41: Move subscription list and editor I/O off the main thread

Type: task
Status: resolved
Blocked by: none

## What to build

`SubSettingActivity` loads subscriptions synchronously on create/resume/search,
and its auto-update toggle, delete confirmation, and refresh-all actions call
`MikuSubscriptions` on the main looper. `SubEditActivity` also loads the
subscription and group synchronously on create, while its save coroutine runs
`MikuSubscriptions.saveAndRefresh` (`list`, `upsert`, and `onSaved`) and
`MikuProfiles.moveToGroup` on the main thread; only the network refresh was
dispatched to IO. A large profile store or mirror sync can therefore block the
UI and risk an ANR.

## Acceptance criteria

- [x] Subscription list loading, auto-update persistence, deletion, and refresh-all run their storage calls off the main thread.
- [x] Subscription editor load and save (`list`, `upsert`, group move, and refresh) run off the main thread while UI updates remain on the main thread.
- [x] Editing an existing subscription preserves its selected group.
- [x] Recreating the editor while its async load is still in flight preserves the original group instead of persisting the default placeholder.
- [x] A regression test records that `list`, `upsert`, `remove`, `refresh`, `get`, and `moveToGroup` are not called on the main looper.
- [x] Existing subscription toggle and dialog tests remain green.

## Answer

- RED: `SubscriptionMainThreadIoTest` recorded `list`, `upsert`, and `remove`
  on the main looper (`/tmp/ticket-41-red1.log`); the expanded editor/refresh
  check also failed on `list` (`/tmp/ticket41-red-expanded.log`).
- GREEN: `SubSettingActivity` now dispatches list/toggle/delete/refresh-all
  storage work to `Dispatchers.IO`; `SubEditActivity` loads the subscription
  and group in IO and wraps `saveAndRefresh` plus `moveToGroup` in an IO
  context while updating fields and feedback on main. Group resolution is
  tracked explicitly so a configuration change before the IO load completes
  cannot overwrite the persisted group with the default placeholder. The existing
  `SchemesAndSubRefreshTest` toggle test now waits for the async persistence
  and initializes the synthetic activity lifecycle.
- Verification: `SubscriptionMainThreadIoTest` and
  `SchemesAndSubRefreshTest.subSettingActivityPreservesUpdateWhenConnectedOnlyWhenTogglingAutoUpdate`
  pass (`/tmp/ticket41-group-green2.log`,
  `/tmp/ticket41-regression13.log`, `/tmp/ticket41-recreate-green.log`).
  Full `:app:testDebugUnitTest`, `lintDebug`, locale coverage, and Go bridge
  tests also pass (`/tmp/ticket41-full-unit2.log`, `/tmp/ticket41-lint2.log`).
