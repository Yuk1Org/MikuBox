# 11: Wire incoming .mikubackup/.mikutheme ACTION_VIEW imports via exported relay

Type: task
Status: claimed
Blocked by: none

## What to build

Restore `.mikubackup` and `.mikutheme` external `ACTION_VIEW` file imports cleanly without exporting `MainActivity`:

- Add a non-UI exported relay activity (`FileImportActivity` in `com.mikubox.mihomo.service`) declaring the `ACTION_VIEW` intent filters for `.mikubackup` and `.mikutheme` files (keeping `MainActivity` `exported="false"` in release manifests).
- Validate the incoming intent has `ACTION_VIEW` and a non-null `data` URI, reject unsafe/empty intents cleanly, forward the URI with `FLAG_GRANT_READ_URI_PERMISSION` to `MainActivity` (without exporting `MainActivity`), and finish immediately.
- Ensure `MainActivity.handleIncomingFileIntent` still requires explicit user confirmation (`confirmBackupImportFromUri` / `confirmThemeImportFromUri`) before writing anything, and never passes arbitrary intent extras through.

## Acceptance criteria

- [ ] `MainActivity` stays `android:exported="false"` in release manifests (`app/` + `mikuray-ui/`).
- [ ] `FileImportActivity` is exported, declares `ACTION_VIEW` filters for `.mikubackup` and `.mikutheme`, forwards valid URIs to `MainActivity` with read grant, and ignores missing/non-`ACTION_VIEW` intents without crashing.
- [ ] `MainActivity.handleIncomingFileIntent` remains reachable through the relay and routes `.mikubackup` and `.mikutheme` to their confirmation flows.
- [ ] Unit tests in `BacklogPolishTest` or `FileImportAndThemeTest` verify manifest resolution, relay forwarding/rejection, and `MainActivity` stayed non-exported.

## Comments
