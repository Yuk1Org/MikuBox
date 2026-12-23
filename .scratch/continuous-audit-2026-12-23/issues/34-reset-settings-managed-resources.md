# 34: Reset all settings must clean managed resources and launcher state

Type: task
Status: resolved
Blocked by: none

## What to build

`SettingsManager.resetAllSettings()` clears the setting MMKV store and rebuilds
default routing rules, but it leaves the managed settings directories
`filesDir/{banners,sounds,custom_font}` on disk. The cleared preferences no
longer reference those files, so they become unreachable orphans. The current
`CustomFontManager` cache and global typeface override also remain live, and
the PackageManager activity-alias selected for the old icon/name is not reset
to the default launcher alias.

Clear only the managed settings resources, reset font runtime state, and
restore the default launcher alias while preserving profiles, subscriptions,
and other user data.

## Acceptance criteria

- [x] Managed files under `filesDir/banners`, `filesDir/sounds`, and `filesDir/custom_font` are removed.
- [x] Custom font file/display-name state is cleared.
- [x] The default launcher icon/name alias is enabled and the previous non-default alias is disabled.
- [x] Server profiles are preserved by resetting settings.
- [x] Default settings and routing rulesets are still initialized after reset.

## Answer

- RED: `ResetAllSettingsResourcesTest.resetAllSettingsClearsManagedResourcesFontCacheAndRestoresDefaultLauncherAlias`
  failed with `Banner file must be removed by reset` (`/tmp/ticket-34-red2.log`).
- GREEN: the focused test passed after `resetAllSettings()` cleared the three
  managed directories, called `CustomFontManager.clearFont()`, restored the
  default launcher alias, and emitted the UI customization change event
  (`/tmp/ticket-34-green2.log`).
