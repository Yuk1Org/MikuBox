# 14: Expose NAT/ICMP TUN settings, fix CoreSeam KDoc, and fix ProxyMemberAdapter.updateProbe

Type: task
Status: claimed
Blocked by: none

## What to build

Finish the remaining small functional and doc gaps:

- Expose `CoreOverrides.endpointIndependentNat` (`tun.endpoint-independent-nat`) and `CoreOverrides.disableIcmpForwarding` (`tun.disable-icmp-forwarding`) as tri-state preferences in `pref_vpn_settings.xml` + `MihomoSettingsFragment.kt` with localized titles across all 4 locales (`values`, `values-zh-rCN`, `values-in`, `values-ru`). Verify changes appear in `MihomoCoreSettings.overridesJson(context)`.
- Fix stale KDoc on `CoreSeam.kt:48` (`queryAllOutboundTrafficStats`) to describe the JSON array format (plus legacy CSV fallback).
- Fix `ProxyMemberAdapter.updateProbe(name, value)` so it updates `members[index]` with `probed = value` before calling `notifyItemChanged(index)` (instead of ignoring `value`).

## Acceptance criteria

- [ ] Both `tun.endpoint-independent-nat` and `tun.disable-icmp-forwarding` appear in VPN settings, persist via `CoreOverrides`, and emit expected booleans/omissions into `overridesJson(context)`.
- [ ] `CoreSeam.kt:48` KDoc accurately documents the JSON array format.
- [ ] `ProxyMemberAdapter.updateProbe(name, value)` updates the target member's `probed` latency and repaints that row (verified by test).
- [ ] `python3 tools/locale-coverage.py --ci` passes with 0 missing/placeholder issues across all 4 locales.

## Comments
