# Smart server scanner and automatic connection

## Queue and UI
- The catalogue is fetched once and held as a queue; the screen renders only the current batch (maximum five rows).
- Five TCP endpoint checks run concurrently. After a batch finishes, successful candidates are sorted with sub-400 ms results first, then by measured handshake time.
- Each TCP endpoint is probed at most once per scan. Failed entries are left behind as the next batch is shown; the app never retries the same failed server repeatedly in one scan. Consecutive failures accumulate across separate catalogue refreshes; only after five separate scans is a server added to the local blacklist.
- On upgrade to scanner-state schema 2, the obsolete blacklist and TCP failure counters are cleared. The previous retry loop could reach the five-failure threshold in one scan and incorrectly blacklist the entire catalogue.
- The first batch containing a reachable TCP endpoint ends the preflight scan and selects the best candidate from that batch. The full catalogue remains available to the automatic connection fallback sequence.
- Activity history is on a separate tab and can be copied as plain text. The in-memory feed is bounded to the latest 500 events.

## Automatic connection and verification
- The user starts one smart-connect action. The app builds an ordered candidate list: selected/reachable candidates first, then remaining non-blacklisted catalogue entries.
- Invalid configurations are skipped automatically. A tunnel startup error or failed egress verification advances to the next candidate.
- A candidate is marked connected only after sing-box has established the Android TUN interface and an HTTPS request to the quality endpoint returns a valid public client IP.
- A changed public IP is diagnostic only, not a hard requirement; same-egress deployments can still be healthy.
- Download/upload/latency measurements run after egress verification. A speed-test failure is logged as a warning and does not invalidate a working tunnel.
- The service rechecks HTTPS egress every 15 seconds. Two consecutive failed checks signal tunnel loss and trigger automatic failover while the app's smart-connect session is active.
- Android's VPN permission prompt is unavoidable the first time (and whenever Android revokes permission). All server selection, retry, verification, and failover steps after approval are automatic.

## What the preflight means
The preflight is a TCP socket connection-establishment measurement. It is not ICMP ping and does not prove that proxy authentication, TLS/reality, transport negotiation, sing-box startup, or end-to-end traffic will work. The UI intentionally labels it as a TCP port response, not as a verified VPN connection.

Hysteria2 and TUIC are UDP-based. A generic TCP socket probe would incorrectly classify them as offline, so they are excluded from TCP failure counts and displayed as requiring a real tunnel test. Full validation happens only after the app starts the actual VPN tunnel and verifies HTTPS egress.

## Local state and privacy
- Failure counters and the blacklist are stored in Android SharedPreferences on the device.
- No raw share links, credentials, or UUIDs are written to the activity log.
- The activity export contains only timestamps and user-facing event text.
- The health monitor sends only ordinary HTTPS requests to the configured quality endpoint; it does not transmit the selected share link or proxy credentials to that endpoint.
