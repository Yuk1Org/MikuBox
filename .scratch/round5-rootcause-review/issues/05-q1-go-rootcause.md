# Ticket 05: Q1 Go bridge/overlay root-cause remediation

Type: bug
Status: needs-triage
Blocked by: Q1 audit report `/Users/hill/Library/Application Support/orca/agy-sessions/2d45aaa80d60a402478f9cc60fda50cb/brain/08db2000-df20-4986-9662-8b14fec4ac59/scratch/round5/audit_q1_go_rootcause_tests.md`
Spec: `.scratch/round5-rootcause-review/spec.md`

## Scope

Read the Q1 audit report when available. Fix every `NON_ROOT_FIX`, `REAL_BUG_OR_REGRESSION`, `BROKEN_VERTICAL_SLICE`, and `WEAK_OR_FAKE_TEST` finding in Go bridges, core patches/overlays, `app/build.gradle.kts` overlay preparation, and Go tests. Root-cause fixes only; every test must fail when its production fix is reverted.

## Verification

`go test -race -count=10` with overlay/modfile/tags per `core/mihomo-bridge` conventions, `go vet`, and `:app:prepareMihomoOverlay`.

Commit on child branch as `Yuk1Org <admin@yuk1.org>` (author + committer). Do not push or tag.
