export interface Env {
  DB: D1Database;
}

type ServerRow = {
  id: string;
  protocol: string;
  country_code: string | null;
  label: string | null;
  config_uri: string;
  updated_at: string;
};

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
};

function json(data: unknown, status = 200, extra: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      ...corsHeaders,
      ...extra,
    },
  });
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const url = new URL(request.url);

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders });
    }

    if (request.method !== "GET") {
      return json({ error: "method_not_allowed" }, 405, { Allow: "GET, OPTIONS" });
    }

    if (url.pathname === "/api/v1/health") {
      return json({ status: "ok", service: "freeroute-api", version: 1 });
    }

    if (url.pathname === "/api/v1/servers") {
      if (!env.DB) return json({ error: "database_not_configured" }, 503);

      const rawLimit = Number(url.searchParams.get("limit") ?? "100");
      const limit = Number.isFinite(rawLimit)
        ? Math.min(Math.max(Math.trunc(rawLimit), 1), 200)
        : 100;

      try {
        const result = await env.DB.prepare(
          `SELECT id, protocol, country_code, label, config_uri, updated_at
           FROM servers
           WHERE is_published = 1
           ORDER BY priority DESC, updated_at DESC
           LIMIT ?`
        ).bind(limit).all<ServerRow>();

        return json({
          items: result.results,
          count: result.results.length,
          generated_at: new Date().toISOString(),
        }, 200, {
          "Cache-Control": "public, max-age=60, s-maxage=60",
        });
      } catch {
        // Do not return database details or configuration values in errors.
        return json({ error: "server_catalogue_unavailable" }, 503);
      }
    }

    return json({ error: "not_found" }, 404);
  },
};
