# Ticket 06: Q2 Kotlin core/services/storage root-cause remediation

Type: bug
Status: needs-triage
Blocked by: Q2 audit report `/Users/hill/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q2_core_rootcause_tests.md`
Spec: `.scratch/round5-rootcause-review/spec.md`

## Scope

Read the Q2 audit report when available. Fix every `NON_ROOT_FIX`, `REAL_BUG_OR_REGRESSION`, `BROKEN_VERTICAL_SLICE`, and `WEAK_OR_FAKE_TEST` finding in Kotlin core/services/storage/WebDAV/YAML/MMKV/Updater and their tests. Root-cause fixes only; every test must fail when its production fix is reverted.

## Verification

Targeted `:app:testDebugUnitTest` on `Round5CoreServicesTest`, `Round4ServicesStorageTest`, `BackupAndThemeSafetyTest`, plus `:app:lintDebug`.

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag.
