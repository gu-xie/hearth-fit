// Local synthetic preview only. Never included by the Worker.
import { createServer } from "node:http";
import { assets } from "./assets.mjs";
import { fixture } from "./fixture.mjs";

const server = createServer(async (req,res)=>{
  const {OVERVIEW_JS,OVERVIEW_CSS,THEME_INIT_JS,buildAccountThemeCss,STRICT_CSP}=await assets();
  const routes = {
    "/":["text/html",`<!doctype html><html lang="en"><head><meta charset="utf-8">
      <meta name="viewport" content="width=device-width,initial-scale=1">
      <title>Hearth Fit · Synthetic analytics</title><script src="/theme.js"></script>
      <link rel="stylesheet" href="/app.css"></head><body><div id="app"></div>
      <script src="/app.js"></script></body></html>`],
    "/theme.js":["text/javascript",THEME_INIT_JS],
    "/app.css":["text/css",buildAccountThemeCss()+"body{margin:0}"+OVERVIEW_CSS],
    "/app.js":["text/javascript",OVERVIEW_JS+"\nmountAnalyticsOverview(document.querySelector('#app'),("+fixture.toString()+")());"],
  };
  const [type,body]=routes[req.url] || ["text/plain",""];
  res.writeHead(body?200:404,{"Content-Type":type+"; charset=utf-8","Content-Security-Policy":STRICT_CSP,"Cache-Control":"no-store"});
  res.end(body);
});
server.listen(41947,"127.0.0.1",()=>console.log("Synthetic preview on port 41947"));
