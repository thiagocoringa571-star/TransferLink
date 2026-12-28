const JSON_HEADERS = { "content-type": "application/json; charset=utf-8", "cache-control": "no-store" };
const SESSION_TTL = 2 * 60 * 60;
const MAX_FILES = 100;

function json(data, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: JSON_HEADERS });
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
  return (request.headers.get("authorization") || "").replace(/^Bearer\s+/i, "");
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
async function authorized(request, session, role) {
  const token = bearer(request);
  if (!token) return false;
  return (await digest(token)) === session[role + "TokenHash"];
}
function cors(response, origin) {
  const headers = new Headers(response.headers);
  headers.set("access-control-allow-origin", origin || "*");
  headers.set("access-control-allow-headers", "authorization,content-type,x-file-name");
  headers.set("access-control-allow-methods", "GET,POST,DELETE,OPTIONS");
  headers.set("vary", "Origin");
  return new Response(response.body, { status: response.status, headers });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const origin = request.headers.get("origin");
    if (request.method === "OPTIONS") {
      return cors(new Response(null, { status: 204 }), origin);
    }

    try {
      if (url.pathname === "/api/sessions" && request.method === "POST") {
        const id = crypto.randomUUID();
        const senderToken = randomToken();
        const receiverToken = randomToken();
        const expiresAt = Date.now() + SESSION_TTL * 1000;
        const session = {
          senderTokenHash: await digest(senderToken),
          receiverTokenHash: await digest(receiverToken),
          createdAt: Date.now(),
          expiresAt,
          files: []
        };
        await env.SESSIONS.put("s:" + id, JSON.stringify(session), { expirationTtl: SESSION_TTL });
        const base = env.PUBLIC_BASE_URL || url.origin;
        return cors(json({
          sessionId: id,
          senderToken,
          receiverToken,
          senderUrl: base + "/send/" + id + "?token=" + encodeURIComponent(senderToken),
          expiresAt
        }, 201), origin);
      }

      // WebRTC signaling endpoints. Each operation is authorized for its publishing/reading peer.
      const signalMatch = url.pathname.match(/^\\/api\\/sessions\\/([a-f0-9-]{36})\\/signal\\/(offer|answer|ice\\/sender|ice\\/receiver)$/i);
      if (signalMatch) {
        const [, signalId, channel] = signalMatch;
        const signalSession = await getSession(env, signalId);
        if (!signalSession) return cors(json({ error: "Sessão inexistente ou expirada." }, 410), origin);
        const publisherRole = channel === "offer" || channel === "ice/sender" ? "sender" : "receiver";
        const readerRole = publisherRole === "sender" ? "receiver" : "sender";
        const key = "sig:" + signalId + ":" + channel.replace("/", ":");
        const ttl = Math.max(60, Math.floor((signalSession.expiresAt - Date.now()) / 1000));
        if (channel === "offer" || channel === "answer") {
          const role = request.method === "POST" ? publisherRole : readerRole;
          if (!["POST", "GET"].includes(request.method) || !(await authorized(request, signalSession, role))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
          if (request.method === "POST") {
            const raw = await request.text();
            if (raw.length > 256 * 1024) return cors(json({ error: "Descrição SDP excede 256 KB." }, 413), origin);
            let description;
            try { description = JSON.parse(raw); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
            if (!description || description.type !== channel || typeof description.sdp !== "string") return cors(json({ error: "Descrição SDP inválida." }, 400), origin);
            await env.SESSIONS.put(key, JSON.stringify(description), { expirationTtl: ttl });
            return cors(json({ saved: true }), origin);
          }
          const value = await env.SESSIONS.get(key);
          return cors(json({ description: value ? JSON.parse(value) : null }), origin);
        }
        const role = request.method === "POST" ? publisherRole : readerRole;
        if (!["POST", "GET"].includes(request.method) || !(await authorized(request, signalSession, role))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
        if (request.method === "POST") {
          const raw = await request.text();
          if (raw.length > 64 * 1024) return cors(json({ error: "Candidato ICE excede 64 KB." }, 413), origin);
          let candidate;
          try { candidate = JSON.parse(raw); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
          if (!candidate || typeof candidate.candidate !== "string" || candidate.candidate.length > 4096) return cors(json({ error: "Candidato ICE inválido." }, 400), origin);
          const list = JSON.parse(await env.SESSIONS.get(key) || "[]");
          if (list.length >= 128) return cors(json({ error: "Limite de candidatos ICE atingido." }, 413), origin);
          list.push(candidate);
          await env.SESSIONS.put(key, JSON.stringify(list), { expirationTtl: ttl });
          return cors(json({ accepted: true, count: list.length }), origin);
        }
        const value = await env.SESSIONS.get(key);
        return cors(json({ candidates: value ? JSON.parse(value) : [] }), origin);
      }
      const match = url.pathname.match(/^\/api\/sessions\/([a-f0-9-]{36})(?:\/(upload|status|download\/([a-f0-9-]{36})|finish))?$/i);
      if (!match) return cors(json({ error: "Rota não encontrada." }, 404), origin);
      const [, id, action, fileId] = match;
      const session = await getSession(env, id);
      if (!session) return cors(json({ error: "Sessão inexistente ou expirada." }, 410), origin);

      if (action === "upload" && request.method === "POST") {
        if (!(await authorized(request, session, "sender"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
        if (session.files.length >= MAX_FILES) return cors(json({ error: "Limite de arquivos atingido." }, 413), origin);
        const fileIdNew = crypto.randomUUID();
        const objectKey = id + "/" + fileIdNew;
        const name = (request.headers.get("x-file-name") || "arquivo.bin").slice(0, 180).replace(/[\\/\0]/g, "_");
        const size = Number(request.headers.get("content-length") || 0);
        if (size > 100 * 1024 * 1024) return cors(json({ error: "Arquivo excede o limite inicial de 100 MB." }, 413), origin);
        await env.TRANSFERS.put(objectKey, request.body, { httpMetadata: { contentType: "application/octet-stream" } });
        session.files.push({ id: fileIdNew, name, encrypted: true, size, uploadedAt: Date.now() });
        await env.SESSIONS.put("s:" + id, JSON.stringify(session), { expirationTtl: Math.max(60, Math.floor((session.expiresAt - Date.now()) / 1000)) });
        return cors(json({ fileId: fileIdNew, accepted: true }, 201), origin);
      }

      if (action === "status" && request.method === "GET") {
        if (!(await authorized(request, session, "receiver"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
        return cors(json({ sessionId: id, files: session.files, expiresAt: session.expiresAt }), origin);
      }

      if (action && action.startsWith("download/") && request.method === "GET") {
        if (!(await authorized(request, session, "receiver"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
        const file = session.files.find(item => item.id === fileId);
        if (!file) return cors(json({ error: "Arquivo não encontrado." }, 404), origin);
        const object = await env.TRANSFERS.get(id + "/" + fileId);
        if (!object) return cors(json({ error: "Arquivo expirado." }, 404), origin);
        const headers = new Headers();
        headers.set("content-type", "application/octet-stream");
        headers.set("content-disposition", "attachment; filename*=UTF-8''" + encodeURIComponent(file.name + ".encrypted"));
        headers.set("cache-control", "no-store");
        return cors(new Response(object.body, { headers }), origin);
      }

      if (action === "finish" && request.method === "POST") {
        if (!(await authorized(request, session, "receiver"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
        await Promise.all(session.files.map(file => env.TRANSFERS.delete(id + "/" + file.id)));
        await env.SESSIONS.delete("s:" + id);
        return cors(json({ deleted: true }), origin);
      }
      return cors(json({ error: "Método não permitido." }, 405), origin);
    } catch (_) {
      return cors(json({ error: "Falha interna ao processar a solicitação." }, 500), origin);
    }
  }
};
