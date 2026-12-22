# FreeRoute

FreeRoute is a lightweight Android VPN client foundation with a minimal, live activity log.

## Product goals

- Native Android app (Kotlin + Jetpack Compose).
- Minimal UI: no banners, photos, or heavy visual assets.
- Clear, timestamped activity events for every real operation.
- Cloudflare Worker API for publishing public server metadata.
- sing-box as the planned VPN engine, subject to its integration and license requirements.
- APK distribution; no account required.

## Current status

This repository starts the Android UI and engineering foundation. It is **not yet a working VPN client**: the native sing-box/libbox runtime, real server ingestion pipeline, and Cloudflare deployment still need to be implemented and tested. The UI must never report a successful VPN connection unless the underlying engine confirms that the tunnel is up.

See [Architecture](docs/ARCHITECTURE.md), [Activity events](docs/ACTIVITY-EVENTS.md), and [Roadmap](docs/ROADMAP.md).

## Build

Open the project in Android Studio (JDK 17, Android SDK 35) and run the `app` configuration.

A GitHub Actions workflow builds the debug APK on pushes and pull requests.

## Security

Public VPN configurations are untrusted input. Do not log full configuration URIs, UUIDs, passwords, private keys, or subscription URLs. Review the license and redistribution obligations of every bundled third-party component before shipping an APK.
