import { UpdateRelay } from "./updateRelay";
import { PhoneRelay } from "./phoneRelay";
import { isDashboardReport, isNightReport, isSleepTrends } from "./dashboardReport";
import { STRICT_CSP } from "./security";

const headers = { "Cache-Control": "no-store", "Content-Security-Policy": STRICT_CSP };
const offline = () => Response.json({ state: "offline" }, { headers });

// One live Mac per vault. Only in-flight resolvers live here. Never use storage,
// replay a response, or forward a browser request/header to the Mac.
export class DashboardRelay {
  private updates?: UpdateRelay;
  private phone?: PhoneRelay;
  private mac?: WebSocket;
  private pending = new Map<string, { finish: (response: Response) => void; validate: typeof isDashboardReport }>();

  private disconnect(socket: WebSocket) {
    if (this.mac !== socket) return;
    this.mac = undefined;
    for (const { finish } of this.pending.values()) finish(offline());
    try { socket.close(); } catch { /* already disconnected */ }
  }

  private connect() {
    const [client, mac] = Object.values(new WebSocketPair());
    if (this.mac) this.disconnect(this.mac);
    this.mac = mac;
    mac.accept();
    mac.addEventListener("close", () => this.disconnect(mac));
    mac.addEventListener("error", () => this.disconnect(mac));
    mac.addEventListener("message", ({ data }) => {
      if (this.mac !== mac || typeof data !== "string" || data.length > 8_000_000) return;
      try {
        const { id, state, report } = JSON.parse(data);
        const pending = this.pending.get(id);
        if (!pending) return;
        const { finish, validate } = pending;
        if (state === "paused") finish(Response.json({ state }, { headers }));
        else if (state === "online" && validate(report)) {
          finish(Response.json({ state, report }, { headers }));
        } else finish(offline());
      } catch { /* Ignore malformed frames without logging payloads. */ }
    });
    return new Response(null, { status: 101, webSocket: client, headers });
  }

  async fetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    if (path.startsWith("/updates/")) return (this.updates ??= new UpdateRelay()).fetch(request);
    if (path.startsWith("/phone/")) return (this.phone ??= new PhoneRelay()).fetch(request);
    if (path === "/connect" && request.headers.get("Upgrade") === "websocket") return this.connect();
    const mac = this.mac;
    if (path !== "/read" || !mac || this.pending.size >= 8) return offline();
    const offset = Number(request.headers.get("X-Dashboard-Offset"));
    if (!Number.isInteger(offset) || offset < -720 || offset > 840) return offline();
    const night = request.headers.get("X-Dashboard-Night") ?? undefined;
    const id = crypto.randomUUID();
    return new Promise((resolve) => {
      const timeout = setTimeout(() => this.pending.get(id)?.finish(offline()), 6000);
      const validate = night === "trends" ? isSleepTrends : night ? isNightReport : isDashboardReport;
      this.pending.set(id, { validate, finish: response => {
        clearTimeout(timeout);
        this.pending.delete(id);
        resolve(response);
      }});
      try { mac.send(JSON.stringify({ id, offset, night })); }
      catch { this.disconnect(mac); }
    });
  }
}
