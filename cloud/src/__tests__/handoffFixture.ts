// Loopback Worker for the RC handoff probe. Only Google's identity is simulated.
import { buildSync } from "esbuild";
import { createApp } from "../app";
import { createTestD1, makeEnv, makeOAuthClient, OWNER_IDENTITY, signInWeb } from "./testHelpers";

const script = buildSync({
  entryPoints: ["src/index.ts"], bundle: true, write: false, format: "esm", target: "es2022",
}).outputFiles[0].text;
const fixture = await createTestD1(script, {
  PUBLIC_URL: "http://127.0.0.1",
  GOOGLE_OAUTH_CLIENT_ID: "synthetic",
  GOOGLE_OAUTH_CLIENT_SECRET: "synthetic",
});
try {
  const app = createApp({ oauthClient: makeOAuthClient(OWNER_IDENTITY) });
  const web = await signInWeb(app, makeEnv(fixture.db));
  if (!web.sessionCookieHeader || process.stdout.isTTY) throw Error("Expected a private fixture pipe");
  const { origin } = await fixture.mf.ready;
  process.stdout.write(JSON.stringify({ origin, cookie: web.sessionCookieHeader }) + "\n");
  await new Promise<void>(resolve => process.stdin.resume().once("end", resolve));
} finally {
  await fixture.dispose();
}
