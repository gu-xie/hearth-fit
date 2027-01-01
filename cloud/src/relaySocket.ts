// Only the runtime owns an idle socket. Request handlers and their timers
// keep an object awake while it has work, but an idle Mac must not do so.
export function activeSocket(ctx: DurableObjectState, tag: string) {
  return ctx.getWebSockets(tag).find(ws => ws.readyState === WebSocket.OPEN);
}

export function replaceSocket(ctx: DurableObjectState, tag: string) {
  const [client, mac] = Object.values(new WebSocketPair());
  for (const old of ctx.getWebSockets(tag)) {
    try { old.close(1000, "replaced"); } catch { /* already closed */ }
  }
  ctx.acceptWebSocket(mac, [tag]);
  return new Response(null, {status:101, webSocket:client});
}

export async function connectRelay(ns: DurableObjectNamespace, tag: "phone" | "updates", digest: string) {
  try {
    return await ns.get(ns.idFromName(tag + ":" + digest)).fetch("https://internal/" + tag + "/connect", {
      headers: { Upgrade: "websocket" },
    });
  } catch {
    return new Response(null, {status:503});
  }
}
