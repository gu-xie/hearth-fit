(() => {
  "use strict";

  const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const GROUP_COLORS_LIGHT = {
    push: "#0964BB",
    pull: "#6851B7",
    legs: "#9E511C",
  };

  /* -------------------------------------------------------------------------
   * Theme toggle (Blue Steel dark / light)
   * ----------------------------------------------------------------------- */
  const root = document.documentElement;
  const themeToggle = document.getElementById("themeToggle");

  function syncThemeScreens() {
    const mode = root.dataset.theme === "light" ? "light" : "dark";
    document.querySelectorAll("[data-screen-light][data-screen-dark]").forEach((img) => {
      img.src = mode === "light" ? img.dataset.screenLight : img.dataset.screenDark;
    });
    if (themeToggle) {
      themeToggle.setAttribute("aria-label", mode === "light" ? "Switch to dark mode" : "Switch to light mode");
    }
  }

  if (themeToggle) {
    themeToggle.addEventListener("click", () => {
      const next = root.dataset.theme === "light" ? "dark" : "light";
      root.dataset.theme = next;
      syncThemeScreens();
    });
  }

  /* -------------------------------------------------------------------------
   * Scroll reveals (IntersectionObserver)
   * ----------------------------------------------------------------------- */
  const revealEls = document.querySelectorAll(".reveal-scroll");
    if (reducedMotion || !("IntersectionObserver" in window)) {
      revealEls.forEach((el) => el.classList.add("is-visible"));
    } else {
      const revealVisible = () => {
        const vh = window.innerHeight || 900;
        revealEls.forEach((el) => {
          const r = el.getBoundingClientRect();
          if (r.top < vh * 1.15) el.classList.add("is-visible");
        });
      };
      const io = new IntersectionObserver(
        (entries) => {
          entries.forEach((entry) => {
            if (entry.isIntersecting) {
              entry.target.classList.add("is-visible");
              io.unobserve(entry.target);
            }
          });
        },
        { threshold: 0.06, rootMargin: "0px 0px -20px 0px" }
      );
      revealEls.forEach((el) => io.observe(el));
      revealVisible();
      window.addEventListener("scroll", revealVisible, { passive: true });
    }

  /* -------------------------------------------------------------------------
   * Subtle Hero Canvas (cool steel atmospheric particles)
   * ----------------------------------------------------------------------- */
  function initSteelCanvas() {
    const canvas = document.getElementById("steelCanvas");
    if (!canvas || reducedMotion) return;
    const ctx = canvas.getContext("2d");
    if (!ctx) return;

    let width = 0;
    let height = 0;
    const dpr = Math.min(window.devicePixelRatio || 1, 2);
    const particles = Array.from({ length: 28 }, (_, i) => ({
      x: (i * 0.37) % 1,
      y: (i * 0.61) % 1,
      vx: (Math.random() - 0.5) * 0.00018,
      vy: -0.0001 - Math.random() * 0.00022,
      r: 0.9 + Math.random() * 1.6,
      alpha: 0.12 + Math.random() * 0.28,
    }));

    function resize() {
      const rect = canvas.getBoundingClientRect();
      width = rect.width;
      height = rect.height;
      canvas.width = Math.max(1, Math.floor(width * dpr));
      canvas.height = Math.max(1, Math.floor(height * dpr));
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }
    resize();
    window.addEventListener("resize", resize, { passive: true });

    let visible = true;
    document.addEventListener("visibilitychange", () => {
      visible = !document.hidden;
    });

    function tick() {
      if (visible && width > 0 && height > 0) {
        ctx.clearRect(0, 0, width, height);
        const isLight = root.dataset.theme === "light";
        const base = isLight ? "9, 100, 187" : "105, 206, 255";
        for (const p of particles) {
          p.x = (p.x + p.vx + 1) % 1;
          p.y = (p.y + p.vy + 1) % 1;
          ctx.beginPath();
          ctx.arc(p.x * width, p.y * height, p.r, 0, Math.PI * 2);
          ctx.fillStyle = `rgba(${base}, ${isLight ? p.alpha * 0.55 : p.alpha})`;
          ctx.fill();
        }
      }
      requestAnimationFrame(tick);
    }
    requestAnimationFrame(tick);
  }
  initSteelCanvas();

  /* -------------------------------------------------------------------------
   * Shared Plate Math & Animated Barbell Sleeve Renderer
   * ----------------------------------------------------------------------- */
  const PLATE_SETS = {
    lb: [
      { w: 45, h: 92, th: 16, accent: true },
      { w: 35, h: 80, th: 14, accent: false },
      { w: 25, h: 68, th: 13, accent: false },
      { w: 10, h: 50, th: 10, small: true },
      { w: 5, h: 40, th: 8, small: true },
      { w: 2.5, h: 32, th: 7, small: true },
    ],
    kg: [
      { w: 20, h: 92, th: 16, accent: true },
      { w: 15, h: 80, th: 14, accent: false },
      { w: 10, h: 66, th: 12, accent: false },
      { w: 5, h: 50, th: 10, small: true },
      { w: 2.5, h: 40, th: 8, small: true },
      { w: 1.25, h: 32, th: 7, small: true },
    ],
  };

  function barWeight(unit) {
    return unit === "kg" ? 20 : 45;
  }

  function platesPerSide(total, unit) {
    const bar = barWeight(unit);
    let remaining = Math.max(0, (total - bar) / 2);
    const plates = [];
    for (const spec of PLATE_SETS[unit]) {
      while (remaining >= spec.w - 1e-4 && plates.length < 10) {
        plates.push(spec);
        remaining -= spec.w;
      }
    }
    return plates;
  }

  function formatLoad(val) {
    return Number.isInteger(val) ? String(val) : String(Math.round(val * 100) / 100);
  }

  function summarizePlates(plates, unit) {
    if (!plates.length) return `0 ${unit} per side`;
    const counts = new Map();
    for (const p of plates) counts.set(p.w, (counts.get(p.w) || 0) + 1);
    const parts = [];
    for (const [w, n] of counts.entries()) {
      parts.push(n > 1 ? `${n}×${formatLoad(w)}` : formatLoad(w));
    }
    return `${parts.join(" + ")} ${unit} per side`;
  }

  function renderSleeve(leftEl, rightEl, total, unit, scale = 1) {
    if (!leftEl || !rightEl) return;
    const plates = platesPerSide(total, unit);
    const populate = (container) => {
      container.replaceChildren();
      plates.forEach((p, idx) => {
        const el = document.createElement("div");
        el.className = `weight-plate${p.accent ? " is-accent-ring" : ""}${p.small ? " is-small" : ""}`;
        const h = Math.round(p.h * scale);
        const w = Math.max(6, Math.round(p.th * scale));
        el.style.height = `${h}px`;
        el.style.width = `${w}px`;
        el.style.animationDelay = `${Math.min(idx * 45, 220)}ms`;
        if (w >= 11) {
          const tag = document.createElement("span");
          tag.className = "plate-tag";
          tag.textContent = formatLoad(p.w);
          el.appendChild(tag);
        }
        container.appendChild(el);
      });
    };
    populate(leftEl);
    populate(rightEl);
  }

  /* Hero Sleeve Choreography */
  const heroSleeveLeft = document.getElementById("heroSleeveLeft");
  const heroSleeveRight = document.getElementById("heroSleeveRight");
  const heroBarLabel = document.getElementById("heroBarLabel");

  function setHeroBar(weight) {
    const plates = platesPerSide(weight, "lb");
    renderSleeve(heroSleeveLeft, heroSleeveRight, weight, "lb", 0.78);
    if (heroBarLabel) {
      heroBarLabel.textContent = `${weight} lb · ${summarizePlates(plates, "lb")}`;
    }
    document.querySelectorAll("[data-hero-weight]").forEach((btn) => {
      btn.classList.toggle("is-active", Number(btn.dataset.heroWeight) === weight);
    });
  }
  setHeroBar(185);
  document.querySelectorAll("[data-hero-weight]").forEach((btn) => {
    btn.addEventListener("click", () => setHeroBar(Number(btn.dataset.heroWeight)));
  });

  /* -------------------------------------------------------------------------
   * Exact MovementGuide SVG Overlay Renderer (matches MovementStage.swift)
   * ----------------------------------------------------------------------- */
  const SVG_W = 1000;
  const SVG_H = 833;
  const GUIDE_DURATION = 4.0;
  const GUIDE_FPS = 30;
  const SIDE_FRAMES = 60;
  const HOLD_FRAMES = 5;

  function sampleIndex(seconds) {
    const frame = Math.floor(Math.min(GUIDE_DURATION, Math.max(0, seconds)) * GUIDE_FPS + 0.0001);
    const pose = frame < SIDE_FRAMES ? frame - HOLD_FRAMES : 2 * SIDE_FRAMES - 1 - frame;
    return Math.min(SIDE_FRAMES - HOLD_FRAMES - 1, Math.max(0, pose));
  }

  function renderMotionPath(svgEl, tracks, seconds, group) {
    if (!svgEl || !tracks || !tracks.length) return;
    const sample = sampleIndex(seconds);
    const tint = GROUP_COLORS_LIGHT[group] || "#0964BB";
    const parts = [];

    for (const path of tracks) {
      if (!path || path.length <= sample) continue;
      const pts = path.map(([x, y]) => [x * SVG_W, y * SVG_H]);
      const fullD = pts.map(([x, y], i) => `${i === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`).join("");
      const tracePts = pts.slice(0, sample + 1);
      const traceD = tracePts.map(([x, y], i) => `${i === 0 ? "M" : "L"}${x.toFixed(1)},${y.toFixed(1)}`).join("");
      const start = pts[0];
      const end = pts[pts.length - 1];
      const cur = pts[sample];

      parts.push(
        `<path d="${fullD}" fill="none" stroke="rgba(255,255,255,0.78)" stroke-width="7.5" stroke-linecap="round" stroke-linejoin="round"/>`,
        `<path d="${fullD}" fill="none" stroke="rgba(0,0,0,0.42)" stroke-width="4" stroke-dasharray="7.5 11.5" stroke-linecap="round" stroke-linejoin="round"/>`,
        `<path d="${traceD}" fill="none" stroke="rgba(255,255,255,0.82)" stroke-width="9.5" stroke-linecap="round" stroke-linejoin="round"/>`,
        `<path d="${traceD}" fill="none" stroke="${tint}" stroke-width="5.6" stroke-linecap="round" stroke-linejoin="round"/>`,
        `<circle cx="${start[0].toFixed(1)}" cy="${start[1].toFixed(1)}" r="8.2" fill="rgba(255,255,255,0.92)"/>`,
        `<circle cx="${start[0].toFixed(1)}" cy="${start[1].toFixed(1)}" r="5.2" fill="${tint}"/>`,
        `<circle cx="${end[0].toFixed(1)}" cy="${end[1].toFixed(1)}" r="8.2" fill="rgba(255,255,255,0.92)"/>`,
        `<circle cx="${end[0].toFixed(1)}" cy="${end[1].toFixed(1)}" r="5.2" fill="${tint}"/>`,
        `<circle cx="${cur[0].toFixed(1)}" cy="${cur[1].toFixed(1)}" r="16.5" fill="rgba(0,0,0,0.22)"/>`,
        `<circle cx="${cur[0].toFixed(1)}" cy="${cur[1].toFixed(1)}" r="14" fill="rgba(255,255,255,0.95)"/>`,
        `<circle cx="${cur[0].toFixed(1)}" cy="${cur[1].toFixed(1)}" r="10.4" fill="${tint}"/>`,
        `<circle cx="${cur[0].toFixed(1)}" cy="${cur[1].toFixed(1)}" r="4.5" fill="#FFFFFF"/>`
      );
    }
    svgEl.innerHTML = parts.join("");
  }

  /* -------------------------------------------------------------------------
   * Heavy Compound Warm-Up Ramp (exact port of PlannedLift.ramp in Workout.swift)
   * ----------------------------------------------------------------------- */
  function loadRange(unit) {
    return unit === "kg"
      ? { min: 20, inc: 2.5, max: 140 }
      : { min: 45, inc: 5, max: 315 };
  }

  function loadAt(range, index) {
    const last = Math.floor((range.max - range.min) / range.inc + 1e-8);
    const step = Math.min(Math.max(index, 0), last);
    return Math.round((range.min + range.inc * step) * 100) / 100;
  }

  function indexAtOrBelow(range, value) {
    const last = Math.floor((range.max - range.min) / range.inc + 1e-8);
    const bounded = Math.min(Math.max(value, range.min), range.max);
    return Math.min(last, Math.max(0, Math.floor((bounded - range.min) / range.inc + 1e-8)));
  }

  function buildRamp(top, unit) {
    const range = loadRange(unit);
    const end = indexAtOrBelow(range, top);
    const first = end - Math.min(2, Math.max(0, end - 3));
    const work = loadAt(range, first);
    const warmupCount = Math.min(4, first);
    const reps = [10, 6, 4, 2];
    const ratios = [0.0, 0.4, 0.6, 0.8];
    let previous = -1;
    const sets = [];
    for (let i = 0; i < warmupCount; i++) {
      const proposed = indexAtOrBelow(range, work * ratios[i]);
      const next = Math.min(Math.max(proposed, previous + 1), first - (warmupCount - i));
      sets.push({ load: loadAt(range, next), reps: reps[i], isWarmup: true });
      previous = next;
    }
    if (first === 0) {
      sets.push({ load: work, reps: 6, isWarmup: true });
    }
    for (let offset = 0; offset <= 2; offset++) {
      sets.push({ load: loadAt(range, Math.min(end, first + offset)), reps: 5 - offset, isWarmup: false });
    }
    return sets;
  }

  const rampState = {
    lift: "Bench press",
    unit: "lb",
    top: 200,
    sets: [],
    selected: 0,
  };

  const rampSlider = document.getElementById("rampSlider");
  const rampTopLabel = document.getElementById("rampTopLabel");
  const rampTicks = document.getElementById("rampTicks");
  const rampLiftTitle = document.getElementById("rampLiftTitle");
  const warmupCountText = document.getElementById("warmupCountText");
  const rampBars = document.getElementById("rampBars");
  const selectedSetMeta = document.getElementById("selectedSetMeta");
  const selectedSetLoad = document.getElementById("selectedSetLoad");
  const plateDeltaCue = document.getElementById("plateDeltaCue");
  const plateBreakdown = document.getElementById("plateBreakdown");
  const rampSleeveLeft = document.getElementById("rampSleeveLeft");
  const rampSleeveRight = document.getElementById("rampSleeveRight");
  const rampPrevBtn = document.getElementById("rampPrevBtn");
  const rampNextBtn = document.getElementById("rampNextBtn");

  function updateRampSelection() {
    const sets = rampState.sets;
    const idx = Math.min(Math.max(rampState.selected, 0), sets.length - 1);
    rampState.selected = idx;
    const cur = sets[idx];
    const prev = idx > 0 ? sets[idx - 1] : null;
    const unit = rampState.unit;

    document.querySelectorAll(".ramp-col").forEach((el, i) => {
      el.classList.toggle("is-selected", i === idx);
      el.classList.toggle("is-done", i < idx);
      const shell = el.querySelector(".ramp-bar-shell");
      if (shell) shell.textContent = i < idx ? "✓" : i === idx ? "●" : "";
    });

    if (selectedSetMeta) {
      selectedSetMeta.textContent = `SET ${idx + 1} OF ${sets.length} · ${cur.isWarmup ? "WARM-UP" : "WORK SET"}`;
    }
    if (selectedSetLoad) {
      selectedSetLoad.textContent = `${formatLoad(cur.load)} ${unit} × ${cur.reps}`;
    }

    const plates = platesPerSide(cur.load, unit);
    renderSleeve(rampSleeveLeft, rampSleeveRight, cur.load, unit, 1);

    if (plateBreakdown) plateBreakdown.textContent = summarizePlates(plates, unit);
    if (plateDeltaCue) {
      const bar = barWeight(unit);
      if (!prev) {
        plateDeltaCue.textContent =
          cur.load <= bar
            ? `Start with empty ${bar} ${unit} bar`
            : `Load ${formatLoad((cur.load - bar) / 2)} ${unit} per side`;
      } else {
        const delta = Math.round(((cur.load - prev.load) / 2) * 100) / 100;
        if (delta > 0) plateDeltaCue.textContent = `Add ${formatLoad(delta)} ${unit} per side`;
        else if (delta < 0) plateDeltaCue.textContent = `Remove ${formatLoad(Math.abs(delta))} ${unit} per side`;
        else plateDeltaCue.textContent = "Keep the same load";
      }
    }

    if (rampPrevBtn) rampPrevBtn.disabled = idx === 0;
    if (rampNextBtn) rampNextBtn.disabled = idx === sets.length - 1;
  }

  function renderRamp() {
    const sets = buildRamp(rampState.top, rampState.unit);
    rampState.sets = sets;
    const maxLoad = Math.max(...sets.map((s) => s.load), 1);
    const warmups = sets.filter((s) => s.isWarmup).length;

    if (rampTopLabel) rampTopLabel.textContent = `${formatLoad(rampState.top)} ${rampState.unit}`;
    if (rampLiftTitle) rampLiftTitle.textContent = rampState.lift;
    if (warmupCountText) warmupCountText.textContent = `${warmups} warm-up${warmups === 1 ? "" : "s"}`;

    if (rampBars) {
      rampBars.replaceChildren();
      sets.forEach((s, i) => {
        const pct = Math.max(22, Math.round((s.load / maxLoad) * 100));
        const px = Math.round((pct / 100) * 145);
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = `ramp-col${s.isWarmup ? "" : " is-work"}`;
        btn.dataset.setIdx = String(i);
        btn.setAttribute(
          "aria-label",
          `Set ${i + 1}, ${s.isWarmup ? "warm-up" : "work"}, ${formatLoad(s.load)} ${rampState.unit} for ${s.reps} reps`
        );

        const shell = document.createElement("div");
        shell.className = "ramp-bar-shell";
        shell.style.height = `${px}px`;

        const wt = document.createElement("span");
        wt.className = "ramp-weight mono";
        wt.textContent = formatLoad(s.load);

        const reps = document.createElement("span");
        reps.className = "ramp-reps mono";
        reps.textContent = `×${s.reps}`;

        const line = document.createElement("span");
        line.className = "ramp-active-line";

        btn.append(shell, wt, reps, line);
        btn.addEventListener("click", () => {
          rampState.selected = i;
          updateRampSelection();
        });
        rampBars.appendChild(btn);
      });
    }

    // Default highlight to first work set when changing weight/unit for instant clarity
    rampState.selected = Math.min(Math.max(warmups, 0), sets.length - 1);
    updateRampSelection();
  }

  if (rampSlider) {
    rampSlider.addEventListener("input", () => {
      rampState.top = Number(rampSlider.value);
      renderRamp();
    });
  }
  if (rampPrevBtn) {
    rampPrevBtn.addEventListener("click", () => {
      rampState.selected = Math.max(0, rampState.selected - 1);
      updateRampSelection();
    });
  }
  if (rampNextBtn) {
    rampNextBtn.addEventListener("click", () => {
      rampState.selected = Math.min(rampState.sets.length - 1, rampState.selected + 1);
      updateRampSelection();
    });
  }
  document.querySelectorAll("[data-ramp-lift]").forEach((btn) => {
    btn.addEventListener("click", () => {
      rampState.lift = btn.dataset.rampLift;
      document.querySelectorAll("[data-ramp-lift]").forEach((b) => b.classList.toggle("is-active", b === btn));
      const presets = {
        lb: { "Bench press": 200, "Back squat": 245, Deadlift: 295, "Overhead press": 135 },
        kg: { "Bench press": 90, "Back squat": 110, Deadlift: 135, "Overhead press": 60 },
      };
      const nextTop = presets[rampState.unit][rampState.lift] || rampState.top;
      rampState.top = nextTop;
      if (rampSlider) rampSlider.value = String(nextTop);
      renderRamp();
    });
  });
  const LB_TO_KG = 0.45359237;
  const KG_TO_LB = 2.2046226218;

  function convertTopLoad(value, fromUnit, toUnit) {
    if (fromUnit === toUnit) return value;
    const raw = toUnit === "kg" ? value * LB_TO_KG : value * KG_TO_LB;
    const range = loadRange(toUnit);
    return loadAt(range, indexAtOrBelow(range, raw));
  }

  document.querySelectorAll("[data-unit]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const nextUnit = btn.dataset.unit;
      if (nextUnit === rampState.unit) return;
      const converted = convertTopLoad(rampState.top, rampState.unit, nextUnit);
      rampState.unit = nextUnit;
      document.querySelectorAll("[data-unit]").forEach((b) => b.classList.toggle("is-active", b === btn));
      const range = loadRange(nextUnit);
      if (rampSlider) {
        rampSlider.min = String(range.min);
        rampSlider.max = String(range.max);
        rampSlider.step = String(range.inc);
        rampState.top = converted;
        rampSlider.value = String(converted);
      }
      if (rampTicks) {
        rampTicks.innerHTML =
          nextUnit === "kg"
            ? "<span>20 kg</span><span>60 kg</span><span>100 kg</span><span>140 kg</span>"
            : "<span>45 lb</span><span>135 lb</span><span>225 lb</span><span>315 lb</span>";
      }
      renderRamp();
    });
  });
  renderRamp();

  /* -------------------------------------------------------------------------
   * Load Showcase Videos + Exact Motion Paths + 100-Exercise Catalog
   * ----------------------------------------------------------------------- */
  function syncHeroPlaybackFallback() {
    const video = document.getElementById("heroVideo");
    if (!video) return;
    if (reducedMotion) {
      video.pause();
    } else {
      video.play().catch(() => {});
    }
  }

  async function loadData() {
    syncHeroPlaybackFallback();
    try {
      const [showcaseRes, catalogRes] = await Promise.all([
        fetch("assets/data/showcase.json?v=6"),
        fetch("assets/data/catalog.json?v=12"),
      ]);
      const showcase = await showcaseRes.json();
      const catalog = await catalogRes.json();
      initHeroLoop(showcase[0]);
      initMotionStage(showcase);
      initEquipmentFilter(catalog);
    } catch (err) {
      console.error("Failed to load Hearth Fit static showcase data:", err);
      syncHeroPlaybackFallback();
    }
  }

  function initHeroLoop(bench) {
    const video = document.getElementById("heroVideo");
    const svg = document.getElementById("heroPathSvg");
    const phasePill = document.getElementById("heroPhasePill");
    const cueText = document.getElementById("heroCueText");
    if (!video || !svg || !bench) return;

    function syncHeroAt(seconds) {
      const t = Number.isFinite(seconds) ? seconds % GUIDE_DURATION : 0;
      const idx = t < 2.0 ? 0 : 1;
      renderMotionPath(svg, bench.tracks[0], t, bench.group);
      if (phasePill) phasePill.textContent = bench.phase[idx];
      if (cueText) cueText.textContent = bench.cues[idx];
    }

    if (reducedMotion) {
      video.pause();
      syncHeroAt(video.currentTime || 0);
      video.addEventListener("loadedmetadata", () => syncHeroAt(video.currentTime || 0), { once: true });
      video.addEventListener("timeupdate", () => syncHeroAt(video.currentTime || 0));
      return;
    }

    syncHeroAt(video.currentTime || 0);
    video.play().catch(() => {});

    function updateHeroOverlay() {
      syncHeroAt(video.currentTime || 0);
      requestAnimationFrame(updateHeroOverlay);
    }
    requestAnimationFrame(updateHeroOverlay);
  }

  function initMotionStage(showcase) {
    const picker = document.getElementById("stagePicker");
    const video = document.getElementById("stageVideo");
    const poster = document.getElementById("stagePoster");
    const svg = document.getElementById("stagePathSvg");
    const playBtn = document.getElementById("stagePlayBtn");
    const scrubber = document.getElementById("stageScrubber");
    const clock = document.getElementById("stageClock");
    const angleBadge = document.getElementById("stageAngleBadge");
    const phaseBadge = document.getElementById("stagePhaseBadge");
    const phaseStart = document.getElementById("stagePhaseStart");
    const phaseEnd = document.getElementById("stagePhaseEnd");
    const groupPill = document.getElementById("stageGroupPill");
    const tagEl = document.getElementById("stageTag");
    const titleEl = document.getElementById("stageTitle");
    const metaEl = document.getElementById("stageEquipMeta");
    const noteEl = document.getElementById("stageNote");
    const angleBtn0 = document.getElementById("angleBtn0");
    const angleBtn1 = document.getElementById("angleBtn1");
    const pathToggleBtn = document.getElementById("pathToggleBtn");
    const cueItem0 = document.getElementById("cueItem0");
    const cueItem1 = document.getElementById("cueItem1");
    const cuePhase0 = document.getElementById("cuePhase0");
    const cuePhase1 = document.getElementById("cuePhase1");
    const cueText0 = document.getElementById("cueText0");
    const cueText1 = document.getElementById("cueText1");

    const state = {
      index: 0,
      angle: 0,
      speed: 1,
      showPath: true,
      playing: !reducedMotion,
      time: reducedMotion ? 1.1 : 0,
      scrubbing: false,
    };

    if (picker) {
      picker.innerHTML = showcase
        .map(
          (item, i) => `
          <button class="stage-tab" type="button" role="tab"
                  id="stageTab${i}" aria-controls="stagePanel" data-stage-idx="${i}">
            <span class="stage-tab-idx">${String(i + 1).padStart(2, "0")}</span>
            <span class="stage-tab-name">${item.title}</span>
            <span class="stage-tab-meta">${item.equipmentLabel}</span>
          </button>`
        )
        .join("");

      const tabs = picker.querySelectorAll("[data-stage-idx]");
      const panel = document.getElementById("stagePanel");

      function syncTabs() {
        tabs.forEach((tab, index) => {
          const selected = index === state.index;
          tab.tabIndex = selected ? 0 : -1;
          tab.classList.toggle("is-active", selected);
          tab.setAttribute("aria-selected", String(selected));
        });
        panel?.setAttribute("aria-labelledby", tabs[state.index].id);
      }

      tabs.forEach((tab, index) => {
        tab.addEventListener("click", () => {
          state.index = index;
          state.angle = 0;
          state.time = 0;
          syncTabs();
          applyExercise(false);
        });
        tab.addEventListener("keydown", (event) => {
          if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
          let next;
          switch (event.key) {
            case "ArrowLeft": next = (index + tabs.length - 1) % tabs.length; break;
            case "ArrowRight": next = (index + 1) % tabs.length; break;
            case "Home": next = 0; break;
            case "End": next = tabs.length - 1; break;
            default: return;
          }
          event.preventDefault();
          if (next === index) return;
          tabs[next].click();
          tabs[next].focus();
        });
      });
      if (tabs.length) syncTabs();
    }

    function syncPlayButton() {
      if (!playBtn) return;
      playBtn.classList.toggle("is-paused", !state.playing);
      playBtn.setAttribute("aria-label", state.playing ? "Pause demonstration" : "Play demonstration");
    }

    function applyExercise(preserveTime) {
      const ex = showcase[state.index];
      if (!ex) return;
      const targetTime = preserveTime ? state.time : 0;

      if (poster) poster.src = ex.cover;
      if (poster) poster.alt = `${ex.title} demonstration`;
      if (titleEl) titleEl.textContent = ex.title;
      if (metaEl) metaEl.textContent = `${ex.equipmentLabel} · ${ex.muscle}`;
      if (noteEl) noteEl.textContent = ex.note;
      if (tagEl) tagEl.textContent = ex.tag;
      if (groupPill) {
        groupPill.textContent = ex.group.charAt(0).toUpperCase() + ex.group.slice(1);
        groupPill.className = `group-pill ${ex.group}`;
      }
      if (angleBtn0) angleBtn0.textContent = ex.angles[0];
      if (angleBtn1) angleBtn1.textContent = ex.angles[1];
      if (angleBtn0) angleBtn0.classList.toggle("is-active", state.angle === 0);
      if (angleBtn1) angleBtn1.classList.toggle("is-active", state.angle === 1);
      if (angleBadge) angleBadge.textContent = ex.angles[state.angle];
      if (phaseStart) phaseStart.textContent = ex.phase[0];
      if (phaseEnd) phaseEnd.textContent = ex.phase[1];
      if (cuePhase0) cuePhase0.textContent = `01 · ${ex.phase[0].toUpperCase()}`;
      if (cuePhase1) cuePhase1.textContent = `02 · ${ex.phase[1].toUpperCase()}`;
      if (cueText0) cueText0.textContent = ex.cues[0];
      if (cueText1) cueText1.textContent = ex.cues[1];

      const nextSrc = ex.videos[state.angle];
      if (video) {
        const shouldResume = state.playing;
        const onLoaded = () => {
          try {
            video.currentTime = Math.min(Math.max(targetTime, 0), Math.max(0, (video.duration || GUIDE_DURATION) - 0.02));
          } catch {}
          video.playbackRate = state.speed;
          if (shouldResume) video.play().catch(() => {});
          else video.pause();
          drawFrame();
        };
        if (video.getAttribute("src") !== nextSrc) {
          video.setAttribute("src", nextSrc);
          video.setAttribute("poster", ex.cover);
          video.addEventListener("loadedmetadata", onLoaded, { once: true });
          video.load();
        } else {
          onLoaded();
        }
      }
      syncPlayButton();
      drawFrame();
    }

    function drawFrame() {
      const ex = showcase[state.index];
      if (!ex) return;
      const t = video && Number.isFinite(video.currentTime) && !state.scrubbing ? video.currentTime % GUIDE_DURATION : state.time;
      state.time = t;
      const phaseIdx = t < 2.0 ? 0 : 1;

      if (phaseBadge) phaseBadge.textContent = ex.phase[phaseIdx];
      if (cueItem0) cueItem0.classList.toggle("is-active", phaseIdx === 0);
      if (cueItem1) cueItem1.classList.toggle("is-active", phaseIdx === 1);
      if (clock) clock.textContent = `${t.toFixed(2)}s / ${GUIDE_DURATION.toFixed(2)}s`;
      if (scrubber && !state.scrubbing) scrubber.value = t.toFixed(2);
      if (svg) {
        svg.classList.toggle("is-hidden", !state.showPath);
        if (state.showPath) {
          renderMotionPath(svg, ex.tracks[state.angle], t, ex.group);
        }
      }
    }

    [angleBtn0, angleBtn1].forEach((btn) => {
      if (!btn) return;
      btn.addEventListener("click", () => {
        const nextAngle = Number(btn.dataset.angle);
        if (nextAngle === state.angle) return;
        state.time = video ? video.currentTime % GUIDE_DURATION : state.time;
        state.angle = nextAngle;
        applyExercise(true);
      });
    });

    document.querySelectorAll("[data-speed]").forEach((btn) => {
      btn.addEventListener("click", () => {
        state.speed = Number(btn.dataset.speed);
        if (video) video.playbackRate = state.speed;
        document.querySelectorAll("[data-speed]").forEach((b) => b.classList.toggle("is-active", b === btn));
      });
    });

    if (pathToggleBtn) {
      pathToggleBtn.addEventListener("click", () => {
        state.showPath = !state.showPath;
        pathToggleBtn.classList.toggle("is-active", state.showPath);
        pathToggleBtn.setAttribute("aria-pressed", String(state.showPath));
        drawFrame();
      });
    }

    if (playBtn) {
      playBtn.addEventListener("click", () => {
        state.playing = !state.playing;
        if (video) {
          if (state.playing) video.play().catch(() => {});
          else video.pause();
        }
        syncPlayButton();
      });
    }

    if (scrubber) {
      scrubber.addEventListener("pointerdown", () => { state.scrubbing = true; });
      scrubber.addEventListener("pointerup", () => { state.scrubbing = false; });
      scrubber.addEventListener("input", () => {
        const val = Number(scrubber.value);
        state.time = val;
        if (video) {
          try { video.currentTime = Math.min(val, GUIDE_DURATION - 0.02); } catch {}
        }
        drawFrame();
      });
    }

    applyExercise(false);

    function loop() {
      if (state.playing && video && !video.paused) {
        drawFrame();
      }
      requestAnimationFrame(loop);
    }
    requestAnimationFrame(loop);
  }

  /* -------------------------------------------------------------------------
   * Interactive 16-Equipment & Single-Dumbbell Filter Preview (exact 100 lifts)
   * ----------------------------------------------------------------------- */
  function initEquipmentFilter(catalog) {
    const panel = document.getElementById("equipChipsPanel");
    const listEl = document.getElementById("exerciseList");
    const countEl = document.getElementById("eligibleCount");
    const singleDbBtn = document.getElementById("singleDbToggle");
    const singleDbNote = document.getElementById("singleDbNote");
    const barPush = document.getElementById("barPush");
    const barPull = document.getElementById("barPull");
    const barLegs = document.getElementById("barLegs");
    const countPush = document.getElementById("countPush");
    const countPull = document.getElementById("countPull");
    const countLegs = document.getElementById("countLegs");

    const allEquipIds = catalog.equipment.map((e) => e.id);
    const activeEquip = new Set(allEquipIds);
    let singleDumbbell = false;
    let groupFilter = "all";

    const categories = ["Free weights", "Bands & cables", "Machines"];
    if (panel) {
      panel.innerHTML = categories
        .map((cat) => {
          const items = catalog.equipment.filter((e) => e.category === cat);
          return `
            <div class="equip-cat">
              <div class="equip-cat-title mono">${cat}</div>
              <div class="equip-chips">
                ${items
                  .map(
                    (e) => `
                  <button class="equip-chip is-active" type="button" data-eq-id="${e.id}" aria-pressed="true">
                    <span class="equip-check" aria-hidden="true"></span>
                    <span>${e.label}</span>
                  </button>`
                  )
                  .join("")}
              </div>
            </div>`;
        })
        .join("");

      panel.querySelectorAll("[data-eq-id]").forEach((btn) => {
        btn.addEventListener("click", () => {
          const id = btn.dataset.eqId;
          if (activeEquip.has(id)) activeEquip.delete(id);
          else activeEquip.add(id);
          if (!activeEquip.has("dumbbells")) singleDumbbell = false;
          clearPresetHighlight();
          updateFilter();
        });
      });
    }

    function clearPresetHighlight() {
      document.querySelectorAll("[data-preset]").forEach((b) => b.classList.remove("is-active"));
    }

    document.querySelectorAll("[data-preset]").forEach((btn) => {
      btn.addEventListener("click", () => {
        const preset = btn.dataset.preset;
        activeEquip.clear();
        singleDumbbell = false;
        if (preset === "full") {
          allEquipIds.forEach((id) => activeEquip.add(id));
        } else if (preset === "pair-db") {
          activeEquip.add("dumbbells");
        } else if (preset === "single-db") {
          activeEquip.add("dumbbells");
          singleDumbbell = true;
        } else if (preset === "bands-cables") {
          ["resistanceBand", "lowCable", "highCable"].forEach((id) => activeEquip.add(id));
        }
        document.querySelectorAll("[data-preset]").forEach((b) => b.classList.toggle("is-active", b === btn));
        updateFilter();
      });
    });

    if (singleDbBtn) {
      singleDbBtn.addEventListener("click", () => {
        if (!activeEquip.has("dumbbells")) {
          activeEquip.add("dumbbells");
        }
        singleDumbbell = !singleDumbbell;
        clearPresetHighlight();
        updateFilter();
      });
    }

    document.querySelectorAll("[data-group-filter]").forEach((btn) => {
      btn.addEventListener("click", () => {
        groupFilter = btn.dataset.groupFilter;
        document.querySelectorAll("[data-group-filter]").forEach((b) => b.classList.toggle("is-active", b === btn));
        updateFilter();
      });
    });

    function supports(lift) {
      const hasGear = lift.gear.every((g) => activeEquip.has(g));
      if (!hasGear) return false;
      if (singleDumbbell && lift.perHand) return false;
      return true;
    }

    function updateFilter() {
      const hasDb = activeEquip.has("dumbbells");
      panel?.querySelectorAll("[data-eq-id]").forEach((btn) => {
        const on = activeEquip.has(btn.dataset.eqId);
        btn.classList.toggle("is-active", on);
        btn.setAttribute("aria-pressed", String(on));
      });
      if (singleDbBtn) {
        singleDbBtn.disabled = !hasDb;
        singleDbBtn.classList.toggle("is-active", singleDumbbell && hasDb);
        singleDbBtn.setAttribute("aria-pressed", String(singleDumbbell && hasDb));
      }
      if (singleDbNote) {
        const showNote = singleDumbbell && hasDb;
        singleDbNote.hidden = !showNote;
        if (showNote) {
          const withoutSingle = catalog.exercises.filter((lift) => lift.gear.every((g) => activeEquip.has(g)));
          const omittedPair = withoutSingle.filter((lift) => lift.perHand).length;
          const keptSingle = withoutSingle.filter((lift) => lift.gear.includes("dumbbells") && !lift.perHand).length;
          singleDbNote.textContent = `${omittedPair} pair-required dumbbell lift${omittedPair === 1 ? "" : "s"} omitted. ${keptSingle} single-dumbbell lift${keptSingle === 1 ? "" : "s"} kept.`;
        }
      }

      const eligible = catalog.exercises.filter(supports);
      const counts = { push: 0, pull: 0, legs: 0 };
      const totals = { push: 0, pull: 0, legs: 0 };
      for (const ex of catalog.exercises) totals[ex.group]++;
      for (const ex of eligible) counts[ex.group]++;

      if (countEl) countEl.textContent = String(eligible.length);
      if (countPush) countPush.textContent = String(counts.push);
      if (countPull) countPull.textContent = String(counts.pull);
      if (countLegs) countLegs.textContent = String(counts.legs);
      if (barPush) barPush.style.width = `${Math.round((counts.push / totals.push) * 100)}%`;
      if (barPull) barPull.style.width = `${Math.round((counts.pull / totals.pull) * 100)}%`;
      if (barLegs) barLegs.style.width = `${Math.round((counts.legs / totals.legs) * 100)}%`;

      const shown = groupFilter === "all" ? eligible : eligible.filter((ex) => ex.group === groupFilter);
      if (listEl) {
        listEl.replaceChildren();
        shown.forEach((ex, idx) => {
          const li = document.createElement("li");
          li.className = `ex-item ${ex.group}`;
          li.style.animationDelay = `${Math.min(idx * 12, 160)}ms`;

          const wrap = document.createElement("div");
          const title = document.createElement("div");
          title.className = "ex-item-title";
          title.textContent = ex.title;
          const sub = document.createElement("div");
          sub.className = "ex-item-sub";
          sub.textContent = `${ex.muscle} · ${ex.equipmentLabel}`;

          wrap.append(title, sub);
          li.appendChild(wrap);
          listEl.appendChild(li);
        });
      }
    }

    updateFilter();
  }

  /* -------------------------------------------------------------------------
   * 3D Tilt-Parallax iPhone Bezels & Duo Screen Switcher
   * ----------------------------------------------------------------------- */
  if (!reducedMotion && window.matchMedia("(hover: hover)").matches) {
    document.querySelectorAll("[data-tilt]").forEach((stage) => {
      const bezel = stage.querySelector(".iphone-bezel");
      if (!bezel) return;
      stage.addEventListener("pointermove", (e) => {
        const rect = stage.getBoundingClientRect();
        const px = (e.clientX - rect.left) / rect.width - 0.5;
        const py = (e.clientY - rect.top) / rect.height - 0.5;
        bezel.style.transform = `rotateY(${(px * 10).toFixed(2)}deg) rotateX(${(-py * 8).toFixed(2)}deg) translateY(-4px)`;
      });
      stage.addEventListener("pointerleave", () => {
        bezel.style.transform = "";
      });
    });
  }

  const duoVisual = document.getElementById("duoVisual");
  const duoViews = {
    duo: `<div class="duo-pair">
      <img class="duo-img duo-img--open" src="assets/screens/duo-open.png?v=5" loading="lazy" alt="Hearth Fit running side-by-side on open iPhone Duo">
      <img class="duo-img duo-img--closed" src="assets/screens/duo-closed.png?v=5" loading="lazy" alt="Hearth Fit continuing in a single column on closed iPhone Duo">
    </div>`,
    muscles: `<img class="duo-single-frame" src="assets/screens/dark-muscles.png?v=5" alt="Front and back muscle map showing soreness and estimated recovery">`,
    journal: `<img class="duo-single-frame" src="assets/screens/dark-journal.png?v=5" alt="Journal review of a push workout with effort, soreness, heart rate and energy">`,
    profile: `<img class="duo-single-frame" src="assets/screens/light-profile.png?v=6" alt="Training profile with a preferred name, lifting experience and optional age range and sex">`,
    next: `<img class="duo-single-frame" src="assets/screens/light-next-day.png?v=6" alt="Setup suggests Legs after an imported Apple Health strength session was marked Pull">`,
  };
  const screenButtons = document.querySelectorAll("[data-duo]");
  screenButtons.forEach((btn) => {
    btn.setAttribute("aria-pressed", String(btn.classList.contains("is-active")));
    btn.addEventListener("click", () => {
      const key = btn.dataset.duo;
      if (!duoVisual || !duoViews[key]) return;
      duoVisual.innerHTML = duoViews[key];
      screenButtons.forEach((button) => {
        button.classList.toggle("is-active", button === btn);
        button.setAttribute("aria-pressed", String(button === btn));
      });
    });
  });

  // Initialize data & theme sync
  syncThemeScreens();
  loadData();
})();
