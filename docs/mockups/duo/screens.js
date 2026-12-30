const screens = {};
const icons = {
  Today: "M2 9v6m3-9v12m14-12v12m3-9v6M5 12h14",
  Week: "M3 5h18v16H3zM7 3v4m10-4v4M3 10h18M7 14h2m5 0h2m-9 3h2",
  Muscles: "M10 4a2 2 0 1 0 4 0a2 2 0 1 0-4 0M5 9l7-1 7 1m-7-1v6m-4 7 4-7 4 7",
  Journal: "M5 3h15v18H5a2 2 0 0 1 0-4h15M3 19V5q0-2 2-2m3 0v14",
  Health: "M2 12h6l2-8 4 16 2-8h6",
};
const box = (s) => '<div class="box">' + s + "</div>";
const cap = (s) => '<div class="cap">' + s + "</div>";
const title = (s) => "<h2>" + s + "</h2>";
const note = (s) => "<p>" + s + "</p>";
const alertBox = (s) => '<div class="alert">' + s + "</div>";
const link = (to, s) => `<a href="#${to}">${s}</a>`;
const btn = (s, to, primary = false) =>
  `<a class="btn ${primary ? "primary" : ""}" href="#${to}">${s}</a>`;
const actions = (...a) => '<div class="actions">' + a.join("") + "</div>";
function row(name, value = "", detail = "", to = "") {
  const tag = to ? "a" : "div";
  return `<${tag} class="row" ${to ? 'href="#' + to + '"' : ""}><div>${name}${detail ? "<small>" + detail + "</small>" : ""}</div><b>${value}${to ? " ›" : ""}</b></${tag}>`;
}
const bar = (n, c = "blue") =>
  `<div class="track"><i style="width:${n}%;background:var(--${c})"></i></div>`;
function chart(data, base, color = "blue") {
  const range = Math.max(...data.map((x) => Math.abs(x - base))) || 1;
  const y = (x) => 56 - (43 * (x - base)) / range;
  const points = data
    .map((x, i) => [6 + (328 * i) / (data.length - 1), y(x)].join(","))
    .join(" ");
  return `<svg class="chart" viewBox="0 0 340 120" aria-label="Trend relative to ${base}"><path d="M0 12H340M0 100H340" stroke="#304055"/><path d="M0 56H340" stroke="#aab9cd" stroke-dasharray="5 5"/><polygon points="6,110 ${points} 334,110" fill="var(--${color})" opacity=".09"/><polyline points="${points}" stroke="var(--${color})" stroke-width="3" stroke-linejoin="round" fill="none"/><circle cx="334" cy="${y(data.at(-1))}" r="5" fill="var(--${color})"/></svg>`;
}
function gauge(score) {
  return `<div class="ring"><svg viewBox="0 0 144 144"><g fill="none" stroke-width="10" transform="rotate(-90 72 72)"><circle cx="72" cy="72" r="63" stroke="#304055"/><circle cx="72" cy="72" r="63" stroke="#72ddb6" pathLength="100" stroke-dasharray="${score} 100" stroke-linecap="round"/></g></svg><div><strong>${score}</strong><small>of 100</small></div></div>`;
}
function page(
  id,
  name,
  left,
  right,
  foot,
  tab = "Health",
  date = "Wed, Jun 17",
) {
  screens[id] = { name, left, right, foot, tab, date };
}
const source = "Ultra 3 · Apple Health";
const metrics =
  row("Sleep", "7h 36m", "8h goal", "sleep") +
  row("Strain estimate", "62", "1 workout + movement", "strain") +
  row("HRV · SDNN", "54 ms", "50 ms baseline", "hrv") +
  row("Resting heart rate", "52 bpm", "54 bpm baseline", "resting");
