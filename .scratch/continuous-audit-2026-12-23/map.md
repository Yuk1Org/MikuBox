# MikuBox Continuous Audit Map — 2026-12-23

## Notes

- Baseline before edits: `:app:testDebugUnitTest` green, Go bridge `go test ./...` 10 passed, working tree clean at `13018d4`.
- CI for `13018d4` completed successfully (run `51292997519`).

## Key Decisions-so-far

- Accepted findings are split into vertical tickets `01`–`24`; each ticket must be claimed before work and closed with red→green evidence.
- Profile operations use the canonical `MihomoProfileStore`; MMKV remains a list/mirror layer, not a second source of truth.
- Traffic baselines reset at actual core/session boundaries, not before a debounced restart request.

## Tickets

- [x] [01](issues/01-mikuray-native-profile-roundtrip.md)
- [x] [02](issues/02-delete-all-native-profiles.md)
- [x] [03](issues/03-traffic-reset-native-store.md)
- [x] [04](issues/04-traffic-delta-on-core-reload.md)
- [x] [05](issues/05-hysteria2-tcp-probe-filter.md)
- [x] [06](issues/06-shutdown-external-controller.md)
- [x] [07](issues/07-update-service-preserve-process.md)
- [x] [08](issues/08-atomic-theme-import.md)
- [x] [09](issues/09-proxy-group-and-asset-cleanup.md)
- [x] [10](issues/10-backup-sound-deletion-boundary.md)
- [x] [11](issues/11-backup-font-atomic-restore.md)
- [x] [12](issues/12-backup-native-validation.md)
- [x] [13](issues/13-stale-mirror-group-cleanup.md)
- [x] [14](issues/14-stale-delay-writeback.md)
- [x] [15](issues/15-total-traffic-includes-direct.md)
- [x] [16](issues/16-reset-all-traffic-clears-totals.md)

- [x] [17](issues/17-hysteria1-obfs-field-mapping.md)
- [x] [18](issues/18-native-backup-value-types.md)


- [x] [20](issues/20-theme-partial-asset-uri.md)

- [x] [21](issues/21-same-profile-session-delay.md)
- [x] [22](issues/22-rawless-composite-profile-import.md)
- [x] [23](issues/23-native-backup-known-key-types.md)
- [x] [24](issues/24-live-route-switch-delay.md)
