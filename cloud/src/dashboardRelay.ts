import { analyticsHeader, parseSelector, isAnalyticsReport, type Selector } from "./analyticsReport";
import { UpdateRelay } from "./updateRelay";
import { PhoneRelay } from "./phoneRelay";
import { isDashboardReport, isNightReport, isSleepTrends, projectLegacyOverview, redactLegacyLabels } from "./dashboardReport";
import { STRICT_CSP } from "./security";

const headers = { "Cache-Control": "no-store", "Content-Security-Policy": STRICT_CSP };
const offline = () => Response.json({ state: "offline" }, { headers });
const READ_MS = 25_000; // Allow a busy Mac to finish a sync batch before the browser's 30s deadline.
type Read = {
  socket: WebSocket;
  key: string;
  offset: number;
  sent: boolean;
  night?: string;
  analytics?: Selector;
  waiters: Array<(response: Response) => void>;
  timer: ReturnType<typeof setTimeout>;
};

// One tagged Mac per vault. Only in-flight resolvers live here. No report
// storage, replay, or browser credentials on the socket.
export class DashboardRelay {
  private updates: UpdateRelay;
  private phone: PhoneRelay;
  private pending = new Map<string, Read>();

  constructor(private readonly ctx: DurableObjectState, env?: {DB?: D1Database}) {
    this.updates = new UpdateRelay(ctx);
    this.phone = new PhoneRelay(ctx,env?.DB);
  }

  // A watcher can only receive this fixed signal. Never relay Mac frames,
  // revision numbers, identifiers or report data to the browser socket.
  private invalidate(unlinked = false) {
    for (const socket of this.ctx.getWebSockets("watch")) {
      try {
        if (socket.deserializeAttachment() > Date.now()) socket.send("changed");
        else { socket.close(1000); continue; }
        if (unlinked) socket.close(1000);
      } catch { /* Already disconnected. */ }
    }
  }

  private active() {
    return this.ctx.getWebSockets("dashboard").find(s => s.readyState === WebSocket.OPEN);
  }

  // The Mac has one WAL reader. Serialize distinct in-flight analytics
  // reads so parallel panels cannot cause a spurious offline response.
  private sendNext(socket: WebSocket) {
    for (const [id, read] of this.pending) {
      if (read.socket !== socket) continue;
      if (read.sent) return;
      try {
        const { offset, analytics, night } = read;
        read.sent = true;
        const overviewOnly = socket.deserializeAttachment() === "overview-only";
        socket.send(JSON.stringify({ id, offset, analytics, night: overviewOnly ? undefined : night }));
      } catch { this.disconnect(socket); }
      return;
    }
  }

  private finish(id: string, state = "offline", report?: unknown, advance = true) {
    const read = this.pending.get(id);
    if (!read) return;
    clearTimeout(read.timer);
    this.pending.delete(id);
    for (const resolve of read.waiters) resolve(Response.json({ state, report }, { headers }));
    if (advance && read.sent) this.sendNext(read.socket);
  }

  private disconnect(socket: WebSocket) {
    for (const [id, read] of this.pending) if (read.socket === socket) this.finish(id, "offline", undefined, false);
    try { socket.close(1000, "disconnected"); } catch { /* already closed */ }
  }

  webSocketClose(socket: WebSocket, code: number) {
    if (this.ctx.getTags(socket).includes("import")) return this.phone.imports.close(socket,code);
    if (this.ctx.getTags(socket).includes("phone")) return this.phone.disconnect(socket);
    if (this.ctx.getTags(socket).includes("dashboard")) {
      console.info("dashboard socket closed", code);
      const current = this.active();
      if (!current || current === socket) this.invalidate();
    }
    this.disconnect(socket);
  }

  webSocketError(socket: WebSocket) {
    if (this.ctx.getTags(socket).includes("import")) return this.phone.imports.close(socket,1006);
    if (this.ctx.getTags(socket).includes("phone")) return this.phone.disconnect(socket);
    if (this.ctx.getTags(socket).includes("dashboard")) this.invalidate();
    this.disconnect(socket);
  }

