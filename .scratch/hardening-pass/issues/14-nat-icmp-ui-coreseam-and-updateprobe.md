# 14: Expose NAT/ICMP TUN settings, fix CoreSeam KDoc, and fix ProxyMemberAdapter.updateProbe

Type: task
Status: resolved
Blocked by: none

## What to build

Finish the remaining small functional and doc gaps:

- Expose `CoreOverrides.endpointIndependentNat` (`tun.endpoint-independent-nat`) and `CoreOverrides.disableIcmpForwarding` (`tun.disable-icmp-forwarding`) as tri-state preferences in `pref_vpn_settings.xml` + `MihomoSettingsFragment.kt` with localized titles across all 4 locales (`values`, `values-zh-rCN`, `values-in`, `values-ru`). Verify changes appear in `MihomoCoreSettings.overridesJson(context)`.
- Fix stale KDoc on `CoreSeam.kt:48` (`queryAllOutboundTrafficStats`) to describe the JSON array format (plus legacy CSV fallback).
- Fix `ProxyMemberAdapter.updateProbe(name, value)` so it updates `members[index]` with `probed = value` before calling `notifyItemChanged(index)` (instead of ignoring `value`).

## Acceptance criteria

- [x] Both `tun.endpoint-independent-nat` and `tun.disable-icmp-forwarding` appear in VPN settings, persist via `CoreOverrides`, and emit expected booleans/omissions into `overridesJson(context)`.
- [x] `CoreSeam.kt:48` KDoc accurately documents the JSON array format.
- [x] `ProxyMemberAdapter.updateProbe(name, value)` updates the target member's `probed` latency and repaints that row (verified by test).
- [x] `python3 tools/locale-coverage.py --ci` passes with 0 missing/placeholder issues across all 4 locales.

## Comments
- Two-axis review: Spec noted the `tun.icmp-timeout` layout change to `uwu_mid` is intentional so the rounded bottom stays on the new last TUN row, and flagged the localization test could pass on fallback strings; Standards flagged duplicated tri-state bindings. In `ef73717` the test now asserts exact zh-rCN/in/ru/en titles and all follow/on/off bindings share the `triState(...)` helper.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `dc8dacc` (commit `ada43c5`, review fix-up `ef73717`, both `Yuk1Org <admin@yuk1.org>`). Verified green after merge: `./gradlew :app:testDebugUnitTest :app:testMihomoBridge --console=plain` (`BUILD SUCCESSFUL`, 152/152 tests including `TunPrefsAndAdapterTest` 3/3), `./gradlew :app:lintDebug :app:assembleDebug --console=plain` (`BUILD SUCCESSFUL`), and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
