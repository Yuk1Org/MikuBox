# 06: Fix traffic chain-depth inflation, session counter, and wire alert/notification preferences

Type: task
Status: ready-for-agent
Blocked by: 01

## What to build

Make traffic accounting and notification/alert settings reflect reality:

- Stop `TrafficController` from multiplying proxy traffic and speed by proxy-group chain depth (e.g. `GLOBAL` + `SELECT` + `AUTO` + leaf node must be counted once, not 4×), and guard against zero-millisecond tick intervals (no `Infinity`/`NaN` speeds).
- Display per-session `uploadSession` / `downloadSession` counters in `MikuVpnService`'s "Session" notification line instead of process-lifetime totals.
- Wire `AlertSettingsActivity` preferences into `MikuVpnService`: honor `pref_speed_enabled`, `pref_hide_direct_traffic_notification`, `pref_show_group_name_notification`, `pref_sound_on_connect`, and custom connect/disconnect sounds via `SoundPlayer`.

## Acceptance criteria

- [ ] Feeding a multi-hop chain traffic delta (`GLOBAL`, `SELECT`, `HK-01` all carrying the same connection bytes) into `TrafficController` records the single-hop byte total and speed once, and same-millisecond ticks produce finite non-NaN speeds.
- [ ] Reconnecting after prior traffic reports the new session's counters (`uploadSession`/`downloadSession`) on the Session notification line.
- [ ] Disabling `pref_speed_enabled` suppresses live speed text; enabling `pref_show_group_name_notification` includes the active group name; enabling `pref_hide_direct_traffic_notification` hides direct-traffic stats; toggling `pref_sound_on_connect` controls `SoundPlayer` connect/disconnect invocation.
- [ ] Unit tests cover the traffic accounting and notification formatting/preference honoring seams.

## Comments
