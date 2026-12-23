# 17: Preserve Hysteria1 obfuscation and SNI URI fields

Type: task
Status: resolved
Blocked by: none

## What to build

Legacy Hysteria1 `.mikuray` import converts a `ProfileItem` into a share link,
then `MihomoSubscriptionDecoder` converts that link to Mihomo YAML. The decoder
currently writes the URI's `obfsParam` value into YAML `obfs-protocol`, while
Mihomo treats `obfs` as the obfuscation key and `obfs-protocol` as a protocol
override. This corrupts imported Hysteria1 nodes.

Map official Hysteria1 URI fields to the Mihomo fields they represent: `peer`
(and legacy `sni`) to `sni`, `obfs` to `obfs`, and `obfsParam` to `obfs`.
Keep a non-standard `obfs` value intact when it is the key.

## Acceptance criteria

- [x] Importing a legacy Hysteria1 profile preserves its obfuscation key in `obfs`, not `obfs-protocol`.
- [x] A standard Hysteria1 URI with `peer`, `upmbps`, `downmbps`, `obfs=xplus`, and `obfsParam=<key>` decodes to `sni`, `up`, `down`, `obfs=<key>`, and no `obfs-protocol`.
- [x] Existing Hysteria2 and profile round-trip behavior remains green.

## Answer

- RED: `./gradlew :app:testDebugUnitTest --tests 'com.mikubox.mihomo.MikuRayNativeProfileRoundTripTest.legacyHysteriaProfileConvertsUsingHysteria1Syntax' --tests 'com.mikubox.mihomo.SubscriptionDecoderTest.hysteria1MapsStandardPeerObfsModeAndObfsParamToMihomoFields' --no-daemon --console=plain`
  → both tests failed: legacy import lacked `obfs` and standard URI lacked `peer`-derived `sni` (`/tmp/ticket-17-red.log`).
- GREEN: the same focused tests plus `hysteria2PreservesObfsPortsPinAndAlpn` passed (`/tmp/ticket-17-green.log`).
- Implementation: `MihomoSubscriptionDecoder` maps Hysteria1 `peer`/legacy `sni` to `sni`, maps `obfsParam` to Mihomo `obfs` (with compatibility for non-standard `obfs` keys), and no longer emits `obfs-protocol`; legacy export writes standard `peer`, `obfs=xplus`, and `obfsParam`.
