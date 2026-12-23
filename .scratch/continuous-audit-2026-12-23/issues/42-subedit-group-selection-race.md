# 42: Preserve a group selected before the subscription editor finishes loading

Type: task
Status: resolved
Blocked by: none

## What to build

`SubEditActivity.load()` resolves the persisted profile group on a background
thread. If the user opens the group picker and chooses a group before that
lookup returns, the stale lookup result unconditionally overwrites
`selectedGroup` and saving moves the subscription back to its old group.

## Acceptance criteria

- [x] Choosing a group while the editor's initial async load is still running keeps the user's choice.
- [x] The async persisted-group result still applies when the user has not made a group choice.
- [x] Configuration-change recovery still preserves the original group.
- [x] A regression test covers the in-flight load plus group-picker path.

## Answer

- RED: `SubscriptionMainThreadIoTest.subEditGroupChosenBeforeLoadCompletesIsNotOverwritten`
  failed with `expected:<group-2> but was:<group-1>` (`/tmp/ticket42-red.log`).
- GREEN: `SubEditActivity.load()` only applies the persisted group when
  `groupResolved` is still false, so a picker choice made while I/O is in
  flight cannot be overwritten by the older lookup result.
- Verification: focused `SubscriptionMainThreadIoTest` passes
  (`/tmp/ticket42-green.log`), full `:app:testDebugUnitTest` passes
  (`/tmp/ticket42-full-unit.log`), `:app:lintDebug` passes
  (`/tmp/ticket42-lint.log`), and locale coverage plus Go bridge tests pass.
