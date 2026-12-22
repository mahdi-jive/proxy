# Live activity events

The activity feed is a user-facing operational timeline, not a debug dump. Events are broadcast by the Android VPN service and displayed by the Compose UI.

## Implemented lifecycle and quality events

| Event | Meaning | UI severity |
|---|---|---|
| `CONNECTING` | Android permission accepted; baseline egress and libbox setup are in progress | info |
| `CONNECTED` | libbox accepted the configuration and Android's TUN service started | success |
| `DISCONNECTED` | VPN service or tunnel stopped | info |
| `ERROR` | Configuration validation or VPN service startup failed | error |
| `INFO` | Informational step such as egress verification | info |
| `SUCCESS` | Egress IP changed or all quality checks completed | success |
| `WARNING` | Egress could not be verified or a quality check did not complete | warning |
| `PING` | HTTP round-trip measurement to the FreeRoute Worker | info |
| `DOWNLOAD` | Bounded 1 MB download test through the tunnel | info |
| `UPLOAD` | Bounded 250 KB upload test through the tunnel | info |

## Connection and quality semantics

1. The app captures the public egress IP before the tunnel starts.
2. After libbox starts the TUN service, the app requests the same Worker endpoint again.
3. Download/upload/latency tests run only if the observed egress IP changes. If it does not change, the UI warns that the route could not be verified and skips speed tests.
4. The displayed latency is HTTP round-trip time to the Worker edge, **not ICMP ping**.
5. The download and upload tests use bounded, uncacheable Worker endpoints. Test payloads and egress IPs are not written to D1.
6. `CONNECTED` means the local VPN tunnel started; it does not guarantee that the selected public server is reachable or that every app's traffic is routed correctly.

## Safety rules

- Emit an event only after the corresponding operation really starts or finishes.
- Never include full config links, UUIDs, passwords, private keys, subscription URLs, or raw request headers.
- Engine debug output is intentionally not copied to Android logs because it may contain configuration details.
- Keep a bounded in-memory feed (latest 200 events); do not persist secrets or raw configs.
- Physical-device checks for DNS leaks, IPv4/IPv6, process recreation and network handoff remain required before production release.

## Not yet implemented

- Distinguishing DNS failure, TCP timeout, TLS failure, authentication failure and remote close where the engine exposes them.
- Long-running stability sampling and automatic fallback between servers.
