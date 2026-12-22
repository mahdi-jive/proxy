# Roadmap

## Phase 1 — UI and project foundation

- [x] Kotlin / Compose Android project.
- [x] Minimal screen and typed activity event model.
- [x] Document architecture and event semantics.
- [x] Verify debug APK build in GitHub Actions.

## Phase 2 — Cloudflare API

- [x] Worker API contract and deployment.
- [x] D1 schema and migrations.
- [ ] Allowlisted public source registry.
- [x] Subscription/config parsers with size and timeout limits.
- [x] Deduplication and safe metadata publication.
- [x] Scheduled refresh configured.
- [ ] Verify first scheduled refresh in production.
- [ ] Rate limiting and abuse controls.

- [x] Android app automatically retrieves and displays the Cloudflare server catalogue.

## Phase 3 — Real VPN runtime

- [x] Select and pin sing-box/libbox 1.14.10 in the engine integration decision.
- [x] Review GPLv3 and third-party notice implications.
- [ ] Add GPL-3.0-compatible app license and third-party notices before packaging libbox.
- [ ] Integrate Android VpnService lifecycle.
- [ ] Start/stop tunnel and consume actual engine state.
- [x] Add first-pass share-link to sing-box JSON conversion for VLESS, VMess, Trojan, Shadowsocks, Hysteria2 and TUIC.
- [ ] Validate generated JSON with libbox 1.14.10 and complete transport/protocol edge-case coverage.
- [ ] Add supported protocol adapters and configuration conversion to the live VPN runtime.
- [ ] Verify DNS routing, IPv4/IPv6 behavior, and no unintended traffic leaks.

## Phase 4 — Real device tests

- [ ] Tunnel RTT measurement.
- [ ] Bounded download and upload tests.
- [ ] Stability sampling and cancellation.
- [ ] Local history and ranking with missing-metric handling.
- [ ] Test on Wi-Fi and mobile networks.

## Phase 5 — Smart connect and release

- [ ] Best-server selection based on fresh device measurements.
- [ ] Bounded fallback attempts.
- [ ] APK signing and reproducible release workflow.
- [ ] Test matrix across Android versions and vendors.

## Acceptance criteria

A release must not claim VPN connectivity, ping, speed, or stability unless those values came from real operations on the device. Demo/sample values must be clearly labelled and must never be mixed with production results.
