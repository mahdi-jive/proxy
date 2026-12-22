# Smart server scanner

## Queue and UI
- The catalogue is fetched once and held as a queue; the screen renders only the current batch (maximum five rows).
- Five TCP endpoint checks run concurrently. After a batch finishes, successful candidates are sorted with sub-400 ms results first, then by measured handshake time.
- Failed TCP endpoints move to the tail of the queue. Their consecutive failure count is stored locally; after five failures the server ID is added to a persistent local blacklist and is skipped on later scans.
- The first batch containing a reachable TCP endpoint ends automatic scanning and selects the best candidate from that batch. The user can still select another visible candidate.
- Activity history is on a separate tab and can be copied as plain text. The in-memory feed is bounded to the latest 500 events.

## What the preflight means
The preflight is a TCP socket connection-establishment measurement. It is not ICMP ping and does not prove that proxy authentication, TLS/reality, transport negotiation, sing-box startup, or end-to-end traffic will work. The UI intentionally labels it as a TCP port response, not as a verified VPN connection.

Hysteria2 and TUIC are UDP-based. A generic TCP socket probe would incorrectly classify them as offline, so they are excluded from TCP failure counts and displayed as requiring a real tunnel test. Full validation of a selected proxy still happens only after the user starts the VPN and the service verifies egress.

## Local state and privacy
- Failure counters and the blacklist are stored in Android SharedPreferences on the device.
- No raw share links, credentials, or UUIDs are written to the activity log.
- The activity export contains only timestamps and user-facing event text.
