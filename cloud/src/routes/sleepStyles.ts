export const SLEEP_CSS = `
.wide:has(.sleep-report) { max-width:80rem; }
body:has(.sleep-report) { padding:0; }
.wide:has(.sleep-report) :is(footer,.transport) { margin:1rem; }
.sleep-report {
  --awake:#ffb47e; --rem:#a592e0; --core:#69ceff; --deep:#5b8ef4;
  --unspecified:#8aa6c8; --hatch:#6d8199; --purple:#d4beff; --shift:#9cc8ff;
  font-size:.83rem; line-height:1.35; container-type:inline-size;
}
:root[data-theme=light] .sleep-report {
  --awake:#c26018; --rem:#5b3da6; --core:#2278c9; --deep:#163172;
  --unspecified:#4a6380; --hatch:#5a7088; --purple:#5b3da6; --shift:#1f5496;
}
@media(prefers-color-scheme:light) {
  :root:not([data-theme]) .sleep-report {
    --awake:#c26018; --rem:#5b3da6; --core:#2278c9; --deep:#163172;
    --unspecified:#4a6380; --hatch:#5a7088; --purple:#5b3da6; --shift:#1f5496;
  }
}
.sleep-report .between { gap:.35rem; }
.sleep-report .sleep-mast { padding:.64rem 1.25rem; background:var(--surface); border-bottom:1px solid var(--border); gap:.7rem; }
.sleep-report .crumb,.date-nav,.time-total,.goal,.stage-name,.stage-value,.facts { display:flex; align-items:center; gap:.4rem; flex-wrap:wrap; }
.sleep-report .crumb { gap:.65rem; }
.sleep-report h1,.sleep-report .link { font-size:.92rem; }
.sleep-report .hf,.sleep-report .tag,.sleep-report .step,.goal,.sleep-report .inspection,.fact {
  color:var(--muted); background:var(--raised); border:1px solid var(--border); border-radius:.55rem;
  font-size:.75rem; font-weight:600; padding:.35rem .55rem;
}
.sleep-report .hf { font:700 .8rem ui-monospace,monospace; padding:.18rem; border-color:var(--accent); color:var(--accent); }
.sleep-report .tag { border-radius:2rem; padding:.23rem .5rem; }
.sleep-report .source { color:var(--text); font-size:.72rem; font-weight:500; }
.sleep-report .step { font-size:1.25rem; line-height:1; padding:.08rem .42rem .18rem; color:var(--text); }
.sleep-report .step:disabled { opacity:.4; cursor:default; }
.sleep-report button:enabled:hover { border-color:var(--accent); color:var(--accent); }
.sleep-report button { transition:background-color 140ms,color 140ms; }
@media(prefers-reduced-motion:reduce) { .sleep-report button { transition:none; } }
.sleep-report .sub { font-size:.77rem; }
.sleep-report .caption,.sleep-report .kicker { color:var(--muted); font-size:.7rem; }
.sleep-report .stack { gap:.06rem; }
.sleep-report .switches { display:flex; flex-wrap:wrap; gap:.2rem; padding:.18rem; border:1px solid var(--border); border-radius:.6rem; background:var(--bg); }
.switches button { text-align:center; border:1px solid transparent; border-radius:.45rem; font-size:.8rem; color:var(--muted); font-weight:600; padding:.37rem .9rem; flex:1 0 auto; }
.switches button[aria-pressed=true] { background:var(--raised); color:var(--text); border-color:var(--border); }
.sleep-panes { display:grid; grid-template-columns:minmax(0,54fr) minmax(0,46fr); }
.sleep-column { min-width:0; display:flex; flex-direction:column; gap:.7rem; padding:.9rem 1.3rem; }
.sleep-column + .sleep-column { border-left:1px solid var(--border); }
.sleep-report .sleep-card,.sleep-report dialog { display:grid; grid-template-columns:minmax(0,1fr); gap:.42rem; padding:.86rem 1rem; border-radius:1rem; }
.sleep-report dialog { color:var(--text); width:min(25rem,90%); gap:1rem; }
.sleep-report dialog:not([open]) { display:none; }
.sleep-report dialog::backdrop { background:#02081599; }
.sleep-report h2 { font-size:.97rem; }
.sleep-report .kicker { text-transform:uppercase; font-weight:600; letter-spacing:.08em; }
.kicker:before { content:""; width:.45rem; height:.45rem; display:inline-block; border-radius:50%; background:var(--rem); margin-right:.4rem; }
.sleep-report .kicker + h2 { font-size:1.2rem; line-height:1.16; letter-spacing:-.035em; }
.result,.sleep-card details { border-top:1px solid var(--border); padding-top:.4rem; }
.time-total strong,.bedtime { font-weight:750; font-size:1.46rem; letter-spacing:-.04em; }
.bedtime { color:var(--purple); }
.goal { color:var(--text); text-align:right; padding:.25rem .55rem; line-height:1.1; }
.goal > strong { font-size:1.2rem; color:var(--accent); }
.goal .sub { font-size:.68rem; font-weight:400; }
.sleep-card summary { color:var(--muted); padding:.2rem 0; font-size:.78rem; }
.sleep-report .notice { margin:.35rem .7rem; color:var(--accent); font-weight:600; }
.sleep-report .awake { --stage:var(--awake); }
.sleep-report .core { --stage:var(--core); }
.sleep-report .deep { --stage:var(--deep); }
.sleep-report .rem { --stage:var(--rem); }
.sleep-report .unspecified { --stage:var(--unspecified); }
.sleep-report .unknown { background:repeating-linear-gradient(-45deg,transparent 0 3px,var(--hatch) 3px 4px); }
.stage-row,.sleep-report .night-row { background:var(--raised); border-radius:.55rem; padding:.36rem .6rem; }
.stage-row.awake { background:none; border:1px solid var(--border); }
.swatch { display:inline-block; width:.53rem; height:.53rem; border-radius:.16rem; background:var(--stage); flex-shrink:0; }
.stage-name { flex-wrap:nowrap; }
.stage-value { gap:.65rem; }
.stage-row .caption { min-width:2.4rem; text-align:right; }
.sleep-report .track { position:relative; background:var(--raised); height:.45rem; margin:.42rem 0; border-radius:.5rem; }
.stage-row .track { height:.22rem; background:var(--border); margin:.25rem 0 0; }
.avg-row .track { height:.82rem; }
.track .fill,.track .band { height:100%; border-radius:inherit; background:var(--stage); }
.track .band { position:absolute; border:1px solid var(--accent); background:color-mix(in srgb,var(--accent) 25%,transparent); min-width:.25rem; }
.track .dot,.track .tick { position:absolute; top:50%; transform:translate(-50%,-50%); background:var(--shift); width:.5rem; height:.5rem; border-radius:50%; box-shadow:0 0 0 2px var(--surface); }
.track .tick { height:130%; width:.15rem; border-radius:0; background:var(--text); }
.track .tick:before { content:"◆"; position:absolute; top:-.7rem; left:-.25rem; font-size:.68rem; }
.measure:has(.within) .dot { background:var(--success); }
.sleep-report .shift { color:var(--shift); }
.sleep-report .within { color:var(--success); }
.measure .tag { padding:.08rem .48rem; border-color:currentColor; }
.measure { margin:.15rem 0; }
.measure .sub { font-size:.75rem; }
.timeline,.trend-chart { display:grid; grid-template-columns:auto minmax(0,1fr); gap:.6rem .4rem; margin:.6rem 0 .2rem; }
.timeline > .between,.trend-chart > .between { grid-column:2; }
.lanes,.hypnogram { display:grid; grid-auto-rows:1fr; }
.lanes { max-width:5.4rem; text-align:right; }
.lanes span { display:grid; align-items:center; font-weight:600; min-height:2rem; }
.hypnogram { position:relative; cursor:crosshair; touch-action:pan-y; }
.lane { background:var(--raised); opacity:.65; border-radius:.36rem; margin:.12rem 0; }
.block { position:absolute; border-radius:.25rem; background:var(--stage); min-width:1px; }
.block.unknown { top:0; height:100%; }
.block.inspected { outline:2px solid var(--text); }
.cursor { position:absolute; inset-block:0; border-left:2px dashed var(--text); }
.cursor:before { content:""; background:var(--accent); width:.45rem; height:.45rem; border-radius:50%; position:absolute; top:-.4rem; left:-.28rem; }
.sleep-card input { width:100%; accent-color:var(--accent); margin:0; }
.sleep-report .inspection { color:var(--text); font-weight:400; }
.sleep-report .naps[aria-pressed=true] { color:var(--purple); border-color:currentColor; }
.sleep-report .night-row { width:100%; border:1px solid transparent; padding:.6rem .75rem; }
.night-row .stack:last-child { text-align:right; }
.night-row[aria-pressed=true] { border-color:var(--accent); }
.night-row:disabled { background:none; border:1px dashed var(--border); cursor:default; }
.fact { flex:1 1 5rem; color:var(--text); }
.fact strong { font-size:1rem; }
.sleep-plot { display:flex; height:12rem; position:relative; background:linear-gradient(var(--border) 1px,transparent 1px) 0 0/100% 25%; border-bottom:1px solid var(--border); }
.sleep-plot .day-bar { flex:1; min-width:0; position:relative; }
.sleep-plot span { position:absolute; background:var(--stage); left:15%; width:70%; border-radius:.2rem; min-height:1px; }
.sleep-plot button:is(:hover,:focus-visible) span { outline:2px solid var(--text); }
.sleep-plot .target,.sleep-plot .mean { position:absolute; width:100%; border-bottom:2px dashed var(--accent); pointer-events:none; }
.sleep-plot .mean { border-bottom:1px solid var(--text); }
@container (max-width:54rem) {
  .sleep-panes { display:block; }
  .sleep-column + .sleep-column { padding-top:0; border:0; }
  .sleep-column,.sleep-report .sleep-mast { padding:.65rem .75rem; }
  .sleep-report .sleep-card { padding:.7rem .75rem; }
  .sleep-report .date-nav { gap:.18rem; font-size:.75rem; }
  .date-nav .caption { font-size:.63rem; }
  .sleep-report .source { font-size:.68rem; padding:.28rem .4rem; }
  .lanes span { min-height:1.65rem; }
}
@container (max-width:28rem) {
  .timeline .caption { font-size:.63rem; }
  .time-total strong { font-size:1.27rem; }
  .time-total { gap:.2rem; }
  .sleep-report .goal { font-size:.68rem; padding:.26rem .4rem; }
  .switches button { padding:.43rem .55rem; }
}
@container (max-width:22rem) {
  .timeline .between span:not(:first-child,:last-child) { display:none; }
  .sleep-report .switches { flex-direction:column; }
  .sleep-report .facts { display:grid; }
}
`;
