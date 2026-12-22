# VPN engine integration decision

## Selected engine

Use the Android libbox distribution for sing-box, pinned to **1.14.10**:

- Upstream distribution: https://github.com/singbox-libbox/libbox-android
- Upstream core: https://github.com/SagerNet/sing-box
- Maven coordinate: `com.github.singbox-libbox:libbox-android:1.14.10`
- Minimum Android API of the AAR: 24; this app currently targets API 26+.
- Published native ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`.

The old `singbox-android/libbox` distribution is deprecated; use the replacement distribution above.

## Licensing and size

The libbox distribution is GPL-3.0. Before shipping an APK containing it:

- License the combined application in a GPL-3.0-compatible way.
- Include the required license and third-party notices.
- Provide the corresponding source and build instructions for the exact engine version.
- Keep the engine version pinned and verify published AAR checksums.
- Use ABI-specific APK outputs so a phone does not need to download native libraries for every CPU architecture.

The current debug APK does not contain libbox yet. This decision document records the engine choice; it is not evidence that the engine is already integrated.

## Android integration sequence

1. Add the pinned AAR dependency and verify its checksum.
2. Add a dedicated `VpnService` with foreground notification and the Android VPN consent flow (`VpnService.prepare`).
3. Implement the libbox platform interface for TUN creation, network-interface discovery, socket protection, and lifecycle callbacks.
4. Initialize libbox once per process and start/stop its command server safely.
5. Convert supported share-link formats into sing-box outbound JSON:
   - VLESS (including TLS/REALITY and supported transports)
   - VMess
   - Trojan
   - Shadowsocks
   - Hysteria2
   - TUIC
6. Reject unsupported or malformed fields explicitly; never silently drop security-critical parameters.
7. Emit UI events only from actual engine state and test the tunnel on physical devices.

## Test requirements

- Android VPN consent granted and revoked.
- Connect/disconnect and app/service process recreation.
- Wi-Fi to cellular handoff.
- DNS and IPv4/IPv6 routing.
- No direct-traffic leakage when the tunnel is expected to be full-device.
- Correct endpoint parsing for each protocol and transport.
- Cancellation and timeout handling.
- Measure RTT and throughput only through the established tunnel.
- Confirm the foreground notification remains visible while the VPN service is active.
