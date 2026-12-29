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

function authorizationLanding(base, enrollmentId, enrollmentToken) {
  const appLink = "promocoes://autorizar?id=" + encodeURIComponent(enrollmentId) + "&token=" + encodeURIComponent(enrollmentToken);
  const html = `<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><meta name="referrer" content="no-referrer"><meta name="theme-color" content="#f36b21"><title>Promoções da Shoppe</title>
  <style>
    *{box-sizing:border-box}body{margin:0;min-height:100vh;display:grid;place-items:center;padding:24px;background:linear-gradient(145deg,#fff5eb,#ffe1cc);color:#512b1b;font:16px system-ui,-apple-system,Segoe UI,sans-serif}
    main{width:min(100%,440px);padding:36px 28px;background:#fff;border:1px solid #f5ddce;border-radius:24px;box-shadow:0 18px 55px rgba(111,55,22,.12);text-align:center}
    .mark{width:68px;height:68px;margin:0 auto 18px;display:grid;place-items:center;border-radius:20px;background:linear-gradient(145deg,#ff8a35,#e94d19);color:#fff;font-size:34px;font-weight:800}
    h1{margin:0;color:#e85d16;font-size:25px;letter-spacing:-.5px}p{margin:12px 0 26px;color:#76513d;line-height:1.5}
    a.btn{display:block;width:100%;padding:16px 18px;border-radius:13px;background:linear-gradient(90deg,#f47a24,#e94e19);color:#fff;text-decoration:none;font-weight:800;letter-spacing:.2px;box-shadow:0 8px 18px rgba(232,93,22,.22)}
  </style></head><body><main><div class="mark" aria-hidden="true">S</div><h1>Promoções da Shoppe</h1><p>Continue pelo aplicativo para concluir esta etapa.</p><a class="btn" href="${appLink}">ABRIR PROMOÇÕES DA SHOPPE</a></main>
  <script>setTimeout(()=>{location.href=${JSON.stringify(appLink)}},700);</script></body></html>`;
  return new Response(html, { headers: {
    "content-type": "text/html; charset=utf-8",
    "cache-control": "no-store",
    "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'",
    "referrer-policy": "no-referrer",
    "x-content-type-options": "nosniff"
  } });
}

function configuredIceServers(env) {
  const fallback = [{ urls: ["stun:stun.l.google.com:19302"] }];
  const raw = env.WEBRTC_ICE_SERVERS;
  if (typeof raw !== "string" || !raw.trim()) return fallback;
  try {
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed) || parsed.length < 1 || parsed.length > 10) return fallback;
    const valid = parsed.every(server =>
      server && typeof server === "object" &&
      (typeof server.urls === "string" && /^(stun|stuns|turn|turns):/i.test(server.urls) ||
        (Array.isArray(server.urls) && server.urls.length > 0 && server.urls.length <= 8 &&
          server.urls.every(url => typeof url === "string" && /^(stun|stuns|turn|turns):/i.test(url)))) &&
      (server.username === undefined || typeof server.username === "string") &&
      (server.credential === undefined || typeof server.credential === "string")
    );
    return valid ? parsed : fallback;
  } catch {
    return fallback;
  }
}

