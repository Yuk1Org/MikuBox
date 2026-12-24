# Dead Entries Audit & Root-Cause Fix Map

## Notes

- Triggered by user feedback on 2026-12-24: `pref_indicator_style` ("服务器指示器样式") is a dead entry, and QR export was previously left half-wired.
- Parallel Orca audit run `run_6958fde827ea` completed all 3 read-only scans at baseline `1381910`.
- User decisions locked via `ask_question`:
  - `global-client-fingerprint`: **REMOVE** from advanced settings (and `CoreOverrides` / `MihomoSettingsFragment` / XML).
  - `WidgetProvider` & `TrafficDetailWidgetProvider`: **REGISTER** both in `AndroidManifest.xml` so they work in launcher widget picker and handle broadcasts.
  - Xray-only form inputs & `share_clipboard`: **REMOVE/HIDE** unsupported Xray-only inputs (`Mux`, SS Transport/TLS, `btn_pinned_ca256_action` stub, `pref_real_ping_concurrency`); **show `share_clipboard` only when a single-node has a real share URI**; **WIRE** Hysteria2 bandwidth/port-hop round-trip (`Hysteria2Fmt.toUri()` ↔ `MihomoSubscriptionDecoder.hysteriaCommon()`).
  - `uwu_maintainer` static card: **REBRAND** to MikuBox / Yuk1Org (`https://github.com/Yuk1Org/MikuBox`).
- Policy: Root-cause fixes only (no covers/adapters), real vertical-slice RED→GREEN tests, anonymous commits as `Yuk1Org <admin@yuk1.org>`.

## Dispatched Fix Tickets

- [x] [01-batch](issues/01-indicator-ui-settings-rebrand.md) — `fix-indicator-ui` (`74cd7db`, from `3976f1fe`): `pref_indicator_style`, `UiSettingsActivity` inverted toggles, `pref_show_isp_info`, `CheckUpdateActivity` card, `ExitPickerPanel` pill styling, disconnect sound summary, `pref_banner_settings_character` default, `uwu_maintainer` rebrand
- [x] [02-batch](issues/02-shortcuts-widgets-recents-boot.md) — `fix-shortcuts-widgets-recents-boot` (`444b0ab`, from `a6b16a2c`): `hide_from_recent_apps` (`MikuApp.onActivityResumed`), `shortcuts.xml` on all 182 launcher aliases, register `WidgetProvider` & `TrafficDetailWidgetProvider` (non-exported `InternalReceiver`), `BootReceiver` → `MihomoSubscriptionUpdater.reconfigure`, remove unreachable `ServerGroupActivity`/`ServerProxyChainActivity` (`.kt` files deleted in integration commit)
- [x] [03-batch](issues/03-main-actions-dedup-probe.md) — `fix-main-actions-dedup-probe` (`2d1088c`, from `457e640a`): `pref_confirm_remove`, `removeDuplicateServer` canonical Mihomo dedup, `export_all` YAML `---` + profile count, `"All"` tab scope (`export_group_file`/`reset_traffic`/`clear_test_results`/`clear_country_codes`), `share_clipboard` real single-node URI gating, `ProxyGroupsActivity`/`ProxyMemberAdapter` offline/non-live probe guard, remove dead `SubscriptionUpdater.sync()` in `MainActivity`, dead `0x6d02`/`0x6d03` in `ServerCustomConfigActivity`, dead `onPinToggle`/`togglePinServer`, empty `applyTabSelectedStyle`, reroute `POLICYGROUP`/`PROXYCHAIN` in `GroupServerFragment`
- [x] [04-batch](issues/04-forms-hy2-dead-xml-cleanup.md) — `fix-forms-hy2-dead-xml-cleanup` (`c24f4a6`, from `896b2f25`): remove `global-client-fingerprint`, `pref_real_ping_concurrency`, hidden `on_demand`/`pref_is_booted`, `pref_vpn_bypass_lan` 4-mode non-translatable array, `pref_country_code_timeout` decimal parsing, hide unsupported Xray controls & `btn_pinned_ca256_action` stub, wire Hysteria2 bandwidth/port-hop round-trip, remove 9 dead XMLs & `onModeHelpClicked` & `UserAssetAdapter` empty click listener (`SortSubBottomSheet` + `sub_sort` + `AngConfigManager` Hy2 share URI fields completed in integration commit)

## Integration Verification

- `python3 tools/locale-coverage.py --ci`: `mikuray-ui` 1305 keys, `app` 44 keys, 0 missing/plurals-quantity/placeholder across `values-in`, `values-ru`, `values-zh-rCN`.
- `(cd core/mihomo-bridge && go test -v ./...)`: 16 passed in 1 package.
- `./gradlew :app:testDebugUnitTest :app:testMihomoBridge :app:lintDebug --no-daemon --console=plain`: `BUILD SUCCESSFUL`; 43 XMLs, `tests=317 failures=0 errors=0 skipped=0`.
