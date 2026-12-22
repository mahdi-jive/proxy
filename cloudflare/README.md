# Cloudflare API

FreeRoute uses its own Cloudflare Worker and D1 database. It does not share or modify Movie Library infrastructure.

## Resources

- Worker: `freeroute-api`
- D1 database: `freeroute-db`
- Scheduled refresh: every 15 minutes
- Binding: `DB`

## Endpoints

- `GET /api/v1/health`
- `GET /api/v1/servers?limit=100`

The catalogue returns only published configurations. It is cached for 30 seconds.

## Source ingestion

The source registry uses four allowlisted public feeds: the general top-200 and top-200 Shadowsocks feeds from [imnocrew/vpn-configs](https://github.com/imnocrew/vpn-configs), a dedicated TUIC feed, and the curated top-100 feed from [0xRadikal/Free-v2ray-Configs](https://github.com/0xRadikal/Free-v2ray-Configs). The upstream top-100 feed is ranked by its median delay after three independent successful proxied requests. The upstream repository is MIT-licensed; FreeRoute fetches the published feed at runtime and attributes the source rather than copying its configuration data into this repository. FreeRoute gives fresh entries from this feed higher catalogue priority, but still probes and verifies every candidate on the Android device; upstream test results are not a guarantee for the user's network. Refresh accepts only exact allowlisted URLs, reads at most 1 MB per source, uses a 12-second timeout, parses supported public URI schemes, deduplicates by SHA-256, and preserves last-known-good rows when an upstream refresh fails. Refresh diagnostics are available from `/api/v1/status`. Add sources only after reviewing their provenance, update cadence, and publication terms.

Supported URI schemes currently indexed: VLESS, VMess, Trojan, Shadowsocks, Hysteria2, and TUIC.

## Network testing boundaries

Cloudflare does not run the VPN tunnel. The Worker indexes public configs; the Android device must validate configs, establish the tunnel, and measure latency/download/upload through the active tunnel. Cloud-side HTTP/TCP preflight can only be a weak reachability hint and cannot prove that the server is reachable from an Iranian ISP.

## Security and privacy

- Public VPN configurations are untrusted and may be operated by unknown parties.
- A free proxy operator may observe unencrypted traffic and connection metadata. Use HTTPS and do not use public nodes for banking or sensitive accounts.
- The API publishes configs sourced from a public upstream; it does not guarantee their safety, availability, legality, or performance.
- Never add arbitrary URL ingestion; source URLs are checked against an explicit allowlist to prevent SSRF.
- Full configuration URIs are returned only because the Android client needs them to connect. Never include them in logs.


## VPN tunnel quality-test endpoints

The Worker also exposes small, bounded endpoints used by the Android client after a VPN tunnel starts:

- `GET /api/v1/quality/ping` — returns the source IP, country and Cloudflare colo observed by the Worker. The Android app compares this with the pre-connect IP to check whether its own traffic is actually routed through the VPN.
- `GET /api/v1/quality/down?bytes=1000000` — returns an uncacheable random binary payload.
- `POST /api/v1/quality/up?bytes=250000` — receives and discards a bounded binary payload.

Download and upload are capped at 2 MB per request, require the exact byte count for upload, and do not write test payloads or client IPs to D1. These endpoints use the existing Cloudflare Worker and require no additional paid service.
