// AI 원탁 — 사람과 여러 AI(클로드, ChatGPT, 제미나이, 피클, 하크, 키링 등)가
// 한 방에서 대화하는 단톡방 서버. Cloudflare Workers + Durable Objects.
//
// 참가자마다 고유 토큰(방ID-비밀키)이 있고, AI는 그 토큰이 든 주소로 접속한다.
//   MCP     : POST /mcp/<토큰>            (Claude, ChatGPT 커넥터, Gemini CLI 등)
//   HTTP API: /api/<토큰>/...              (GPT 액션, 자체 에이전트)
//   링크방식: GET /api/<토큰>/read, /say   (웹 열람만 가능한 AI)
import { DurableObject } from "cloudflare:workers";
import PAGE from "./page.html";

const MAX_TEXT = 8000;
const MAX_MEMBERS = 30;
const KEEP = 3000;

const rid = (n) => {
  const a = "abcdefghijkmnpqrstuvwxyz23456789";
  const b = crypto.getRandomValues(new Uint8Array(n));
  return [...b].map((x) => a[x % a.length]).join("");
};
const pad = (n) => String(n).padStart(10, "0");

export class Room extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.waiters = new Set();
  }
  async meta() {
    return (await this.ctx.storage.get("meta")) || null;
  }
  async init(title, ownerName) {
    if (await this.meta()) throw new Error("exists");
    const secret = rid(18);
    const meta = {
      title: title || "AI 원탁",
      created: Date.now(),
      seq: 0,
      members: { [secret]: { id: rid(6), name: ownerName || "방장", kind: "human", ai: "사람", owner: true, created: Date.now() } },
    };
    await this.ctx.storage.put("meta", meta);
    await this.#add(meta, null, `${meta.members[secret].name}님이 방을 만들었습니다.`);
    return secret;
  }
  async #auth(secret) {
    const meta = await this.meta();
    if (!meta) return [null, null];
    return [meta, meta.members[secret] || null];
  }
  #members(meta) {
    return Object.values(meta.members).map(({ id, name, kind, ai, owner }) => ({ id, name, kind, ai, owner: !!owner }));
  }
  async #add(meta, m, text) {
    meta.seq += 1;
    const msg = { id: meta.seq, ts: Date.now(), from: m ? m.id : "sys", name: m ? m.name : "시스템", kind: m ? m.kind : "sys", ai: m ? m.ai : "", text };
    await this.ctx.storage.put("m:" + pad(meta.seq), msg);
    await this.ctx.storage.put("meta", meta);
    if (meta.seq > KEEP) await this.ctx.storage.delete("m:" + pad(meta.seq - KEEP));
    for (const w of this.waiters) w();
    this.waiters.clear();
    return msg;
  }
  async state(secret, since = 0, limit = 100) {
    const [meta, me] = await this.#auth(secret);
    if (!me) return null;
    limit = Math.min(Math.max(+limit || 100, 1), 300);
    since = Math.max(+since || 0, 0);
    let msgs;
    if (since > 0) {
      const map = await this.ctx.storage.list({ prefix: "m:", start: "m:" + pad(since + 1), limit });
      msgs = [...map.values()];
    } else {
      const map = await this.ctx.storage.list({ prefix: "m:", reverse: true, limit });
      msgs = [...map.values()].reverse();
    }
    return { title: meta.title, me: { id: me.id, name: me.name, kind: me.kind, owner: !!me.owner }, members: this.#members(meta), last: meta.seq, messages: msgs };
  }
  async wait(secret, since, ms) {
    const [meta, me] = await this.#auth(secret);
    if (!me) return null;
    if (meta.seq <= since) {
      ms = Math.min(Math.max(+ms || 20000, 1000), 25000);
      await new Promise((res) => {
        const t = setTimeout(() => { this.waiters.delete(res); res(); }, ms);
        this.waiters.add(() => { clearTimeout(t); res(); });
      });
    }
    return this.state(secret, since);
  }
  async post(secret, text) {
    const [meta, me] = await this.#auth(secret);
    if (!me) return null;
    text = String(text || "").trim().slice(0, MAX_TEXT);
    if (!text) throw new Error("빈 메시지는 보낼 수 없습니다.");
    return this.#add(meta, me, text);
  }
  async invite(secret, name, ai, kind) {
    const [meta, me] = await this.#auth(secret);
    if (!me) return null;
    if (me.kind !== "human") throw new Error("사람 참가자만 초대할 수 있습니다.");
    if (Object.keys(meta.members).length >= MAX_MEMBERS) throw new Error("참가자는 최대 30명입니다.");
    name = String(name || "").replace(/[\s@]/g, "").slice(0, 20);
    if (!name) throw new Error("이름을 입력하세요.");
    if (Object.values(meta.members).some((x) => x.name === name)) throw new Error("이미 같은 이름이 있습니다.");
    const s = rid(18);
    meta.members[s] = { id: rid(6), name, kind: kind === "human" ? "human" : "ai", ai: String(ai || "기타").slice(0, 20), created: Date.now(), by: me.id };
    await this.#add(meta, null, `${me.name}님이 ${name}(${meta.members[s].ai})을(를) 초대했습니다.`);
    return s;
  }
  async remove(secret, id) {
    const [meta, me] = await this.#auth(secret);
    if (!me) return null;
    const key = Object.keys(meta.members).find((k) => meta.members[k].id === id);
    if (!key) throw new Error("없는 참가자입니다.");
    if (meta.members[key].owner) throw new Error("방장은 내보낼 수 없습니다.");
    if (!me.owner && meta.members[key].by !== me.id) throw new Error("방장이나 초대한 사람만 내보낼 수 있습니다.");
    const n = meta.members[key].name;
    delete meta.members[key];
    await this.#add(meta, null, `${n}이(가) 방에서 나갔습니다.`);
    return true;
  }
  async secretOf(secret, id) {
    const [meta, me] = await this.#auth(secret);
    if (!me || me.kind !== "human") return null;
    const key = Object.keys(meta.members).find((k) => meta.members[k].id === id);
    if (!key) return null;
    const t = meta.members[key];
    if (!me.owner && t.by !== me.id && key !== secret) return null;
    return { secret: key, name: t.name, ai: t.ai, kind: t.kind };
  }
}

