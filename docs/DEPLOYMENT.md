# Deployment notes

## Cloudflare

- Worker name: `freeroute-api`
- Public base URL: `https://freeroute-api.buildordev.workers.dev`
- D1 database: `freeroute-db`
- D1 binding: `DB`
- Cron: `*/15 * * * *` (every 15 minutes, UTC)

The Worker was deployed independently and does not modify the existing Movie Library Worker or database. The initial import populated 403 public configuration entries (200 general + 200 Shadowsocks + 3 TUIC).

### API checks

- `GET /api/v1/health`: service health.
- `GET /api/v1/servers?limit=500`: published configurations.
- `GET /api/v1/quality/ping`: reports the source IP/country seen by Cloudflare for tunnel egress verification.
- `GET /api/v1/quality/down?bytes=1000000`: bounded, uncacheable download payload (maximum 2 MB).
- `POST /api/v1/quality/up?bytes=250000`: bounded upload sink (maximum 2 MB); no payloads or client IPs are persisted.

### Source policy

The active upstream feeds are the public top-200 general and top-200 Shadowsocks subscriptions from [imnocrew/vpn-configs](https://github.com/imnocrew/vpn-configs), plus a dedicated TUIC subscription and a curated top-100 feed from [0xRadikal/Free-v2ray-Configs](https://github.com/0xRadikal/Free-v2ray-Configs). The top-100 feed is ranked by median delay after three independent successful proxied requests. Its entries receive higher catalogue priority while the feed remains fresh; Android-side checks and full tunnel egress verification remain authoritative because upstream tests run from a different network. The earlier free-vpn-sub URL was unavailable and has been disabled. All four active URLs are allowlisted in the Worker. The upstream repository publishes its source under the MIT license; FreeRoute fetches the live feed by URL and does not commit its configuration entries. Refreshes are bounded by a 1 MB response cap, a 12-second timeout and a maximum of 500 configurations per run. Stale rows are unpublished after 72 hours; failed source refreshes preserve the last known catalogue.

The upstream maintainer's own README warns that public server operators can observe traffic. Free configurations are untrusted; do not use them for banking or sensitive accounts.

## Android

The app uses the Cloudflare API base URL from the Gradle BuildConfig field and retrieves up to 500 catalogue entries on launch. sing-box/libbox 1.14.10 is integrated through Android VpnService. The app validates generated configs, starts a foreground VPN service, creates the TUN interface, protects core sockets and monitors default-network changes. After startup, it compares the pre-connect and post-connect egress IP; only when the IP changes does it run HTTP RTT and bounded download/upload checks. The RTT is HTTP latency, not ICMP ping. Debug APKs are built separately for arm64-v8a and armeabi-v7a, with compressed native libraries. Physical-device validation, production signing and leak tests remain outstanding.
