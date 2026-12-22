# Cloudflare API

FreeRoute uses its own Cloudflare Worker and D1 database. It does not share or modify Movie Library infrastructure.

## Resources

- Worker: `freeroute-api`
- D1 database: `freeroute-db`
- Scheduled refresh: hourly at minute 17 UTC
- Binding: `DB`

## Endpoints

- `GET /api/v1/health`
- `GET /api/v1/servers?limit=100`

The catalogue returns only published configurations. It is cached for 30 seconds.

## Source ingestion

The initial source registry uses two public feeds from [imnocrew/vpn-configs](https://github.com/imnocrew/vpn-configs): the general top-200 feed and a separate top-200 Shadowsocks feed. Refresh accepts only exact allowlisted URLs, reads at most 1 MB per source, uses a 12-second timeout, parses supported public URI schemes, deduplicates by SHA-256, and preserves last-known-good rows when an upstream refresh fails. Refresh diagnostics are available from `/api/v1/status`. Add sources only after reviewing their provenance, update cadence, and publication terms.

Supported URI schemes currently indexed: VLESS, VMess, Trojan, Shadowsocks, and Hysteria2. TUIC remains accepted by the parser if a future allowlisted source provides it.

## Network testing boundaries

Cloudflare does not run the VPN tunnel. The Worker indexes public configs; the Android device must validate configs, establish the tunnel, and measure latency/download/upload through the active tunnel. Cloud-side HTTP/TCP preflight can only be a weak reachability hint and cannot prove that the server is reachable from an Iranian ISP.

## Security and privacy

- Public VPN configurations are untrusted and may be operated by unknown parties.
- A free proxy operator may observe unencrypted traffic and connection metadata. Use HTTPS and do not use public nodes for banking or sensitive accounts.
- The API publishes configs sourced from a public upstream; it does not guarantee their safety, availability, legality, or performance.
- Never add arbitrary URL ingestion; source URLs are checked against an explicit allowlist to prevent SSRF.
- Full configuration URIs are returned only because the Android client needs them to connect. Never include them in logs.
