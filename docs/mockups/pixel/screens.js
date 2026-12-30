const paths = {
  Today: "M3 9l6-6M2 6l4-4M15 21l6-6M18 22l4-4M6 6l12 12",
  Week: "M4 5h16v16H4zM8 3v4m8-4v4M4 10h16M8 14h1m3 0h1m3 0h1M8 17h1m3 0h1",
  Muscles:
    "M10 4a2 2 0 1 0 4 0a2 2 0 1 0-4 0M3 8q9 3 18 0M12 10v4l-4 7m4-7 4 7",
  Journal: "M2 5q5-2 10 1 5-3 10-1v14q-5-2-10 1-5-3-10-1zM12 6v14",
  Health: "M12 21C-7 9 6-2 12 6c6-8 19 3 0 15zM4 12h5l2-4 3 8 2-4h4",
  Sleep: "M20 15A9 9 0 0 1 9 3a9 9 0 1 0 11 12z",
  Strain: "M14 2L4 14h7l-1 8 10-12h-7z",
  Activity:
    "M13 4a1.5 1.5 0 1 0 3 0 1.5 1.5 0 1 0-3 0M5 12l2-4 5-1 4 5h4M12 7l-2 7 5 3 1 5M10 14l-3 6H3",
  Ride: "M1 16a4 4 0 1 0 8 0 4 4 0 1 0-8 0M15 16a4 4 0 1 0 8 0 4 4 0 1 0-8 0M5 16l5-8h6l3 8M8 6h4m3-2h3M10 8l3 8H5",
  Back: "M20 12H4m7-7-7 7 7 7",
  Settings:
    "M3 6h5m4 0h9M3 12h11m4 0h3M3 18h5m4 0h9M8 4h4v4H8zM14 10h4v4h-4zM8 16h4v4H8z",
};
const icon = (name) =>
  `<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"><path d="${paths[name]}"/></svg>`;
const tabs = ["Today", "Week", "Muscles", "Journal", "Health"];
const screens = {};
function page(id, title, body, tab = "Health", back = "health") {
  const root = tabs.includes(title);
  screens[id] =
    `<header>12:30 <svg width="65" height="16" fill="currentColor"><path d="M0 4Q9-2 18 4L9 15ZM22 14L35 1V14ZM42 3H61V14H42ZM62 6H64V11H62Z"/></svg></header>
<article id="${id}"><div class="row">${root ? "" : link(back, icon("Back"))}<h1 class="grow">${title}</h1>${root ? link("permissions", icon("Settings")) : ""}</div>${body}</article>
<nav>${tabs.map((t) => link(t.toLowerCase(), icon(t) + t, t === tab ? "active" : "")).join("")}</nav>`;
}
function link(id, label, cls = "") {
  return `<a href="#${id}" class="${cls}">${label}</a>`;
}
const button = (id, label, primary = true) =>
  link(id, label, "button" + (primary ? " primary" : ""));
const card = (body, cls = "", tone = "blue") =>
  `<section class="${cls}" style="--tone:var(--${tone})">${body}</section>`;
const row = (left, right) => `<div class="spread">${left}${right}</div>`;
const lines = (...items) => `<div>${items.join("")}</div>`;
function line(title, note = "", value = "", id = "", symbol = "") {
  return `<div class="line">${symbol ? `<span class="icon">${icon(symbol)}</span>` : ""}<div class="grow"><b>${title}</b>${note ? `<small>${note}</small>` : ""}</div>${value ? `<b>${value}</b>` : ""}${id ? link(id, "›", "arrow") : ""}</div>`;
}
const track = (percent, tone = "blue") =>
  `<div class="track"><i style="width:${percent}%;--tone:var(--${tone})"></i></div>`;
