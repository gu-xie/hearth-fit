// Inherit the account theme tokens. Keep all component rules local to this mount.
export const OVERVIEW_CSS = `
.ov-root {
  --ov-gutter: 24px;
  --ov-rail: color-mix(in srgb,var(--surface) 50%,var(--bg));
  --ov-wash: color-mix(in srgb,var(--accent) 11%,var(--surface));
  --ov-line: color-mix(in srgb,var(--accent) 50%,var(--border));
  --ov-purple: light-dark(#5d37ad,#bea6ff);
  --ov-gold: light-dark(#854d08,#f6c567);
  --ov-mono: ui-monospace, "SFMono-Regular", Menlo, monospace;
  display:grid; grid-template-columns:216px minmax(0,1fr); width:100%; min-height:100dvh;
  background:var(--bg); color:var(--text); font:13px/1.5 Inter,-apple-system,BlinkMacSystemFont,"Helvetica Neue",Arial,sans-serif;
  font-variant-numeric:tabular-nums; text-align:left; overflow-wrap:anywhere;
}
.ov-root *, .ov-root *::before, .ov-root *::after { box-sizing:border-box; min-width:0 }
.ov-root :is(h1,h2,h3) { margin:0; color:var(--text); line-height:1.2; letter-spacing:-.03em }
.ov-root h1,.entry .ov-root h1 { font-size:22px; margin:0; line-height:1.2; letter-spacing:-.03em }
.ov-root h2 { font-size:20px }
.ov-root h3 { font-size:15px; font-weight:600 }
.ov-root :focus-visible { outline:2px solid var(--accent); outline-offset:2px; z-index:2 }
.ov-root [hidden] { display:none }
.ov-sr { position:absolute; width:1px; height:1px; clip-path:inset(50%); overflow:hidden }
.ov-btn,.ov-input {
  color:var(--text); font:inherit; font-size:12px; font-weight:500; border-radius:8px;
  border:1px solid var(--border); background:var(--surface); cursor:pointer; padding:4px 8px;
}
.ov-btn:disabled { cursor:default; color:var(--muted) }
.ov-btn:enabled:hover { background:var(--raised); border-color:var(--ov-line) }
.ov-btn[aria-pressed=true],.ov-btn[aria-current=page],.ov-selected {
  color:var(--accent); border-color:var(--ov-line); background:var(--ov-wash);
}
.ov-row,.ov-between,.ov-brand,.ov-top,.ov-crumbs { display:flex; align-items:center; gap:8px; flex-wrap:wrap }
.ov-between,.ov-top { justify-content:space-between }
.ov-push,.ov-controls { margin-left:auto }
.ov-sub,.ov-delta,.ov-read,.ov-hint,.ov-dates { color:var(--muted); font-size:12px }
.ov-sub { margin-top:3px }
.ov-kpi .ov-label { text-align:left }
.ov-label { display:block; font:600 11px/1.5 var(--ov-mono); color:var(--muted); text-transform:uppercase; letter-spacing:.065em }
.ov-nav {
  position:sticky; top:0; display:flex; flex-direction:column; height:100dvh; gap:2px;
  overflow:auto; background:var(--ov-rail); border-right:1px solid var(--border); padding:16px 12px;
}
.ov-nav .ov-btn { flex-shrink:0; display:flex; gap:10px; align-items:center; min-height:40px; text-align:left; padding:8px 10px; font-size:14px }
.ov-nav > .ov-btn:not([aria-current]):not(:hover),.ov-collapse,.ov-crumbs .ov-btn,.ov-dial {
  background:transparent; border-color:transparent; color:var(--muted);
}
.ov-brand { padding:0 8px 14px; font-size:16px; letter-spacing:-.03em }
.ov-brand svg { width:28px; height:28px; padding:4px; border:1px solid var(--ov-line); background:var(--ov-wash); color:var(--accent); border-radius:8px }
.ov-brand .ov-label { font-size:10px }
.ov-status { margin-top:auto; background:var(--surface); border:1px solid var(--border); border-radius:8px; padding:10px }
.ov-top { display:none; padding:10px 12px; background:var(--ov-rail); border-bottom:1px solid var(--border); font-size:16px }
.ov-ribbon,.ov-scope,.ov-history { border-bottom:1px solid var(--border); padding:10px var(--ov-gutter) }
.ov-ribbon { background:linear-gradient(120deg,var(--ov-wash),var(--surface) 60%); color:var(--muted) }
.ov-collapse { margin-left:auto }
.ov-compact:is(strong) { color:var(--text) }
.ov-today { display:grid; gap:18px; grid-template-columns:1.15fr auto 1fr; align-items:center; padding:8px 0 6px }
.ov-intro h2 { font-size:26px; letter-spacing:-.045em; margin:4px 0 6px }
.ov-intro .ov-sub { max-width:360px; font-size:13px }
.ov-rings,.ov-week,.ov-calendar,.ov-kpis,.ov-charts,.ov-filters { display:grid; gap:12px }
.ov-rings { grid-template-columns:repeat(3,1fr); gap:8px }
.ov-dial { display:grid; justify-items:center; gap:5px; font-size:11px; padding:4px 5px }
.ov-circle { width:88px; height:88px; display:grid; place-items:center }
.ov-circle > * { grid-area:1/1 }
.ov-readiness svg,.ov-up { color:var(--success) }
.ov-strain svg { color:var(--accent) }
.ov-sleep svg { color:var(--ov-purple) }
.ov-down { color:var(--ov-gold) }
.ov-circle strong { display:block; color:var(--text); font-size:16px; letter-spacing:-.04em; line-height:1.25 }
.ov-circle small { font-size:10px }
.ov-sleep strong { font-size:14px }
.ov-week,.ov-calendar { grid-template-columns:repeat(7,minmax(0,1fr)); gap:5px; text-align:center }
.ov-cell {
  display:grid; gap:1px; justify-items:center; padding:5px 1px; color:var(--muted);
  font-size:10px; background:var(--bg); --day-color:var(--border);
}
.ov-cell[data-kind=strength] { --day-color:var(--accent) }
.ov-cell[data-kind=cardio] { --day-color:var(--danger) }
.ov-cell[data-kind=mixed] { --day-color:var(--ov-purple) }
.ov-cell[data-kind=rest] { --day-color:var(--success) }
.ov-cell[data-kind=light] { --day-color:var(--ov-gold) }
.ov-cell[data-kind=planned] { --day-color:var(--muted) }
.ov-cell[aria-current=date] { border-color:var(--accent); box-shadow:inset 0 0 0 1px var(--ov-line) }
.ov-cell strong { font-size:13px; color:var(--text); line-height:1.25 }
.ov-line { height:4px; border-radius:3px; width:62%; background:var(--day-color) }
.ov-dim { border-style:dashed; background:transparent }
.ov-dim .ov-line { background:var(--border) }
.ov-next {
  margin-top:8px; padding:8px 12px; color:var(--text); font-size:12px;
  background:var(--bg); border:1px solid var(--border); border-left:3px solid var(--success); border-radius:8px;
}
.ov-next .ov-between { flex-wrap:nowrap }
.ov-tag { padding:2px 6px; border:1px solid var(--border); border-radius:4px; color:var(--muted); font:10px/1.4 var(--ov-mono); background:var(--raised) }
.ov-scope { position:sticky; top:0; z-index:4; background:var(--bg) }
.ov-scope > .ov-row { margin-top:8px }
.ov-crumbs { gap:2px; color:var(--muted) }
.ov-crumbs .ov-btn { font-size:13px; padding:4px 6px; border-radius:4px }
.ov-dates,.ov-read,.ov-history .ov-push,.ov-hint { font:11px/1.5 var(--ov-mono); color:var(--muted) }
.ov-segment { display:flex; background:var(--surface); border:1px solid var(--border); border-radius:8px; padding:2px }
.ov-segment .ov-btn { padding:4px 9px; font-weight:600; color:var(--muted); border:none; border-radius:6px }
.ov-theme { margin-top:10px }
.ov-nav .ov-theme .ov-btn { font-size:12px; padding:4px; min-height:30px; flex:1; justify-content:center }
.ov-segment .ov-btn[aria-pressed=true] { background:var(--accent); color:var(--on-accent) }
.ov-chip { display:inline-flex; gap:6px; align-items:center; padding:3px 8px; color:var(--muted); background:var(--bg); border-radius:20px }
.ov-swatch { width:10px; height:10px; border-radius:2px }
.ov-strength { background:var(--accent) }
.ov-cardio {
  background:repeating-linear-gradient(-45deg,transparent 0 4px,var(--danger) 4px 5.5px),
    color-mix(in srgb,var(--danger) 30%,var(--surface));
  border:1px solid var(--danger);
}
.ov-rest { background:radial-gradient(var(--success) 1px,transparent 1.5px) 0 0/5px 5px; border:1px solid var(--success) }
.ov-other,.ov-planned,.ov-missing { background:var(--muted) }
.ov-mixed { background:var(--ov-purple) }
.ov-light { background:var(--ov-gold) }
.ov-history { background:var(--surface); padding-top:6px }
.ov-history .ov-chip { padding:2px 5px; font-size:11px }
.ov-track { padding:7px 10px 18px; margin-top:5px; border:1px solid var(--border); border-radius:8px; background:var(--bg) }
.ov-history-plot,.ov-plot { display:flex; position:relative; touch-action:pan-y; user-select:none; cursor:crosshair; height:38px }
.ov-bar,.ov-density {
  position:relative; display:flex; justify-content:center; align-items:flex-end; flex:1 1 0;
  border:none; background:transparent; border-radius:2px; padding:0; cursor:crosshair;
}
.ov-density .ov-stack { opacity:.4 }
.ov-density:is(:hover,:focus) .ov-stack { opacity:1 }
.ov-year,.ov-x,.ov-tick { color:var(--muted); font:11px/1.3 var(--ov-mono); white-space:nowrap; position:absolute }
.ov-year { top:100%; left:0 }
.ov-window {
  position:absolute; height:100%; border:1px solid var(--accent); background:color-mix(in srgb,var(--accent) 16%,transparent);
  border-radius:3px; cursor:grab; pointer-events:none;
}
.ov-history-plot .ov-window { pointer-events:auto }
.ov-window.ov-drag::after { content:attr(data-range); position:absolute; bottom:100%; left:50%; transform:translateX(-50%); white-space:nowrap; padding:3px; background:var(--raised); border-radius:4px }
.ov-handle { position:absolute; height:100%; width:15px; border:0; padding:0; cursor:ew-resize; background:transparent }
.ov-from { right:100% }
.ov-to { left:100% }
.ov-handle::after { content:""; position:absolute; top:22%; height:56%; width:6px; background:var(--accent); border-radius:3px }
.ov-from::after { right:-2px }
.ov-to::after { left:-2px }
.ov-padded { padding:var(--ov-gutter) }
.ov-workspace { scroll-margin-top:var(--ov-scope-height,56px) }
.ov-page,.ov-detail-body { display:grid; gap:16px; padding:var(--ov-gutter) }
.ov-page > :first-child { margin-bottom:16px }
.ov-card,.ov-kpi { border:1px solid var(--border); border-radius:12px; background:var(--surface); box-shadow:var(--plate-shadow); padding:18px 20px }
.ov-card > * + * { margin-top:12px }
.ov-kpis { grid-template-columns:repeat(4,minmax(0,1fr)) }
.ov-time { display:block; font-size:11px; margin-top:2px }
.ov-kpi { display:flex; flex-direction:column; align-items:stretch; padding:16px; text-align:left; color:var(--muted); min-height:120px }
.ov-number { display:block; font-size:clamp(20px,1.8vw,26px); line-height:1.25; margin:8px 0 4px; letter-spacing:-.04em; color:var(--text) }
.ov-charts,.ov-filters { grid-template-columns:repeat(2,minmax(0,1fr)); gap:16px }
.ov-plot { margin:28px 8px 34px 46px; height:268px }
.ov-charts .ov-plot { height:168px; margin-left:36px }
.ov-stack { display:flex; flex-direction:column-reverse; height:100%; width:70%; max-width:52px; pointer-events:none }
.ov-stack > div { border-radius:2px; flex-shrink:0 }
.ov-x { top:calc(100% + 8px); left:50%; transform:translateX(-50%) }
.ov-tick { width:100%; text-align:right; transform:translate(-100%,50%); padding-right:8px }
.ov-tick::after { content:""; position:absolute; top:50%; left:100%; width:100%; border-top:1px solid var(--border) }
.ov-calendar { max-height:580px; overflow:auto; padding:4px }
.ov-calendar .ov-label { position:sticky; top:0; background:var(--surface); z-index:1 }
.ov-calendar .ov-cell { font-size:12px; padding:9px 2px }
.ov-workout {
  display:grid; width:100%; gap:8px; grid-template-columns:1fr 2fr 1fr 1fr auto; text-align:left; padding:13px 8px;
  border:0; border-top:1px solid var(--border); border-radius:0; color:var(--muted); font-size:13px;
}
.ov-workout strong { color:var(--text) }
.ov-modal,.ov-detail { background:var(--surface); color:var(--text); border:1px solid var(--border); padding:18px; width:min(92vw,520px); border-radius:14px }
.ov-root dialog::backdrop { background:rgb(2 8 18 / 55%) }
.ov-modal > .ov-between,.ov-filters { margin-bottom:16px }
.ov-input { display:block; width:100%; padding:9px; font-size:14px; background:var(--bg) }
.ov-commands { display:grid; max-height:50dvh; overflow:auto; margin-top:10px; gap:4px; padding:3px }
.ov-commands .ov-btn { text-align:left; padding:8px }
.ov-drawer { margin:0; height:100dvh; max-height:none; width:min(300px,95vw); border-radius:0; background:var(--ov-rail) }
.ov-drawer .ov-nav { height:auto; border:0; position:static; padding:0 }
.ov-detail { padding:0; border-radius:0; width:min(500px,100%); max-width:none; max-height:none; margin:0 0 0 auto; height:100dvh; overflow:auto }
.ov-detail > .ov-between { position:sticky; top:0; z-index:1; padding:16px; background:var(--surface); border-bottom:1px solid var(--border) }
.ov-skeleton { grid-column:1/-1; display:grid; gap:16px; padding:24px; align-content:start }
.ov-skeleton > div:not(.ov-kpis),.ov-skeleton .ov-kpis div { height:200px; background:var(--surface); border-radius:12px }
.ov-skeleton .ov-kpis div { height:120px }
@media (prefers-reduced-motion:no-preference) {
  .ov-skeleton { animation:ov-pulse 1.4s ease-in-out infinite alternate }
  @keyframes ov-pulse { from { opacity:.55 } to { opacity:1 } }
}
@media (min-width:1220px) {
  .ov-split { display:grid; grid-template-columns:minmax(0,1fr) 470px }
  .ov-detail { position:sticky; top:var(--ov-scope-height,56px); height:calc(100dvh - var(--ov-scope-height,56px)) }
  .ov-split .ov-kpis { grid-template-columns:repeat(2,1fr) }
  .ov-split .ov-charts { grid-template-columns:1fr }
}
@media (max-width:1279px) {
  .ov-kpi { padding:12px }
  .ov-dates { display:none }
}
@media (max-width:1219px) {
  .ov-today { grid-template-columns:1fr auto }
  .ov-today > :last-child { grid-column:1/-1 }
  .ov-hint,.ov-compact:not(strong) { display:none }
  .ov-kpis { grid-template-columns:repeat(3,1fr) }
  .ov-controls { margin-left:0 }
}
@media (max-width:979px) {
  .ov-root { grid-template-columns:minmax(0,1fr) }
  .ov-root > .ov-nav { display:none }
  .ov-top { display:flex }
  .ov-charts { grid-template-columns:1fr }
}
@media (max-width:767px) {
  .ov-root { --ov-gutter:12px }
  .ov-today,.ov-charts { grid-template-columns:minmax(0,1fr); gap:12px }
  .ov-intro h2 { font-size:20px }
  .ov-compact,.ov-dates { display:none }
  .ov-rings { gap:0 }
  .ov-dial { padding:0 }
  .ov-sleep strong { font-size:12.5px }
  .ov-calendar .ov-cell { font-size:9px; padding:6px 0 }
  .ov-calendar .ov-cell strong { font-size:11px }
  .ov-crumbs .ov-btn { padding-inline:5px }
  .ov-controls { gap:6px }
  .ov-segment .ov-btn { padding-inline:8px }
  .ov-page { padding-top:24px }
  .ov-page > .ov-between { gap:16px }
  .ov-kpis { grid-template-columns:repeat(2,minmax(0,1fr)) }
  .ov-kpi { padding:10px }
  .ov-time { font-size:11px }
  .ov-card { padding:16px 12px }
  .ov-workout { grid-template-columns:1fr 1fr auto; gap:3px }
  .ov-workout strong { grid-area:1/1 }
  .ov-workout span:last-child { grid-area:1/3/3/4; align-self:center }
  .ov-detail { width:100vw }
  .ov-plot { margin-left:36px; height:185px }
  .ov-label { font-size:10.5px }
  .ov-input { font-size:16px }
}
`;
