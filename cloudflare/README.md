# Cloudflare API

This folder contains the initial Worker API and D1 schema.

## Bindings

Create a D1 database and apply `schema.sql`. Bind it to the Worker as `DB`.

## Endpoints

- `GET /api/v1/health`
- `GET /api/v1/servers?limit=100`

The catalogue endpoint returns only rows explicitly marked `is_published = 1`. The response is cached for 60 seconds.

## Important implementation boundary

Cloudflare Workers do not run the sing-box VPN client. The Worker can fetch allowlisted public source files, parse supported text formats, validate configuration structure, and perform limited HTTP/TCP preflight checks. It cannot prove that a VPN tunnel works end-to-end or that an endpoint is reachable from an Iranian ISP. Actual tunnel establishment, latency, throughput, and stability tests belong on Android through the device's active VPN tunnel.

## Before public deployment

- Add an allowlisted source registry and bounded fetcher.
- Enforce per-source response size and timeout limits.
- Add parsers and deduplication.
- Never fetch arbitrary user-supplied URLs (SSRF protection).
- Review whether publishing each source's configuration is permitted.
- Add abuse controls and operational monitoring.
- Do not log full configuration URIs or credentials.
