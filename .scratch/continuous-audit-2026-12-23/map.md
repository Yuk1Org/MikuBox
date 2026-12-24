# MikuBox Continuous Audit Map — 2026-12-23

## Notes

- Baseline before edits: `:app:testDebugUnitTest` green, Go bridge `go test ./...` 10 passed, working tree clean at `13018d4`.
- CI for `13018d4` completed successfully (run `51292997519`).

## Key Decisions-so-far

- Accepted findings are split into vertical tickets `01`–`41`; each ticket must be claimed before work and closed with red→green evidence.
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
- [x] [25](issues/25-theme-defaults-and-weather-cache.md)
- [x] [26](issues/26-custom-font-picker-preserve-old-font.md)
- [x] [27](issues/27-banner-character-preserve-old-file.md)
- [x] [28](issues/28-per-app-import-failure.md)
- [x] [29](issues/29-invalid-removal-scoped.md)
- [x] [30](issues/30-per-app-exact-package-match.md)
- [x] [31](issues/31-locked-user-asset-delete.md)
- [x] [32](issues/32-drag-reorder-invalid-state.md)
- [x] [33](issues/33-proxy-auth-origin-407-leak.md)
- [x] [34](issues/34-reset-settings-managed-resources.md)
- [x] [35](issues/35-url-asset-unchanged-edit-delete.md)
- [x] [36](issues/36-builtin-geo-name-lock-bypass.md)
- [x] [37](issues/37-managed-asset-delete-boundary.md)
- [x] [38](issues/38-theme-export-unbounded-read.md)
- [x] [39](issues/39-bounded-asset-imports.md)
- [x] [40](issues/40-main-thread-provider-reads.md)
- [x] [41](issues/41-subscription-main-thread-io.md)
- [x] [42](issues/42-subedit-group-selection-race.md)
- [x] [43](issues/43-per-app-filtered-import.md)
- [x] [44](issues/44-backup-font-size-limit.md)
- [x] [45](issues/45-exit-picker-stale-region.md)
- [x] [46](issues/46-reset-settings-native-stores.md)
- [x] [47](issues/47-httputil-https-proxy-auth-leak.md)
- [x] [48](issues/48-yaml-codepoint-limit.md)
- [x] [49](issues/49-traffic-sample-cache-boundary.md)
- [x] [50](issues/50-httputil-redirect-and-size-bounds.md)
- [x] [51](issues/51-wireguard-ipv6-host.md)
- [x] [52](issues/52-speedtest-corebridge-proxy-auth-and-bounds.md)
- [x] [53](issues/53-weather-bounded-body-read.md)
- [x] [54](issues/54-wireguard-conf-ipv6-endpoint.md)
- [x] [55](issues/55-fmtbase-query-param-parsing.md)
- [x] [56](issues/56-subscription-proxy-names-yaml.md)
- [x] [57](issues/57-theme-duplicate-asset-id.md)
- [x] [58](issues/58-dialer-bounded-control-read.md)
- [x] [59](issues/59-backup-json-override-validation.md)
- [x] [60](issues/60-socksfmt-null-password.md)
- [x] [61](issues/61-fmt-default-port-and-vmess-single-query.md)
- [x] [62](issues/62-vpncontroller-restart-race.md)
- [x] [63](issues/63-script-editor-length-limit.md)
- [x] [64](issues/64-user-asset-case-insensitive-builtin.md)
- [x] [65](issues/65-utils-sub-url-loopback-check.md)
- [x] [66](issues/66-utils-ipv6-and-clipboard.md)
- [x] [67](issues/67-restore-origin-server-list.md)
- [x] [68](issues/68-mycontextwrapper-copy-config.md)
- [x] [69](issues/69-mikuray-crypto-header-validation.md)
- [x] [70](issues/70-dialer-wss-scheme.md)
- [x] [71](issues/71-alert-sound-partial-file-leak.md)
- [x] [72](issues/72-remove-subscription-unpin-servers.md)
