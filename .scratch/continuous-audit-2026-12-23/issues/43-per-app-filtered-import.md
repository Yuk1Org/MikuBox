# 43: Preserve hidden app selections during filtered per-app import

Type: task
Status: resolved
Blocked by: none

## What to build

`PerAppProxyActivity.selectProxyApp()` derives its matches from the current
filtered adapter instead of the complete app list. After a search, importing or
auto-selecting only sees visible apps, then clears the selection store, dropping
previously selected apps that the search hid.

## Acceptance criteria

- [x] Per-app import matches against the full installed-app list, not the filtered adapter.
- [x] Proxy-mode import preserves selections hidden by the current search while updating apps named in the imported content.
- [x] Bypass-mode import still computes its complement over all installed apps.
- [x] Existing exact-package and auto-select feedback tests remain green.

## Answer

- RED: `UiFeedbackAndWeatherTest.perAppProxyClipboardImportAfterSearchPreservesHiddenSelection`
  failed because importing while filtered produced `[com.foo.bar]` instead of
  `[com.foo.bar, com.foo.bar.extra]` (`/tmp/ticket43-red.log`).
- GREEN: `selectProxyApp()` uses `appsAll`, and in proxy mode updates the
  packages named by the imported list while retaining selections that the
  search hid. Bypass mode continues to replace the selection with the full
  complement (`/tmp/ticket43-green.log`).
