// Synthetic peer for the Rust benchmark. All requests run inside Miniflare.
// The pipes carry the original WebSocket frames and encrypted HTTP bodies.
import { buildSync } from "esbuild";
import { createInterface } from "node:readline";
import { createApp } from "../app";
import { sha256Hex } from "../crypto";
import { createTestD1, linkPrimaryVault, makeEnv, makeOAuthClient, makeSealedEnrollment,
  OWNER_IDENTITY, signInMobile, signInWeb } from "./testHelpers";

const input = createInterface({ input: process.stdin })[Symbol.asyncIterator]();
const origin = "https://app.hearthfit.app";
const api = origin + "/api/v1/";
const script = buildSync({ entryPoints: ["src/index.ts"], bundle: true, write: false,
  format: "esm", target: "es2022" }).outputFiles[0].text;
const fixture = await createTestD1(script);
try {
  const { credential, vaultKey, phoneKey } = JSON.parse((await input.next()).value!);
  const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
  const env = makeEnv(fixture.db);
  const login = await signInWeb(app, env);
  const vault = await linkPrimaryVault(app, env, login.sessionCookieValue!, { pubkey: vaultKey });
  const mac = { authorization: "Bearer " + vault.vaultToken };
  const phone = await signInMobile(app, env, { platform: "ios", deviceId: "fixture" });
  const request = await app.request(api + "devices/approval-requests", {
    method: "POST", headers: { authorization: "Bearer " + phone.sessionToken, "content-type": "application/json" },
    body: JSON.stringify({ vault_id: vault.vaultId, device_id: "fixture", ecosystem: "ios",
      display_name: "Phone", device_pubkey_x25519: phoneKey }),
  }, env);
  if (request.status !== 201) throw Error("Synthetic approval request failed");
  const grant = (await request.json() as { request_id: string }).request_id;
  const approved = await app.request(api + "vaults/self/approval-requests/" + grant + "/approve", {
    method: "POST", headers: { ...mac, "content-type": "application/json" },
    body: JSON.stringify({ approved_by: "vault", relay_bearer_hash: await sha256Hex(credential),
      sealed_enrollment: makeSealedEnrollment(vaultKey) }),
  }, env);
  if (!approved.ok) throw Error("Synthetic enrollment failed");
  const connection = await fixture.mf.dispatchFetch(api + "vaults/self/phone",
    { headers: { ...mac, Upgrade: "websocket" } });
  const socket = connection.webSocket!;
  socket.accept();
  socket.addEventListener("message", async event => {
    process.stdout.write(String(event.data) + "\n");
    socket.send((await input.next()).value!);
  });
  process.stdout.write("ready\n");
  for (;;) {
    const { done, value } = await input.next();
    if (done) break;
    const response = await fixture.mf.dispatchFetch(origin + "/phone" + value,
      { headers: { authorization: "Bearer " + credential } });
    if (response.status !== 200) throw Error("Relay returned " + response.status);
    process.stdout.write(await response.text() + "\n");
  }
  socket.close();
} finally {
  await fixture.dispose();
}
