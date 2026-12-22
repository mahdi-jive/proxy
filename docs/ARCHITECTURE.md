# Architecture

## Components

- **Android app:** Kotlin, Jetpack Compose, Android VpnService, local event stream.
- **VPN runtime:** sing-box/libbox 1.14.10, Android VpnService, command server, TUN descriptor, protected engine sockets and default-network monitoring.
- **Cloudflare Worker:** public API for the server catalogue, source-refresh diagnostics and bounded quality-test endpoints. The quality endpoints return the observed egress IP and provide small download/upload payloads; they do not persist test data.
- **D1:** structured source, server and health-check metadata; initial catalogue currently contains 403 public configs across VLESS, VMess, Trojan, Shadowsocks, Hysteria2, and TUIC.
- **KV / Workers Cache:** read-heavy response caching where appropriate.

## Trust boundaries

All public proxy configurations are untrusted. Parse and validate them, reject unsupported or malformed formats, and never write secrets to logs. A public configuration can be malicious or monitored by its operator.

## Network tests

1. **Preflight:** parse the share link and validate the generated JSON with libbox 1.14.10. This does not prove that the endpoint is reachable.
2. **Tunnel establishment:** the Android service starts the libbox command server and establishes the TUN descriptor. This confirms local tunnel startup, not remote internet access.
3. **Egress verification:** compare the public IP observed by the Worker before and after the tunnel starts. If the IP is unchanged or unavailable, do not claim that the app's test traffic is routed through the VPN.
4. **Latency:** when egress changes, measure HTTP round-trip time to the Worker. This is not ICMP ping to the proxy server.
5. **Download/upload:** when egress changes, use bounded 1 MB / 250 KB payloads through the tunnel.
6. **Stability:** long-running sampling and fallback are not implemented yet; validate network handoff and leaks on physical devices.

A successful request from a VPN exit to an Iranian website does not prove that the VPN endpoint is reachable from inside Iran. That requires a test client on an Iranian network.

## Event model

The UI consumes service broadcasts from the operation layer. It must not synthesize success messages. Lifecycle events are distinct from quality-test events, and only the service's tunnel startup callback can emit CONNECTED. Sensitive configuration values and engine debug output are excluded.

## Privacy

- No account is required.
- Do not upload browsing history or user traffic.
- Do not upload raw VPN configurations from a user's device.
- Keep per-device speed test history local by default.
- Avoid collecting operator/carrier identifiers unless a future feature has a clear purpose and explicit consent.
