# 04: Wire missing protocol schemes, ANYTLS editing, auto-update toggle preservation, and single-sub refresh

Type: task
Status: resolved
Blocked by: 01

## What to build

Fix broken protocol and subscription entry points across importer, manifest, editor dispatch, and repository refresh:

- Accept `wireguard://`, `anytls://`, and `hysteria2://` in the URI importer and declare matching deep-link intent schemes in the application manifest.
- Route `ANYTLS` server editing from the group server list to the AnyTLS editor instead of falling through to the VMess editor.
- Preserve `updateWhenConnectedOnly` when toggling auto-update on a subscription row in the subscription list.
- Make single-subscription refresh via `MainRepository.updateConfigViaSub(subscriptionCache)` refresh only the targeted subscription instead of calling `refreshAll()`.

## Acceptance criteria

- [x] `importUri` accepts `wireguard://`, `anytls://`, and `hysteria2://` URIs (using `Locale.ROOT` lowercase) and creates valid profiles rather than falling through to content-resolver file reads.
- [x] Merged manifest declarations include `wireguard`, `anytls`, and `hysteria2` VIEW intent schemes.
- [x] Dispatching edit for an `ANYTLS` profile resolves to `ServerAnytlsActivity` (not VMess).
- [x] Toggling auto-update off/on for a subscription with `updateWhenConnectedOnly = true` keeps `updateWhenConnectedOnly = true`.
- [x] Invoking `updateConfigViaSub` for subscription A refreshes A only (handles `try/catch`, null-safe symmetric trim, mismatched `remarks` rejection on unique URL, ambiguous URL warning, and failure counts).

## Comments

- Spec review: PASS. Standards review: no Blockers; applied 3 hardenings in `9cfc592` (`MainRepository` exception/null/trim/remarks-mismatch handling, `Locale.ROOT` scheme normalization, and 3 added boundary tests).

## Answer

Merged anonymously into `chore/setup-agent-skills` at `de47e35` (commits `6306257` + `9cfc592`, both `Yuk1Org <admin@yuk1.org>`).
Verified green after merge: `./gradlew :app:testDebugUnitTest --console=plain` (`BUILD SUCCESSFUL in 1s`, including `SchemesAndSubRefreshTest` 9/9) and `python3 tools/locale-coverage.py --ci` (`locale coverage OK`).
