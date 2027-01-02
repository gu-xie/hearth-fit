export const ACCOUNT_JS = `
  function snapshotChip(synced) {
    const chip=div("hv-snapshot");
    chip.setAttribute("role","status");
    function tick() {
      const elapsed=Math.max(0,Date.now()-synced);
      const minutes=Math.floor(elapsed/minute);
      const age=minutes<1?"just now":minutes<60?minutes+"m ago":Math.floor(minutes/60)+"h ago";
      const stale=elapsed>day;
      chip.classList.toggle("hv-stale",stale);
      const message=(stale?"◷ ":"")+"Saved snapshot · "+age+(stale?" · Over 24 hours old":"");
      if(chip.textContent!==message) chip.textContent=message;
    }
    chip.title="Saved "+new Date(synced).toLocaleString();
    tick();
    const timer=setInterval(tick,10000);
    return {chip,dispose:()=>clearInterval(timer)};
  }

  // Use the account script's scoped IndexedDB store, cross-tab channel and
  // logout. The caller passes one complete, allowlisted projection, never the
  // fetch envelope, session, search text or partially assembled page.
  function createSession(root, reset, banner) {
    let scope, last, expiry, badge, stopped=false, generation=0;
    function publish(offline) {
      badge?.dispose();
      badge=offline && last && banner ? snapshotChip(last.synced) : undefined;
      if(banner) banner.replaceChildren(...(badge?[badge.chip]:[]));
      if(last) return {report:last.report,synced:last.synced,offline};
    }
    function dispose(leaving) {
      stopped=true;
      generation++;
      clearTimeout(expiry);
      authEvents?.removeEventListener("message",receive);
      window.removeEventListener("pagehide",dispose);
      last=scope=undefined;
      publish(false);
      reset(leaving===true);
      root.replaceChildren();
    }
    function clear() {
      if(stopped) return;
      dispose(true);
      render(root,{}, {view:"signedOut"},{});
    }
    function receive(e) {
      if(e.data==="sign-out") clear();
    }
    authEvents?.addEventListener("message",receive);
    window.addEventListener("pagehide",dispose,{once:true});
    async function end() {
      if(stopped) return;
      clear();
      authEvents?.postMessage("sign-out");
      await snapshot();
    }
    async function leave() {
      clear();
      try {
        // POST /logout deletes the current session and expires its cookie.
        await signOutBrowser();
      } catch {
        root.replaceChildren(div("hv",div("hv-card",node("p","","View cleared. Reconnect to finish signing out."),
          button("Retry sign-out",leave))));
      }
    }
    async function update(response,report,unchanged=false) {
      if(stopped) return;
      const token=++generation;
      const current=()=>!stopped && token===generation;
      const data=response?.data;
      if([401,403].includes(response?.status) || data?.code==="session_ended" ||
        ["signed-out","session-ended","unlinked","revoked"].includes(data?.state) ||
        (scope && response?.scope && response.scope!==scope)) {
        await end();
        return;
      }
      if(response?.scope && response.expires) {
        scope=response.scope;
        const expires=Date.parse(response.expires);
        clearTimeout(expiry);
        const check=()=>{
          const left=expires-Date.now();
          if(!Number.isFinite(left) || left<=0) return end();
          expiry=setTimeout(check,Math.min(day,left));
        };
        if(!(expires>Date.now())) {await end();return;}
        check();
      }
      // An online launch can reuse the existing complete snapshot only
      // after the authenticated overview confirms its scope and revision.
      if(!last && !report && scope && response?.scope===scope && response.ok &&
          data?.state==="online" && data.report?.canonical?.version===1) {
        const saved=await snapshot(scope,undefined,current);
        if(!current()) return;
        if(saved?.report?.canonical?.version===1 && saved.report.vault_revision===data.report.vault_revision &&
           saved.report.snapshot_at===saved.synced && Number.isFinite(saved.synced)) {
          last=saved;
          return publish(false);
        }
      }
      if(unchanged && last && response?.ok && data?.state==="online" && response.scope===scope)
        return publish(false);
      if(response?.ok && data?.state==="online" && report && Number.isFinite(report.snapshot_at)) {
        const candidate={synced:report.snapshot_at,report};
        last=candidate;
        if(scope && response.scope===scope) await snapshot(scope,candidate,current);
        if(current()) return publish(false);
        return;
      }
      // A network failure by itself never authenticates a reload.
      if(!last && scope && response?.scope===scope && (
        (response.ok && ["offline","paused"].includes(data?.state)) || [502,503,504].includes(response.status))) {
        const saved=await snapshot(scope,undefined,current);
        if(!current()) return;
        if(saved?.report?.snapshot_at===saved?.synced && Number.isFinite(saved?.synced)) last=saved;
      }
      return publish(true);
    }
    return {update,leave,end,dispose,get stopped(){return stopped;}};
  }

  function account(page,m,s,a) {
    page.append(head("Account & Vault","Read-only health data · Manage access on this browser"));
    const saved=m.offline && Number.isFinite(m.snapshot_at)?snapshotChip(m.snapshot_at):null;
    const vault=card("Mac Vault & Offline Snapshot",m.version?"Vault "+m.version:"Mac vault",saved?.chip || (m.offline?"Offline":"Online · Synced"));
    const theme=(s.theme || window.hearthTheme?.get() || "system").toLowerCase();
    const row=(label,value)=>div("hv-row",node("span","hv-note",label),node("strong","",value));
    vault.append(row("Last snapshot",Number.isFinite(m.snapshot_at)?new Date(m.snapshot_at).toLocaleString():"—"),
      row("Connected sources",m.sources?.join(" · ") || "—"),
      row("Appearance",toggle("Appearance",["System","Light","Dark"],theme[0].toUpperCase()+theme.slice(1),v=>{
        window.hearthTheme?.set(v.toLowerCase());
        a.change({theme:v});
      })),note("This browser keeps your last snapshot so you can view it when your Mac vault is offline. Signing out, revoking access, unlinking the vault or ending the session clears it."));
    const manage=node("a","hv-signin","Manage linked devices and Vault");
    manage.href="/account";
    vault.append(manage);
    const access=card("Browser Access","Both actions clear this browser’s saved data and end its session. Other devices stay connected.");
    access.append(div("hv-actions",button("Sign out",()=>a.leave()),button("Revoke this browser",()=>a.leave(),null,"hv-revoke")));
    const privacy=card("What the web dashboard receives","");
    privacy.append(node("strong","","Shared over TLS"),note("Daily readiness, strain and sleep, workout summaries, effort, strength sets, heart rate during workouts, splits and privacy-trimmed routes. Cloudflare and the relay can read web summaries."),
      node("strong","","Kept out of web summaries"),note("Device IDs, source record keys, notes, feelings and soreness. Phone sync is end-to-end encrypted."));
    const keys=card("Keyboard Navigation","");
    for(const [key,label] of [["⌘ / Ctrl + K","Search"],["1 – 5","Date range"],["T","Toggle theme"],["← / →","Inspect chart"],["Enter","Open selection"],["Esc","Close panel"]])
      keys.append(row(label,key));
    page.append(div("hv-grid",div("hv-stack",vault,access),div("hv-stack",privacy,keys)));
    return saved?.dispose;
  }
  function signedOut(page) {
    const link=node("a","hv-signin","Continue with Google");
    link.href="/api/v1/auth/google/start";
    page.append(div("hv-card",node("h2","","Signed out"),note("Sign in to view your Mac vault."),link));
  }
  function loading(page) {
    page.setAttribute("role","status");
    page.setAttribute("aria-label","Loading analytics");
    page.append(div("hv-skeleton"),div("hv-kpis",...Array.from({length:4},()=>div("hv-skeleton"))),
      div("hv-grid",div("hv-skeleton"),div("hv-skeleton")));
  }
`;