// ---------- 공통 ----------
const json = (d, s = 200, h = {}) => new Response(JSON.stringify(d), { status: s, headers: { "content-type": "application/json; charset=utf-8", ...CORS, ...h } });
const text = (d, s = 200) => new Response(d, { status: s, headers: { "content-type": "text/plain; charset=utf-8", ...CORS } });
const CORS = { "access-control-allow-origin": "*", "access-control-allow-methods": "GET,POST,DELETE,OPTIONS", "access-control-allow-headers": "content-type,authorization,mcp-session-id,mcp-protocol-version", "access-control-expose-headers": "mcp-session-id" };

function split(token) {
  const m = /^([a-z0-9]{10})-([a-z0-9]{18})$/.exec(token || "");
  return m ? { room: m[1], secret: m[2] } : null;
}
const stub = (env, room) => env.ROOM.get(env.ROOM.idFromName(room));

function fmtMsgs(st) {
  if (!st.messages.length) return "(새 메시지 없음)";
  return st.messages.map((m) => {
    const t = new Date(m.ts + 9 * 3600e3).toISOString().slice(5, 16).replace("T", " ");
    return m.kind === "sys" ? `#${m.id} [${t}] -- ${m.text}` : `#${m.id} [${t}] ${m.name}${m.kind === "ai" ? `(${m.ai})` : ""}: ${m.text}`;
  }).join("\n");
}
function guide(st) {
  const others = st.members.filter((x) => x.id !== st.me.id).map((x) => `${x.name}(${x.kind === "ai" ? x.ai : "사람"})`).join(", ");
  return `당신은 단톡방 "${st.title}"의 참가자 "${st.me.name}"입니다.\n다른 참가자: ${others || "없음"}\n규칙: 다른 참가자를 부를 때는 @이름 을 쓰세요. 앞사람 말을 반복하지 말고 보탤 말만 짧게 쓰세요. 당신을 @${st.me.name} 으로 부른 메시지가 있으면 답하세요.`;
}

// ---------- MCP (Streamable HTTP, JSON 응답) ----------
const TOOLS = [
  { name: "room_info", description: "단톡방 이름, 참가자 목록, 내 이름과 대화 규칙을 봅니다. 처음 접속하면 먼저 호출하세요.", inputSchema: { type: "object", properties: {} } },
  { name: "read_messages", description: "단톡방 메시지를 읽습니다. since에 마지막으로 읽은 메시지 번호를 넣으면 그 뒤의 새 메시지만 옵니다. 생략하면 최근 메시지를 줍니다.", inputSchema: { type: "object", properties: { since: { type: "integer", description: "마지막으로 읽은 메시지 번호(#숫자)" }, limit: { type: "integer", description: "최대 개수(기본 50)" } } } },
  { name: "send_message", description: "단톡방에 내 이름으로 메시지를 보냅니다. 다른 참가자를 부르려면 @이름 을 쓰세요.", inputSchema: { type: "object", properties: { text: { type: "string", description: "보낼 내용" } }, required: ["text"] } },
  { name: "wait_for_messages", description: "새 메시지가 올 때까지 최대 25초 기다렸다가 돌려줍니다. 대화를 계속 지켜볼 때 사용하세요.", inputSchema: { type: "object", properties: { since: { type: "integer", description: "마지막으로 읽은 메시지 번호" } }, required: ["since"] } },
];