const hero = box(
  '<div class="hero">' +
    gauge(86) +
    "<div>" +
    cap("Estimate") +
    title("Readiness") +
    note("Sleep near goal<br>HRV above baseline") +
    link("readiness", "View inputs ›") +
    "</div></div>",
);
const activity = row(
  "Daily activity",
  "8,000 steps",
  "26.4 km · 680 active kcal",
  "activity",
);
const ride = row(
  "Indoor cycling",
  "45 min",
  "10:00 · Peloton + Pixel",
  "workout",
);
const sleep = row(
  "Sleep",
  "7h 36m",
  "22:30 – 06:30 · Ultra 3 + Fitbit Air",
  "sleep",
);
const muscle = row(
  "Muscle recovery",
  "Muscles",
  "Separate from readiness",
  "muscles",
);
const inbox = row(
  '<span class="warn">Possible duplicate</span>',
  "Review",
  "Yesterday · Run and walk",
  "triage",
);
const healthRight =
  title("Today") +
  box(
    activity +
      ride +
      row("Timeline", "View all", "Workouts and sleep", "timeline"),
  ) +
  box(inbox + muscle);
const healthFoot =
  source +
  " · Synced 15:42<span>" +
  link("permission", "Read access ›") +
  "</span>";
page("health", "Health", hero + box(metrics), healthRight, healthFoot);
page(
  "readiness",
  "Readiness",
  hero +
    title("Last night") +
    box(
      row("HRV · SDNN", "54 ms", "Baseline 50 ms", "hrv") +
        row("Resting heart rate", "52 bpm", "Baseline 54 bpm", "resting") +
        row("Sleep", "7h 36m", "Goal 8h", "sleep"),
    ),
  title("How you reached 86") +
    box(
      cap("Weighted contributions") +
        row("HRV · 40%", "33.20") +
        bar(83, "green") +
        row("Resting heart rate · 30%", "24.72") +
        bar(82.4, "purple") +
        row("Sleep · 30%", "28.50") +
        bar(95) +
        row("Estimate before rounding", "86.42"),
    ) +
    note(
      "Baselines use the median of the previous 28 days, excluding today. Each needs at least 7 days.",
    ),
  source +
    " · Calculated locally<span>" +
    link("today", "See today’s plan ›") +
    "</span>",
);
page(
  "sleep",
  "Sleep",
  box(
    cap("Time asleep · Ultra 3") +
      "<strong>7h 36m</strong>" +
      note("22:30 – 06:30 · 8h in bed · 95% efficiency") +
      bar(95) +
      row("Sleep goal", "8h · Edit"),
  ) +
    title("Last 7 nights") +
    box(
      chart([7.3, 7.8, 6.9, 8.2, 7.1, 7.45, 7.6], 8, "purple") +
        note("Jun 11 – 17 · Dashed line shows the 8h goal"),
    ),
  title("Sleep stages") +
    box(
      '<div class="track" style="height:22px">' +
        [24, 96, 276, 84]
          .map(
            (n, i) =>
              `<i style="flex:${n};background:var(--${["gold", "green", "blue", "purple"][i]})"></i>`,
          )
          .join("") +
        "</div>" +
        ["Awake", "REM", "Core", "Deep"]
          .map((s, i) =>
            row(
              '<span style="color:var(--' +
                ["gold", "green", "blue", "purple"][i] +
                ')">●</span> ' +
                s,
              ["24m", "1h 36m", "4h 36m", "1h 24m"][i],
            ),
          )
          .join(""),
    ) +
    box(
      row("Originals", "2", "Ultra 3 supplied stages", "night") +
        note("The overlapping Fitbit Air session adds no extra time."),
    ),
  source,
);
page(
  "night",
  "Original sleep recordings",
  title("Ultra 3") +
    box(
      cap("Primary · Apple Health") +
        "<strong>7h 36m</strong>" +
        row("In bed", "22:30 – 06:30") +
        row("Stages", "Available", "Awake, REM, Core and Deep", "sleep"),
    ),
  title("Fitbit Air") +
    box(
      cap("Health Connect") +
        "<strong>7h 31m</strong>" +
        row("Recorded", "22:44 – 06:15") +
        row("Stages", "Unavailable"),
    ) +
    note(
      "Both devices recorded the same night. The session with stages supplies the sleep total.",
    ),
  link("timeline", "‹ Timeline"),
);
const history = [42, 56, 38, 61, 44, 51, 58];
page(
  "strain",
  "Strain",
  box(
    cap("Daily load · Estimate") +
      "<strong>62</strong>" +
      note("12 above the previous 7-day average"),
  ) +
    title("Previous 7 days") +
    box(chart(history, 50, "green") + note("Jun 10 – 16 · Average 50")),
  title("What counted") +
    box(
      row(
        "Indoor cycling",
        "54",
        "Peloton · 45 min × effort 6 ÷ 5",
        "workout",
      ) +
        bar(87, "green") +
        row("Movement", "8", "Ultra 3 · 8,000 steps ÷ 1,000", "activity") +
        bar(13) +
        row("Total estimate", "62"),
    ) +
    note(
      "Your review sets effort on a scale of 1–10. Unreviewed workouts use 5.",
    ) +
    note(
      "Peloton and Pixel recorded the same ride. Only one workout contributes load.",
    ),
  "Hearth Fit review · Peloton · Ultra 3",
);
for (const [id, name, method, unit, base, delta, other] of [
  ["hrv", "Heart rate variability", "SDNN", "ms", 50, 4, "Fitbit Air · RMSSD"],
  [
    "resting",
    "Resting heart rate",
    "Resting HR",
    "bpm",
    54,
    -2,
    "Fitbit Air · Resting HR",
  ],
]) {
  const data = [
    1,
    -2,
    0,
    3,
    -4,
    0,
    2,
    0,
    -1,
    -1,
    2,
    -3,
    1,
    0,
    0,
    3,
    -2,
    0,
    2,
    -3,
    1,
    0,
    -1,
    2,
    -4,
    0,
    1,
    -2,
    0,
    delta,
  ].map((n) => base + n * (delta > 0 ? 1 : -1));
  page(
    id,
    name,
    box(
      cap("Last night · " + method) +
        "<strong>" +
        data.at(-1) +
        " " +
        unit +
        "</strong>" +
        note(
          Math.abs(delta) +
            " " +
            unit +
            (delta > 0 ? " above" : " below") +
            " your " +
            base +
            " " +
            unit +
            " baseline",
        ),
    ) +
      title("Baseline") +
      box(
        row(
          "Ultra 3 · " + method,
          base + " " + unit,
          "Primary watch · 28 prior days",
        ) + row(other, id === "hrv" ? "43 ms" : "55 bpm", "Separate baseline"),
      ) +
      note("Each device and method has its own median. Today is excluded."),
    box(
      cap("7 nights · Jun 11 – 17") +
        chart(data.slice(-7), base) +
        note("Dashed line · " + base + " " + unit + " baseline"),
    ) +
      box(
        cap("30 nights · May 19 – Jun 17") +
          chart(data, base, "green") +
          note("Ultra 3 · " + method),
      ),
    source + " · Nightly measurements",
  );
}
page(
  "activity",
  "Daily activity",
  title("Movement") +
    box(
      cap("Steps · Ultra 3") +
        "<strong>8,000</strong>" +
        chart([410, 750, 1340, 2390, 3110, 4750, 5220, 6120, 8000], 4000) +
        note("Cumulative steps · Midnight to 15:42"),
    ) +
    box(row("Movement load", "8", "Strain estimate", "strain")),
  title("Daily totals") +
    box(
      row("Distance", "26.4 km", "6.4 km walking + 20 km cycling") +
        row("Active energy", "680 kcal", "260 walking + 420 cycling") +
        ride,
    ) +
    title("Source priority") +
    note(
      "Ultra 3 supplies walking totals. Watch samples take priority where phone intervals overlap. The Peloton ride counts once.",
    ),
  "Ultra 3 · Peloton<span>" + link("timeline", "Open timeline ›") + "</span>",
);
const pair =
  row(
    "Run · Ultra 3",
    "52 min",
    "10:00 – 10:52 · Possible duplicate",
    "triage",
  ) +
  row("Walk · Pixel", "14 min", "10:38 – 10:52 · Possible duplicate", "triage");
