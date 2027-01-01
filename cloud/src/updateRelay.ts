import { activeSocket, replaceSocket } from "./relaySocket";
import type { VaultUpdate } from "./contract";

const version = /^(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})\.(0|[1-9]\d{0,8})$/;

function newer(candidate: string, installed: string) {
  const left = candidate.split(".").map(Number);
  const right = installed.split(".").map(Number);
  const index = left.findIndex((n, i) => n !== right[i]);
  return index >= 0 && left[index] > right[index];
}

function status(data: unknown): VaultUpdate | null {
  if (typeof data !== "string" || data.length > 256) return null;
  try {
    const v = JSON.parse(data);
    if (v.type !== "update_status" || Object.keys(v).length !== 4 ||
        (v.channel !== "stable" && v.channel !== "pre-release") ||
        typeof v.current_version !== "string" || !version.test(v.current_version) ||
        (v.available_version !== null && (typeof v.available_version !== "string" ||
          !version.test(v.available_version) || !newer(v.available_version, v.current_version)))) return null;
    return { channel:v.channel, current_version:v.current_version, available_version:v.available_version,
      offer:v.available_version ? crypto.randomUUID() : null };
  } catch { return null; }
}

// Lives only for the lifetime of one Mac credential's outbound socket.
// The browser can accept an offer but cannot supply a command, version or URL.
export class UpdateRelay {
  constructor(private readonly ctx: DurableObjectState) {}

  message(mac: WebSocket, data: string | ArrayBuffer) {
    // Only the validated, small version/offer tuple lives on this socket.
    if (mac === activeSocket(this.ctx, "updates")) mac.serializeAttachment(status(data));
  }

  fetch(request: Request): Response {
    const path = new URL(request.url).pathname;
    if (path === "/updates/connect" && request.headers.get("Upgrade") === "websocket") {
      return replaceSocket(this.ctx, "updates");
    }
    const mac = activeSocket(this.ctx, "updates");
    const update: VaultUpdate | null = mac?.deserializeAttachment() ?? null;
    if (path === "/updates/status") return Response.json(update);
    if (path !== "/updates/start" || request.method !== "POST") return new Response(null,{status:404});
    if (!mac || mac.readyState !== WebSocket.OPEN) return new Response(null,{status:503});
    if (!update?.offer || request.headers.get("If-Match") !== update.offer) {
      return new Response(null,{status:409});
    }
    mac.serializeAttachment({ ...update, offer:null, available_version:null });
    try {
      mac.send('{"type":"trigger_update"}');
      return new Response(null,{status:202});
    } catch {
      try { mac.close(); } catch { /* disconnected */ }
      return new Response(null,{status:503});
    }
  }
}
