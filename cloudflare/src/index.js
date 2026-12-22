const ALLOWED_SOURCES = new Set([
  "https://raw.githubusercontent.com/sakazxc1400-creator/free-vpn-sub/data/output/sub.txt"
]);
const MAX_SOURCE_BYTES = 1000000;
const MAX_CONFIGS = 500;
const SCHEMES = new Set(["vless:", "vmess:", "trojan:", "ss:", "shadowsocks:", "hysteria2:", "hy2:", "tuic:"]);
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type"
};

function json(data, status = 200, headers = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS, ...headers }
  });
}

function parseSubscription(raw) {
  const value = raw.trim();
  if (!value) return [];
  let decoded = value;
  if (!/^(vless|vmess|trojan|ss|shadowsocks|hysteria2|hy2|tuic):/i.test(value)) {
    try {
      decoded = atob(value.replace(/-/g, "+").replace(/_/g, "/"));
    } catch {
      decoded = value;
    }
  }
  return decoded.split(/\r?\n/).map(x => x.trim()).filter(line => {
    if (!line || line.startsWith("#")) return false;
    try { return SCHEMES.has(new URL(line).protocol.toLowerCase()); }
    catch { return false; }
  }).slice(0, MAX_CONFIGS);
}

function protocolOf(uri) {
  const scheme = uri.slice(0, uri.indexOf(":")).toLowerCase();
  return scheme === "hy2" ? "hysteria2" : scheme;
}

function safeLabel(uri) {
  try {
    const fragment = new URL(uri).hash.slice(1);
    return fragment ? decodeURIComponent(fragment).replace(/[\u0000-\u001f]/g, "").slice(0, 80) : null;
  } catch { return null; }
}

async function hash(value) {
  const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(bytes)].map(x => x.toString(16).padStart(2, "0")).join("");
}

async function refreshSources(env) {
  const { results: sources } = await env.DB.prepare(
    "SELECT id, source_url FROM sources WHERE is_enabled = 1"
  ).all();

  for (const source of sources) {
    if (!ALLOWED_SOURCES.has(source.source_url)) continue;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12000);
    try {
      const response = await fetch(source.source_url, {
        headers: { "User-Agent": "FreeRoute-SourceIndexer/0.1", "Accept": "text/plain" },
        signal: controller.signal,
        redirect: "error"
      });
      if (!response.ok) continue;
      const length = Number(response.headers.get("content-length") || "0");
      if (length > MAX_SOURCE_BYTES) continue;
      const bytes = await response.arrayBuffer();
      if (bytes.byteLength > MAX_SOURCE_BYTES) continue;

      const configs = parseSubscription(new TextDecoder().decode(bytes));
      const timestamp = new Date().toISOString();
      for (const uri of configs) {
        const digest = await hash(uri);
        const id = digest.slice(0, 32);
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
        `).bind(id, digest, protocolOf(uri), safeLabel(uri), uri, timestamp, timestamp, timestamp).run();

        await env.DB.prepare(`
          INSERT INTO source_servers (source_id, server_id, first_seen_at, last_seen_at)
          VALUES (?, ?, ?, ?)
          ON CONFLICT(source_id, server_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
        `).bind(source.id, id, timestamp, timestamp).run();
      }
      await env.DB.prepare("UPDATE sources SET last_fetched_at = ? WHERE id = ?")
        .bind(timestamp, source.id).run();
    } catch {
      // Preserve last-known-good rows if the upstream source is temporarily unavailable.
    } finally {
      clearTimeout(timeout);
    }
  }

  await env.DB.prepare(
    "UPDATE servers SET is_published = 0 WHERE last_seen_at < datetime('now', '-72 hours')"
  ).run();
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405, { Allow: "GET, OPTIONS" });

    if (url.pathname === "/api/v1/health") {
      return json({ status: "ok", service: "freeroute-api", version: 1 });
    }

    if (url.pathname === "/api/v1/servers") {
      const n = Number(url.searchParams.get("limit") || "100");
      const limit = Number.isFinite(n) ? Math.min(Math.max(Math.trunc(n), 1), 200) : 100;
      try {
        const result = await env.DB.prepare(`
          SELECT id, protocol, country_code, label, config_uri, updated_at
          FROM servers
          WHERE is_published = 1
          ORDER BY updated_at DESC
          LIMIT ?
        `).bind(limit).all();
        return json({
          items: result.results,
          count: result.results.length,
          generated_at: new Date().toISOString()
        }, 200, { "Cache-Control": "public, max-age=30, s-maxage=30" });
      } catch {
        return json({ error: "server_catalogue_unavailable" }, 503);
      }
    }
    return json({ error: "not_found" }, 404);
  },

  async scheduled(_controller, env) {
    await refreshSources(env);
  }
};
