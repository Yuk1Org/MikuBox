# 46: Clear native core, VPN, DNS, and route stores on settings reset

Type: task
Status: resolved
Blocked by: none

## What to build

The Settings reset action cleared only MMKV settings, managed files, fonts,
and launcher aliases. Native Mihomo preferences live in separate
SharedPreferences stores, so values such as allow-LAN, TUN stack, VPN bypass,
DNS resolvers, and custom routes survived a reset.

## Acceptance criteria

- [x] Resetting all settings clears the native core, VPN, DNS, override, route, and routing-choice stores.
- [x] Per-profile routing toggles and policy switches are cleared while profile/group/selection records remain.
- [x] Night mode returns to follow-system after resetting settings.
- [x] Profile/group data and traffic data are not cleared by the settings reset.
- [x] Existing managed-resource and launcher-alias reset behavior stays intact.

## Answer

- RED: `ResetAllSettingsResourcesTest.resetAllSettingsClearsNativeCoreVpnDnsAndRoutePreferences`
  failed because `allow-lan` remained enabled (`/tmp/ticket46-red.log`);
  after removing a stray debug print, it also caught `UiFeedbackShadowMmkv`
  missing `clearAll()`, which left `PREF_UI_MODE_NIGHT` set to `"2"`.
- GREEN: `SettingsManager.resetAllSettings()` clears the native settings stores,
  profile routing keys, and re-applies `setNightMode()` while leaving
  profile/group/selection and traffic records untouched.
  `UiFeedbackShadowMmkv.clearAll()` now clears the shadowed store so MMKV
  settings reset is faithfully tested.
