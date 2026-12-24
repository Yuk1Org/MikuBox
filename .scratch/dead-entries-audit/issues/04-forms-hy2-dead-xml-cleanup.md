# Batch 04: Remove Dead Xray Fields/XMLs, Remove global-client-fingerprint & Concurrency, Wire Hy2 Extras, Fix Timeout

Type: bug
Status: resolved
Resolution: Integrated as `c24f4a6` (from child commit `896b2f25`); `SortSubBottomSheet.kt`, `uwu_bottom_sheet_sort_sub.xml`, `MainViewModel.kt` call, and `action_sub_setting.xml` `sub_sort` item removed in the follow-up integration commit. Worker RED→GREEN 89/89 + `locale-coverage.py --ci` OK; full integrated suite `317/317` passed.
Owner: Orca worker `fix-forms-hy2-dead-xml-cleanup`

## What to fix (root cause only)
1. **Remove `global-client-fingerprint`** (user decision):
   - Remove from `mikuray-ui/src/main/res/xml/pref_advanced_settings.xml`, `MihomoSettingsFragment.kt`, and `CoreOverrides.kt` (and check any tests referencing it).
2. **Remove `pref_real_ping_concurrency`** (legacy single-lock no-op):
   - Remove from `pref_advanced_settings.xml`, `AdvancedSettingsActivity.kt` (and check callers/tests; leave `SettingsManager.kt` clean if unused).
3. **Fix `pref_country_code_timeout` decimal parsing**:
   - Parse decimal seconds (`toDoubleOrNull()` / `toFloatOrNull()`) in `AdvancedSettingsActivity.kt` and `SettingsManager.kt` (converting seconds → ms properly, clamping valid positive range) so `"3.5"` actually waits 3500ms instead of silently falling back to 5s!
4. **Fix `pref_vpn_bypass_lan` XML array mismatch**:
   - Ensure `pref_vpn_settings.xml` / `arrays.xml` matches all 4 runtime modes (`0, 1, 2, 3` including custom routes) so Settings Search resolves summaries cleanly.
5. **Remove hidden dead legacy XML blocks**:
   - Remove `on_demand` category + 7 children from `pref_vpn_settings.xml` and `pref_is_booted` from `pref_advanced_settings.xml` (plus their now-redundant `isVisible = false` lines in `MihomoSettingsFragment.kt` and banned keys in `SettingsActivity.kt` if clean; update `NavigationAndSearchTest.kt` to assert those keys no longer exist in XML/search index at all!).
6. **Wire Hysteria2 bandwidth/port-hop round-trip**:
   - `Hysteria2Fmt.toUri()` must emit `mport` / `up` / `down` / `hop-interval` (verify exact Mihomo YAML & Hysteria2 URI parameter names!) and `MihomoSubscriptionDecoder.hysteriaCommon()` must parse `up`, `down`, `hop-interval` into Mihomo YAML (`up`, `down`, `hop-interval` under `hysteria2`)! Hide `sp_stream_fingerprint` on `ServerHysteria2Activity` (unsupported).
7. **Remove/hide unsupported Xray-only server form inputs** (user decision):
   - Hide/remove `MuxFields` section on `ServerVmessActivity`, `ServerVlessActivity`, `ServerTrojanActivity`, `ServerShadowsocksActivity`, `ServerSocksActivity`.
   - Hide/remove `TransportFields`, `TlsFields`, and `MuxFields` on `ServerShadowsocksActivity` (since `ShadowsocksFmt.toUri()` ignores `dicQuery`).
   - Hide/remove `btn_pinned_ca256_action` (always-null stub in `CertificateFingerprintManager.kt` — remove `btn_pinned_ca256_action` wiring in `TlsFields.kt` and the 6 `Server*Activity` files!).
   - Hide/remove unsupported `TlsFields` (`et_ech_config_list`, `et_verify_peer_cert_by_name`, `et_mldsa65_verify`, plus `et_pinned_ca256` on non-Hy2 forms) and unsupported `TransportFields` (`sp_browser_dialer_mode`, `et_fm`, `et_extra`, `et_kcp_mtu`, `et_kcp_tti`) and `ServerWireguardActivity` `et_fm`.
