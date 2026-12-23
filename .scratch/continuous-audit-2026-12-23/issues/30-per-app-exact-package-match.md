# 30: Match imported per-app package names exactly

Type: task
Status: resolved
Blocked by: none

## What to build

`PerAppProxyActivity.inProxyApps()` checks `proxyApps.contains(packageName)`.
A package whose name is a prefix of another installed package therefore matches
the longer package too (for example `com.foo.bar` also selects
`com.foo.bar.extra`), so clipboard/auto imports and exports select apps that
were not present in the imported list.

Parse the imported list into package tokens/lines and compare exact package
names. Preserve the existing force mode behavior for Google apps and the
existing header/boolean line in exported clipboard content.

## Acceptance criteria

- [x] A list containing `com.foo.bar` selects only `com.foo.bar`, not `com.foo.bar.extra`.
- [x] Existing auto-select force mode still selects Google packages and excludes WebView.
- [x] A successful clipboard import selects the exact listed package and enables per-app proxying.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.UiFeedbackAndWeatherTest.perAppProxyClipboardImportMatchesExactPackageNameOnly' --no-daemon --console=plain`
  → `Prefix package must not be selected by a longer package token: [com.foo.bar, com.foo.bar.extra]` (`/tmp/ticket-30-red2.log`).
- GREEN: the new exact-match test plus both existing per-app tests passed (`/tmp/ticket-30-green.log`).
- Implementation: `inProxyApps()` now tokenizes the imported list by line and compares trimmed package names with exact equality instead of substring matching.
