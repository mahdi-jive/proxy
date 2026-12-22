# FreeRoute

FreeRoute is a lightweight Android VPN client built with Kotlin, Jetpack Compose and sing-box/libbox, with a minimal activity log.

## Product goals

- Native Android app (Kotlin + Jetpack Compose).
- Minimal UI: no banners, photos, or heavy visual assets.
- Clear, timestamped activity events for every real operation.
- Cloudflare Worker API for publishing public server metadata.
- sing-box 1.14.10 as the native VPN engine, integrated through Android's VpnService and libbox.
- APK distribution; no account required.

## Current status

The Cloudflare Worker and D1 catalogue ingest public configurations from four allowlisted feeds, including an upstream-curated top-100 feed whose entries receive priority while fresh. The Android app retrieves the catalogue automatically on launch. The app now includes the pinned sing-box 1.14.10 libbox runtime, Android VPN consent flow, foreground VpnService, TUN creation, socket protection, default-network monitoring and a share-link adapter for six protocol families. It validates each generated configuration with libbox before starting. After startup, it compares the pre-connect and post-connect public egress IP; only when the IP changes does it run HTTP RTT plus bounded download/upload tests through the tunnel. HTTP RTT is not ICMP ping. A successful libbox service start alone does not prove that the selected public server can reach the internet. Real-device routing, DNS, IPv6, network handoff and leak tests are still required before calling this release production-ready. Public configs may be dead or untrusted.

See [Architecture](docs/ARCHITECTURE.md), [Activity events](docs/ACTIVITY-EVENTS.md), [Engine integration](docs/ENGINE-INTEGRATION.md), [Deployment](docs/DEPLOYMENT.md), and [Roadmap](docs/ROADMAP.md).

## Cloudflare API

The catalogue API is deployed at:

- Health: https://freeroute-api.buildordev.workers.dev/api/v1/health
- Servers: https://freeroute-api.buildordev.workers.dev/api/v1/servers
- Quality/egress check: https://freeroute-api.buildordev.workers.dev/api/v1/quality/ping
- Download test: https://freeroute-api.buildordev.workers.dev/api/v1/quality/down?bytes=1000000
- Upload test: POST https://freeroute-api.buildordev.workers.dev/api/v1/quality/up?bytes=250000

The Worker uses a dedicated D1 database and a scheduled source refresh every 15 minutes. It is separate from other Cloudflare projects in the account.

## Build

Open the project in Android Studio (JDK 17, Android SDK 35) and run the `app` configuration.

A GitHub Actions workflow runs JVM unit tests and builds ABI-specific debug APKs (arm64-v8a and armeabi-v7a) on pushes and pull requests. The libbox dependency is large; ABI-specific APKs avoid shipping both native ABIs to each device. Native libraries are compressed in the APK and extracted during installation. Current debug APKs are approximately 47 MB per ABI.

## Security

Public VPN configurations are untrusted input. Do not log full configuration URIs, UUIDs, passwords, private keys, or subscription URLs. This combined app is distributed under GPL-3.0 due to the libbox integration. See [LICENSE](LICENSE), [third-party notices](THIRD_PARTY_NOTICES.md), and [engine integration](docs/ENGINE-INTEGRATION.md). The debug build is for testing and is not a production-signed release.
