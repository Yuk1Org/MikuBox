# 11: Wire incoming .mikubackup/.mikutheme ACTION_VIEW imports via exported relay

Type: task
Status: resolved
Blocked by: none

## What to build

Restore `.mikubackup` and `.mikutheme` external `ACTION_VIEW` file imports cleanly without exporting `MainActivity`:

- Add a non-UI exported relay activity (`FileImportActivity` in `com.mikubox.mihomo.service`) declaring the `ACTION_VIEW` intent filters for `.mikubackup` and `.mikutheme` files (keeping `MainActivity` `exported="false"` in release manifests).
- Validate the incoming intent has `ACTION_VIEW` and a non-null `data` URI, reject unsafe/empty intents cleanly, forward the URI with `FLAG_GRANT_READ_URI_PERMISSION` to `MainActivity` (without exporting `MainActivity`), and finish immediately.
- Ensure `MainActivity.handleIncomingFileIntent` still requires explicit user confirmation (`confirmBackupImportFromUri` / `confirmThemeImportFromUri`) before writing anything, and never passes arbitrary intent extras through.

## Acceptance criteria

- [x] `MainActivity` stays `android:exported="false"` in release manifests (`app/` + `mikuray-ui/`).
- [x] `FileImportActivity` is exported, declares `ACTION_VIEW` filters for `.mikubackup` and `.mikutheme`, forwards valid URIs to `MainActivity` with read grant, and ignores missing/non-`ACTION_VIEW` intents without crashing.
- [x] `MainActivity.handleIncomingFileIntent` remains reachable through the relay and routes `.mikubackup` and `.mikutheme` to their confirmation flows.
- [x] Unit tests in `BacklogPolishTest` or `FileImportAndThemeTest` verify manifest resolution, relay forwarding/rejection, and `MainActivity` stayed non-exported.

## Comments
- Two-axis review: Standards flagged duplicated `parseManifestActivity` helper and personal-prefixed local branch names; Spec noted the spec named `FileImportAndThemeTest` while the test class was `FileImportRelayTest`. In `ef73717` the test was renamed to `FileImportAndThemeTest` and the manifest helper moved to shared `ManifestTestSupport.kt`; child branch refs were renamed to anonymous `ticket-*` names.

## Answer

Merged anonymously into `chore/setup-agent-skills` at `164126d` (commit `81df741`, review fix-up `ef73717`, both `Yuk1Org <admin@yuk1.org>`). Verified green after merge: `./gradlew :app:testDebugUnitTest :app:testMihomoBridge --console=plain` (`BUILD SUCCESSFUL`, 152/152 tests including `FileImportAndThemeTest` 5/5), `./gradlew :app:lintDebug :app:assembleDebug --console=plain` (`BUILD SUCCESSFUL`), and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
