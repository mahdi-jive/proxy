export interface Env {
  DB: D1Database;
}

type SourceRow = {
  id: string;
  name: string;
  source_url: string;
};

type ServerRow = {
  id: string;
  protocol: string;
  country_code: string | null;
  label: string | null;
  config_uri: string;
  updated_at: string;
};

const ALLOWED_SOURCES = new Set([
  "https://raw.githubusercontent.com/sakazxc1400-creator/free-vpn-sub/data/output/sub.txt",
]);
const MAX_SOURCE_BYTES = 1_000_000;
const MAX_CONFIGS_PER_REFRESH = 500;
const SUPPORTED_SCHEMES = new Set([
  "vless:", "vmess:", "trojan:", "ss:", "shadowsocks:",
  "hysteria2:", "hy2:", "tuic:",
]);
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
};

function json(data: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...CORS,
      ...headers,
    },
  });
}

function decodeSubscription(raw: string): string[] {
  const trimmed = raw.trim();
  if (!trimmed) return [];

  // Most public subscription files are Base64-encoded lists of URI lines.
  // Accept plaintext URI lists too; malformed Base64 falls back to plaintext.
  let decoded = trimmed;
  if (!/^(vless|vmess|trojan|ss|shadowsocks|hysteria2|hy2|tuic):/i.test(trimmed)) {
    try {
      const normalized = trimmed.replace(/-/g, "+").replace(/_/g, "/");
      decoded = atob(normalized);
    } catch {
      decoded = trimmed;
    }
  }

  return decoded
    .split(/\r?\n/)
    .map(line => line.trim())
    .filter(line => {
      if (!line || line.startsWith("#")) return false;
      try {
        return SUPPORTED_SCHEMES.has(new URL(line).protocol.toLowerCase());
      } catch {
        return false;
      }
    })
    .slice(0, MAX_CONFIGS_PER_REFRESH);
}

function protocolOf(uri: string): string {
  const scheme = uri.slice(0, uri.indexOf(":")).toLowerCase();
  return scheme === "hy2" ? "hysteria2" : scheme;
}

function safeLabel(uri: string): string | null {
  try {
    const fragment = new URL(uri).hash.slice(1);
    if (!fragment) return null;
    return decodeURIComponent(fragment).replace(/[\u0000-\u001f]/g, "").slice(0, 80);
  } catch {
    return null;
  }
}

async function sha256(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map(x => x.toString(16).padStart(2, "0")).join("");
}

async function refreshSources(env: Env): Promise<void> {
  const { results: sources } = await env.DB.prepare(
    "SELECT id, name, source_url FROM sources WHERE is_enabled = 1"
  ).all<SourceRow>();

  for (const source of sources) {
    if (!ALLOWED_SOURCES.has(source.source_url)) continue;

    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12_000);
    try {
      const response = await fetch(source.source_url, {
        headers: { "User-Agent": "FreeRoute-SourceIndexer/0.1", "Accept": "text/plain" },
        signal: controller.signal,
        redirect: "error",
      });
      if (!response.ok) continue;

      const declaredLength = Number(response.headers.get("content-length") ?? "0");
      if (declaredLength > MAX_SOURCE_BYTES) continue;

      const body = await response.arrayBuffer();
      if (body.byteLength > MAX_SOURCE_BYTES) continue;
      const text = new TextDecoder("utf-8", { fatal: false }).decode(body);
      const configs = decodeSubscription(text);
      const timestamp = new Date().toISOString();

      for (const uri of configs) {
        const hash = await sha256(uri);
        const id = hash.slice(0, 32);
        await env.DB.prepare(`
          INSERT INTO servers (
            id, config_hash, protocol, country_code, label, config_uri,
            is_published, priority, first_seen_at, last_seen_at, updated_at
          ) VALUES (?, ?, ?, NULL, ?, ?, 1, 0, ?, ?, ?)
          ON CONFLICT(config_hash) DO UPDATE SET
            protocol = excluded.protocol,
            label = COALESCE(excluded.label, servers.label),
            config_uri = excluded.config_uri,
            is_published = 1,
            last_seen_at = excluded.last_seen_at,
            updated_at = excluded.updated_at
        `).bind(id, hash, protocolOf(uri), safeLabel(uri), uri, timestamp, timestamp, timestamp).run();

        await env.DB.prepare(`
          INSERT INTO source_servers (source_id, server_id, first_seen_at, last_seen_at)
          VALUES (?, ?, ?, ?)
          ON CONFLICT(source_id, server_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
        `).bind(source.id, id, timestamp, timestamp).run();
      }

      await env.DB.prepare(
        "UPDATE sources SET last_fetched_at = ? WHERE id = ?"
      ).bind(timestamp, source.id).run();
    } catch {
      // A failed source refresh must not erase the last known good catalogue.
    } finally {
      clearTimeout(timeout);
    }
  }

  // Retain a short grace period for transient upstream failures, then hide stale entries.
  await env.DB.prepare(
    "UPDATE servers SET is_published = 0 WHERE last_seen_at < datetime('now', '-72 hours')"
  ).run();
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405, { Allow: "GET, OPTIONS" });

    if (url.pathname === "/api/v1/health") {
      return json({ status: "ok", service: "freeroute-api", version: 1 });
    }

    if (url.pathname === "/api/v1/servers") {
      const rawLimit = Number(url.searchParams.get("limit") ?? "100");
      const limit = Number.isFinite(rawLimit) ? Math.min(Math.max(Math.trunc(rawLimit), 1), 200) : 100;
      try {
        const result = await env.DB.prepare(`
          SELECT id, protocol, country_code, label, config_uri, updated_at
          FROM servers
          WHERE is_published = 1
          ORDER BY updated_at DESC
          LIMIT ?
        `).bind(limit).all<ServerRow>();
        return json({
          items: result.results,
          count: result.results.length,
          generated_at: new Date().toISOString(),
        }, 200, { "Cache-Control": "public, max-age=30, s-maxage=30" });
      } catch {
        return json({ error: "server_catalogue_unavailable" }, 503);
      }
    }

    return json({ error: "not_found" }, 404);
  },

  async scheduled(_controller: ScheduledController, env: Env, _ctx: ExecutionContext): Promise<void> {
    await refreshSources(env);
  },
};