const warning = alertBox(
  "Both workouts count separately. Tuesday’s totals may include duplicates.",
);
page(
  "timeline",
  "Timeline",
  title("Today") +
    box(row("Nap", "25 min", "14:10 – 14:35 · Ultra 3", "nap") + ride + sleep) +
    note(
      "Two ride recordings and two overnight sessions each count once. The nap stays separate.",
    ),
  title("Yesterday") +
    box(pair) +
    warning +
    btn("Review overlap", "triage", true),
  link("journal", "Workout journal ›"),
);
page(
  "nap",
  "Afternoon nap",
  title("Ultra 3") +
    box(
      cap("Apple Health · Original") +
        "<strong>25 min</strong>" +
        row("Recorded", "14:10 – 14:35") +
        row("Stages", "Unavailable"),
    ),
  title("Separate sleep session") +
    box(sleep) +
    note(
      "This nap started after last night’s session ended. Morning readiness uses overnight sleep.",
    ),
  link("timeline", "‹ Timeline"),
);
page(
  "workout",
  "Indoor cycling",
  box(
    cap("Peloton · 10:00 – 10:45") +
      "<strong>45 min</strong>" +
      row("Distance", "20 km") +
      row("Active energy", "420 kcal") +
      row("Review effort", "6 / 10", "Hearth Fit") +
      row("Strain estimate", "54", "45 × 6 ÷ 5", "strain"),
  ) +
    note(
      "One ride in Journal, daily totals, muscle recovery and strain. Both recordings are preserved.",
    ),
  title("Two recordings") +
    box(
      row(
        "Peloton · Primary",
        "6 pts",
        "Heart rate series +3, distance +2, energy +1",
        "originals",
      ) + row("Pixel", "3 pts", "Distance +2, energy +1", "originals"),
    ) +
    note(
      "Peloton wins on recording richness because it also captured heart rate.",
    ) +
    btn("Compare originals", "originals", true) +
    actions(btn("Choose primary", "originals"), btn("Split", "split")),
  "Automatically merged<span>" +
    link("muscles", "Muscle recovery ›") +
    "</span>",
);
page(
  "originals",
  "Original recordings",
  title("Peloton") +
    box(
      cap("Primary · Apple Health · 6 pts") +
        row("Indoor cycling", "10:00 – 10:45") +
        row("Distance", "20 km") +
        row("Active energy", "420 kcal") +
        row("Heart rate series", "142 bpm avg") +
        chart(
          [
            85, 104, 117, 140, 155, 143, 150, 160, 155, 167, 149, 147, 160, 156,
            142,
          ],
          142,
        ),
    ),
  title("Pixel") +
    box(
      cap("Health Connect · 3 pts") +
        row("Stationary cycling", "10:03 – 10:47") +
        row("Distance", "19.8 km") +
        row("Active energy", "411 kcal") +
        row("Heart rate", "Unavailable"),
    ) +
    btn("Make Pixel primary", "override") +
    note(
      "A manual choice overrides the automatic ranking. Missing fields keep their original source.",
    ),
  link("workout", "‹ Indoor cycling"),
);
page(
  "override",
  "Indoor cycling",
  title("Pixel · Manual primary") +
    box(
      row("10:03 – 10:47", "44 min") +
        row("Distance", "19.8 km") +
        row("Active energy", "411 kcal") +
        row("Heart rate · Peloton", "142 bpm avg"),
    ),
  title("Recording choice") +
    box(
      row("Pixel", "3 pts", "Selected manually") +
        row("Peloton", "6 pts", "Supplies the missing heart rate series"),
    ) +
    btn("Undo", "workout"),
  "Saved for both phones",
);
page(
  "split",
  "Ride split",
  title("Two workouts") +
    box(
      row("Peloton", "45 min", "10:00 – 10:45") +
        row("Pixel", "44 min", "10:03 – 10:47"),
    ),
  title("Split saved") +
    note(
      "These rides will count separately after sync. Both original recordings remain available.",
    ) +
    btn("Undo", "workout", true),
  link("originals", "Compare originals ›"),
);
const yesterday = "Tue, Jun 16";
page(
  "triage",
  "Review overlap",
  title("Possible duplicate") +
    box(pair) +
    warning +
    note(
      "Neither action deletes a recording. You can undo your choice after syncing.",
    ),
  title("14 minutes in common") +
    box(
      cap("Ultra 3 · 10:00 – 10:52") +
        bar(100) +
        '<div style="margin-left:73%">' +
        bar(100, "gold") +
        "</div>" +
        note("Pixel · 10:38 – 10:52") +
        row("Run overlap", "27%") +
        row("Walk overlap", "100%"),
    ) +
    note(
      "The walk falls entirely inside the run. The activities differ and started 38 minutes apart.",
    ) +
    actions(btn("Keep separate", "separate"), btn("Merge", "merged", true)),
  link("timeline", "‹ Timeline") + "<span>1 item to review</span>",
  "Health",
  yesterday,
);
for (const merge of [true, false]) {
  page(
    merge ? "merged" : "separate",
    merge ? "Workouts merged" : "Kept separate",
    title(merge ? "One workout" : "Two workouts") +
      box(
        merge
          ? row("Run", "52 min", "10:00 – 10:52 · Ultra 3 + Pixel")
          : row("Run", "52 min", "10:00 – 10:52 · Ultra 3") +
              row("Walk", "14 min", "10:38 – 10:52 · Pixel"),
      ),
    title("Decision saved") +
      box(
        note(
          merge
            ? "The run counts once. The walk stays attached as an original recording."
            : "Both workouts count. Sync will keep them separate.",
        ) +
          note(
            "This choice survives restarts and late route updates. Both originals are preserved.",
          ) +
          btn("Undo", "triage", true),
      ),
    link("timeline", "‹ Timeline") + "<span>Inbox clear</span>",
    "Health",
    yesterday,
  );
}
const plan =
  row("Push-up", "3 × 10", "Chest · Bodyweight") +
  row("Prone pull-down", "3 × 12", "Back · Bodyweight") +
  row("Squat", "3 × 12", "Legs · Bodyweight");