  webSocketMessage(socket: WebSocket, data: string | ArrayBuffer) {
    const tags = this.ctx.getTags(socket);
    if (tags.includes("watch")) return socket.close(1008, "read only");
    if (tags.includes("import")) return this.phone.imports.message(socket,data);
    if (tags.includes("phone")) return this.phone.message(socket, data);
    if (tags.includes("updates")) return this.updates.message(socket, data);
    if (typeof data !== "string" || data.length > 8_000_000) return;
    try {
      if (data === '{"type":"changed"}' && socket === this.active()) return this.invalidate();
      const { id, state, report } = JSON.parse(data);
      const read = this.pending.get(id);
      if (!read || !read.sent || read.socket !== socket) return;
      if (state === "paused") return this.finish(id, state);
      if (state !== "online") return this.finish(id);
      if (read.analytics) {
        if (data.length <= 2_000_000 && isAnalyticsReport(read.analytics, report)) this.finish(id, state, report);
        else this.finish(id);
        return;
      }
      // 0.2.1 understands only {id,offset} and rejects a night selector.
      // Store just that capability on the socket across hibernation.
      const legacy = projectLegacyOverview(report);
      if (legacy) {
        socket.serializeAttachment("overview-only");
        if (read.night) legacy.sleep_night = null;
        return this.finish(id, state, redactLegacyLabels(legacy));
      }
      const validate = read.night === "trends" ? isSleepTrends : read.night ? isNightReport : isDashboardReport;
      if (validate(report)) this.finish(id, state, redactLegacyLabels(report));
      else this.finish(id);
    } catch { /* Never log frames. */ }
  }

  async fetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    if (path.startsWith("/updates/")) return this.updates.fetch(request);
    if (path.startsWith("/phone/")) return this.phone.fetch(request);
    if (path === "/watch" && request.headers.get("Upgrade") === "websocket") {
      const expires = Date.parse(request.headers.get("X-Dashboard-Expires") ?? "");
      if (!(expires > Date.now())) return new Response(null, { status: 401 });
      const [client, watcher] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(watcher, ["watch"]);
      watcher.serializeAttachment(expires);
      return new Response(null, { status: 101, webSocket: client, headers });
    }
    if (path === "/reauthorize") {
      this.invalidate();
      return new Response(null, { status: 204 });
    }
    if (path === "/unlinked") {
      this.invalidate(true);
      for (const old of this.ctx.getWebSockets("dashboard")) this.disconnect(old);
      return new Response(null, { status: 204 });
    }
    if (path === "/connect" && request.headers.get("Upgrade") === "websocket") {
      const [client, mac] = Object.values(new WebSocketPair());
      for (const old of this.ctx.getWebSockets("dashboard")) this.disconnect(old);
      this.ctx.acceptWebSocket(mac, ["dashboard"]);
      // Older Macs deny unknown fields and would disconnect on a v2 selector.
      if (request.headers.get("X-Analytics-Version") === "2") mac.serializeAttachment("analytics-v2");
      this.invalidate();
      return new Response(null, { status: 101, webSocket: client, headers: {
        ...headers, "X-Analytics-Units": "1", "X-Analytics-Canonical": "1",
      } });
    }
    const mac = this.active();
    if (path !== "/read" || !mac) return offline();
    const offset = Number(request.headers.get("X-Dashboard-Offset"));
    if (!Number.isInteger(offset) || offset < -720 || offset > 840) return offline();
    const night = request.headers.get("X-Dashboard-Night") ?? undefined;
    const raw = request.headers.get(analyticsHeader);
    // Negotiate only the initial read. Old browsers and old Macs both
    // retain the original report, with no extra round trip on reconnect.
    const prefer = !night && request.headers.get("X-Dashboard-Prefer") === "analytics-v2"
      && mac.deserializeAttachment() === "analytics-v2";
    const analytics: Selector | undefined = raw !== null ? parseSelector(raw) : prefer ? { kind: "overview" } : undefined;
    if (raw !== null && (!analytics || night !== undefined || mac.deserializeAttachment() !== "analytics-v2")) return offline();
    const key = JSON.stringify([offset, night, analytics]);
    const reads = [...this.pending.values()];
    if (reads.reduce((n, r) => n + r.waiters.length, 0) >= 8) return offline();
    const existing = reads.find(r => r.socket === mac && r.key === key);
    if (existing) return new Promise(resolve => existing.waiters.push(resolve));

    const id = crypto.randomUUID();
    return new Promise(resolve => {
      const timer = setTimeout(() => {
        console.info("dashboard read deadline");
        this.finish(id);
      }, analytics ? 6_000 : READ_MS);
      this.pending.set(id, { socket: mac, key, offset, sent: false, night, analytics, timer, waiters: [resolve] });
      this.sendNext(mac);
    });
  }
}
