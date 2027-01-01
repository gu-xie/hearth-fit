export const HEALTH_V2_CSS = `
.ov-slot.hv-sleep.wide { max-width:none; }
.hv {
  --hv-0:var(--accent); --hv-1:#8ab8ff; --hv-2:#7adff1; --hv-3:#bca7ff; --hv-4:#d7a7ff;
  --hv-5:var(--success); --hv-6:#ffb67e; --hv-7:#ff9dcc; --hv-8:#f6c567; --hv-9:#b9e48c;
  color:var(--text); font-size:13px; line-height:1.45; font-variant-numeric:tabular-nums;
}
:root[data-theme=light] .hv {
  --hv-1:#2155a0; --hv-2:#006379; --hv-3:#5d4197; --hv-4:#79379a;
  --hv-6:#903f08; --hv-7:#a02960; --hv-8:#854d08; --hv-9:#3a6412;
}
@media(prefers-color-scheme:light) {
  :root:not([data-theme]) .hv {
    --hv-1:#2155a0; --hv-2:#006379; --hv-3:#5d4197; --hv-4:#79379a;
    --hv-6:#903f08; --hv-7:#a02960; --hv-8:#854d08; --hv-9:#3a6412;
  }
}
.hv *, .hv, .hv-snapshot { box-sizing:border-box; min-width:0; }
.hv, .hv-stack, .hv-grid, .hv-kpis { display:grid; gap:16px; align-items:start; grid-template-columns:minmax(0,1fr); }
.hv-grid { grid-template-columns:repeat(2,minmax(0,1fr)); }
.hv-progress { grid-template-columns:1.45fr 1fr; }
.hv-kpis { grid-template-columns:repeat(4,minmax(0,1fr)); gap:12px; }
.hv-head,.hv-actions,.hv-row,.hv-legend,.hv-toggle,.hv-legend span,.hv-list button {
  display:flex; align-items:center; flex-wrap:wrap; gap:8px;
}
.hv-head,.hv-row,.hv-list button { justify-content:space-between; }
.hv > .hv-head { margin-bottom:10px; }
.hv h2, .hv h3, .hv p { margin:0; overflow-wrap:anywhere; }
.hv h2 { font-size:22px; letter-spacing:-.035em; }
.hv h3 { font-size:15px; letter-spacing:-.018em; }
.hv-note,.hv-legend,.hv-reading,.hv-empty { color:var(--muted); font-size:12px; }
.hv .hv-note { margin-top:2px; }
.hv-card, .hv-skeleton {
  border:1px solid var(--border); border-radius:12px; padding:18px 20px;
  background:var(--surface); overflow-wrap:anywhere; display:grid; gap:12px; grid-template-columns:minmax(0,1fr);
}
.hv-kpis .hv-card { gap:2px; padding:16px; height:100%; }
.hv-kicker, .hv-axis, .hv-ticks, .hv-reading { font-family:ui-monospace,monospace; color:var(--muted); }
.hv-kicker { text-transform:uppercase; letter-spacing:.09em; font-size:11px; font-weight:600; }
.hv-stat { font-size:clamp(19px,2vw,26px); letter-spacing:-.04em; line-height:1.25; }
.hv button,.hv select,.hv-toggle,.hv-signin {
  border-radius:8px; background:var(--surface); border:1px solid var(--border); color:var(--text);
  padding:7px 10px; font:inherit; font-weight:550; font-size:12px; max-width:100%; cursor:pointer;
}
.hv button { display:inline-flex; align-items:center; gap:6px; }
.hv button:hover,.hv select:hover { border-color:var(--accent); }
.hv button:disabled { opacity:.6; cursor:default; }
.hv button[aria-pressed=true],.hv button.hv-primary,.hv .hv-signin { color:var(--on-accent); background:var(--accent); }
.hv .hv-signin { justify-self:start; text-decoration:none; }
.hv button.hv-revoke { color:var(--danger); }
.hv button:focus-visible,.hv select:focus-visible,.hv [tabindex]:focus-visible,.hv a:focus-visible {
  outline:2px solid var(--accent); outline-offset:2px;
}
.hv-toggle { gap:2px; padding:2px; cursor:default; }
.hv-toggle button { border:0; border-radius:6px; padding:5px 9px; color:var(--muted); }
.hv-toggle button:hover { background:var(--raised); }
.hv-legend { gap:8px 12px; }
.hv-legend button { border-radius:20px; padding:4px 8px; background:var(--bg); color:var(--muted); }
.hv-legend button[aria-pressed=true] { background:var(--raised); color:var(--text); border-color:var(--accent); }
.hv-legend span { gap:5px; }
.hv-chart { display:grid; grid-template-columns:auto 1fr; gap:8px; margin:8px 4px 0 0; }
.hv-plot { height:166px; touch-action:pan-y; cursor:crosshair; }
.hv > .hv-card .hv-plot { height:210px; }
.hv-plot svg { width:100%; height:100%; overflow:visible; display:block; }
.hv-axis, .hv-ticks { display:flex; justify-content:space-between; font-size:11px; }
.hv-axis { flex-direction:column; text-align:right; line-height:1; margin:-5px 0; }
.hv-ticks { grid-column:2; white-space:nowrap; }
.hv-reading { font-size:11px; font-variant-numeric:tabular-nums; overflow-wrap:anywhere; }
.hv-empty { padding:36px 8px; text-align:center; }
.hv-list { display:grid; gap:6px; max-height:480px; overflow:auto; padding:4px; }
.hv-list button { width:100%; text-align:left; }
.hv-list button > :last-child { text-align:right; }
.hv-record { color:var(--hv-8); }
.hv-scroll { overflow:auto; padding:4px; }
.hv-heat { display:grid; grid-template-columns:auto minmax(0,1fr); gap:8px; }
.hv-calendar { min-width:636px; display:grid; grid-auto-flow:column; grid-template-rows:repeat(7,16px); gap:3px; cursor:pointer; }
.hv-weekdays { font:11px/16px ui-monospace,monospace; display:grid; gap:3px; padding:4px 0; color:var(--muted); }
.hv-calendar i { border-radius:3px; background:var(--raised); }
.hv-calendar .hv-level-1 { background:color-mix(in srgb,var(--accent) 32%,var(--surface)); }
.hv-calendar .hv-level-2 { background:color-mix(in srgb,var(--accent) 54%,var(--surface)); }
.hv-calendar .hv-level-3 { background:color-mix(in srgb,var(--accent) 76%,var(--surface)); }
.hv-calendar .hv-level-4 { background:var(--accent); }
.hv-current { outline:2px solid var(--text); }
.hv table { width:100%; text-align:left; border-collapse:collapse; white-space:nowrap; }
.hv td,.hv th,.hv-row { padding:9px 6px; border-bottom:1px solid var(--border); }
.hv th { color:var(--muted); }
.hv-info,.hv-snapshot {
  padding:10px 14px; background:var(--raised); border:1px solid var(--border);
  border-radius:8px; color:var(--text); font-size:13px;
}
.hv-snapshot { display:inline-flex; font-size:12px; padding:6px 10px; }
.hv-snapshot.hv-stale { border:2px solid var(--muted); font-weight:700; }
.hv-skeleton { height:110px; }
.hv-grid .hv-skeleton { height:260px; }
@media(prefers-reduced-motion:no-preference) {
  .hv-skeleton { animation:hv-loading 1.6s ease-in-out infinite alternate; }
  @keyframes hv-loading { to { background:var(--raised); } }
}
@media(max-width:979px) {
  .hv-grid { grid-template-columns:minmax(0,1fr); }
  .hv-kpis { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .hv-card { padding:16px; }
  .hv button { min-height:36px; }
}
@media(max-width:600px) {
  .hv-legend { gap:6px; }
  .hv-card, .hv-kpis .hv-card { padding:12px; }
  .hv > .hv-card .hv-plot { height:162px; }
  .hv-ticks span:nth-child(even):not(:last-child) { display:none; }
  .hv-legend button { padding:4px 7px; }
  .hv-toggle button { padding:5px 7px; }
  .hv h2 { font-size:20px; }
  .hv thead { position:absolute; width:1px; height:1px; overflow:hidden; clip-path:inset(50%); }
  .hv tbody tr {
    display:grid; grid-template-columns:auto 1fr auto; align-items:center;
    border-bottom:1px solid var(--border); gap:4px 10px; padding:10px 0;
  }
  .hv tbody td { padding:0; border:0; white-space:normal; }
  .hv td:first-child,.hv td:nth-child(2) { font-weight:650; }
  .hv td:nth-child(3),.hv td:nth-child(4) { grid-row:2; color:var(--muted); font-size:12px; }
  .hv td:last-child { grid-column:3; grid-row:1/3; }
  .hv td button { padding:6px; }
}
`;
