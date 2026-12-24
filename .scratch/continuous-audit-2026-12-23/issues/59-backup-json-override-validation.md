# 59: Validate JSON for extra.hosts and extra.dns.nameserver-policy on backup restore

Type: task
Status: resolved
Blocked by: none

## What to build

`MihomoSettingsFragment` validates that `extra.hosts` and
`extra.dns.nameserver-policy` are blank or valid JSON objects on save, because
`CoreOverrides.coreJson()` and `DnsOverrides.json()` call `JSONObject(...)`
directly during core startup.

However, `com.mikubox.mihomo.core.BackupManager.parse()` only validates
`extra.script.library`, `profiles`, and `groups`. A corrupted or crafted backup
can write non-JSON strings into `extra.hosts` or `extra.dns.nameserver-policy`,
causing `MihomoCoreSettings.overridesJson()` to throw `JSONException` and block
VPN startup until settings are reset.

Validate both keys (blank or valid `JSONObject`) inside `BackupManager.parse()`
so bad backups are rejected atomically before modifying any store.

## Acceptance criteria

- [x] Backups with malformed `miku_core_overrides/extra.hosts` are rejected by `validate()` and `import()` without mutating existing preferences.
- [x] Backups with malformed `miku_core_overrides/extra.dns.nameserver-policy` are rejected by `validate()` and `import()` without mutating existing preferences.
- [x] Blank or valid JSON object values for both keys continue to restore normally.
- [x] `BackupAndImportSecurityTest` passes.

## Answer

- RED: `BackupAndImportSecurityTest.backupRestoreRejectsMalformedHostsAndNameserverPolicyJson`
  passed backup validation and reached `MMKV.restoreAllFromDirectory()`
  (`restoreCalls == 2` instead of `0`).
- GREEN: Validated `extra.hosts` and `extra.dns.nameserver-policy` as blank or
  `JSONObject` in `com.mikubox.mihomo.core.BackupManager.parse()`.
  `BackupAndImportSecurityTest` passed.