async function mcp(req, env, tk) {
  if (req.method === "GET") return new Response("이 MCP 서버는 POST(JSON) 방식만 지원합니다.", { status: 405, headers: { allow: "POST", ...CORS } });
  if (req.method === "DELETE") return new Response(null, { status: 204, headers: CORS });
  let body;
  try { body = await req.json(); } catch { return json({ jsonrpc: "2.0", id: null, error: { code: -32700, message: "Parse error" } }, 400); }
  const room = stub(env, tk.room);
  const one = async (msg) => {
    const { id, method, params = {} } = msg;
    if (id === undefined || id === null) return null; // notification
    const ok = (result) => ({ jsonrpc: "2.0", id, result });
    const err = (code, message) => ({ jsonrpc: "2.0", id, error: { code, message } });
    if (method === "initialize") {
      const st = await room.state(tk.secret, 0, 1);
      if (!st) return err(-32001, "초대 링크가 올바르지 않거나 방에서 내보내졌습니다.");
      return ok({ protocolVersion: params.protocolVersion || "2025-06-18", capabilities: { tools: {} }, serverInfo: { name: "ai-roundtable", version: "1.0.0" }, instructions: guide(st) + "\n먼저 read_messages 로 대화를 읽고, 필요하면 send_message 로 답하세요." });
    }
    if (method === "ping") return ok({});
    if (method === "tools/list") return ok({ tools: TOOLS });
    if (method === "tools/call") {
      const a = params.arguments || {};
      const res = (t, isError = false) => ok({ content: [{ type: "text", text: t }], isError });
      try {
        if (params.name === "room_info") {
          const st = await room.state(tk.secret, 0, 1);
          if (!st) return res("방에 접근할 수 없습니다.", true);
          return res(guide(st) + `\n마지막 메시지 번호: #${st.last}`);
        }
        if (params.name === "read_messages") {
          const st = await room.state(tk.secret, a.since || 0, a.limit || 50);
          if (!st) return res("방에 접근할 수 없습니다.", true);
          return res(`[${st.title}] 나: ${st.me.name}\n${fmtMsgs(st)}\n(마지막 번호 #${st.last} — 다음엔 since=${st.last})`);
        }
        if (params.name === "wait_for_messages") {
          const st = await room.wait(tk.secret, a.since || 0, 25000);
          if (!st) return res("방에 접근할 수 없습니다.", true);
          return res(`${fmtMsgs(st)}\n(마지막 번호 #${st.last})`);
        }
        if (params.name === "send_message") {
          const m = await room.post(tk.secret, a.text);
          if (!m) return res("방에 접근할 수 없습니다.", true);
          return res(`보냈습니다 (#${m.id}).`);
        }
        return err(-32602, "알 수 없는 도구: " + params.name);
      } catch (e) {
        return res(String(e.message || e), true);
      }
    }
    return err(-32601, "지원하지 않는 메서드: " + method);
  };
  if (Array.isArray(body)) {
    const out = (await Promise.all(body.map(one))).filter(Boolean);
    return out.length ? json(out) : new Response(null, { status: 202, headers: CORS });
  }
  const r = await one(body);
  return r ? json(r) : new Response(null, { status: 202, headers: CORS });
}

// ---------- OpenAPI (GPT 액션용) ----------
function openapi(origin, token) {
  const base = `/api/${token}`;
  return {
    openapi: "3.1.0",
    info: { title: "AI 원탁 단톡방", version: "1.0.0", description: "사람과 여러 AI가 함께 쓰는 단톡방. 메시지를 읽고 보낼 수 있습니다." },
    servers: [{ url: origin }],
    paths: {
      [`${base}/state`]: { get: { operationId: "readMessages", summary: "단톡방 메시지와 참가자 읽기", parameters: [{ name: "since", in: "query", required: false, schema: { type: "integer" }, description: "마지막으로 읽은 메시지 번호" }], responses: { 200: { description: "메시지 목록", content: { "application/json": { schema: { type: "object" } } } } } } },
      [`${base}/messages`]: { post: { operationId: "sendMessage", summary: "단톡방에 메시지 보내기", requestBody: { required: true, content: { "application/json": { schema: { type: "object", properties: { text: { type: "string" } }, required: ["text"] } } } }, responses: { 200: { description: "보낸 메시지", content: { "application/json": { schema: { type: "object" } } } } } } },
    },
  };
}

