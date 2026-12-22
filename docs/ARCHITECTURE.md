# Architecture

## Components

- **Android app:** Kotlin, Jetpack Compose, Android VpnService, local event stream.
- **VPN runtime:** sing-box/libbox is the selected engine, but its Android native integration is not yet included in the APK.
- **Cloudflare Worker:** public read-only API for the server catalogue and source-refresh diagnostics; scheduled ingestion is configured.
- **D1:** structured source, server and health-check metadata; initial catalogue currently contains 403 public configs across VLESS, VMess, Trojan, Shadowsocks, Hysteria2, and TUIC.
- **KV / Workers Cache:** read-heavy response caching where appropriate.

## Trust boundaries

All public proxy configurations are untrusted. Parse and validate them, reject unsupported or malformed formats, and never write secrets to logs. A public configuration can be malicious or monitored by its operator.

## Network tests

1. **Preflight:** format validation and basic reachability checks; this does not prove that a user in Iran can reach the VPN endpoint.
2. **Tunnel establishment:** the Android engine must confirm that the VPN tunnel is actually up.
3. **Latency:** measure an HTTP/TCP round trip through the established tunnel. Do not label ICMP-to-server latency as tunnel latency.
4. **Download/upload:** use controlled test endpoints, small bounded payloads, and explicit user consent.
5. **Stability:** observe tunnel state and periodic probe results over a bounded interval.

A successful request from a VPN exit to an Iranian website does not prove that the VPN endpoint is reachable from inside Iran. That requires a test client on an Iranian network.

## Event model

The UI consumes typed events from the operation layer. It must not synthesize success messages. Every event includes a timestamp, stage, severity, and safe user-facing message. Sensitive configuration values are excluded.

## Privacy

- No account is required.
- Do not upload browsing history or user traffic.
- Do not upload raw VPN configurations from a user's device.
- Keep per-device speed test history local by default.
- Avoid collecting operator/carrier identifiers unless a future feature has a clear purpose and explicit consent.