8. **Remove verified-dead XMLs, classes & empty handlers**:
   - `SortSubBottomSheet.kt` + `uwu_bottom_sheet_sort_sub.xml` (first verify `MainViewModel.kt` usage — wait: `MainViewModel.kt` is owned by Batch 03! **DO NOT touch `MainViewModel.kt` or delete `SortSubBottomSheet.kt` if `MainViewModel.kt:588` still calls `SortSubBottomSheet.sorted(...)`! Instead leave `SortSubBottomSheet.kt` alone and just note it for integration cleanup — OR remove only the truly zero-reference files!**)
   - Zero-reference dead XMLs to delete after `git grep` confirms 0 callers:
     - `mikuray-ui/src/main/res/layout/uwu_bottom_sheet_routing_menu.xml`
     - `mikuray-ui/src/main/res/layout/uwu_bottom_sheet_share_sub.xml`
     - `mikuray-ui/src/main/res/layout/uwu_bottom_sheet_sub_group_options.xml`
     - `mikuray-ui/src/main/res/menu/menu_drawer.xml`
     - `mikuray-ui/src/main/res/menu/menu_main.xml`
     - `mikuray-ui/src/main/res/menu/menu_routing_setting.xml`
     - `mikuray-ui/src/main/res/menu/menu_scanner.xml`
     - `mikuray-ui/src/main/res/layout/dialog_sub_update_options.xml`
     - `mikuray-ui/src/main/res/layout/preference_with_help_link.xml`
   - Remove dead `onModeHelpClicked` in `AdvancedSettingsActivity.kt`.
   - Remove empty `layoutCard.setOnClickListener { }` in `UserAssetAdapter.kt`.

## Strict file ownership (do NOT touch `MainActivity.kt`, `MainViewModel.kt`, `GroupServerFragment.kt`, `ServerCustomConfigActivity.kt`, `MikuApp.kt`, `AndroidManifest.xml`, `strings.xml`, `BannerSettingsActivity.kt`, `UiSettingsActivity.kt`)
- `mikuray-ui/src/main/res/xml/pref_advanced_settings.xml`
- `mikuray-ui/src/main/res/xml/pref_vpn_settings.xml`
- `mikuray-ui/src/main/res/values/arrays.xml`
- `app/src/main/java/com/mikubox/mihomo/core/MihomoSettingsFragment.kt`
- `app/src/main/java/com/mikubox/mihomo/core/CoreOverrides.kt`
- `app/src/main/java/com/miku/ray/ui/preference/activity/AdvancedSettingsActivity.kt`
- `app/src/main/java/com/miku/ray/ui/preference/activity/SettingsActivity.kt`
- `app/src/main/java/com/miku/ray/handler/SettingsManager.kt`
- `app/src/main/java/com/miku/ray/fmt/Hysteria2Fmt.kt`
- `app/src/main/java/com/mikubox/mihomo/profile/MihomoSubscriptionDecoder.kt`
- `app/src/main/java/com/miku/ray/ui/server/fields/{MuxFields,TlsFields,TransportFields}.kt`
- `app/src/main/java/com/miku/ray/ui/server/Server{Vmess,Vless,Trojan,Shadowsocks,Socks,Wireguard,Hysteria2,Anytls}Activity.kt`
- `app/src/main/java/com/miku/ray/ui/userasset/UserAssetAdapter.kt`
- The 9 zero-reference dead XMLs listed above (double-check `git grep` before deleting each!)
- `app/src/test/java/com/mikubox/mihomo/NavigationAndSearchTest.kt` (update if `on_demand`/`pref_is_booted`/`global-client-fingerprint` assertions change)
- NEW test file: `app/src/test/java/com/mikubox/mihomo/ProtocolFormsAndCleanupTest.kt` (unique `instrumentedPackages`!)

## Verification & commit
- Write RED→GREEN vertical tests in `ProtocolFormsAndCleanupTest.kt` covering:
  - `pref_country_code_timeout` parses `"3.5"` → `3500` ms
  - `global-client-fingerprint`, `pref_real_ping_concurrency`, `on_demand`, `pref_is_booted` absent from preference XMLs / `CoreOverrides`
  - Hysteria2 `up`, `down`, `hop-interval` round-trip through `Hysteria2Fmt.toUri()` ↔ `MihomoSubscriptionDecoder.toMihomoConfig()`
  - `TlsFields`/`MuxFields`/`TransportFields` hide unsupported controls on the protocol forms
- Run `ANDROID_HOME=/opt/homebrew/share/android-commandlinetools ANDROID_SDK_ROOT=/opt/homebrew/share/android-commandlinetools JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home ./gradlew :app:testDebugUnitTest --tests "com.mikubox.mihomo.ProtocolFormsAndCleanupTest" --tests "com.mikubox.mihomo.NavigationAndSearchTest" --tests "com.mikubox.mihomo.SubscriptionDecoderTest" --tests "com.mikubox.mihomo.MikuRayNativeProfileRoundTripTest" --console=plain` and `python3 tools/locale-coverage.py --ci`.
- Commit on your child branch as `Yuk1Org <admin@yuk1.org>` (verify `git var GIT_AUTHOR_IDENT` and `git var GIT_COMMITTER_IDENT`, no personal names/emails/trailers). Do NOT push or tag.

## Deliverable
Report back with `worker_done`: child worktree path, branch, commit hash, exact test results, exact deleted files, and any items intentionally skipped for coordinator integration (such as `SortSubBottomSheet.kt` if still referenced by `MainViewModel.kt`).

Placement: this machine (local), the user requested Orca orchestration for scanning and fixing all dead entries.
