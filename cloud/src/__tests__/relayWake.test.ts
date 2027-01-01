import { expect, it, vi } from "vitest";
import { DashboardRelay } from "../dashboardRelay";

// Reconstruct the object between requests. Only sockets registered with
// acceptWebSocket and their attachments survive an idle eviction.
function runtime() {
  const sockets = new Map<WebSocket, string[]>();
  class Socket {
    readyState = 1;
    attachment: unknown;
    accept = vi.fn();
    addEventListener = vi.fn();
    send = vi.fn();
    close() { this.readyState = 3; }
    serializeAttachment(value: unknown) { this.attachment = structuredClone(value); }
    deserializeAttachment() { return structuredClone(this.attachment); }
  }
  vi.stubGlobal("WebSocket", { OPEN: 1 });
  vi.stubGlobal("WebSocketPair", class { 0 = new Socket(); 1 = new Socket(); });
  const NativeResponse = Response;
  vi.stubGlobal("Response", new Proxy(NativeResponse, {
    construct(target, args) {
      return args[1]?.status === 101 ? args[1] : Reflect.construct(target, args);
    },
  }));
  const ctx = {
    acceptWebSocket: (ws: WebSocket, tags: string[]) => sockets.set(ws, tags),
    getTags: (ws: WebSocket) => sockets.get(ws),
    getWebSockets: (tag: string) => [...sockets.keys()].filter(ws => sockets.get(ws)?.includes(tag)),
  } as unknown as DurableObjectState;
  const wake = () => new DashboardRelay(ctx);
  async function connect(tag: string) {
    await wake().fetch(new Request("https://internal/" + tag + "/connect", {headers:{Upgrade:"websocket"}}));
    const live = ctx.getWebSockets(tag).filter(ws => ws.readyState === WebSocket.OPEN);
    expect(live).toHaveLength(1);
    return live[0];
  }
  return {wake, connect};
}

it("routes concurrent replies after idle eviction and releases waiters on replacement", async () => {
  try {
    const {wake,connect} = runtime();
    const mac = await connect("phone");
    const relay = wake();
    const send = (id: string) => relay.fetch(new Request("https://internal/phone/send",
      {method:"POST",body:JSON.stringify({request_id:id})}));
    const a = send("a"), b = send("b");
    await vi.waitFor(() => expect(mac.send).toHaveBeenCalledTimes(2));
    relay.webSocketMessage(mac, JSON.stringify({type:"http_response",request_id:"b",status:413}));
    expect((await b).status).toBe(413);
    await relay.fetch(new Request("https://internal/phone/connect",{headers:{Upgrade:"websocket"}}));
    expect((await a).status).toBe(503);
  } finally { vi.unstubAllGlobals(); }
});

it("preserves a single-use updater offer through idle eviction", async () => {
  try {
    const {wake,connect} = runtime();
    const mac = await connect("updates");
    wake().webSocketMessage(mac, JSON.stringify({type:"update_status",channel:"stable",
      current_version:"0.2.1",available_version:"0.2.2"}));
    const status = await wake().fetch(new Request("https://internal/updates/status"));
    const {offer} = await status.json<{offer:string}>();
    expect(offer).toBeTruthy();
    const start = () => wake().fetch(new Request("https://internal/updates/start",
      {method:"POST",headers:{"If-Match":offer}}));
    expect((await start()).status).toBe(202);
    expect((await start()).status).toBe(409);
    expect(mac.send).toHaveBeenCalledTimes(1);
  } finally { vi.unstubAllGlobals(); }
});
