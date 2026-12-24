# 62: Synchronize VpnController restart queuing with tunnel-connected transition

Type: task
Status: resolved
Blocked by: none

## What to build

`VpnController.restart()` reads `MikuVpnService.running` and
`MikuVpnService.starting` and writes `pendingRestartWhenConnected = true`
without holding `restartLock`. `onTunnelConnected()` and `clearPendingRestart()`
also touch `pendingRestartWhenConnected` outside `restartLock`.

When a restart request runs concurrently with `MikuVpnService` flipping
`starting = false; running = true` and calling `onTunnelConnected()`, the
restart can either see `running == false && starting == false` (dropped) or
set `pendingRestartWhenConnected = true` right after `onTunnelConnected()` saw
`false` (lost until a future unrelated connect).

Guard all `pendingRestartWhenConnected` state transitions under `restartLock`
and add `VpnController.markConnectedAndReplayRestart(context, markConnected)`
so `MikuVpnService` transitions from `starting` to `running` and drains any
queued restart atomically.

## Acceptance criteria

- [x] `VpnController.restart()` never loses a restart that races with `markConnectedAndReplayRestart()`.
- [x] `clearPendingRestart()` clears `pendingRestartWhenConnected` atomically under `restartLock`.
- [x] `VpnGuardsAndAuthTest` and the new concurrency regression test pass.

## Answer

- RED: `VpnControllerRestartRaceTest.restartDuringStartingToRunningTransitionIsNeverLost`
  dropped the restart when `restart()` ran between `starting = false` and
  `running = true`.
- GREEN: Guarded `pendingRestartWhenConnected` under `restartLock` across
  `restart()`, `onTunnelConnected()`, `clearPendingRestart()`, and added
  `markConnectedAndReplayRestart()`, wired from `MikuVpnService`.
  `VpnControllerRestartRaceTest`, `VpnGuardsAndAuthTest`, and
  `TrafficDeltaBoundaryTest` passed.
