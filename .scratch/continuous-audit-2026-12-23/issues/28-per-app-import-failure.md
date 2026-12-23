# 28: Report per-app import failure without enabling the proxy

Type: task
Status: resolved
Blocked by: none

## What to build

`PerAppProxyActivity.importProxyApp()` ignores the Boolean result of
`selectProxyApp()` and always shows success. Its menu branch then calls
`allowPerAppProxy()` unconditionally, enabling `PREF_PER_APP_PROXY` and
restarting the tunnel even when the app list has not loaded or the clipboard
payload matched no installed package.

Only show success and enable per-app proxying when the import actually applied.
A failed import must show error feedback and leave the feature switch unchanged.

## Acceptance criteria

- [x] Importing before the app list is ready reports failure and does not enable per-app proxying.
- [x] Importing a clipboard payload that matches no installed app reports failure and does not enable per-app proxying.
- [x] A successful import still selects matching packages, reports success, and enables per-app proxying.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.UiFeedbackAndWeatherTest.perAppProxyClipboardImportFailureLeavesChipUnchecked' --no-daemon --console=plain`
  → `expected:<[Failure]> but was:<[Import from Clipboard]>` (`/tmp/ticket-28-red.log`).
- GREEN: the new failure test plus the existing auto-select failure/success test passed (`/tmp/ticket-28-green.log`).
- Implementation: `selectProxyApp()` returns `false` when no package matches; `importProxyApp()` now returns whether it applied, reports error on failure, and the menu enables per-app proxying only on success.