function chart(data, base, height = 94) {
  const low = Math.min(...data, base) - 1,
    high = Math.max(...data, base) + 1;
  const y = (n) => height - 5 - ((n - low) / (high - low)) * (height - 10);
  const points = data
    .map((n, i) => [4 + (332 * i) / (data.length - 1), y(n)])
    .join(" ");
  return `<svg class="chart" viewBox="0 0 340 ${height}"><polygon points="4,${height} ${points} 336,${height}" fill="currentColor" opacity=".08"/><path d="M0 ${y(base)}h340" stroke="#aab9cd" stroke-dasharray="4 4"/><polyline points="${points}" stroke="currentColor" stroke-width="3" stroke-linejoin="round" fill="none"/><circle cx="336" cy="${y(data.at(-1))}" r="4" fill="currentColor"/></svg>`;
}
const axis = (labels) =>
  `<div class="axis">${labels
    .split(" ")
    .map((v) => `<span>${v}</span>`)
    .join("")}</div>`;
const days = axis("Thu Fri Sat Sun Mon Tue Wed");
const ring = `<div class="ring"><svg viewBox="0 0 120 120"><g fill="none" stroke-width="9"><circle cx="60" cy="60" r="53" stroke="#304055"/><circle cx="60" cy="60" r="53" pathLength="100" stroke-dasharray="86 14" stroke-linecap="round" transform="rotate(-90 60 60)" stroke="#69ceff"/></g></svg><strong>86</strong></div>`;
const ready = card(
  `<div class="row">${ring}<div class="grow"><em>Readiness · Estimate</em><h2>Well recovered</h2><small>Ultra 3 · Last night</small></div>${link("readiness", "›", "arrow")}</div>`,
  "hero",
);
const measures = lines(
  line("Sleep", "Ultra 3 · 8 h goal", "7 h 36 m", "sleep", "Sleep"),
  line("Strain estimate", "Ride + steps", "62", "strain", "Strain"),
  line("HRV · SDNN", "Ultra 3 · Baseline 50 ms", "54 ms", "hrv", "Health"),
  line(
    "Resting heart rate",
    "Ultra 3 · Baseline 54 bpm",
    "52 bpm",
    "resting",
    "Health",
  ),
);
const activity = line(
  "Daily activity",
  "6.1 km  ·  540 active kcal",
  "8,000 steps",
  "activity",
  "Activity",
);
page(
  "health",
  "Health",
  row("<em>Wednesday · Today</em>", link("timeline", "Timeline  ›")) +
    ready +
    card(measures) +
    card(activity) +
    card(
      lines(
        line(
          "Muscle recovery",
          "Based on training history",
          "",
          "muscles",
          "Muscles",
        ),
        line(
          "Review overlaps",
          "Yesterday · Run and walk",
          "1 pair",
          "triage",
          "Journal",
        ),
      ),
    ),
);
page(
  "readiness",
  "Readiness",
  ready +
    card(`<em>How the estimate adds up</em>
${line("HRV · 40%", "54 ms vs 50 ms baseline", "83 / 100", "hrv")}${track(83)}
${line("Resting heart rate · 30%", "52 bpm vs 54 bpm baseline", "82 / 100", "resting")}${track(82)}
${line("Sleep · 30%", "7 h 36 m of 8 h goal", "95 / 100", "sleep")}${track(95)}
<p>We weight the unrounded estimates, then round the result to 86 out of 100.</p>`) +
    card(
      "<h2>Your baseline</h2><p>Each heart measure uses its own median from the previous 28 days on Ultra 3. Today is excluded.</p>",
    ) +
    button("today", "See today’s plan", false),
);
const sleepBars = [6.5, 7.1, 8.3, 7.8, 6.8, 7.4, 7.6];
page(
  "sleep",
  "Sleep",
  card(
    `<em>Ultra 3 · Last night</em>${row("<strong>7 h 36 m</strong>", link("goal", "8 h goal  ›"))}${track(95, "purple")}${row("<p>10:30 pm – 6:30 am</p>", "<b>95% efficiency</b>")}<p>8 h in bed · 24 min awake</p>`,
    "hero",
    "purple",
  ) +
    card(
      `<h2>Sleep stages</h2><div class="track" style="height:26px">${[5, 40, 30, 20, 16, 6, 32, 25, 25, 28, 7, 55, 17, 32, 32, 6, 28, 0, 38, 38].map((v, i) => `<i style="flex:${v};background:var(--${["warn", "blue", "purple", "blue", "green"][i % 5]})"></i>`).join("")}</div>${lines(
        ...[
          "Deep|1 h 12 m|purple",
          "Core|4 h 30 m|blue",
          "REM|1 h 54 m|green",
          "Awake|24 m|warn",
        ].map((s) => {
          const [name, v, c] = s.split("|");
          return line(
            `<span style="color:var(--${c})">●</span>　${name}`,
            "",
            v,
          );
        }),
      )}`,
    ) +
    card(
      `${row("<h2>Last 7 nights</h2>", "<p>8 h goal</p>")}<svg class="chart" viewBox="0 0 340 92">${sleepBars.map((n, i) => `<rect x="${4 + i * 51}" y="${92 - 10 * n}" width="25" height="${10 * n}" fill="${i === 6 ? "#bca6ff" : "#70619c"}"/>`).join("")}<path d="M0 12h340" stroke="white" stroke-dasharray="4 4"/></svg>${days}`,
    ),
);
page(
  "goal",
  "Sleep goal",
  card(
    "<em>Nightly target</em><strong>−　8 h 00 m　+</strong><p>Used for the sleep part of your readiness estimate.</p>",
  ) + button("sleep", "Save goal"),
  "Health",
  "sleep",
);

