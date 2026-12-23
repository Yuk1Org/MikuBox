# 04: Wire missing protocol schemes, ANYTLS editing, auto-update toggle preservation, and single-sub refresh

Type: task
Status: ready-for-agent
Blocked by: 01

## What to build

Fix broken protocol and subscription entry points across importer, manifest, editor dispatch, and repository refresh:

- Accept `wireguard://`, `anytls://`, and `hysteria2://` in the URI importer and declare matching deep-link intent schemes in the application manifest.
- Route `ANYTLS` server editing from the group server list to the AnyTLS editor instead of falling through to the VMess editor.
- Preserve `updateWhenConnectedOnly` when toggling auto-update on a subscription row in the subscription list.
- Make single-subscription refresh via `MainRepository.updateConfigViaSub(subscriptionCache)` refresh only the targeted subscription instead of calling `refreshAll()`.

## Acceptance criteria

- [ ] `importUri` accepts `wireguard://`, `anytls://`, and `hysteria2://` URIs and creates valid profiles rather than falling through to content-resolver file reads.
- [ ] Merged manifest declarations include `wireguard`, `anytls`, and `hysteria2` VIEW intent schemes.
- [ ] Dispatching edit for an `ANYTLS` profile resolves to the AnyTLS editor activity class (not VMess).
- [ ] Toggling auto-update off/on for a subscription with `updateWhenConnectedOnly = true` keeps `updateWhenConnectedOnly = true`.
- [ ] Invoking `updateConfigViaSub` for subscription A against an HTTP server triggers a request for A only and does not request subscription B.

## Comments