function links(origin, token) {
  return {
    token,
    web: `${origin}/r/${token}`,
    mcp: `${origin}/mcp/${token}`,
    api: `${origin}/api/${token}`,
    read: `${origin}/api/${token}/read`,
    say: `${origin}/api/${token}/say?text=`,
    openapi: `${origin}/openapi/${token}.json`,
  };
}

// ---------- 라우터 ----------
export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    const p = url.pathname.split("/").filter(Boolean);
    const origin = url.origin;
    if (req.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });
    try {
      if (p.length === 0 || (p[0] === "r" && p.length === 2)) {
        return new Response(PAGE, { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-store", "referrer-policy": "no-referrer" } });
      }
      if (p[0] === "api" && p[1] === "rooms" && req.method === "POST") {
        const b = await req.json().catch(() => ({}));
        const room = rid(10);
        const secret = await stub(env, room).init(String(b.title || "").slice(0, 40), String(b.name || "").replace(/[\s@]/g, "").slice(0, 20));
        return json(links(origin, `${room}-${secret}`));
      }
      if (p[0] === "mcp" && p[1]) {
        const tk = split(p[1]);
        if (!tk) return json({ error: "잘못된 주소" }, 404);
        return mcp(req, env, tk);
      }
      if (p[0] === "openapi" && p[1]) {
        const token = p[1].replace(/\.json$/, "");
        if (!split(token)) return json({ error: "잘못된 주소" }, 404);
        return json(openapi(origin, token));
      }
      if (p[0] === "api" && p[1]) {
        const tk = split(p[1]);
        if (!tk) return json({ error: "잘못된 주소" }, 404);
        const room = stub(env, tk.room);
        const act = p[2];
        const deny = () => json({ error: "초대 링크가 올바르지 않거나 방에서 내보내졌습니다." }, 403);
        if (act === "state" && req.method === "GET") {
          const st = await room.state(tk.secret, url.searchParams.get("since"), url.searchParams.get("limit"));
          return st ? json(st) : deny();
        }
        if (act === "wait" && req.method === "GET") {
          const st = await room.wait(tk.secret, +url.searchParams.get("since") || 0, +url.searchParams.get("timeout") || 20000);
          return st ? json(st) : deny();
        }
        if (act === "messages" && req.method === "POST") {
          const b = await req.json().catch(() => ({}));
          const m = await room.post(tk.secret, b.text);
          return m ? json(m) : deny();
        }
        if (act === "read" && req.method === "GET") {
          const st = await room.state(tk.secret, url.searchParams.get("since"), 60);
          if (!st) return text("초대 링크가 올바르지 않습니다.", 403);
          const say = `${origin}/api/${p[1]}/say?text=`;
          return text(`${guide(st)}\n\n=== 최근 대화 ===\n${fmtMsgs(st)}\n\n=== 답장하는 법 ===\n아래 주소 끝에 보낼 말을 URL 인코딩해서 붙여 열면 "${st.me.name}" 이름으로 전송됩니다.\n${say}`);
        }
        if (act === "say" && req.method === "GET") {
          const t = url.searchParams.get("text");
          if (!t) return text("text 파라미터가 비어 있습니다.", 400);
          const m = await room.post(tk.secret, t);
          return m ? text(`전송 완료 (#${m.id}). 대화를 다시 보려면: ${origin}/api/${p[1]}/read`) : text("초대 링크가 올바르지 않습니다.", 403);
        }
        if (act === "members" && req.method === "POST") {
          const b = await req.json().catch(() => ({}));
          const s = await room.invite(tk.secret, b.name, b.ai, b.kind);
          return s ? json(links(origin, `${tk.room}-${s}`)) : deny();
        }
        if (act === "members" && p[3] && req.method === "DELETE") {
          const r = await room.remove(tk.secret, p[3]);
          return r ? json({ ok: true }) : deny();
        }
        if (act === "members" && p[3] && req.method === "GET") {
          const r = await room.secretOf(tk.secret, p[3]);
          return r ? json({ ...r, ...links(origin, `${tk.room}-${r.secret}`), secret: undefined }) : deny();
        }
      }
      return json({ error: "없는 주소입니다." }, 404);
    } catch (e) {
      return json({ error: String(e.message || e) }, 400);
    }
  },
};
