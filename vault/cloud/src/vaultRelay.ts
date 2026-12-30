import {
  base64ToBytes,
  bytesToBase64,
  type TunnelHttpRequestFrame,
  type TunnelHttpResponseFrame,
} from "./tunnelProtocol";

interface PendingRequest {
  resolve: (frame: TunnelHttpResponseFrame) => void;
  reject: (err: Error) => void;
  timer: ReturnType<typeof setTimeout>;
}

const REQUEST_TIMEOUT_MS = 25_000;
const SKIP_REQ_HEADERS = new Set([
  "host",
  "connection",
  "cf-connecting-ip",
  "cf-ray",
  "cf-visitor",
  "cf-ipcountry",
  "x-forwarded-proto",
]);
const SKIP_RESP_HEADERS = new Set(["content-length", "transfer-encoding", "connection"]);

/**
 * Hibernatable Cloudflare Durable Object bridging HTTP requests from iOS/Android/Web
 * to the single outbound TLS WebSocket held by the Mac mini `pulsebridge-vault`.
 * Zero health records or E2EE keys are ever persisted here.
 */
export class VaultRelayDO implements DurableObject {
  private readonly ctx: DurableObjectState;
  private readonly pending = new Map<string, PendingRequest>();

  constructor(ctx: DurableObjectState) {
    this.ctx = ctx;
    this.ctx.setWebSocketAutoResponse(
      new WebSocketRequestResponsePair("ping", "pong"),
    );
  }

  private getActiveVaultSocket(): WebSocket | null {
    const sockets = this.ctx.getWebSockets("vault");
    return sockets.length > 0 ? sockets[sockets.length - 1] : null;
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);

    // 1. Outbound vault WebSocket upgrade
    if (url.pathname === "/vault/connect") {
      if (request.headers.get("upgrade")?.toLowerCase() !== "websocket") {
        return new Response(JSON.stringify({ error: "WebSocket upgrade required" }), {
          status: 426,
          headers: { "content-type": "application/json" },
        });
      }

      // Close any superseded vault sockets cleanly
      for (const old of this.ctx.getWebSockets("vault")) {
        try {
          old.close(1000, "superseded");
        } catch {
          // ignore
        }
      }

      const pair = new WebSocketPair();
      const [client, server] = Object.values(pair);
      this.ctx.acceptWebSocket(server, ["vault"]);
      return new Response(null, { status: 101, webSocket: client });
    }

    // 2. Non-sensitive relay connection status
    if (url.pathname === "/relay/status") {
      const active = this.getActiveVaultSocket();
      return new Response(
        JSON.stringify({
          ok: true,
          vault_connected: active !== null,
          active_sockets: this.ctx.getWebSockets("vault").length,
        }),
        {
          status: 200,
          headers: {
            "content-type": "application/json",
            "cache-control": "no-store",
          },
        },
      );
    }

    // 3. Forward HTTP API request over the active WebSocket to Mac mini Vault
    const ws = this.getActiveVaultSocket();
    if (!ws) {
      return new Response(
        JSON.stringify({
          error: "Mac mini PulseBridge Vault is currently offline",
          code: "vault_offline",
        }),
        {
          status: 503,
          headers: {
            "content-type": "application/json",
            "cache-control": "no-store",
          },
        },
      );
    }

    const requestId = crypto.randomUUID();
    const headers: Record<string, string> = {};
    request.headers.forEach((value, key) => {
      const lower = key.toLowerCase();
      if (!SKIP_REQ_HEADERS.has(lower)) {
        headers[lower] = value;
      }
    });

    const bodyBuf =
      request.method === "GET" || request.method === "HEAD"
        ? new Uint8Array(0)
        : new Uint8Array(await request.arrayBuffer());

    const frame: TunnelHttpRequestFrame = {
      type: "http_request",
      request_id: requestId,
      method: request.method,
      path: url.pathname,
      query: url.search.startsWith("?") ? url.search.slice(1) : url.search,
      headers,
      body_base64: bytesToBase64(bodyBuf),
    };

    try {
      const respFrame = await this.dispatchFrame(ws, frame);
      const respHeaders = new Headers();
      for (const [k, v] of Object.entries(respFrame.headers)) {
        if (!SKIP_RESP_HEADERS.has(k.toLowerCase())) {
          respHeaders.set(k, v);
        }
      }
      respHeaders.set("cache-control", "no-store");
      respHeaders.set("x-pulsebridge-relay", "cloudflare-do");

      const bodyBytes = base64ToBytes(respFrame.body_base64);
      const bodyBuffer = new ArrayBuffer(bodyBytes.byteLength);
      new Uint8Array(bodyBuffer).set(bodyBytes);
      return new Response(bodyBuffer, {
        status: respFrame.status,
        headers: respHeaders,
      });
    } catch (err) {
      const message = err instanceof Error ? err.message : "Vault tunnel timeout";
      const status = message.includes("timeout") ? 504 : 502;
      return new Response(JSON.stringify({ error: message, code: "relay_error" }), {
        status,
        headers: {
          "content-type": "application/json",
          "cache-control": "no-store",
        },
      });
    }
  }

  private dispatchFrame(
    ws: WebSocket,
    frame: TunnelHttpRequestFrame,
  ): Promise<TunnelHttpResponseFrame> {
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(frame.request_id);
        reject(new Error("Vault relay timeout"));
      }, REQUEST_TIMEOUT_MS);

      this.pending.set(frame.request_id, { resolve, reject, timer });
      try {
        ws.send(JSON.stringify(frame));
      } catch (err) {
        clearTimeout(timer);
        this.pending.delete(frame.request_id);
        reject(err instanceof Error ? err : new Error("WebSocket send failed"));
      }
    });
  }

  webSocketMessage(_ws: WebSocket, message: string | ArrayBuffer): void {
    if (typeof message !== "string") return;
    if (message === "ping" || message === "pong") return;

    let parsed: { type?: string; request_id?: string };
    try {
      parsed = JSON.parse(message) as { type?: string; request_id?: string };
    } catch {
      return;
    }

    if (parsed.type === "http_response" && typeof parsed.request_id === "string") {
      const entry = this.pending.get(parsed.request_id);
      if (entry) {
        clearTimeout(entry.timer);
        this.pending.delete(parsed.request_id);
        entry.resolve(parsed as TunnelHttpResponseFrame);
      }
    }
  }

  webSocketClose(_ws: WebSocket): void {
    this.failAllPending("Vault WebSocket closed");
  }

  webSocketError(_ws: WebSocket): void {
    this.failAllPending("Vault WebSocket error");
  }

  private failAllPending(reason: string): void {
    for (const [id, entry] of this.pending.entries()) {
      clearTimeout(entry.timer);
      entry.reject(new Error(reason));
      this.pending.delete(id);
    }
  }
}
