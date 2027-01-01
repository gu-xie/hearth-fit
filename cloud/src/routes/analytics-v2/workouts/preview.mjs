// Loopback-only, standalone synthetic preview with the account CSP and palette.
import { createServer } from "node:http";
import { buildSync } from "esbuild";
import { fileURLToPath } from "node:url";
import { fixtures } from "./fixtures.mjs";

export function assets() {
  const result=buildSync({
    absWorkingDir:fileURLToPath(new URL(".",import.meta.url)),bundle:true,write:false,platform:"node",
    stdin:{contents:'export * from "./index"; export * from "../../../themeTokens"; export * from "../../../security";',resolveDir:fileURLToPath(new URL(".",import.meta.url))}
  });
  const mod={exports:{}};
  new Function("module",result.outputFiles[0].text)(mod);
  return mod.exports;
}
if (process.argv[1]===fileURLToPath(import.meta.url)) {
  const {STRICT_CSP,WORKOUTS_JS,WORKOUTS_CSS,buildAccountThemeCss}=assets();
  const files={
    "/":["text/html",`<!DOCTYPE html><html lang="en" data-theme="dark"><meta charset="utf-8">
      <meta name="viewport" content="width=device-width, initial-scale=1"><title>Workouts · Synthetic</title>
      <link rel="stylesheet" href="/preview.css"><main></main><script src="/preview.js"></script></html>`],
    "/preview.css":["text/css",buildAccountThemeCss()+"body{margin:0;background:var(--bg)}"+WORKOUTS_CSS],
    "/preview.js":["text/javascript",WORKOUTS_JS+"\n"+fixtures.toString()+`
      const sample=fixtures(), read=()=>Object.fromEntries(new URLSearchParams(location.hash.slice(1)));
      const api=workoutAnalytics.mount(document.querySelector("main"),{...sample,state:read(),
        onState:state=>history.pushState(null,"","#"+new URLSearchParams(state))});
      addEventListener("popstate",()=>api.update(read()));`]
  };
  createServer((req,res)=>{
    const file=files[req.url];
    if (!file) return res.writeHead(404).end();
    res.writeHead(200,{"Content-Type":file[0]+";charset=utf-8","Content-Security-Policy":STRICT_CSP,"Cache-Control":"no-store"});
    res.end(file[1]);
  }).listen(5147,"127.0.0.1");
}