for (const hrv of [true, false]) {
  const data = hrv
    ? [
        48, 49, 47, 51, 50, 52, 49, 50, 53, 51, 50, 47, 50, 51, 48, 49, 50, 53,
        49, 52, 50, 51, 49, 48, 52, 50, 49, 53, 51, 54,
      ]
    : [
        55, 56, 53, 54, 55, 52, 54, 53, 54, 57, 55, 54, 52, 53, 55, 56, 54, 54,
        52, 53, 54, 56, 55, 56, 53, 55, 54, 51, 53, 52,
      ];
  const base = hrv ? 50 : 54,
    unit = hrv ? "ms" : "bpm",
    tone = hrv ? "green" : "orange";
  page(
    hrv ? "hrv" : "resting",
    hrv ? "Heart rate variability" : "Resting heart rate",
    card(
      `<em>Last night · Ultra 3</em>${row(`<strong>${data.at(-1)} ${unit}</strong>`, `<b>${hrv ? "+4" : "−2"} ${unit} vs baseline</b>`)}<p>${hrv ? "SDNN · Nightly median" : "Resting pulse · Nightly median"}</p>`,
      "hero",
      tone,
    ) +
      [7, 30]
        .map((n) =>
          card(
            row(
              `<h2>Last ${n} days</h2>`,
              `<p>┄ Baseline ${base} ${unit}</p>`,
            ) +
              chart(data.slice(-n), base, 80) +
              (n === 7 ? days : axis("30d 20d 10d Today")),
            "",
            tone,
          ),
        )
        .join("") +
      card(
        `<h2>Baseline by device and method</h2><p>Median of the previous 28 days. Other watches ${hrv ? "and RMSSD readings " : ""}have separate baselines.</p>${line(hrv ? "Fitbit Air · RMSSD" : "Fitbit Air · Resting pulse", "Separate history", hrv ? "42 ms" : "56 bpm")}`,
      ),
  );
}
page(
  "strain",
  "Strain",
  card(
    `<em>Today · Load estimate</em>${row("<strong>62</strong>", "<b>+11 vs average</b>")}<div class="track" style="height:16px"><i style="flex:54"></i><i style="flex:8;background:var(--green)"></i></div>${row("<p>Ride · 54</p>", "<p>Steps · 8</p>")}`,
    "hero",
  ) +
    card(
      `<h2>What counted</h2>${lines(line("Indoor cycling", "Peloton · 45 min × effort 6 ÷ 5", "54", "workout", "Ride"), line("Daily movement", "Ultra 3 · 8,000 steps ÷ 1,000", "8", "activity", "Activity"))}<p>Peloton and Pixel recorded the same ride. Only the Peloton ride counts.</p>`,
    ) +
    card(
      row("<h2>Previous 7 days</h2>", "<p>Average · 51</p>") +
        chart([43, 57, 32, 68, 48, 39, 70], 51) +
        axis("Wed Thu Fri Sat Sun Mon Tue"),
    ) +
    card(
      "<p>Effort comes from your workout review. Without a rating, we use 5 out of 10.</p>",
    ),
);
page(
  "activity",
  "Daily activity",
  card(
    `<em>Today · Ultra 3</em><strong>8,000 steps</strong>${chart([0, 0, 0, 0, 0, 0, 450, 1270, 3800, 4200, 4400, 5300, 8000], 4000, 120)}${axis("Midnight 4am 8am Noon")}`,
    "hero",
  ) +
    `<div class="pair">${card("<em>Walking</em><strong>6.1 km</strong><p>Ultra 3</p>") + card("<em>Active energy</em><strong>540 kcal</strong><p>Ultra 3</p>")}</div>` +
    card(
      `<h2>How totals are counted</h2><p>Ultra 3 takes priority when recordings overlap. Pixel fills gaps. Each interval counts once.</p>${lines(line("Ultra 3", "Apple Health", "Primary watch"), line("Pixel", "Health Connect", "Overlapping"))}`,
    ) +
    button("timeline", "View timeline", false),
);
const ride = line(
  "Indoor cycling",
  "10:00 – 10:45 am · Peloton + Pixel",
  "45 min",
  "workout",
  "Ride",
);
const reviewRows = lines(
  line(
    "Walk · Pixel",
    "10:38 – 10:52 am · Possible duplicate",
    "14 min",
    "triage",
    "Activity",
  ),
  line(
    "Run · Ultra 3",
    "10:00 – 10:52 am · Possible duplicate",
    "52 min",
    "triage",
    "Activity",
  ),
);
const warning = card(
  "<em>Possible duplicate</em><p>Both workouts count for now. Daily totals may include duplicates.</p>",
  "warn",
);
page(
  "timeline",
  "Timeline",
  row("<em>Today</em>", link("triage", "Review 1 pair  ›")) +
    card(
      lines(
        ride,
        line(
          "Sleep · Ultra 3",
          "10:30 pm – 6:30 am · 2 recordings",
          "7 h 36 m",
          "night",
          "Sleep",
        ),
      ),
    ) +
    "<em>Yesterday · 2 workouts · 66 min</em>" +
    warning +
    card(
      lines(
        line("Nap · Ultra 3", "2:00 – 2:25 pm", "25 min", "nap", "Sleep"),
        reviewRows,
      ),
    ) +
    button("triage", "Review overlap", false),
);
page(
  "night",
  "Sleep recordings",
  card(
    "<em>One night · Two originals</em><strong>7 h 36 m</strong><p>Ultra 3 includes sleep stages, so it supplies the night’s totals.</p>",
    "hero",
  ) +
    card(
      lines(
        line(
          "Ultra 3 · Apple Health",
          "10:30 pm – 6:30 am · Stages",
          "7 h 36 m",
          "sleep",
        ),
        line(
          "Fitbit Air · Health Connect",
          "10:35 pm – 6:28 am · No stages",
          "7 h 39 m",
        ),
      ),
    ),
  "Health",
  "timeline",
);
page(
  "nap",
  "Nap",
  card(
    "<em>Yesterday · Ultra 3</em><strong>25 min</strong><p>2:00 – 2:25 pm · Apple Health</p><p>Recorded separately from overnight sleep.</p>",
    "hero",
  ),
  "Health",
  "timeline",
);
const source = (peloton) =>
  line(
    peloton ? "Peloton · Primary" : "Pixel",
    peloton ? "10:00 – 10:45 am · HR, km, kcal" : "10:01 – 10:46 am · km, kcal",
    peloton ? "6 pts" : "3 pts",
    peloton ? "peloton" : "pixel",
    "Ride",
  );