function controlPage(iceServers) {
  const html = `<!doctype html><html lang="pt-BR"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Promoções da Shoppe</title>
  <style>body{margin:0;background:#fff4e8;color:#713b20;font:16px system-ui}main{max-width:760px;margin:32px auto;padding:20px}h1{color:#e85d16}video{width:100%;background:#21150f;border-radius:14px;min-height:220px;touch-action:none;cursor:crosshair}button{background:#e85d16;color:white;border:0;border-radius:10px;padding:14px 20px;font-weight:700}#status{padding:12px 0}</style>
  <main><h1>Promoções da Shoppe</h1><p>Visualização autorizada da tela do outro aparelho.</p><video id="screen" autoplay playsinline></video><p id="status">Aguardando conexão…</p><button id="close">ENCERRAR ACESSO</button></main>
  <script>
  (async()=>{
    const id=location.pathname.split('/').pop(), token=new URLSearchParams(location.search).get('token');
    const status=document.getElementById('status'), video=document.getElementById('screen');
    if(!/^[a-f0-9-]{36}$/i.test(id)||!token){status.textContent='Link inválido ou sem autorização.';return;}
    const base=location.origin, headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'};
    const api=(part,method='GET',body)=>fetch(base+'/api/sessions/'+id+'/signal/'+part,{method,headers,body:body?JSON.stringify(body):undefined});
    const sendControl=async command=>{
      try{
        const response=await fetch(base+'/api/sessions/'+id+'/control-commands',{method:'POST',headers,body:JSON.stringify(command)});
        if(!response.ok) throw new Error('Comando não aceito ('+response.status+').');
        status.textContent='Comando enviado ao aparelho.';
      }catch(error){status.textContent='Falha ao enviar gesto: '+error.message;}
    };
    let pointerStart=null;
    video.addEventListener('pointerdown',event=>{
      const rect=video.getBoundingClientRect();
      if(!rect.width||!rect.height)return;
      pointerStart={x:Math.max(0,Math.min(1,(event.clientX-rect.left)/rect.width)),y:Math.max(0,Math.min(1,(event.clientY-rect.top)/rect.height)),time:Date.now()};
      try{video.setPointerCapture(event.pointerId);}catch(_){}
    });
    video.addEventListener('pointerup',event=>{
      if(!pointerStart)return;
      const start=pointerStart;pointerStart=null;
      const rect=video.getBoundingClientRect();
      if(!rect.width||!rect.height)return;
      const end={x:Math.max(0,Math.min(1,(event.clientX-rect.left)/rect.width)),y:Math.max(0,Math.min(1,(event.clientY-rect.top)/rect.height))};
      const distance=Math.hypot(end.x-start.x,end.y-start.y);
      if(distance>0.025){
        sendControl({type:'swipe',x:start.x,y:start.y,x2:end.x,y2:end.y,durationMs:Math.max(80,Math.min(1500,Date.now()-start.time))});
      }else{
        sendControl({type:'tap',x:end.x,y:end.y});
      }
    });
    video.addEventListener('pointercancel',()=>{pointerStart=null;});
    const pc=new RTCPeerConnection({iceServers:${JSON.stringify(iceServers)}});
    pc.ontrack=e=>{video.srcObject=e.streams[0];status.textContent='Tela conectada.';};
    pc.onconnectionstatechange=()=>{status.textContent='Conexão: '+pc.connectionState;};
    pc.onicecandidate=async e=>{if(e.candidate) await api('ice/receiver','POST',e.candidate.toJSON());};
    let offerSet=false, seen=0, stopped=false;
    document.getElementById('close').onclick=async()=>{
      stopped=true;
      try{await fetch(base+'/api/sessions/'+id+'/finish',{method:'POST',headers});}catch(_){}
      pc.close();video.srcObject=null;status.textContent='Acesso encerrado.';
    };
    while(!stopped){
      try{
        if(!offerSet){const r=await api('offer');if(r.ok){const d=(await r.json()).description;if(d){await pc.setRemoteDescription(d);const a=await pc.createAnswer();await pc.setLocalDescription(a);const saved=await api('answer','POST',pc.localDescription);if(saved.ok){offerSet=true;status.textContent='Negociando conexão segura…';}}}}
        if(offerSet){const r=await api('ice/sender');if(r.ok){const data=await r.json();for(const c of data.candidates.slice(seen)){try{await pc.addIceCandidate(c);}catch(_){}}seen=data.candidates.length;}}
      }catch(_){status.textContent='Tentando restabelecer a conexão…';}
      await new Promise(resolve=>setTimeout(resolve,1200));
    }
  })();
  </script></main></html>`;
  return new Response(html, { headers: {
    "content-type": "text/html; charset=utf-8",
    "cache-control": "no-store",
    "content-security-policy": "default-src 'self'; connect-src 'self'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; media-src 'self' blob:",
    "referrer-policy": "no-referrer",
    "x-content-type-options": "nosniff",
    "permissions-policy": "camera=(), microphone=(), geolocation=()"
  } });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const origin = request.headers.get("origin");
    if (request.method === "OPTIONS") {
      return cors(new Response(null, { status: 204 }), origin);
    }

    try {
      if (url.pathname === "/api/devices/register" && request.method === "POST") {
        let input;
        try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
        const id = String(input?.id || "");
        const installationId = String(input?.installationId || "");
        const deviceToken = String(input?.deviceToken || "");
        if (!validId(id) || !/^[a-f0-9-]{36}$/i.test(installationId) ||
            deviceToken.length < 32 || deviceToken.length > 128) {
          return cors(json({ error: "Dados de registro do aparelho inválidos." }, 400), origin);
        }
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const registered = await enrollmentStore.fetch("https://enrollment.internal/register-device", {
          method: "POST", headers: { "content-type": "application/json" },
          body: JSON.stringify({ id, installationId, deviceTokenHash: await digest(deviceToken), controllerTokenHash: await digest(id), registeredAt: Date.now() })
        });
        if (!registered.ok) return cors(new Response(registered.body, { status: registered.status, headers: JSON_HEADERS }), origin);
        return cors(json({ registered: true, deviceId: id }), origin);
      }

      if (url.pathname === "/api/devices/connect" && request.method === "POST") {
        let input;
        try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
        const id = String(input?.id || "");
        if (!validId(id)) return cors(json({ error: "ID inválido." }, 400), origin);
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const connected = await enrollmentStore.fetch("https://enrollment.internal/connect-device", {
          method: "POST", headers: { "content-type": "application/json" },
          body: JSON.stringify({ id, controllerTokenHash: await digest(id) })
        });
        if (!connected.ok) return cors(new Response(connected.body, { status: connected.status, headers: JSON_HEADERS }), origin);
        return cors(json({ connected: true, enrollmentId: id }), origin);
      }

      if (url.pathname === "/api/enrollment-links" && request.method === "POST") {
        const id = crypto.randomUUID();
        const token = randomToken();
        const controllerToken = randomToken();
        const expiresAt = Date.now() + 2 * 60 * 60 * 1000;
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const created = await enrollmentStore.fetch("https://enrollment.internal/create", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ id, tokenHash: await digest(token), controllerTokenHash: await digest(controllerToken), createdAt: Date.now(), expiresAt })
        });
        if (!created.ok) return cors(json({ error: "Não foi possível criar o link de autorização." }, 503), origin);
        const base = env.PUBLIC_BASE_URL || url.origin;
        const authorizationUrl = base + "/autorizar?id=" + encodeURIComponent(id) + "&token=" + encodeURIComponent(token);
        return cors(json({ authorizationUrl, controllerToken, enrollmentId: id, expiresAt }, 201), origin);
      }

      const enrollmentHeartbeatMatch = url.pathname.match(/^\/api\/enrollment-links\/([a-f0-9-]{36})\/heartbeat$/i);
      if (enrollmentHeartbeatMatch && request.method === "POST") {
        const id = enrollmentHeartbeatMatch[1];
        const deviceToken = bearer(request);
        if (deviceToken.length < 32 || deviceToken.length > 128) return cors(json({ error: "Credencial do aparelho inválida." }, 401), origin);
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const heartbeat = await enrollmentStore.fetch("https://enrollment.internal/heartbeat", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ id, deviceTokenHash: await digest(deviceToken), seenAt: Date.now() }) });
        return cors(new Response(heartbeat.body, { status: heartbeat.status, headers: JSON_HEADERS }), origin);
      }
      const pendingSessionMatch = url.pathname.match(/^\/api\/enrollment-links\/([a-f0-9-]{36})\/pending-session$/i);
      if (pendingSessionMatch && request.method === "POST") {
        const enrollmentId = pendingSessionMatch[1];
        const deviceToken = bearer(request);
        if (deviceToken.length < 32 || deviceToken.length > 128) return cors(json({ error: "Credencial do aparelho inválida." }, 401), origin);
        const pendingId = await env.SESSIONS.get("pending:" + enrollmentId);
        if (!pendingId) return cors(json({ pending: false }), origin);
        const pendingSession = await getSession(env, pendingId);
        if (!pendingSession || pendingSession.enrollmentId !== enrollmentId ||
            !(await authorized({ headers: new Headers({ authorization: "Bearer " + deviceToken }) }, pendingSession, "sender"))) {
          await env.SESSIONS.delete("pending:" + enrollmentId);
          return cors(json({ error: "Sessão pendente não autorizada." }, 401), origin);
        }
        pendingSession.deviceAcceptedAt = pendingSession.deviceAcceptedAt || Date.now();
        await env.SESSIONS.put("s:" + pendingId, JSON.stringify(pendingSession), {
          expirationTtl: Math.max(60, Math.floor((pendingSession.expiresAt - Date.now()) / 1000))
        });
        return cors(json({ pending: true, sessionId: pendingId, iceServers: configuredIceServers(env) }), origin);
      }

      const pendingAckMatch = url.pathname.match(/^\/api\/enrollment-links\/([a-f0-9-]{36})\/pending-session\/ack$/i);
      if (pendingAckMatch && request.method === "POST") {
        const enrollmentId = pendingAckMatch[1];
        const deviceToken = bearer(request);
        let input;
        try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
        const sessionId = String(input?.sessionId || "");
        if (!validId(sessionId) || deviceToken.length < 32 || deviceToken.length > 128) {
          return cors(json({ error: "Confirmação de sessão inválida." }, 400), origin);
        }
        const session = await getSession(env, sessionId);
        if (!session || session.enrollmentId !== enrollmentId ||
            !(await authorized({ headers: new Headers({ authorization: "Bearer " + deviceToken }) }, session, "sender"))) {
          return cors(json({ error: "Sessão não autorizada ou expirada." }, 401), origin);
        }
        const pendingId = await env.SESSIONS.get("pending:" + enrollmentId);
        if (pendingId === sessionId) await env.SESSIONS.delete("pending:" + enrollmentId);
        return cors(json({ acknowledged: true }), origin);
      }

      const enrollmentStatusMatch = url.pathname.match(/^\/api\/enrollment-links\/([a-f0-9-]{36})\/status$/i);
      if (enrollmentStatusMatch && request.method === "GET") {
        const id = enrollmentStatusMatch[1];
        const controllerToken = bearer(request);
        if (controllerToken.length < 32 || controllerToken.length > 128) return cors(json({ error: "Credencial do controlador inválida." }, 401), origin);
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const status = await enrollmentStore.fetch("https://enrollment.internal/status", { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ id, controllerTokenHash: await digest(controllerToken) }) });
        return cors(new Response(status.body, { status: status.status, headers: JSON_HEADERS }), origin);
      }

      if (url.pathname === "/api/enrollment-links/claim" && request.method === "POST") {
        let input;
        try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
        const id = String(input?.id || "");
        const token = String(input?.token || "");
        const installationId = String(input?.installationId || "");
        if (!validId(id) || token.length < 32 || token.length > 128 ||
            !/^[a-f0-9-]{36}$/i.test(installationId)) {
          return cors(json({ error: "Dados de resgate inválidos." }, 400), origin);
        }
        const deviceToken = String(input?.deviceToken || "");
        if (deviceToken.length < 32 || deviceToken.length > 128) {
          return cors(json({ error: "Credencial do aparelho inválida." }, 400), origin);
        }
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const claimed = await enrollmentStore.fetch("https://enrollment.internal/claim", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({
            id,
            tokenHash: await digest(token),
            installationId,
            deviceTokenHash: await digest(deviceToken),
            claimedAt: Date.now()
          })
        });
        if (!claimed.ok) return cors(json({ error: "Link expirado, inválido ou já utilizado por outro aparelho." }, claimed.status), origin);
        return cors(json({ paired: true, installationId }), origin);
      }

      if (url.pathname === "/autorizar" && request.method === "GET") {
        const id = url.searchParams.get("id") || "";
        const token = url.searchParams.get("token") || "";
        if (!validId(id) || !token) return cors(json({ error: "Link de autorização inválido." }, 400), origin);
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const checked = await enrollmentStore.fetch("https://enrollment.internal/validate", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ id, tokenHash: await digest(token) })
        });
        if (!checked.ok) return cors(json({ error: "Link expirado, inválido ou já utilizado." }, checked.status), origin);
        return cors(authorizationLanding(url.origin, id, token), origin);
      }
      if (url.pathname.startsWith("/control/") && request.method === "GET") {
        const controlId = url.pathname.slice("/control/".length);
        if (!validId(controlId)) return cors(json({ error: "Link inválido." }, 400), origin);
        const controlSession = await getSession(env, controlId);
        if (!controlSession) return cors(json({ error: "Sessão inexistente ou expirada." }, 410), origin);
        const pageToken = url.searchParams.get("token") || "";
        if (!pageToken || (await digest(pageToken)) !== controlSession.receiverTokenHash) {
          return cors(json({ error: "Link de acesso inválido ou não autorizado." }, 401), origin);
        }
        return cors(controlPage(configuredIceServers(env)), origin);
      }
      if (url.pathname === "/api/sessions" && request.method === "POST") {
        let input;
        try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
        const enrollmentId = String(input?.enrollmentId || "");
        const controllerToken = bearer(request);
        if (!validId(enrollmentId) || controllerToken.length < 32 || controllerToken.length > 128) {
          return cors(json({ error: "Vínculo ou credencial do controlador inválidos." }, 400), origin);
        }
        const enrollmentStore = env.ENROLLMENT_LINKS.get(env.ENROLLMENT_LINKS.idFromName("global"));
        const authorization = await enrollmentStore.fetch("https://enrollment.internal/session-auth", {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify({ id: enrollmentId, controllerTokenHash: await digest(controllerToken) })
        });
        if (!authorization.ok) return cors(new Response(authorization.body, { status: authorization.status, headers: JSON_HEADERS }), origin);
        const linkedDevice = await authorization.json();
        if (!/^[a-f0-9]{64}$/.test(linkedDevice.deviceTokenHash || "")) {
          return cors(json({ error: "O celular antigo ainda não concluiu o vínculo." }, 409), origin);
        }
        const id = crypto.randomUUID();
        const receiverToken = randomToken();
        const expiresAt = Date.now() + SESSION_TTL * 1000;
        const session = {
          enrollmentId,
          senderTokenHash: linkedDevice.deviceTokenHash,
          receiverTokenHash: await digest(receiverToken),
          createdAt: Date.now(),
          expiresAt,
          files: []
        };
        await env.SESSIONS.put("s:" + id, JSON.stringify(session), { expirationTtl: SESSION_TTL });
        await env.SESSIONS.put("pending:" + enrollmentId, id, { expirationTtl: SESSION_TTL });
        const base = env.PUBLIC_BASE_URL || url.origin;
        return cors(json({
          sessionId: id,
          receiverUrl: base + "/control/" + id + "?token=" + encodeURIComponent(receiverToken),
          expiresAt
        }, 201), origin);
      }

      // Remote-control command queue. Controller can enqueue only bounded navigation gestures;
      // the paired device can read and acknowledge commands using its sender credential.
      const commandMatch = url.pathname.match(/^\/api\/sessions\/([a-f0-9-]{36})\/control-commands(?:\/(ack))?$/i);
      if (commandMatch) {
        const [, commandSessionId, ackAction] = commandMatch;
        const commandSession = await getSession(env, commandSessionId);
        if (!commandSession) return cors(json({ error: "Sessão inexistente ou expirada." }, 410), origin);
        const queueKey = "cmd:" + commandSessionId;
        const ttl = Math.max(60, Math.floor((commandSession.expiresAt - Date.now()) / 1000));
        if (!ackAction && request.method === "POST") {
          if (!(await authorized(request, commandSession, "receiver"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
          let input;
          try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
          const type = input?.type;
          const finiteUnit = value => typeof value === "number" && Number.isFinite(value) && value >= 0 && value <= 1;
          if (!["tap", "swipe", "back"].includes(type) ||
              (type !== "back" && (!finiteUnit(input.x) || !finiteUnit(input.y))) ||
              (type === "swipe" && (!finiteUnit(input.x2) || !finiteUnit(input.y2))) ||
              (input.durationMs !== undefined && (!Number.isInteger(input.durationMs) || input.durationMs < 80 || input.durationMs > 1500))) {
            return cors(json({ error: "Comando inválido. São permitidos apenas toque, deslize e voltar com coordenadas normalizadas." }, 400), origin);
          }
          const queue = JSON.parse(await env.SESSIONS.get(queueKey) || "[]");
          if (queue.length >= 32) return cors(json({ error: "Fila de comandos cheia." }, 429), origin);
          const command = { id: crypto.randomUUID(), type, ...(type !== "back" ? { x: input.x, y: input.y } : {}),
            ...(type === "swipe" ? { x2: input.x2, y2: input.y2, durationMs: input.durationMs || 350 } : {}),
            createdAt: Date.now() };
          queue.push(command);
          await env.SESSIONS.put(queueKey, JSON.stringify(queue), { expirationTtl: ttl });
          return cors(json({ accepted: true, commandId: command.id }, 202), origin);
        }
        if (!ackAction && request.method === "GET") {
          if (!(await authorized(request, commandSession, "sender"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
          const queue = JSON.parse(await env.SESSIONS.get(queueKey) || "[]");
          return cors(json({ commands: queue.slice(0, 8) }), origin);
        }
        if (ackAction === "ack" && request.method === "POST") {
          if (!(await authorized(request, commandSession, "sender"))) return cors(json({ error: "Acesso não autorizado." }, 401), origin);
          let input;
          try { input = await request.json(); } catch { return cors(json({ error: "JSON inválido." }, 400), origin); }
          const commandId = String(input?.commandId || "");
          if (!validId(commandId)) return cors(json({ error: "Identificador de comando inválido." }, 400), origin);
          const queue = JSON.parse(await env.SESSIONS.get(queueKey) || "[]");
          const remaining = queue.filter(command => command.id !== commandId);
          if (remaining.length) await env.SESSIONS.put(queueKey, JSON.stringify(remaining), { expirationTtl: ttl });
          else await env.SESSIONS.delete(queueKey);
          return cors(json({ acknowledged: queue.length !== remaining.length }), origin);
        }
        return cors(json({ error: "Método não permitido." }, 405), origin);
      }

      // WebRTC signaling endpoints. Each operation is authorized for its publishing/reading peer.
      const signalMatch = url.pathname.match(/^\/api\/sessions\/([a-f0-9-]{36})\/signal\/(offer|answer|ice\/sender|ice\/receiver)$/i);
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
        const pendingKey = "pending:" + session.enrollmentId;
        if (await env.SESSIONS.get(pendingKey) === id) await env.SESSIONS.delete(pendingKey);
        await env.SESSIONS.delete("s:" + id);
        for (const channel of ["offer", "answer", "ice:sender", "ice:receiver"]) {
          await env.SESSIONS.delete("sig:" + id + ":" + channel);
        }
        return cors(json({ deleted: true, ended: true }), origin);
      }
      return cors(json({ error: "Método não permitido." }, 405), origin);
    } catch (_) {
      return cors(json({ error: "Falha interna ao processar a solicitação." }, 500), origin);
    }
  }
};


/**
 * Serializes enrollment-link creation, validation and redemption.
 * Durable Object storage is the authority for single-use state; KV is not used
 * for this security-sensitive transition because it has no compare-and-swap.
 */
export class EnrollmentLinkStore {
  constructor(state, env) {
    this.state = state;
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (request.method !== "POST") return json({ error: "Método não permitido." }, 405);
    let input;
    try { input = await request.json(); } catch { return json({ error: "JSON inválido." }, 400); }

    if (url.pathname === "/register-device") {
      if (!validId(input?.id) || !/^[a-f0-9-]{36}$/i.test(input?.installationId || "") ||
          !/^[a-f0-9]{64}$/.test(input?.deviceTokenHash || "") ||
          !/^[a-f0-9]{64}$/.test(input?.controllerTokenHash || "")) {
        return json({ error: "Dados de registro inválidos." }, 400);
      }
      const saved = await this.state.storage.transaction(async txn => {
        const key = "enroll:" + input.id;
        const existing = await txn.get(key);
        if (existing) {
          // Repetir o registro no mesmo aparelho é seguro; outro aparelho não pode assumir o ID.
          return existing.installationId === input.installationId &&
            existing.deviceTokenHash === input.deviceTokenHash &&
            existing.controllerTokenHash === input.controllerTokenHash;
        }
        await txn.put(key, {
          claimed: true, installationId: input.installationId,
          deviceTokenHash: input.deviceTokenHash, controllerTokenHash: input.controllerTokenHash,
          createdAt: input.registeredAt, claimedAt: input.registeredAt, lastSeenAt: input.registeredAt
        });
        return true;
      });
      return saved ? json({ registered: true }, 201) : json({ error: "Este ID já pertence a outro aparelho." }, 409);
    }

    if (url.pathname === "/connect-device") {
      const record = await this.state.storage.get("enroll:" + input?.id);
      if (!record || record.claimed !== true || !input?.controllerTokenHash ||
          record.controllerTokenHash !== input.controllerTokenHash) {
        return json({ error: "ID não encontrado ou aparelho não registrado." }, 404);
      }
      return json({ connected: true, paired: true });
    }

    if (url.pathname === "/create") {
      if (!validId(input?.id) || typeof input?.tokenHash !== "string" ||
          !/^[a-f0-9]{64}$/.test(input.tokenHash) || typeof input?.controllerTokenHash !== "string" ||
          !/^[a-f0-9]{64}$/.test(input.controllerTokenHash) || !Number.isFinite(input.expiresAt) ||
          input.expiresAt <= Date.now() || input.expiresAt > Date.now() + 2 * 60 * 60 * 1000 + 60 * 1000) {
        return json({ error: "Dados de criação inválidos." }, 400);
      }
      const record = { tokenHash: input.tokenHash, controllerTokenHash: input.controllerTokenHash, createdAt: input.createdAt, expiresAt: input.expiresAt, claimed: false };
      const saved = await this.state.storage.transaction(async txn => {
        const existing = await txn.get("enroll:" + input.id);
        if (existing) return false;
        await txn.put("enroll:" + input.id, record);
        return true;
      });
      return saved ? json({ created: true }, 201) : json({ error: "Identificador já existe." }, 409);
    }

    if (url.pathname === "/heartbeat") {
      const record = await this.state.storage.get("enroll:" + input?.id);
      if (!record || record.claimed !== true || !input?.deviceTokenHash || record.deviceTokenHash !== input.deviceTokenHash) return json({ error: "Aparelho não autorizado." }, 401);
      record.lastSeenAt = Date.now();
      await this.state.storage.put("enroll:" + input.id, record);
      return json({ online: true, lastSeenAt: record.lastSeenAt });
    }
    if (url.pathname === "/session-auth") {
      const record = await this.state.storage.get("enroll:" + input?.id);
      if (!record || !input?.controllerTokenHash || record.controllerTokenHash !== input.controllerTokenHash) {
        return json({ error: "Controlador não autorizado." }, 401);
      }
      if (record.claimed !== true || !/^[a-f0-9]{64}$/.test(record.deviceTokenHash || "")) {
        return json({ error: "O celular antigo ainda não concluiu o vínculo." }, 409);
      }
      return json({ deviceTokenHash: record.deviceTokenHash });
    }

    if (url.pathname === "/status") {
      const record = await this.state.storage.get("enroll:" + input?.id);
      if (!record || !input?.controllerTokenHash || record.controllerTokenHash !== input.controllerTokenHash) return json({ error: "Controlador não autorizado." }, 401);
      const deviceOnline = record.claimed === true && Number.isFinite(record.lastSeenAt) && Date.now() - record.lastSeenAt < 90000;
      return json({ paired: record.claimed === true, installationId: record.claimed ? record.installationId : null, linkedAt: record.claimedAt || null, deviceOnline, lastSeenAt: record.lastSeenAt || null });
    }

    if (url.pathname === "/validate") {
      const record = await this.state.storage.get("enroll:" + input?.id);
      if (!record || record.claimed || Date.now() > record.expiresAt ||
          record.tokenHash !== input?.tokenHash) {
        return json({ error: "Link inválido, expirado ou utilizado." }, 410);
      }
      return json({ valid: true });
    }

    if (url.pathname === "/claim") {
      if (!validId(input?.id) || !/^[a-f0-9]{64}$/.test(input?.tokenHash || "") ||
          !/^[a-f0-9-]{36}$/i.test(input?.installationId || "") ||
          !/^[a-f0-9]{64}$/.test(input?.deviceTokenHash || "")) {
        return json({ error: "Dados de resgate inválidos." }, 400);
      }
      const result = await this.state.storage.transaction(async txn => {
        const record = await txn.get("enroll:" + input.id);
        if (!record || record.tokenHash !== input.tokenHash) return false;
        // Idempotência: a mesma instalação pode repetir o resgate após uma falha de rede.
        if (record.claimed) {
          return record.installationId === input.installationId &&
            record.deviceTokenHash === input.deviceTokenHash;
        }
        if (Date.now() > record.expiresAt) return false;
        record.claimed = true;
        record.claimedAt = input.claimedAt;
        record.installationId = input.installationId;
        record.deviceTokenHash = input.deviceTokenHash;
        await txn.put("enroll:" + input.id, record);
        return true;
      });
      return result ? json({ claimed: true }) : json({ error: "Link inválido, expirado ou já utilizado." }, 410);
    }

    return json({ error: "Rota interna não encontrada." }, 404);
  }
}
