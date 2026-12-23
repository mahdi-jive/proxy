const ALLOWED_SOURCES = new Set([
  "https://raw.githubusercontent.com/imnocrew/vpn-configs/master/top200.txt",
  "https://raw.githubusercontent.com/imnocrew/vpn-configs/master/top200-ss.txt",
  "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/protocols/tuic_base64.txt",
  "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/top100.txt"
]);
const MAX_SOURCE_BYTES = 1000000;
const MAX_CONFIGS = 500;
const SCHEMES = new Set(["vless:", "vmess:", "trojan:", "ss:", "shadowsocks:", "hysteria2:", "hy2:", "tuic:"]);
const CORS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type"
};

function json(data, status = 200, headers = {}) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS, ...headers }
  });
}

async function readBounded(response, maxBytes) {
  if (!response.body) {
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (bytes.byteLength > maxBytes) throw new Error("source_too_large");
    return bytes;
  }
  const reader = response.body.getReader();
  const chunks = [];
  let total = 0;
  while (true) {
    const part = await reader.read();
    if (part.done) break;
    total += part.value.byteLength;
    if (total > maxBytes) {
      await reader.cancel();
      throw new Error("source_too_large");
    }
    chunks.push(part.value);
  }
  const output = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    output.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return output;
}

async function readRequestBounded(request, maxBytes) {
  if (!request.body) return 0;
  const reader = request.body.getReader();
  let total = 0;
  while (true) {
    const part = await reader.read();
    if (part.done) break;
    total += part.value.byteLength;
    if (total > maxBytes) {
      await reader.cancel();
      throw new Error("payload_too_large");
    }
  }
  return total;
}

function speedTestBytes(value, fallback = 1000000) {
  const parsed = Number(value ?? fallback);
  if (!Number.isSafeInteger(parsed) || parsed < 1 || parsed > 2000000) return null;
  return parsed;
}