page(
  "workout",
  "Indoor cycling",
  card(
    `<em>Today · Peloton · 10:00 – 10:45 am</em><strong>45 min</strong>${row("<b>18.2 km</b>", "<b>360 active kcal</b>")}${chart([90, 100, 111, 118, 125, 133, 123, 129, 147, 155, 146, 143, 132, 139, 141, 153, 140, 128, 112], 130, 78)}${row("<p>Heart rate · Peloton</p>", "<b>Peak 155 bpm</b>")}`,
    "hero",
  ) +
    card(
      lines(
        line("Your effort", "Workout review", "6 / 10"),
        line("Strain estimate", "45 min × 6 ÷ 5", "54", "strain"),
      ),
    ) +
    card(
      `${row("<h2>Original recordings</h2>", link("split", "Split"))}${lines(source(true), source(false))}<p>Auto-merged. Peloton wins on detail with a heart rate series worth 3 extra points. Only one ride counts toward totals and recovery.</p>`,
    ) +
    button("pixel", "Choose primary recording", false),
  "Health",
  "timeline",
);
for (const peloton of [true, false]) {
  page(
    peloton ? "peloton" : "pixel",
    "Original recording",
    card(
      `<em>${peloton ? "Primary · Peloton" : "Alternate · Pixel"} · Health Connect</em><strong>Indoor cycling</strong><p>${peloton ? "10:00 – 10:45" : "10:01 – 10:46"} am · 45 min</p>`,
      "hero",
    ) +
      card(
        `${row("<h2>Recording detail</h2>", `<b>${peloton ? 6 : 3} points</b>`)}${lines(line("Heart rate series", peloton ? "Peak 155 bpm" : "Unavailable", peloton ? "+3" : ""), line("Distance", peloton ? "18.2 km" : "18.0 km", "+2"), line("Active energy", peloton ? "360 kcal" : "354 kcal", "+1"))}${peloton ? chart([90, 100, 111, 118, 125, 133, 123, 129, 147, 155, 146, 143, 132, 139, 141, 153, 140, 128, 112], 130) : "<p>Choosing Pixel keeps the heart rate series labeled Peloton.</p>"}`,
      ) +
      card(
        "<p>Changing the primary updates the ride summary. Both originals and your review stay saved.</p>",
      ) +
      button(
        peloton ? "workout" : "manual",
        peloton ? "Keep Peloton as primary" : "Make Pixel primary",
      ),
    "Health",
    "workout",
  );
}
page(
  "manual",
  "Indoor cycling",
  card(
    "<em>Pixel · Selected manually</em><strong>45 min</strong><p>10:01 – 10:46 am · 18.0 km · 354 active kcal</p>",
    "hero",
  ) +
    card(
      lines(
        line("Heart rate · Peloton", "Peak 155 bpm", "", "peloton"),
        line("Pixel · Primary", "Health Connect", "", "pixel"),
      ),
    ) +
    button("workout", "Undo"),
  "Health",
  "workout",
);
const comparison = card(
  `<em>Yesterday · 14 min overlap</em><b>Run · Ultra 3　 10:00 – 10:52 am</b>${track(100)}<b>Walk · Pixel　 10:38 – 10:52 am</b><div class="track" style="justify-content:end"><i style="width:26.92%;background:var(--warn)"></i></div>${axis("10:00 10:26 10:52")}<p>The whole walk falls inside the run (27% of the run). The activity types differ and the starts are 38 minutes apart.</p>`,
);
page(
  "triage",
  "Review overlap",
  warning +
    comparison +
    card(
      `${reviewRows}<p>Both originals stay saved. Your choice carries over after sync and restart.</p>`,
    ) +
    `<div class="actions">${button("separate", "Keep separate", false) + button("merge", "Merge")}</div>`,
  "Health",
  "timeline",
);
for (const [id, title, text] of [
  [
    "merge",
    "Workouts merged",
    "One 52 min run counts. The 14 min walk stays attached as an original.",
  ],
  [
    "separate",
    "Kept separate",
    "Both workouts count toward yesterday’s 66 min. They won’t merge on the next sync.",
  ],
  [
    "split",
    "Ride split",
    "Both rides now count separately. Sync won’t merge them again.",
  ],
]) {
  const split = id === "split";
  page(
    id,
    title,
    card(
      `<em>Decision saved</em><h2>${text}</h2><p>Both originals are preserved.</p>`,
      "hero",
      "green",
    ) +
      card(
        split
          ? lines(
              line("Peloton", "10:00 – 10:45 am", "45 min", "peloton"),
              line("Pixel", "10:01 – 10:46 am", "45 min", "pixel"),
            )
          : lines(
              line("Run · Ultra 3", "10:00 – 10:52 am", "52 min"),
              line("Walk · Pixel", "10:38 – 10:52 am", "14 min"),
            ),
      ) +
      button(split ? "workout" : "triage", "Undo", false),
    "Health",
    "timeline",
  );
}

