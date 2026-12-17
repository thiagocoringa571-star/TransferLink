const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const SESSION_TTL = 2 * 60 * 60;
const MAX_SIGNAL_BYTES = 64 * 1024;
const MAX_CANDIDATES = 256;

function json(data, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: JSON_HEADERS });
}
function withCors(response, origin) {
  const headers = new Headers(response.headers);
  headers.set("access-control-allow-origin", origin || "*");
  headers.set("access-control-allow-headers", "authorization,content-type");
  headers.set("access-control-allow-methods", "GET,POST,OPTIONS");
  headers.set("access-control-max-age", "86400");
  headers.set("vary", "Origin");
  return new Response(response.body, { status: response.status, headers });
}
function randomToken(bytes = 32) {
  const value = crypto.getRandomValues(new Uint8Array(bytes));
  return btoa(String.fromCharCode(...value)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function digest(value) {
  const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(bytes)].map(x => x.toString(16).padStart(2, "0")).join("");
}
function bearer(request) {
  return (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "").trim();
}
function validId(value) {
  return /^[a-f0-9-]{36}$/i.test(value || "");
}
async function getSession(env, id) {
  const raw = await env.SESSIONS.get("s:" + id);
  if (!raw) return null;
  const session = JSON.parse(raw);
  if (Date.now() > session.expiresAt) {
    await env.SESSIONS.delete("s:" + id);
    return null;
  }
  return session;
}
async function roleFor(request, session) {
  const token = bearer(request);
  if (!token) return null;
  const tokenHash = await digest(token);
  if (tokenHash === session.senderTokenHash) return "sender";
  if (tokenHash === session.receiverTokenHash) return "receiver";
  return null;
}
async function readBody(request) {
  const raw = await request.text();
  if (new TextEncoder().encode(raw).byteLength > MAX_SIGNAL_BYTES) throw new Error("SIGNAL_TOO_LARGE");
  return JSON.parse(raw);
}
function ttlFor(session) {
  return Math.max(60, Math.floor((session.expiresAt - Date.now()) / 1000));
}
async function listCandidates(env, id, role) {
  const prefix = `s:${id}:candidate:${role}:`;
  const result = [];
  let cursor;
  do {
    const page = await env.SESSIONS.list({ prefix, cursor, limit: 100 });
    for (const key of page.keys) {
      const value = await env.SESSIONS.get(key.name);
      if (value) result.push({ id: key.name.slice(prefix.length), candidate: JSON.parse(value) });
      if (result.length >= MAX_CANDIDATES) return result;
    }
    cursor = page.list_complete ? undefined : page.cursor;
  } while (cursor);
  return result;
}
async function deleteSessionKeys(env, id) {
  const prefix = "s:" + id;
  let cursor;
  do {
    const page = await env.SESSIONS.list({ prefix, cursor, limit: 100 });
    for (const key of page.keys) await env.SESSIONS.delete(key.name);
    cursor = page.list_complete ? undefined : page.cursor;
  } while (cursor);
}
export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const origin = request.headers.get("origin");
    if (request.method === "OPTIONS") return withCors(new Response(null, { status: 204 }), origin);
    try {
      if (url.pathname === "/health" && request.method === "GET") {
        return withCors(json({ ok: true, service: "transferlink-signaling", storage: "kv-only" }), origin);
      }
      if (url.pathname === "/api/sessions" && request.method === "POST") {
        const id = crypto.randomUUID();
        const senderToken = randomToken();
        const receiverToken = randomToken();
        const expiresAt = Date.now() + SESSION_TTL * 1000;
        const session = {
          senderTokenHash: await digest(senderToken),
          receiverTokenHash: await digest(receiverToken),
          createdAt: Date.now(),
          expiresAt
        };
        await env.SESSIONS.put("s:" + id, JSON.stringify(session), { expirationTtl: SESSION_TTL });
        return withCors(json({
          sessionId: id,
          receiverToken,
          senderUrl: url.origin + "/send/" + id + "?token=" + encodeURIComponent(senderToken),
          expiresAt
        }, 201), origin);
      }
      const match = url.pathname.match(/^\/api\/sessions\/([a-f0-9-]{36})(?:\/(offer|answer|candidate|signals|close))?$/i);
      if (!match || !validId(match[1])) {
        if (url.pathname.startsWith("/send/") && request.method === "GET" && env.ASSETS) {
          return env.ASSETS.fetch(new Request(new URL("/send.html", url).toString(), { method: "GET", headers: request.headers }));
        }
        if (env.ASSETS && request.method === "GET") return env.ASSETS.fetch(request);
        return withCors(json({ error: "Rota não encontrada." }, 404), origin);
      }
      const [, id, action] = match;
      const session = await getSession(env, id);
      if (!session) return withCors(json({ error: "Sessão inexistente ou expirada." }, 410), origin);
      const role = await roleFor(request, session);
      if (!role) return withCors(json({ error: "Acesso não autorizado." }, 401), origin);

      if (action === "signals" && request.method === "GET") {
        const otherRole = role === "sender" ? "receiver" : "sender";
        const [offer, answer, candidates] = await Promise.all([
          env.SESSIONS.get("s:" + id + ":offer"),
          env.SESSIONS.get("s:" + id + ":answer"),
          listCandidates(env, id, otherRole)
        ]);
        return withCors(json({
          offer: offer ? JSON.parse(offer) : null,
          answer: answer ? JSON.parse(answer) : null,
          candidates
        }), origin);
      }
      if (action === "offer" || action === "answer") {
        const expectedRole = action === "offer" ? "receiver" : "sender";
        if (request.method !== "POST") return withCors(json({ error: "Método não permitido." }, 405), origin);
        if (role !== expectedRole) return withCors(json({ error: "Papel não autorizado para esta sinalização." }, 403), origin);
        const body = await readBody(request);
        if (!body || body.type !== action || typeof body.sdp !== "string" || body.sdp.length > 50000) {
          return withCors(json({ error: "Descrição WebRTC inválida." }, 400), origin);
        }
        await env.SESSIONS.put("s:" + id + ":" + action, JSON.stringify({ type: body.type, sdp: body.sdp }), {
          expirationTtl: ttlFor(session)
        });
        return withCors(json({ accepted: true }), origin);
      }
      if (action === "candidate" && request.method === "POST") {
        const body = await readBody(request);
        if (!body || typeof body.candidate !== "string" || body.candidate.length > 4096) {
          return withCors(json({ error: "Candidato ICE inválido." }, 400), origin);
        }
        const prefix = `s:${id}:candidate:${role}:`;
        const current = await env.SESSIONS.list({ prefix, limit: 1000 });
        if (current.keys.length >= MAX_CANDIDATES) return withCors(json({ error: "Limite de candidatos ICE atingido." }, 429), origin);
        const candidate = {
          candidate: body.candidate,
          sdpMid: body.sdpMid ?? null,
          sdpMLineIndex: body.sdpMLineIndex ?? null,
          usernameFragment: body.usernameFragment ?? null
        };
        await env.SESSIONS.put(prefix + crypto.randomUUID(), JSON.stringify(candidate), { expirationTtl: ttlFor(session) });
        return withCors(json({ accepted: true }), origin);
      }
      if (action === "close" && request.method === "POST") {
        await deleteSessionKeys(env, id);
        return withCors(json({ closed: true }), origin);
      }
      return withCors(json({ error: "Método não permitido." }, 405), origin);
    } catch (error) {
      if (error?.message === "SIGNAL_TOO_LARGE") return withCors(json({ error: "Sinalização excede o tamanho permitido." }, 413), origin);
      if (error instanceof SyntaxError) return withCors(json({ error: "JSON inválido." }, 400), origin);
      return withCors(json({ error: "Falha interna ao processar a solicitação." }, 500), origin);
    }
  }
};