function parseSubscription(raw) {
  const value = raw.trim();
  if (!value) return [];
  let decoded = value;
  if (!/^(vless|vmess|trojan|ss|shadowsocks|hysteria2|hy2|tuic):/i.test(value)) {
    try {
      decoded = atob(value.replace(/\s+/g, "").replace(/-/g, "+").replace(/_/g, "/"));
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

function countryCodeOf(uri) {
  const match = (safeLabel(uri) || "").match(/^\[([A-Z]{2})\]/);
  return match ? match[1] : null;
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
    const sourcePriority = source.id === "radikal-top100" ? 100 : 0;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 12000);
    const attemptedAt = new Date().toISOString();
    await env.DB.prepare("UPDATE sources SET last_attempted_at = ?, last_error = NULL WHERE id = ?")
      .bind(attemptedAt, source.id).run();
    try {
      const response = await fetch(source.source_url, {
        headers: { "User-Agent": "FreeRoute-SourceIndexer/0.1", "Accept": "text/plain" },
        signal: controller.signal,
        redirect: "error"
      });
      if (!response.ok) {
        await env.DB.prepare("UPDATE sources SET last_error = ? WHERE id = ?")
          .bind("http_" + response.status, source.id).run();
        continue;
      }
      const length = Number(response.headers.get("content-length") || "0");
      if (length > MAX_SOURCE_BYTES) {
        await env.DB.prepare("UPDATE sources SET last_error = ? WHERE id = ?")
          .bind("source_too_large", source.id).run();
        continue;
      }
      const bytes = await readBounded(response, MAX_SOURCE_BYTES);
      const configs = parseSubscription(new TextDecoder().decode(bytes));
      const timestamp = new Date().toISOString();
      // Keep each D1 batch below its 100-statement limit. Batching avoids
      // hundreds of sequential round trips and lets the source status update
      // complete within the Worker execution budget.
      let batch = [];
      for (const uri of configs) {
        const digest = await hash(uri);
        const id = digest.slice(0, 32);
        batch.push(env.DB.prepare(`
          INSERT INTO servers (
            id, config_hash, protocol, country_code, label, config_uri,
            is_published, priority, first_seen_at, last_seen_at, updated_at
          ) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?)
          ON CONFLICT(config_hash) DO UPDATE SET
            protocol = excluded.protocol,
            label = COALESCE(excluded.label, servers.label),
            config_uri = excluded.config_uri,
            is_published = 1,
            priority = MAX(servers.priority, excluded.priority),
            last_seen_at = excluded.last_seen_at,
            updated_at = excluded.updated_at
        `).bind(id, digest, protocolOf(uri), countryCodeOf(uri), safeLabel(uri), uri, sourcePriority, timestamp, timestamp, timestamp));

        batch.push(env.DB.prepare(`
          INSERT INTO source_servers (source_id, server_id, first_seen_at, last_seen_at)
          VALUES (?, ?, ?, ?)
          ON CONFLICT(source_id, server_id) DO UPDATE SET last_seen_at = excluded.last_seen_at
        `).bind(source.id, id, timestamp, timestamp));

        if (batch.length >= 80) {
          await env.DB.batch(batch);
          batch = [];
        }
      }
      if (batch.length > 0) await env.DB.batch(batch);
      await env.DB.prepare("UPDATE sources SET last_fetched_at = ?, last_config_count = ?, last_error = ? WHERE id = ?")
        .bind(timestamp, configs.length, configs.length === 0 ? "no_supported_configs" : null, source.id).run();
    } catch (error) {
      const reason = error && error.message === "source_too_large" ? "source_too_large" : "refresh_failed";
      await env.DB.prepare("UPDATE sources SET last_error = ? WHERE id = ?")
        .bind(reason, source.id).run();
      // Preserve last-known-good rows if the upstream source is temporarily unavailable.
    } finally {
      clearTimeout(timeout);
    }
  }

  await env.DB.prepare(`
    UPDATE servers
    SET priority = CASE WHEN EXISTS (
      SELECT 1 FROM source_servers
      WHERE source_servers.server_id = servers.id
        AND source_servers.source_id = 'radikal-top100'
        AND julianday(source_servers.last_seen_at) >= julianday('now', '-2 hours')
    ) THEN 100 ELSE 0 END
  `).run();

  await env.DB.prepare(
    "UPDATE servers SET is_published = 0 WHERE last_seen_at < datetime('now', '-72 hours')"
  ).run();
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    if (url.pathname === "/api/v1/quality/ping") {
      if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405, { Allow: "GET, OPTIONS" });
      return json({
        status: "ok",
        client_ip: request.headers.get("CF-Connecting-IP"),
        country: request.cf?.country ?? null,
        colo: request.cf?.colo ?? null,
        server_time: Date.now()
      }, 200, { "Cache-Control": "no-store" });
    }

    if (url.pathname === "/api/v1/quality/down") {
      if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405, { Allow: "GET, OPTIONS" });
      const bytes = speedTestBytes(url.searchParams.get("bytes"));
      if (bytes === null) return json({ error: "invalid_bytes", max_bytes: 2000000 }, 400);
      const body = new Uint8Array(bytes);
      for (let offset = 0; offset < bytes; offset += 65536) {
        crypto.getRandomValues(body.subarray(offset, Math.min(offset + 65536, bytes)));
      }
      return new Response(body, {
        headers: {
          "Content-Type": "application/octet-stream",
          "Content-Length": String(bytes),
          "Cache-Control": "no-store",
          "X-Content-Type-Options": "nosniff"
        }
      });
    }

    if (url.pathname === "/api/v1/quality/up") {
      if (request.method !== "POST") return json({ error: "method_not_allowed" }, 405, { Allow: "POST, OPTIONS" });
      const bytes = speedTestBytes(url.searchParams.get("bytes"), 0);
      if (bytes === null) return json({ error: "invalid_bytes", max_bytes: 2000000 }, 400);
      const contentLength = Number(request.headers.get("Content-Length") || "0");
      if (contentLength > 2000000) return json({ error: "payload_too_large", max_bytes: 2000000 }, 413);
      const startedAt = Date.now();
      try {
        const receivedBytes = await readRequestBounded(request, 2000000);
        if (receivedBytes !== bytes) return json({ error: "size_mismatch", expected_bytes: bytes, received_bytes: receivedBytes }, 400);
        return json({ received_bytes: receivedBytes, elapsed_ms: Date.now() - startedAt }, 200, { "Cache-Control": "no-store" });
      } catch (error) {
        return json({ error: error?.message === "payload_too_large" ? "payload_too_large" : "upload_failed" }, 413);
      }
    }

    if (request.method !== "GET") return json({ error: "method_not_allowed" }, 405, { Allow: "GET, OPTIONS" });

    if (url.pathname === "/api/v1/health") {
      return json({ status: "ok", service: "freeroute-api", version: 1 });
    }

    if (url.pathname === "/api/v1/status") {
      try {
        const [sources, count] = await Promise.all([
          env.DB.prepare("SELECT id, name, last_attempted_at, last_fetched_at, last_error, last_config_count FROM sources").all(),
          env.DB.prepare("SELECT COUNT(*) AS count FROM servers WHERE is_published = 1").first()
        ]);
        return json({
          sources: sources.results,
          published_server_count: count?.count ?? 0,
          generated_at: new Date().toISOString()
        });
      } catch {
        return json({ error: "status_unavailable" }, 503);
      }
    }

    if (url.pathname === "/api/v1/servers") {
      const n = Number(url.searchParams.get("limit") || "100");
      const limit = Number.isFinite(n) ? Math.min(Math.max(Math.trunc(n), 1), 500) : 100;
      try {
        const result = await env.DB.prepare(`
          SELECT id, protocol, country_code, label, config_uri, updated_at
          FROM servers
          WHERE is_published = 1
          ORDER BY priority DESC, updated_at DESC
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