const plan = card(
  `${row("<em>Full gym · 30 min</em>", '<span class="chip">Edit plan</span>')}<strong>Push</strong><p>5 lifts · 15 work sets · 4 warm-ups</p>${lines(...["Bench press", "Incline dumbbell press", "Shoulder press", "Lateral raise", "Triceps pushdown"].map((name, i) => line(name, "", ["3 × 6", "3 × 8", "3 × 8", "3 × 12", "3 × 12"][i], "", "Today")))}`,
);
const start =
  '<div class="actions"><span class="button">Guide</span><span class="button primary">Start workout</span></div>';
page(
  "today",
  "Today",
  row("<em>Wednesday</em>", '<span class="chip">Routines</span>') +
    card(
      line(
        "Readiness estimate · 86",
        "Well recovered · Ultra 3",
        "",
        "readiness",
        "Health",
      ),
      "hero",
    ) +
    plan +
    start,
  "Today",
);
page(
  "light",
  "Today",
  card(
    '<em>Readiness estimate · 41</em><h2>Consider a light day</h2><p>Short sleep and lower HRV on Ultra 3. Your confirmed Push plan stays as selected.</p><div class="actions"><span class="chip">Preview light day</span><b>Keep Push</b></div>',
    "warn",
  ) +
    plan +
    start,
  "Today",
);
page(
  "week",
  "Week",
  card(
    `<em>Working sets · This week</em>${axis("Mon Tue Wed Thu Fri Sat Sun")}${axis("15 12 — — — — —")}<strong>27 sets</strong>`,
    "hero",
  ) +
    card(
      [
        ["Push", 15, "blue"],
        ["Pull", 12, "purple"],
        ["Legs", 0, "orange"],
        ["Core", 0, "green"],
      ]
        .map(([t, n, c]) => line(t, "", n + " / 18") + track((100 * n) / 18, c))
        .join(""),
    ) +
    card(
      line("Next in rotation", "Push · Full gym", "30 min", "today", "Today"),
    ),
  "Week",
);
page(
  "muscles",
  "Muscles",
  card(
    "<em>Recovery estimates</em><h2>Lowest recovery first</h2><p>Based on sets and reviewed workouts. Each merged workout counts once, independently of readiness.</p>",
    "hero",
  ) +
    card(
      ["Quads", "Glutes", "Hamstrings", "Back", "Chest", "Triceps"]
        .map(
          (t, i) =>
            line(t, "", [46, 58, 63, 78, 92, 95][i] + "%") +
            track([46, 58, 63, 78, 92, 95][i], i < 3 ? "orange" : "blue"),
        )
        .join(""),
    ),
  "Muscles",
);
page(
  "journal",
  "Journal",
  row("<em>Recent workouts</em>", link("timeline", "Full timeline  ›")) +
    card("<em>Today · 1 workout</em>" + ride) +
    card("<em>Yesterday · 66 min</em>" + reviewRows) +
    warning +
    button("triage", "Review overlap") +
    card(
      line("Push · Full gym", "Monday · 15 work sets", "30 min", "", "Today"),
    ),
  "Journal",
);
page(
  "empty",
  "Health",
  card(
    `<div class="icon">${icon("Health")}</div><strong>No readings yet</strong><p>Choose which records Hearth Fit can read from Health Connect. You can keep training without connecting.</p>${button("permissions", "Choose read access")}`,
    "hero",
  ) +
    card(
      lines(
        ...[
          "Readiness estimate",
          "Sleep",
          "Strain estimate",
          "HRV",
          "Resting heart rate",
          "Daily activity",
        ].map((t) => line(t, "", "—")),
      ),
    ) +
    button("today", "Go to Today", false),
);
page(
  "baseline",
  "Health",
  card(
    "<em>Readiness estimate</em><h2>Not enough data</h2><strong>6 of 7 days</strong>" +
      track(600 / 7) +
      "<p>HRV and resting heart rate each need at least 7 days in the previous 28. Today doesn’t count.</p>",
    "hero",
  ) +
    card(
      lines(
        line("Sleep", "Ultra 3", "7 h 36 m", "sleep"),
        line("HRV · SDNN", "Ultra 3 · Building baseline", "54 ms"),
        line("Resting heart rate", "Ultra 3 · Building baseline", "52 bpm"),
        line("Strain estimate", "Ride and steps", "62", "strain"),
        activity,
      ),
    ),
);
page(
  "permissions",
  "Read access",
  card(
    "<em>Health Connect · Read only</em><h2>Choose what to share</h2><p>Turning access off stops new reads. Saved records stay on your device.</p>",
    "hero",
  ) +
    card(
      lines(
        ...[
          "Sleep",
          "Heart rate variability",
          "Resting heart rate",
          "Workouts",
          "Steps",
          "Distance",
          "Active energy",
        ].map((t, i) =>
          line(t, "", `<div class="toggle ${i === 1 ? "" : "on"}"></div>`),
        ),
      ),
    ) +
    button("missing", "Done"),
);
page(
  "missing",
  "Health",
  card(
    "<em>Readiness estimate</em><h2>Not enough data</h2><p>HRV access is off. Allow reads in Health Connect to include nightly HRV.</p>" +
      button("permissions", "Manage read access", false),
    "warn",
  ) +
    card(
      lines(
        line("Sleep", "Pixel", "7 h 36 m"),
        line("HRV", "Permission needed", "—", "permissions"),
        line("Resting heart rate", "Pixel", "52 bpm"),
        line("Strain estimate", "Ride and steps", "62", "strain"),
        activity,
      ),
    ),
);
page(
  "offline",
  "Health",
  card(
    "<em>Offline · Last sync 11:58 am</em><h2>Showing saved data</h2><p>Review decisions and logged sets will sync when you reconnect.</p>",
    "warn",
  ) +
    ready +
    card(measures) +
    button("today", "Train offline", false),
);
function render() {
  document.querySelector("main").innerHTML =
    screens[location.hash.slice(1)] || screens.health;
  const current = document.querySelector("article").id;
  document
    .querySelectorAll(`article a.arrow[href="#${current}"]`)
    .forEach((a) => a.remove());
  scrollTo(0, 0);
}
onhashchange = render;
render();
