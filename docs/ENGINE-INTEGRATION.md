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

The libbox distribution is GPL-3.0. This repository now includes a GPL-3.0 `LICENSE` and `THIRD_PARTY_NOTICES.md`. Before distributing a release:

- License the combined application in a GPL-3.0-compatible way.
- Include the required license and third-party notices.
- Provide the corresponding source and build instructions for the exact engine version.
- Keep the engine version pinned and verify published AAR checksums.
- Use ABI-specific APK outputs so a phone does not need to download native libraries for every CPU architecture.

The current debug APK does not contain libbox yet. This decision document records the engine choice; it is not evidence that it is already integrated.

## Android integration sequence

1. [x] Add the pinned AAR dependency and use the upstream JitPack checksum verification.
2. [x] Add a dedicated `VpnService` with foreground notification and the Android VPN consent flow (`VpnService.prepare`).
3. [x] Implement the initial libbox platform interface for TUN creation, interface enumeration and socket protection. Advanced optional platform features are intentionally disabled.
4. [x] Initialize libbox once per process and start/stop its command server.
5. Convert supported share-link formats into sing-box outbound JSON. The adapter at `app/src/main/java/app/freeroute/SingBoxConfigBuilder.kt` currently handles:
   - VLESS (including TLS/REALITY and supported transports)
   - VMess
   - Trojan
   - Shadowsocks
   - Hysteria2
   - TUIC
   - Initial transport coverage: TCP, WebSocket, gRPC and HTTPUpgrade. HTTP/2 transports and Shadowsocks plugins are explicitly rejected for now. This adapter still needs validation against the exact 1.14.10 engine schema before it can be used to start a tunnel.
6. Reject unsupported or malformed fields explicitly; never silently drop security-critical parameters. Unit tests cover the six protocol families and representative rejection cases.
7. [x] Emit connection lifecycle events from the VPN service. `CONNECTED` currently means libbox accepted and started the TUN service; it is not a reachability guarantee for a public endpoint.
8. [ ] Validate all generated configs against libbox 1.14.10 and expand transport coverage.
9. [x] Add a pre-connect and post-connect egress-IP comparison using the FreeRoute Worker.
10. [x] Add HTTP RTT and bounded download/upload tests. These tests run only after a changed egress IP is observed; RTT is HTTP latency, not ICMP.
11. [ ] Run real-device tests for routing, DNS, IPv4/IPv6, network handoff, process recreation and leak prevention.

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
