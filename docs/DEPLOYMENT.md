# Deployment notes

## Cloudflare

- Worker name: `freeroute-api`
- Public base URL: `https://freeroute-api.buildordev.workers.dev`
- D1 database: `freeroute-db`
- D1 binding: `DB`
- Cron: `17 * * * *` (hourly, UTC)

The Worker was deployed independently and does not modify the existing Movie Library Worker or database. The initial import populated 403 public configuration entries (200 general + 200 Shadowsocks + 3 TUIC).

### API checks

- `GET /api/v1/health`: service health.
- `GET /api/v1/servers?limit=100`: published configurations.

### Source policy

The active upstream feeds are the public top-200 general and top-200 Shadowsocks subscriptions from [imnocrew/vpn-configs](https://github.com/imnocrew/vpn-configs), plus a dedicated TUIC subscription from [0xRadikal/Free-v2ray-Configs](https://github.com/0xRadikal/Free-v2ray-Configs). The earlier free-vpn-sub URL was unavailable and has been disabled. All three active URLs are allowlisted in the Worker. Refreshes are bounded by a 1 MB response cap, a 12-second timeout and a maximum of 500 configurations per run. Stale rows are unpublished after 72 hours; failed source refreshes preserve the last known catalogue.

The upstream maintainer's own README warns that public server operators can observe traffic. Free configurations are untrusted; do not use them for banking or sensitive accounts.

## Android

The app uses the Cloudflare API base URL from the Gradle BuildConfig field. The current Android app retrieves and displays up to 500 catalogue entries automatically on launch. The VPN engine is not integrated yet, so the UI deliberately does not claim that a tunnel is connected or that speed/ping tests have completed.