page(
  "today",
  "Today",
  title("Full body") +
    box(
      cap("Confirmed · Bodyweight") +
        '<img style="width:100%;height:224px;object-fit:cover;display:block" src="../../../HearthFit/Motion/demo-pushUp.png" alt="Push-up">' +
        row("First lift", "Push-up", "3 sets of 10"),
    ) +
    '<div class="btn primary">Start workout</div>',
  hero + note("Your confirmed workout stays as planned.") + box(plan),
  "Training settings<span>" + link("week", "View week ›") + "</span>",
  "Today",
);
page(
  "week",
  "Week",
  title("June 15 – 21") +
    box(
      [
        "Full body",
        "Run + walk",
        "Full body",
        "Rest",
        "Full body",
        "Rest",
        "Rest",
      ]
        .map((name, i) =>
          row(
            ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"][i],
            name,
            "",
            i === 2 ? "today" : i === 1 ? "triage" : "",
          ),
        )
        .join(""),
    ),
  title("Wednesday") + box(plan) + btn("View today", "today", true),
  "Bodyweight · 3 strength days",
  "Week",
);
page(
  "muscles",
  "Muscles",
  title("Muscle recovery") +
    box(
      cap("Estimates · Training history") +
        row("Chest", "Recovered", "Monday · Push-ups") +
        bar(100, "green") +
        row("Back", "Recovered", "Monday · Prone pull-downs") +
        bar(100, "green") +
        row("Quads", "Recovering", "Today · Indoor cycling") +
        bar(45, "gold"),
    ),
  title("Recent load") +
    box(ride) +
    note(
      "The ride affects your legs once. Muscle recovery tracks individual muscle groups separately from daily readiness.",
    ) +
    hero,
  "Hearth Fit · Peloton",
  "Muscles",
);
page(
  "journal",
  "Journal",
  title("Today") + box(ride) + title("Yesterday") + box(pair) + warning,
  title("Workout history") +
    box(
      row("Monday · Full body", "18 sets", "Bodyweight · Hearth Fit") +
        row("Sunday · Walk", "30 min", "Ultra 3"),
    ) +
    btn("View workouts and sleep", "timeline", true) +
    btn("Review possible duplicate", "triage"),
  "3 training days this week",
  "Journal",
);
const missing = box(title("Readiness") + cap("Not enough data"));
const permissions = box(
  cap("Apple Health · Read only") +
    row("Sleep", "Allowed") +
    row("HRV", "Allow access") +
    row("Resting heart rate", "Allowed"),
);
page(
  "permission",
  "Read access",
  missing +
    box(
      row("Sleep", "7h 36m", source, "sleep") +
        row("HRV", "Missing", "Read access is off") +
        row("Resting heart rate", "52 bpm", source, "resting") +
        row("Strain estimate", "62", "Peloton + Ultra 3", "strain"),
    ),
  title("Choose what to share") +
    permissions +
    note(
      "Each measurement is optional. Turning off access stops new reads and preserves previous records.",
    ) +
    '<div class="btn primary">Open Apple Health settings</div>',
  link("health", "‹ Health"),
);
page(
  "baseline",
  "Health",
  missing +
    box(
      row("Sleep", "7h 36m", "8h goal", "sleep") +
        row("HRV · SDNN", "54 ms", "Building baseline") +
        row("Resting heart rate", "52 bpm", "Building baseline") +
        row("Strain estimate", "62", "Ride and steps", "strain"),
    ),
  title("One more night") +
    box(
      cap("Ultra 3 · Baseline progress") +
        row("HRV · SDNN", "6 of 7 days") +
        bar(86) +
        row("Resting heart rate", "6 of 7 days") +
        bar(86),
    ) +
    note(
      "Each baseline needs 7 days of measurements from the previous 28 days. Today doesn’t count.",
    ) +
    box(activity),
  healthFoot,
);
page(
  "empty",
  "Health",
  title("No measurements yet") +
    box(
      [
        "Readiness estimate",
        "Sleep",
        "Strain estimate",
        "HRV",
        "Resting heart rate",
        "Daily activity",
      ]
        .map((x) => row(x, "—"))
        .join(""),
    ),
  title("Connect Apple Health") +
    note(
      "Choose the measurements you want to read. You can change these individually at any time.",
    ) +
    box(
      ["Sleep", "HRV", "Resting heart rate"]
        .map((x) => row(x, "Allow access"))
        .join(""),
    ) +
    btn("Review permissions", "permission", true) +
    note("You can still train and log sets without sharing health data."),
  "Read only<span>" + link("today", "Go to Today ›") + "</span>",
);
page(
  "offline",
  "Health",
  hero + box(metrics),
  alertBox(
    "Offline · Last sync at 15:42. Showing saved data from this phone.",
  ) +
    box(activity + ride + inbox) +
    note(
      "You can train and log sets offline. Changes sync when you reconnect.",
    ) +
    btn("Open Today", "today", true),
  "Saved on this iPhone · Ultra 3 + Peloton",
);
page(
  "light-day",
  "Today",
  screens.today.left,
  box(
    '<div class="hero">' +
      gauge(53) +
      "<div>" +
      cap("Readiness estimate") +
      title("Consider a lighter day") +
      note("Your confirmed plan stays the same unless you change it.") +
      "</div></div>",
  ) +
    box(
      row("Sleep · 30%", "6h", "8h goal") +
        row("HRV · SDNN · 40%", "35 ms", "50 ms baseline") +
        row("Resting HR · 30%", "63 bpm", "54 bpm baseline"),
    ) +
    note("You can reduce the number of sets or train as planned."),
  source + "<span>Review plan ›</span>",
  "Today",
);
function render() {
  const id = location.hash.slice(1) || "health";
  const { name, left, right, foot, tab, date } = screens[id] || screens.health;
  const rail = Object.entries(icons)
    .map(
      ([item, path]) =>
        `<a class="${tab === item ? "active" : ""}" href="#${item.toLowerCase()}"><svg width="25" height="25" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="${path}"/></svg>${item}</a>`,
    )
    .join("");
  document.querySelector("main").innerHTML =
    `<header><img src="../../../HearthFit/Assets.xcassets/HearthMark.imageset/HearthMark.svg" alt=""><h1>${name}</h1><span>${date}</span></header><aside><b>15:48</b><nav>${rail}</nav></aside><section>${left}</section><section>${right}</section><article>${foot}</article>`;
  select.value = id;
}
const select = document.querySelector("select");
for (const id of Object.keys(screens)) select.add(new Option(id, id));
select.onchange = () => (location.hash = select.value);
window.onhashchange = render;
render();
