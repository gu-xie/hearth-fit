const pages = {};
function page(id, title, body, tab = "Health") {
  pages[id] = { title, body, tab };
}
const row = (name, note, value = "", link = "") =>
  `<${link ? 'a href="#' + link + '"' : "div"} class="row"><span>${name}<small>${note}</small></span><span>${value}${link ? " ›" : ""}</span></${link ? "a" : "div"}>`;
const list = (...items) => `<section class="rows">${items.join("")}</section>`;
const action = (text, id, alt = false) =>
  `<a class="action ${alt ? "alt" : ""}" href="#${id}">${text}</a>`;
const ring = `<div class="ring"><svg viewBox="0 0 112 112"><g fill="none" stroke-width="8" transform="rotate(-90 56 56)"><circle cx="56" cy="56" r="50" stroke="#304055"/><circle cx="56" cy="56" r="50" stroke="#72ddb6" stroke-dasharray="270.18 315" stroke-linecap="round"/></g></svg><b>86</b><small>/ 100</small></div>`;
const readiness = `<a href="#readiness" class="hero box">${ring}<div><label class="mint">Readiness · Estimate</label><h2 style="margin:6px 0">Ready to train ›</h2><small>HRV is up 4 ms. Resting HR is down 2 bpm.</small></div></a>`;
const sleep = [410, 455, 430, 480, 421, 445, 456];
const hrv = [
  47, 50, 52, 48, 51, 49, 53, 47, 50, 52, 49, 48, 52, 50, 49, 47, 51, 53, 50,
  49, 48, 50, 52, 49, 52, 48, 50, 53, 51, 54,
];
const resting = [
  55, 54, 53, 56, 54, 55, 53, 52, 54, 55, 54, 53, 56, 54, 52, 55, 54, 53, 55,
  54, 53, 52, 54, 55, 53, 54, 51, 54, 53, 52,
];
const strain = [42, 65, 29, 76, 38, 58, 62];
function chart(values, color, height = 30, base) {
  const width = height === 30 ? 140 : 332;
  const low = Math.min(...values) - 1,
    high = Math.max(...values) + 1;
  const y = (v) => height - 4 - ((height - 8) * (v - low)) / (high - low);
  const pts = values
    .map((v, i) => [4 + (i * (width - 8)) / (values.length - 1), y(v)])
    .join(" ");
  return `<svg aria-label="${values.join(", ")}" viewBox="0 0 ${width} ${height}" width="100%" class="${height > 30 ? "chart" : ""}">
 <polygon points="4,${height} ${pts} ${width - 4},${height}" fill="${color}" opacity=".09"/>
 ${base ? `<path d="M0 ${y(base)}h${width}" stroke="#aab9cd" stroke-dasharray="4 4"/>` : ""}
 <polyline points="${pts}" fill="none" stroke="${color}" stroke-width="2.5" stroke-linejoin="round"/>
 <circle cx="${width - 4}" cy="${y(values.at(-1))}" r="3.5" fill="${color}"/></svg>`;
}
const metrics = [
  ["sleep", "Sleep", "7h 36m", "95% of goal", sleep, "#bca6ff"],
  ["strain", "Strain", "62", "Estimate · 7d avg 50", strain, "#ffb47e"],
  ["hrv", "HRV", "54 <em>ms</em>", "SDNN · +4 ms", hrv, "#69ceff"],
  [
    "resting",
    "Resting HR",
    "52 <em>bpm</em>",
    "2 bpm below usual",
    resting,
    "#ff92a1",
  ],
];
const tiles = `<div class="grid">${metrics.map(([id, name, value, note, data, color]) => `<a href="#${id}"><div class="between"><b>${name}</b>›</div><strong>${value}</strong><small>${note}</small>${chart(data.slice(-7), color)}</a>`).join("")}</div>`;
const activity = list(
  row(
    "8,000 steps",
    "6.1 km on foot · 620 active kcal",
    "Activity",
    "activity",
  ),
  row("Sleep & workouts", "Ultra 3, Peloton and Pixel", "Timeline", "timeline"),
);
page(
  "health",
  "Health",
  readiness + tiles + "<h2>Today’s activity</h2>" + activity,
);
page(
  "readiness",
  "Readiness",
  readiness +
    "<h2>How it adds up</h2>" +
    list(
      row("HRV · 40%", "54 ms vs 50 ms baseline", "33.2 pts", "hrv"),
      row("Resting HR · 30%", "52 vs 54 bpm baseline", "24.7 pts", "resting"),
      row("Sleep · 30%", "7h 36m of 8h goal", "28.5 pts", "sleep"),
    ) +
    "<section><label>Ultra 3 · Apple Health</label><p>Each baseline uses the median of the previous 28 days. Today is excluded.</p><p>Your confirmed workout stays the same.</p></section>" +
    action("See muscle recovery", "muscles", true),
);
page(
  "sleep",
  "Sleep",
  `<section><label>Last night · Ultra 3</label><strong>7h 36m asleep</strong><small>10:30 PM – 6:30 AM · 8h in bed · 95% efficient</small>
<div class="track"><i style="flex:87;background:#bca6ff"></i><i style="flex:267"></i><i style="flex:102;background:#72ddb6"></i><i style="flex:24;background:#aab9cd"></i></div>
<div class="between"><b style="color:#bca6ff">Deep</b><b class="blue">Core</b><b class="mint">REM</b><b class="dim">Awake</b></div>
<div class="between"><span>1h 27m</span><span>4h 27m</span><span>1h 42m</span><span>24m</span></div></section>
<h2>Last seven nights</h2><section><small>Time asleep · 6h 50m to 8h</small>${chart(sleep, "#bca6ff", 100, 480)}<div class="between dim"><span>S</span><span>M</span><span>T</span><span>W</span><span>T</span><span>F</span><span>S</span></div></section>` +
    list(
      row("Sleep goal", "Editable in settings", "8h"),
      row("Original recording", "Apple Health · Ultra 3", "7h 36m", "night"),
    ),
);
page(
  "strain",
  "Strain",
  `<section><label>Daily load · Estimate</label><strong>62</strong><small>12 above the previous seven-day average of 50</small>${chart(strain, "#ffb47e", 100, 50)}<div class="between dim"><span>Sun</span><span>Today</span></div></section>
<h2>What counted</h2>` +
    list(
      row("Indoor cycling", "45 min × effort 6/10 ÷ 5", "54 est.", "workout"),
      row(
        "Daily movement",
        "Ultra 3 · 8,000 steps ÷ 1,000",
        "8 est.",
        "activity",
      ),
    ) +
    "<p>Peloton and Pixel recorded the same ride. It counts once toward strain and muscle recovery.</p>" +
    action("See muscle recovery", "muscles", true),
);
for (const [id, name, value, note, data, color] of metrics.slice(2)) {
  const method = id === "hrv" ? "SDNN" : "Nightly resting rate";
  const base = id === "hrv" ? 50 : 54;
  page(
    id,
    id === "hrv" ? "HRV" : "Resting heart rate",
    `<section><label>Ultra 3 · ${method}</label><strong>${value}</strong><small>Last night · ${note}</small></section>` +
      [7, 30]
        .map(
          (days) =>
            `<section><div class="between"><b>${days} nights</b><small>– – Median baseline ${base}</small></div>${chart(data.slice(-days), color, 95, base)}<div class="between dim"><span>${days - 1} days ago</span><span>Today</span></div></section>`,
        )
        .join("") +
      "<p>Apple Health · Previous 28 days. Each device and measurement method has its own baseline.</p>",
  );
}
page(
  "activity",
  "Daily activity",
  `<section><label>Today · Combined totals</label><strong>8,000 steps</strong>${chart([5, 6, 9, 4, 7, 6, 8], "#69ceff", 100)}<small>Past seven days · Ultra 3</small></section>` +
    list(
      row("Walking distance", "Ultra 3", "6.1 km"),
      row(
        "Cycling distance",
        "Peloton · Pixel overlap removed",
        "18 km",
        "workout",
      ),
      row("Active energy", "320 ride + 300 other movement", "620 kcal"),
    ) +
    "<p>Overlapping recordings contribute once.</p>" +
    action("Open timeline", "timeline"),
);
const events = list(
  row(
    "Indoor cycling · 45 min",
    "10:00 AM · Peloton + Pixel",
    "Merged",
    "workout",
  ),
  row("Sleep · 7h 36m", "Last night · Ultra 3", "6:30 AM", "sleep"),
);
page(
  "timeline",
  "Timeline",
  "<h2>Today</h2>" +
    events +
    "<h2>Earlier this week</h2>" +
    list(
      row("Afternoon nap", "Friday · Fitbit Air", "25 min", "nap"),
      row(
        "Review two recordings",
        "Friday · Possible duplicate",
        "Triage",
        "triage",
      ),
    ),
);
page(
  "night",
  "Sleep recording",
  list(
    row("Ultra 3", "Apple Health", "Original"),
    row("In bed", "10:30 PM – 6:30 AM", "8h"),
    row("Asleep", "Three sleep stages", "7h 36m"),
  ) + action("Sleep details", "sleep"),
);
const ride = `<section><label>Indoor cycling · 10:00 AM</label><strong>45 min</strong><div class="between"><b>18 km</b><b>320 active kcal</b><b>138 bpm avg</b></div><p>Peloton · Heart rate during the ride</p>${chart([85, 110, 107, 130, 148, 141, 159, 140, 147, 163, 142, 148, 158, 154, 118], "#ff92a1", 65)}</section>`;
const sources = list(
  row(
    "Peloton · Primary",
    "10:00–10:45 · HR series, km, energy",
    "6 pts",
    "peloton",
  ),
  row("Pixel", "10:03–10:47 · Distance, energy", "3 pts", "pixel"),
);
page(
  "workout",
  "Workout",
  ride +
    "<h2>Automatically merged · 2 originals</h2>" +
    sources +
    "<p>Peloton wins on richness. Its heart rate series adds 3 points. Distance adds 2 and active energy adds 1. This ride counts once.</p>" +
    action("Choose primary", "primary") +
    action("Split recordings", "split", true),
);
page(
  "primary",
  "Choose primary",
  sources +
    "<p>Open either original to select it. Your choice takes priority over richness.</p>",
);
page(
  "peloton",
  "Peloton",
  ride +
    list(row("Original · Apple Health", "10:00–10:45", "Primary")) +
    action("Back to workout", "workout"),
);
page(
  "pixel",
  "Pixel",
  list(
    row("Original · Health Connect", "10:03–10:47", "44 min"),
    row("Distance", "", "17.9 km"),
    row("Active energy", "", "314 kcal"),
  ) + action("Make primary", "manual"),
);
page(
  "manual",
  "Workout",
  list(
    row("Pixel · Manual primary", "10:03–10:47 · 17.9 km", "314 kcal"),
    row("Heart rate · from Peloton", "Missing from Pixel", "138 bpm avg"),
  ) +
    sources +
    action("Undo", "workout"),
);
page(
  "split",
  "Recordings split",
  list(
    row("Peloton", "10:00–10:45", "45 min", "peloton"),
    row("Pixel", "10:03–10:47", "44 min", "pixel"),
  ) + action("Undo", "workout"),
);
const pair = list(
  row("Run · Ultra 3", "10:00–10:52 · Possible duplicate", "52 min"),
  row("Walk · Pixel", "10:38–10:52 · Possible duplicate", "14 min"),
);
page(
  "triage",
  "Triage",
  `<section class="warn"><b>Friday · 66 min counted separately</b><p>Daily totals may include duplicates.</p></section>` +
    pair +
    `<section><label>14 minutes overlap</label><h2>Was this one workout?</h2><p>The entire walk falls inside the run (27% of the run). The starts differ by 38 minutes.</p><div class="track"><i style="flex:1"></i></div><div class="track" style="margin-left:73%"><i style="flex:1;background:#72ddb6"></i></div><div class="between dim"><span>10:00</span><span>10:38 – 10:52</span></div></section>` +
    action("Merge", "merged") +
    action("Keep separate", "separate", true) +
    "<p>Both originals stay available. Decisions sync across phones.</p>",
);
for (const [id, title, total] of [
  ["merged", "Merged", "52 min · One workout"],
  ["separate", "Kept separate", "66 min · Two workouts"],
]) {
  page(
    id,
    title,
    `<section><label>Friday</label><strong>${total}</strong><small>Both recordings saved</small></section>` +
      pair.replaceAll("Possible duplicate", "Original") +
      action("Undo", "triage"),
  );
}
const access = list(
  row("Sleep", "Time asleep and stages", "Allowed"),
  row("HRV", "SDNN samples", "Allow read", "baseline"),
  row("Resting heart rate", "Nightly rate", "Allowed"),
);
const missing = "<section><label>Readiness</label><h2>Not enough data</h2>";
page(
  "permission",
  "Health",
  missing +
    "<p>HRV is unavailable. You can allow read access in Apple Health.</p></section><h2>Read access</h2>" +
    access +
    "<h2>Available measurements</h2>" +
    list(
      row("Sleep", "Ultra 3", "7h 36m", "sleep"),
      row("Resting HR", "Ultra 3", "52 bpm", "resting"),
    ) +
    "<p>Previous readings stay saved. Hearth Fit only reads from Apple Health.</p>",
);
page(
  "baseline",
  "Health",
  missing +
    "<p>6 of 7 nights recorded. One more night is needed for your baseline.</p></section>" +
    list(
      row("HRV", "Ultra 3 · SDNN", "54 ms"),
      row("Resting HR", "Ultra 3", "52 bpm"),
      row("Sleep", "Ultra 3", "7h 36m"),
    ),
);
page(
  "empty",
  "Health",
  missing +
    "<p>No recordings yet. Connect Apple Health or start a workout from Today.</p></section>" +
    action("Choose read permissions", "permission") +
    action("Go to Today", "today", true) +
    "<h2>Timeline</h2><p>Sleep and workouts will appear here.</p>",
);
page(
  "offline",
  "Health",
  '<section class="warn"><b>Offline · Saved at 11:15 AM</b><p>Keep logging workouts. Changes sync when you reconnect.</p></section>' +
    readiness +
    tiles +
    action("Open Today", "today", true),
);
page(
  "today",
  "Today",
  "<section><label>Confirmed workout</label><strong>Upper body</strong><small>35 min · 5 exercises</small></section>" +
    list(
      row("Dumbbell press", "Chest", "3 × 8"),
      row("Seated row", "Back", "3 × 10"),
      row("Shoulder press", "Shoulders", "3 × 8"),
      row("Hammer curl", "Biceps", "2 × 12"),
      row("Triceps extension", "Triceps", "2 × 12"),
    ) +
    list(
      row(
        "Readiness estimate · 86",
        "Your plan is unchanged",
        "Health",
        "readiness",
      ),
    ),
  "Today",
);
page(
  "week",
  "Week",
  list(
    row("Friday", "Run and walk", "Review", "triage"),
    row("Saturday", "Indoor cycling", "45 min", "workout"),
    row("Today’s plan", "Upper body", "35 min", "today"),
  ),
  "Week",
);
page("journal", "Journal", events, "Journal");
page(
  "muscles",
  "Muscles",
  "<h2>Muscle recovery</h2>" +
    list(
      row("Quads", "Indoor cycling · counted once", "Recovering"),
      row("Chest", "Last trained Wednesday", "Ready"),
    ) +
    "<p>Muscle recovery tracks local training load separately from daily readiness.</p>",
  "Muscles",
);
page(
  "light-day",
  "Today",
  '<section class="warn"><b>Consider a lighter day</b><p>Readiness estimate · 49 of 100</p><p>Ultra 3 · 5h sleep, HRV 35 ms vs 50 and resting HR 63 bpm vs 54.</p></section><h2>Confirmed · Unchanged</h2>' +
    list(row("Upper body", "35 min · 5 exercises", "View", "today")) +
    "<p>Only you can change your workout.</p>",
  "Today",
);
page(
  "nap",
  "Afternoon nap",
  list(row("Friday · 2:10–2:35 PM", "Fitbit Air · Health Connect", "25 min")) +
    "<p>This nap is separate from overnight sleep.</p>" +
    action("Timeline", "timeline"),
);
const tabs = {
  Today: "M2 9v6m3-9v12m14-12v12m3-9v6M5 12h14",
  Week: "M3 5h18v16H3zM3 10h18M8 3v4m8-4v4",
  Muscles: "M3 16l4-11h5v4H9l1 5q7-7 11 2v3Q10 23 3 16Z",
  Journal: "M5 3h15v18H5zM3 8h4m-4 7h4m3-7h6m-6 5h6",
  Health: "M12 21C-7 9 6-2 12 6c6-8 19 3 0 15ZM4 12h5l2-3 2 6 2-3h5",
};
function render() {
  const key = location.hash.slice(1) || "health";
  const { title, body, tab } = pages[key] || pages.health;
  document.querySelector("main").innerHTML = `<article>
 <div class="status">11:41<svg width="73" height="16" fill="white"><path d="M0 14V10h3v4zm5 0V7h3v7zm5 0V4h3v10zm5 0V1h3v13zM24 5q9-8 18 0l-2 2q-7-6-14 0zm4 4q5-5 10 0l-2 2q-3-3-6 0zm3 3h4l-2 3z"/><rect x="48" y="2" width="22" height="12" rx="3" fill="none" stroke="white"/><rect x="50" y="4" width="17" height="8" rx="1"/></svg></div>
 <header><img alt="" src="../../../HearthFit/Assets.xcassets/HearthMark.imageset/HearthMark.svg"><h1>${title}</h1>${key === "health" ? '<a href="#triage">Review 1 ›</a>' : key !== tab.toLowerCase() ? '<a href="#health">Health</a>' : ""}</header>${body}</article>
 <footer>${Object.entries(tabs)
   .map(
     ([name, path]) =>
       `<a href="#${name.toLowerCase()}" ${name === tab ? 'aria-current="page"' : ""}><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linejoin="round" stroke-linecap="round"><path d="${path}"/></svg>${name}</a>`,
   )
   .join("")}</footer>
 <nav aria-label="Review screens">${Object.keys(pages)
   .map(
     (id) =>
       `<a href="#${id}" ${key === id ? 'aria-current="page"' : ""}>${id}</a>`,
   )
   .join("")}</nav>`;
  window.scrollTo(0, 0);
}
window.onhashchange = render;
render();
