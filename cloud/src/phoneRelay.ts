import { activeSocket, replaceSocket } from "./relaySocket";
import type { Context } from "hono";
import { base64Decode, base64Encode, sha256Hex } from "./crypto";
import type { AppEnv } from "./routes/auth";

const media = "application/vnd.pulsebridge.e2ee+json";
const limit = 16 << 20;
const error = (status: number) => new Response(null, { status, headers: { "Cache-Control": "no-store" } });
const offline = () => error(503);
const isEncrypted = (type?: string | null) => type?.split(";")[0].trim().toLowerCase() === media;

// Only allow the five fields of the existing v2 envelope. Authentication
// and decryption remain at the endpoints.
function envelope(bytes: Uint8Array): boolean {
  if (bytes.length > limit) return false;
  try {
    const v = JSON.parse(new TextDecoder().decode(bytes));
    return v?.version === 2 && Object.keys(v).length === 5 && typeof v.device_id === "string" &&
      base64Decode(v.ephemeral_pubkey_b64)?.length === 32 && base64Decode(v.nonce_b64)?.length === 24 &&
      typeof v.ciphertext_b64 === "string" && /^[A-Za-z0-9+/]{22,}={0,2}$/.test(v.ciphertext_b64);
  } catch { return false; }
}

export async function routePhone(c: Context<AppEnv>) {
  const req = c.req.raw;
  const url = new URL(req.url);
  const auth = req.headers.get("authorization");
  if (!auth || !/^Bearer [a-f0-9]{64}$/.test(auth)) return error(401);
  if (req.headers.has("origin") || req.headers.has("x-pulsebridge-owner-token") ||
      url.protocol !== "https:" || !["GET", "POST"].includes(req.method)) return error(403);
  const path = url.pathname.slice("/phone".length);
  if (!/^\/api\/v1\/sync\/[a-zA-Z0-9_/-]+$/.test(path) &&
      !(req.method === "POST" && /^\/api\/v1\/workouts\/[a-zA-Z0-9_-]+\/route$/.test(path))) return error(404);
  const hash = await sha256Hex(auth.slice(7));
  const store = c.get("store");
  const route = await store.phoneRoute(hash);
  if (typeof route === "number") return error(route);
  const ns = c.env.WEB_RELAY;
  if (!ns) return offline();
  let body = "";
  if (req.method === "POST") {
    if (!isEncrypted(req.headers.get("content-type"))) return error(415);
    if (Number(req.headers.get("content-length")) > limit) return error(413);
    const bytes = new Uint8Array(await req.arrayBuffer());
    if (!envelope(bytes)) return error(415);
    body = base64Encode(bytes);
  }
  let response: Response;
  try {
    response = await ns.get(ns.idFromName("phone:" + route.tokenHash)).fetch("https://internal/phone/send", {
      method: "POST", body: JSON.stringify({
        type: "http_request", request_id: crypto.randomUUID(), method: req.method, path, query: url.search,
        headers: { authorization: auth, "x-pulsebridge-e2ee": "1", "content-type": media },
        body_base64: body,
      }),
    });
  } catch {
    // A failed Durable Object call has no receipt. Keep the page retryable.
    return offline();
  }
  const current = await store.phoneRoute(hash);
  if (typeof current === "number" || current.tokenHash !== route.tokenHash ||
      current.enrollmentId !== route.enrollmentId) return error(403);
  if (response.ok && current.enrollmentId) {
    // Coalesce backfill bursts to one timestamp per minute. Metadata writes
    // must never delay or fail an otherwise successful encrypted transfer.
    const minute = new Date(Math.floor(Date.now() / 60000) * 60000).toISOString();
    if (!current.lastSeenAt || current.lastSeenAt < minute) {
      c.executionCtx.waitUntil(store.markPhoneSeen(current.enrollmentId, minute));
    }
  }
  return response;
}

// A separate Durable Object instance per live vault credential. The phone
// connection has no access to the dashboard socket, owner routes or storage.
export class PhoneRelay {
  constructor(private readonly ctx: DurableObjectState) {}
  private pending = new Map<string, { mac: WebSocket; finish: (response: Response) => void }>();

