# 14: Drop stale row-delay results after profile selection changes

Type: task
Status: resolved
Blocked by: none

## What to build

`MikuRayProfileSync.refreshRowDetails()` captures the selected profile id,
performs `currentNodeDelay()` on a background thread, and writes the result to
that captured id without checking whether the selection changed while the probe
was in flight. A profile switch can therefore copy the new core's delay onto the
old profile row.

Re-check the selected profile (and running state) when the asynchronous probe
completes; only write the result if it still belongs to the current selection.

## Acceptance criteria

- [x] A delay result that returns after the selected profile changes is not
  written to the previously selected profile row.
- [x] A delay result for the still-selected profile is written normally.
- [x] Existing profile sync and VPN lifecycle tests remain green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.NativeProfileLifecycleAuditTest.staleDelayResultDoesNotOverwriteTheNewlySelectedProfileRow' --no-daemon --console=plain`
  failed with `Stale delay from the previously selected profile must not be written expected null, but was:<321>`
  (`/tmp/ticket-14-red.log`).
- GREEN: `NativeProfileLifecycleAuditTest.staleDelayResultDoesNotOverwriteTheNewlySelectedProfileRow` → passed (`/tmp/ticket-14-green.log`).
- Implementation: `MikuRayProfileSync.refreshRowDetails()` re-checks `MikuCoreBridge.isRunning()` and the current selected profile before writing an async delay result.
