import { closeOutcome, Transfers, type Activity, type End, type Owner } from "./transfers";
import { parseProgress } from "./progress";

// One hibernatable, write-only progress stream per phone import. The Mac
// socket is independent. Never forward counters or phone identities to it.
type Stream = Owner & { started: boolean; ended?: boolean };

export class ImportSocket {
  constructor(private ctx: DurableObjectState, private db?: D1Database) {}

  // Preserve event order across asynchronous D1 writes, including close
  // immediately after the final report. No lock on the encrypted relay.
  private writes = Promise.resolve();
  private enqueue<T>(work: () => Promise<T>) {
    const result = this.writes.then(work);
    this.writes = result.then(() => {}, () => {});
    return result;
  }

  open(owner: Omit<Owner, "run">) {
    if (!this.db) return new Response(null, {status:503});
    return this.enqueue(async () => {
      for (const old of this.ctx.getWebSockets("import")) {
        const previous = old.deserializeAttachment() as Stream;
        if (previous.enrollment !== owner.enrollment || old.readyState !== WebSocket.OPEN) continue;
        old.serializeAttachment({...previous, ended:true});
        await this.end(previous, "superseded");
        old.close(4002, "superseded");
      }
      const [client, socket] = Object.values(new WebSocketPair());
      this.ctx.acceptWebSocket(socket, ["import"]);
      socket.serializeAttachment({...owner, run:crypto.randomUUID(), started:false});
      return new Response(null, {status:101, webSocket:client});
    });
  }

  private end(owner: Stream, reason: End) {
    if (owner.started) return new Transfers(this.db!).end(owner.enrollment, owner.run, reason);
  }

  close(socket: WebSocket, code: number) {
    return this.enqueue(async () => {
      const owner = socket.deserializeAttachment() as Stream;
      await this.end(owner, closeOutcome(code));
    });
  }

  message(socket: WebSocket, data: string | ArrayBuffer) {
    return this.enqueue(async () => {
      const owner = socket.deserializeAttachment() as Stream;
      if (owner.ended) return;
      const p = typeof data === "string" ? parseProgress(data) : undefined;
      if (!p) {
        socket.serializeAttachment({...owner, ended:true});
        await this.end(owner, {error:"invalid_report"});
        socket.close(1008, "invalid progress");
        return;
      }
      const accepted = await new Transfers(this.db!).report(owner,p,owner.run,!owner.started);
      if (!accepted) {
        socket.serializeAttachment({...owner, ended:true});
        await this.end(owner, "superseded");
        socket.close(4002, "superseded");
        return;
      }
      socket.serializeAttachment({...owner, started:true, ended:p.finished});
      if (p.finished) socket.close(1000, "completed");
    }).catch(async () => {
      try { await this.end(socket.deserializeAttachment() as Stream, {error:"storage_error"}); }
      finally { socket.close(1011, "unavailable"); }
    });
  }

  activity(): Promise<Activity[]> {
    return this.enqueue(async () => this.ctx.getWebSockets("import")
      .filter(s => s.readyState === WebSocket.OPEN)
      .map(s => s.deserializeAttachment() as Stream)
      .filter(s => s.started && !s.ended)
      .map(({enrollment,route,run}) => ({enrollment,route,run})));
  }
}