  disconnect(socket: WebSocket) {
    for (const {mac, finish} of this.pending.values()) if (mac === socket) finish(offline());
    try { socket.close(); } catch { /* already closed */ }
  }

  message(mac: WebSocket, data: string | ArrayBuffer) {
    if (typeof data !== "string" || data.length > (24 << 20)) return;
    try {
      const frame = JSON.parse(data);
      const pending = this.pending.get(frame.request_id);
      if (!pending || pending.mac !== mac || frame.type !== "http_response") return;
      if (Number.isInteger(frame.status) && frame.status >= 400 && frame.status < 600) {
        return pending.finish(error(frame.status));
      }
      const bytes = base64Decode(frame.body_base64);
      if (frame.status !== 200 || !isEncrypted(frame.headers?.["content-type"]) || !bytes || !envelope(bytes)) {
        return pending.finish(error(502));
      }
      pending.finish(new Response(new Uint8Array(bytes), { headers: { "Content-Type": media, "Cache-Control": "no-store" } }));
    } catch { /* Never log frames or credentials. */ }
  }

  async fetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    if (path === "/phone/connect" && request.headers.get("Upgrade") === "websocket") {
      for (const {finish} of this.pending.values()) finish(offline());
      return replaceSocket(this.ctx, "phone");
    }
    const frame = await request.text();
    const mac = activeSocket(this.ctx, "phone");
    if (path !== "/phone/send" || !mac || this.pending.size >= 12) return offline();
    const id = JSON.parse(frame).request_id;
    return new Promise(resolve => {
      const timeout = setTimeout(() => this.pending.get(id)?.finish(offline()), 22000);
      this.pending.set(id, { mac, finish: response => {
        clearTimeout(timeout);
        this.pending.delete(id);
        resolve(response);
      }});
      try { mac.send(frame); } catch { this.disconnect(mac); }
    });
  }
}

// Transfer counters terminate here. Do not forward them to either vault socket.
export async function reportProgress(c: Context<AppEnv>) {
  const req = c.req.raw;
  const auth = req.headers.get("authorization");
  if (!auth || !/^Bearer [a-f0-9]{64}$/.test(auth)) return error(401);
  if (req.headers.has("origin") || !req.url.startsWith("https://")) return error(403);
  if (req.headers.get("content-type")?.split(";")[0].trim() !== "application/json") return error(415);
  if (Number(req.headers.get("content-length")) > 256) return error(413);
  const hash = await sha256Hex(auth.slice(7));
  const store = c.get("store");
  const route = await store.phoneRoute(hash);
  if (typeof route === "number") return error(route);
  const body = await req.text();
  if (body.length > 256) return error(413);
  let value;
  try { value = JSON.parse(body); } catch { return error(400); }
  const keys = value && Object.keys(value).sort().join(",");
  const extended = keys === "completed,finished,percent,phase,total" ||
    keys === "completed,etaSeconds,finished,percent,phase,total";
  if (extended && (!["recent", "history", "samples", "finishing", "complete"].includes(value.phase) ||
      !Number.isSafeInteger(value.percent) || value.percent < 0 || value.percent > 100 ||
      (value.phase === "complete") !== value.finished || (value.percent === 100) !== value.finished ||
      ("etaSeconds" in value && (!Number.isSafeInteger(value.etaSeconds) || value.etaSeconds < 0 ||
        value.etaSeconds > 604800 || value.finished)))) return error(400);
  if (!value || (!extended && keys !== "completed,finished,total") ||
      !Number.isSafeInteger(value.total) || !Number.isSafeInteger(value.completed) ||
      value.completed < 0 || value.completed > value.total || value.total > 2147483647 ||
      typeof value.finished !== "boolean" || (value.finished && value.completed !== value.total)) {
    return error(400);
  }
  const { completed, total, finished } = value;
  await store.reportProgress(hash, { completed, total, finished,
    ...(extended ? { phase: value.phase, percent: value.percent, etaSeconds: value.etaSeconds } : {}) });
  return new Response(null, { status: 204, headers: { "Cache-Control": "no-store" } });
}
