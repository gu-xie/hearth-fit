import { UpdateRelay } from "./updateRelay";
import { PhoneRelay } from "./phoneRelay";
import { isDashboardReport, isNightReport, isSleepTrends, projectLegacyOverview } from "./dashboardReport";
import { STRICT_CSP } from "./security";

const headers = { "Cache-Control": "no-store", "Content-Security-Policy": STRICT_CSP };
const offline = () => Response.json({ state: "offline" }, { headers });
const READ_MS = 25_000; // Allow a busy Mac to finish a sync batch before the browser's 30s deadline.
type Read = {
  socket: WebSocket;
  key: string;
  night?: string;
  waiters: Array<(response: Response) => void>;
  timer: ReturnType<typeof setTimeout>;
};

// One tagged Mac per vault. Only in-flight resolvers live here. No report
// storage, replay, or browser credentials on the socket.
export class DashboardRelay {
  private updates: UpdateRelay;
  private phone: PhoneRelay;
  private pending = new Map<string, Read>();

  constructor(private readonly ctx: DurableObjectState) {
    this.updates = new UpdateRelay(ctx);
    this.phone = new PhoneRelay(ctx);
  }

  private active() {
    return this.ctx.getWebSockets("dashboard").find(s => s.readyState === WebSocket.OPEN);
  }

  private finish(id: string, state = "offline", report?: unknown) {
    const read = this.pending.get(id);
    if (!read) return;
    clearTimeout(read.timer);
    this.pending.delete(id);
    for (const resolve of read.waiters) resolve(Response.json({ state, report }, { headers }));
  }

  private disconnect(socket: WebSocket) {
    for (const [id, read] of this.pending) if (read.socket === socket) this.finish(id);
    try { socket.close(1000, "disconnected"); } catch { /* already closed */ }
  }

  webSocketClose(socket: WebSocket, code: number) {
    if (this.ctx.getTags(socket).includes("phone")) return this.phone.disconnect(socket);
    if (this.ctx.getTags(socket).includes("dashboard")) console.info("dashboard socket closed", code);
    this.disconnect(socket);
  }

  webSocketError(socket: WebSocket) {
    if (this.ctx.getTags(socket).includes("phone")) return this.phone.disconnect(socket);
    this.disconnect(socket);
  }

  webSocketMessage(socket: WebSocket, data: string | ArrayBuffer) {
    const tags = this.ctx.getTags(socket);
    if (tags.includes("phone")) return this.phone.message(socket, data);
    if (tags.includes("updates")) return this.updates.message(socket, data);
    if (typeof data !== "string" || data.length > 8_000_000) return;
    try {
      const { id, state, report } = JSON.parse(data);
      const read = this.pending.get(id);
      if (!read || read.socket !== socket) return;
      if (state === "paused") return this.finish(id, state);
      if (state !== "online") return this.finish(id);
      // 0.2.1 understands only {id,offset} and rejects a night selector.
      // Store just that capability on the socket across hibernation.
      const legacy = projectLegacyOverview(report);
      if (legacy) {
        socket.serializeAttachment("overview-only");
        if (read.night) legacy.sleep_night = null;
        return this.finish(id, state, legacy);
      }
      const validate = read.night === "trends" ? isSleepTrends : read.night ? isNightReport : isDashboardReport;
      if (validate(report)) this.finish(id, state, report);
      else this.finish(id);
    } catch { /* Never log frames. */ }
  }

  async fetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    if (path.startsWith("/updates/")) return this.updates.fetch(request);
    if (path.startsWith("/phone/")) return this.phone.fetch(request);
    if (path === "/connect" && request.headers.get("Upgrade") === "websocket") {
      const [client, mac] = Object.values(new WebSocketPair());
      for (const old of this.ctx.getWebSockets("dashboard")) this.disconnect(old);
      this.ctx.acceptWebSocket(mac, ["dashboard"]);
      return new Response(null, { status: 101, webSocket: client, headers });
    }
    const mac = this.active();
    if (path !== "/read" || !mac) return offline();
    const offset = Number(request.headers.get("X-Dashboard-Offset"));
    if (!Number.isInteger(offset) || offset < -720 || offset > 840) return offline();
    const night = request.headers.get("X-Dashboard-Night") ?? undefined;
    const key = JSON.stringify([offset, night]);
    const reads = [...this.pending.values()];
    if (reads.reduce((n, r) => n + r.waiters.length, 0) >= 8) return offline();
    const existing = reads.find(r => r.socket === mac && r.key === key);
    if (existing) return new Promise(resolve => existing.waiters.push(resolve));

    const id = crypto.randomUUID();
    return new Promise(resolve => {
      const timer = setTimeout(() => {
        console.info("dashboard read deadline");
        this.finish(id);
      }, READ_MS);
      this.pending.set(id, { socket: mac, key, night, timer, waiters: [resolve] });
      try {
        const overviewOnly = mac.deserializeAttachment() === "overview-only";
        mac.send(JSON.stringify({ id, offset, night: overviewOnly ? undefined : night }));
      } catch { this.disconnect(mac); }
    });
  }
}
