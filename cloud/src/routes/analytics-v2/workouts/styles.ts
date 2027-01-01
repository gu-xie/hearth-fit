export const WORKOUTS_CSS = `
.hfw-layout {
  --wz1:var(--hf-zone-1,var(--muted)); --wz2:var(--hf-zone-2,var(--accent));
  --wz3:var(--hf-zone-3,var(--success)); --wz4:var(--hf-zone-4,light-dark(#854d08,#f6c567));
  --wz5:var(--hf-zone-5,var(--danger)); --wr-line:var(--hf-route-line,var(--danger));
  --wr-grid:var(--hf-route-grid,color-mix(in srgb,var(--border) 30%,transparent));
  --wr-bg:var(--hf-route-bg,light-dark(#f1f5fa,#0e1623));
  --wm:var(--hf-font-mono,ui-monospace,monospace);
  --selected:color-mix(in srgb,var(--accent) 12%,var(--bg));
  display:flex; min-width:0; align-items:flex-start; color:var(--text);
  font: .8125rem/1.5 var(--hf-font-sans,-apple-system,BlinkMacSystemFont,system-ui,sans-serif);
  font-variant-numeric:tabular-nums;
}
.ov-detail .hfw-layout>.hfw-stack {padding:0;gap:16px}
.ov-detail .hfw-layout button {font-size:.75rem}
.hfw-layout *, .hfw-layout {box-sizing:border-box}
.hfw-layout [hidden] {display:none}
.hfw-layout :is(button,input,select) {
  font:inherit; color:var(--text); padding:6px 9px; border-radius:8px;
  background:var(--surface); border:1px solid var(--border); min-width:0; max-width:100%;
}
.hfw-layout button, .hfw-layout select, .hfw-layout tbody tr {cursor:pointer}
.hfw-layout button:disabled {opacity:.5; cursor:default}
.hfw-layout :is(button:enabled,tbody tr):hover {background:var(--raised)}
.hfw-layout :focus-visible {outline:2px solid var(--accent); outline-offset:-2px}
.hfw-layout .hfw-primary, .hfw-buttons button[aria-pressed=true] {
  background:var(--accent); color:var(--on-accent); border-color:var(--accent); font-weight:650;
}
.hfw-layout .hfw-primary:enabled:hover,.hfw-buttons button[aria-pressed=true]:hover {background:var(--accent);filter:brightness(.94)}
.hfw-layout .hfw-primary:focus-visible,.hfw-buttons button[aria-pressed=true]:focus-visible {outline-color:var(--on-accent)}
.hfw-z1 {color:var(--wz1)} .hfw-z2 {color:var(--wz2)} .hfw-z3 {color:var(--wz3)}
.hfw-z4 {color:var(--wz4)} .hfw-z5 {color:var(--wz5)}
.hfw-stack,.hfw-title,.hfw-tile,.hfw-chart,.hfw-route,.hfw-call,.hfw-zones {
  display:flex; flex-direction:column; gap:8px; min-width:0;
}
.hfw-title {gap:2px} .hfw-stack {gap:16px}
.hfw-layout>.hfw-stack {flex:1; padding:20px 24px; gap:24px}
.hfw-layout h2 {font-size:1.375rem; font-weight:680; margin:0; letter-spacing:-.04em}
.hfw-row,.hfw-between,.hfw-filters,.hfw-legend {display:flex; align-items:center; gap:7px; flex-wrap:wrap; min-width:0}
.hfw-between {justify-content:space-between}
.hfw-note {font-size:.77rem; color:var(--muted)}
.hfw-label,.hfw-layout th button {
  font:600 .67rem/1.5 var(--wm); color:var(--muted); text-transform:uppercase; letter-spacing:.065em;
}
.hfw-card {padding:16px 20px; border-radius:12px; border:1px solid var(--border); background:var(--surface); min-width:0}
.hfw-filters {margin-bottom:12px; font-size:.77rem}
.hfw-filters label {color:var(--muted)}
.hfw-filters .hfw-search {flex:1 1 220px; background:var(--bg)}
.hfw-scroll {overflow:auto; border:1px solid var(--border); border-radius:8px; margin-bottom:12px}
.hfw-table {width:100%; border-collapse:collapse; white-space:nowrap; font-size:.78rem; text-align:left; background:var(--bg)}
.hfw-table th {padding:0; background:var(--surface)}
.hfw-table th button {background:none; padding:10px; border:0}
.hfw-table td {border-top:1px solid var(--border); padding:10px}
.hfw-table tr[aria-current],.hfw-splits button[aria-pressed=true] {background:var(--selected); box-shadow:inset 3px 0 var(--accent)}
.hfw-layout .hfw-sheet {
  margin:0; border:0; border-left:1px solid var(--border); padding:0; color:var(--text);
  background:var(--surface); font:inherit; font-variant-numeric:tabular-nums;
  width:470px; max-width:100%; height:calc(100dvh - var(--workout-inset,0px)); max-height:none;
  position:sticky; top:var(--workout-inset,0px); flex:none; overflow:hidden; overflow-wrap:anywhere;
}
.hfw-sheet[open] {display:flex; flex-direction:column}
.hfw-sheet::backdrop {background:rgb(4 8 15 / .65)}
.hfw-sheet>.hfw-between {border-bottom:1px solid var(--border); padding:14px 16px}
.hfw-sheet button {font-size:.75rem; padding:5px 8px}
.hfw-body {overflow:auto; padding:16px; overscroll-behavior:contain; flex:1}
.hfw-metrics {display:grid; gap:8px; grid-template-columns:repeat(3,minmax(0,1fr))}
.hfw-tile,.hfw-route,.hfw-call {padding:12px; background:var(--bg); border:1px solid var(--border); border-radius:8px; gap:5px}
.hfw-metrics strong {font-size:1.06rem; letter-spacing:-.025em}
.hfw-call {border-left:3px solid var(--success)}
.hfw-tag {font:.7rem var(--wm); padding:3px 6px; border-radius:6px; background:var(--raised); color:var(--accent)}
.hfw-set,.hfw-zone {display:grid; gap:8px; align-items:center; grid-template-columns:52px 1fr auto}
.hfw-set {border-top:1px solid var(--border); padding:5px 0}
.hfw-set .hfw-tag {justify-self:start}
.hfw-zone {grid-template-columns:84px minmax(25px,1fr) auto; font-size:.75rem}
.hfw-bar {background:var(--raised); border-radius:6px; margin:3px 0}
.hfw-hr,.hfw-map {width:100%; display:block; touch-action:none; cursor:crosshair; user-select:none}
.hfw-hr {max-height:170px; fill:var(--muted)}
.hfw-hr text,.hfw-map text {font:10px var(--wm)}
.hfw-map {height:220px; border-radius:8px; border:1px solid var(--border); background-color:var(--wr-bg);
  background-image:linear-gradient(var(--wr-grid) 1px, transparent 1px),linear-gradient(90deg,var(--wr-grid) 1px,transparent 1px);
  background-size:24px 24px}
.hfw-map [role=button] {cursor:pointer}
.hfw-map [role=button]:focus-visible circle {stroke:var(--accent);stroke-width:3}
.hfw-map [role=button] text {font-weight:750}
.hfw-readout {font:.73rem/1.5 var(--wm); color:var(--muted); min-height:1.5em}
.hfw-chart input.hfw-slider {flex:1; accent-color:var(--accent); margin:0; padding:0; min-width:95px}
.hfw-zone .hfw-note,.hfw-chart>.hfw-note,.hfw-route .hfw-note {font-size:.72rem}
.hfw-zones {margin-top:6px; gap:5px}
.hfw-route {gap:8px; align-self:stretch}
.hfw-route .hfw-readout {min-height:3em}
.hfw-streams>.hfw-between {min-height:37px}
.hfw-route .hfw-row {font-size:.75rem}
.hfw-legend {font:600 .71rem var(--wm)}
.hfw-buttons {display:flex; padding:2px; border:1px solid var(--border); border-radius:8px; flex-wrap:wrap}
.hfw-buttons button {background:transparent; color:var(--muted); font-weight:600; border:0; padding:5px 9px; border-radius:6px}
.hfw-splits {min-width:0}
.hfw-splits button,.hfw-splithead {
  display:grid; grid-template-columns:1.05fr .8fr 1.25fr 1fr; gap:4px; text-align:left;
  width:100%; padding:9px; border:1px solid var(--border); border-radius:0;
}
.hfw-splithead {margin-top:7px; border-radius:8px 8px 0 0}
.hfw-splits button {background:var(--bg); border-top:0}
.hfw-splits button:last-child {border-radius:0 0 8px 8px}
@media (min-width:1280px) {
  .hfw-layout .hfw-sheet.hfw-wide {width:clamp(660px,50vw,780px)}
  .hfw-sheet .hfw-streams.hfw-outdoor {display:grid; grid-template-columns:repeat(2,minmax(0,1fr))}
  .hfw-sheet .hfw-outdoor>* {grid-column:1 / -1}
  .hfw-sheet .hfw-outdoor>.hfw-linked {grid-column:1; grid-row:1; min-width:0}
  .hfw-sheet .hfw-outdoor>.hfw-route {grid-column:2; grid-row:1}
}
@media (max-width:1219px) {
  .hfw-layout .hfw-sheet {position:fixed; inset:0 0 0 auto; height:100dvh; width:min(500px,100vw)}
}
@media (max-width:767px) {
  .hfw-layout>.hfw-stack,.hfw-card {padding:12px}
  .hfw-layout .hfw-sheet {width:100vw}
  .hfw-metrics {grid-template-columns:repeat(2,minmax(0,1fr))}
  .hfw-map {height:210px}
  .hfw-filters {display:grid;grid-template-columns:repeat(2,minmax(0,1fr))}
  .hfw-filters .hfw-search,.hfw-filters label {grid-column:1/-1}
  .hfw-filters input {flex:1}
  .hfw-layout :is(select,input,button) {min-height:36px}
  .hfw-table,.hfw-table tbody {display:block;white-space:normal}
  .hfw-table thead {display:none}
  .hfw-table tbody tr {display:grid; grid-template-columns:1fr 1fr; border-bottom:1px solid var(--border); padding:8px}
  .hfw-table td {border:none; padding:3px 6px; overflow-wrap:anywhere}
  .hfw-table td:nth-child(n+3)::before {content:attr(data-label) " "; color:var(--muted);font-size:.7rem}
}
`;
