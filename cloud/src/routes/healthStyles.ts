import { SLEEP_CSS } from "./sleepStyles";

export const HEALTH_CSS = `
body:has(.wide) { align-items:start; }
.entry.wide { width:100%; max-width:68rem; font-variant-numeric:tabular-nums; }
.wide .between,.wide .choices,.wide .session { display:flex; align-items:center; gap:12px; flex-wrap:wrap; }
.wide .between { justify-content:space-between; }
.wide .choices { gap:6px; }
.wide .stack { display:flex; flex-direction:column; gap:3px; }
.wide .mast { padding:0 0 20px; border-bottom:1px solid var(--border); }
.wide .mast a,.wide .link { color:var(--accent); font-weight:600; text-decoration:none; }
.wide .brand { color:var(--text); font-size:1.125rem; letter-spacing:-.025em; }
.wide :where(button:not(.theme-btn)) { font:inherit; color:inherit; background:none; border:0; padding:0; cursor:pointer; text-align:left; }
.wide .link { font-size:.91rem; color:var(--accent); font-weight:600; }
.wide .pill { padding:10px 18px; border-radius:24px; color:var(--muted); font-size:.94rem; font-weight:600; }
.wide .pill:hover,.wide .session:hover { background:var(--raised); }
.wide .pill[aria-pressed=true] { color:var(--on-accent); background:var(--accent); }
.wide .title { margin:32px 0 22px; }
.wide .eyebrow { font-size:.875rem; font-weight:600; color:var(--muted); }
.wide h1 { margin:0; outline:none; }
.wide .section { margin:26px 0 12px; }
.wide h2 { margin:0; font-size:1.28rem; letter-spacing:-.025em; }
.wide .online { color:var(--success); font-size:.875rem; font-weight:600; }
.wide .tiles,.wide .history,.wide .cells { display:grid; gap:16px; grid-template-columns:repeat(3,minmax(0,1fr)); }
.wide .plate { background:var(--surface); border:1px solid var(--border); border-radius:19px; box-shadow:var(--plate-shadow); }
.wide .tile { padding:18px 21px; display:grid; grid-template-rows:auto minmax(56px,auto) auto 54px; gap:4px; }
.wide .tile:hover { border-color:var(--accent); }
.wide .tile svg,.wide .chart,.wide .arrow { color:var(--accent); }
.wide .readiness svg,.wide .steps svg { color:var(--success); }
.wide .resting svg { color:var(--danger); }
.wide .arrow { font-size:1.25rem; line-height:1; }
.wide .label { font-weight:600; font-size:1.05rem; letter-spacing:-.02em; }
.wide .sub,.wide .baseline { color:var(--muted); font-size:.88rem; }
.wide .big { font-size:clamp(1.75rem, 3.35vw, 2.45rem); line-height:1.2; font-weight:650; letter-spacing:-.045em; }
.wide .chart { width:100%; height:54px; display:block; }
.wide .plot,.wide .workout { padding:clamp(18px, 3vw, 32px); }
.wide .plot { margin-bottom:18px; }
.wide .plot h2 { margin-bottom:16px; }
.wide .graph { display:grid; grid-template-columns:auto minmax(0,1fr); gap:12px; margin:26px 0 8px; }
.wide .scale { display:flex; flex-direction:column; justify-content:space-between; text-align:right; }
.wide .plot .chart { height:clamp(150px, 24vw, 260px); }
.wide .plot .between .stack:last-child { text-align:right; }
.wide .baseline::before { content:""; border-top:2px dashed; display:inline-block; width:24px; margin:0 8px 4px 0; }
.wide .plot details { margin:20px 0 8px; padding-top:12px; border-top:1px solid var(--border); }
.wide summary { cursor:pointer; color:var(--accent); font-weight:600; padding:8px 0; }
.wide .reading { padding:8px 0; border-bottom:1px solid var(--border); }
.wide .history { grid-template-columns:minmax(0, 4fr) minmax(0, 6fr); align-items:start; }
.wide .sessions { overflow:hidden; }
.wide .history .sessions { max-height:32rem; overflow:auto; }
.wide .session { width:100%; padding:16px 22px; gap:20px; }
.wide .session + .session { border-top:1px solid var(--border); }
.wide .session[aria-pressed=true] { background:var(--raised); box-shadow:inset 4px 0 var(--accent); }
.wide .session .stack { flex:1; }
.wide .clock { font-weight:600; }
.wide .workout h2 { font-size:1.75rem; }
.wide .cells { grid-template-columns:repeat(2,minmax(0,1fr)); margin:18px 0; }
.wide .cells .stack { padding:16px; border-radius:13px; background:var(--raised); }
.wide .metric { font-size:clamp(1.125rem, 2.25vw, 1.65rem); letter-spacing:-.03em; font-weight:650; }
.wide .sessions p { margin:20px; }
.wide .workout p,.wide .plot p { margin:12px 0 0; font-size:.9rem; }
.wide .transport { margin-top:24px; padding-top:18px; border-top:1px solid var(--border); font-size:.8rem; }
@media(max-width:900px) {
  .wide .tiles { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .wide .history { grid-template-columns:minmax(0,1fr); }
  .wide .history .sessions { max-height:12rem; }
}
@media(max-width:640px) {
  body:has(.wide) { padding:16px; }
  .wide nav { order:3; width:100%; justify-content:space-between; }
  .wide .mast { padding-bottom:12px; gap:18px; }
  .wide .title { margin:18px 0; }
  .wide .pill { padding:10px 12px; }
  .wide .tiles,.wide .cells { gap:10px; }
  .wide .tile { padding:13px; grid-template-rows:minmax(44px,auto) minmax(40px,auto) auto 42px; }
  .wide .tile svg:not(.chart),.wide .tile .arrow { display:none; }
  .wide .chart { height:42px; }
  .wide .label { font-size:1rem; }
  .wide .tile .big { font-size:1.48rem; }
  .wide .session { padding:14px; gap:10px; }
  .wide .cells .stack { padding:10px; }
}
@media(max-width:350px) { .wide .tiles,.wide .cells { grid-template-columns:minmax(0,1fr); } }
${SLEEP_CSS}
`;
