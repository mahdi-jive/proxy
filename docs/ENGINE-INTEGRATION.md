# VPN engine integration decision

## Selected engine

Use the maintained Android libbox distribution for sing-box, pinned to **1.14.10**:

- Upstream distribution: https://github.com/singbox-libbox/libbox-android
- Upstream core: https://github.com/SagerNet/sing-box
- Maven coordinate: `com.github.singbox-libbox:libbox-android:1.14.10`
- Official release AAR SHA-256: `f5cc11c29327651560d78cb1d70d46625d9da042c72099148e97b1215eca0fa7`
- The multi-ABI AAR is approximately 120 MB before APK packaging; configure ABI filters/splits rather than shipping every native architecture to every user.
- Minimum Android API of the AAR: 24; this app currently targets API 26+.
- Published native ABIs: `arm64-v8a`, `armeabi-v7a`, `x86_64`, `x86`.

The former `singbox-android/libbox` distribution was archived on 2026-12-20; use the replacement distribution above. Its current upstream release remains 1.14.10.

## Licensing and size

The libbox distribution is GPL-3.0. Before shipping an APK containing it:

- License the combined application in a GPL-3.0-compatible way.
- Include the required license and third-party notices.
- Provide the corresponding source and build instructions for the exact engine version.
- Keep the engine version pinned and verify published AAR checksums.
- Use ABI-specific APK outputs so a phone does not need to download native libraries for every CPU architecture.

The current debug APK does not contain libbox yet. This decision document records the engine choice; it is not evidence that it is already integrated.

## Android integration sequence

1. Add the pinned AAR dependency and verify its checksum.
2. Add a dedicated `VpnService` with foreground notification and the Android VPN consent flow (`VpnService.prepare`).
3. Implement the libbox platform interface for TUN creation, network-interface discovery, socket protection, and lifecycle callbacks.
4. Initialize libbox once per process and start/stop its command server safely.
5. Convert supported share-link formats into sing-box outbound JSON. The first adapter now exists at `app/src/main/java/app/freeroute/SingBoxConfigBuilder.kt`; it currently handles:
   - VLESS (including TLS/REALITY and supported transports)
   - VMess
   - Trojan
   - Shadowsocks
   - Hysteria2
   - TUIC
   - Initial transport coverage: TCP, WebSocket, gRPC and HTTPUpgrade. HTTP/2 transports and Shadowsocks plugins are explicitly rejected for now. This adapter still needs validation against the exact 1.14.10 engine schema before it can be used to start a tunnel.
6. Reject unsupported or malformed fields explicitly; never silently drop security-critical parameters. Unit tests cover the six protocol families and representative rejection cases.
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
