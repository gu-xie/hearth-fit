(() => {
  'use strict';

  /* ==========================================================================
     SVG Icons (Original Hearth Fit Geometry)
     ========================================================================== */
  const ICON_PATHS = {
    backIos: 'M15 5 8 12l7 7',
    backAndroid: 'M19 12H5m6-7-7 7 7 7',
    next: 'm9 5 7 7-7 7',
    moreH: 'M6 12h.01M12 12h.01M18 12h.01',
    moreV: 'M12 6h.01M12 12h.01M12 18h.01',
    time: 'M12 6v6l4 2M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z',
    route: 'M7 6a2.2 2.2 0 1 1-4.4 0A2.2 2.2 0 0 1 7 6ZM21.4 18a2.2 2.2 0 1 1-4.4 0 2.2 2.2 0 0 1 4.4 0ZM7 6h9a3 3 0 0 1 0 6H8a3 3 0 0 0 0 6h9',
    pace: 'M3 17a9.5 9.5 0 1 1 18 0M12 14l4.5-4.5M12 15.5a1.5 1.5 0 1 1 0-3 1.5 1.5 0 0 1 0 3Z',
    energy: 'M12 21.5c-7.5 0-9-8.8-4.5-13.5 0 2.8 1.8 3.6 1.8 3.6 1.9-3.6 2.8-5.6 1.8-8.4 8.2 4.5 11.8 17.5.9 18.3Z',
    heart: 'M12 20.5 4.2 13C-1.2 7 6.2 1 12 6.6 17.8 1 25.2 7 19.8 13Z',
    pulse: 'M2 12h4.5l2.8-7.5 4.8 15 2.9-7.5H22',
    watch: 'M7 6l1-3.5h8L17 6M7 18l1 3.5h8L17 18M8 6h8a2.5 2.5 0 0 1 2.5 2.5v7A2.5 2.5 0 0 1 16 18H8a2.5 2.5 0 0 1-2.5-2.5v-7A2.5 2.5 0 0 1 8 6Z',
    trash: 'M3 6h18M6 6l1 15h10l1-15M9 6V3.5h6V6M10 10.5v6.5M14 10.5v6.5',
    info: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18ZM12 11v5M12 8h.01',
    copy: 'M8.5 8.5h11v12h-11zM5 15.5H4.5v-11h11V5',
    mapPin: 'M12 21s-6.5-5.6-6.5-11a6.5 6.5 0 1 1 13 0c0 5.4-6.5 11-6.5 11ZM12 12.2a2.2 2.2 0 1 0 0-4.4 2.2 2.2 0 0 0 0 4.4Z',
    sleep: 'M20 14.5A8 8 0 0 1 9.5 4a8.2 8.2 0 1 0 10.5 10.5Z',
    steps: 'M7 15.5c0-2 1.2-3.5 2.5-3.5s2 1.5 2 3.5-1 3.5-2.2 3.5S7 17.5 7 15.5ZM13.5 9.5c0-2 1.2-3.5 2.5-3.5s2 1.5 2 3.5-1 3.5-2.2 3.5-2.3-1.5-2.3-3.5Z',
    todayTab: 'M6 5v14M18 5v14M6 12h12M3 8v8M21 8v8',
    weekTab: 'M4 6h16a1.5 1.5 0 0 1 1.5 1.5v11A1.5 1.5 0 0 1 20 20H4a1.5 1.5 0 0 1-1.5-1.5v-11A1.5 1.5 0 0 1 4 6ZM8 3v4M16 3v4M2.5 10.5h19',
    musclesTab: 'M12 5a2 2 0 1 0 0-4 2 2 0 0 0 0 4ZM6 9l6 2 6-2M12 11v6l-3.5 5M12 17l3.5 5',
    journalTab: 'M5 4h14v16H5zM9 8h6M9 12h6M9 16h4',
    healthTab: 'M3 12h4l2.5-6.5 4.5 13 2.5-6.5H21',
    bike: 'M6 17a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7ZM18 17a3.5 3.5 0 1 0 0-7 3.5 3.5 0 0 0 0 7ZM12 17v-5l-3.5-2.5L12 7l2.5 3H17',
    chevDown: 'm6 9 6 6 6-6',
    chevUp: 'm6 15 6-6 6 6',
    sliders: 'M4 7h16M4 17h16M9 4v6M15 14v6'
  };

  function icon(name, size = 16, cls = '') {
    const strokeW = (name === 'moreH' || name === 'moreV') ? 2.8 : 1.9;
    return `<svg class="${cls}" aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="${strokeW}" stroke-linecap="round" stroke-linejoin="round"><path d="${ICON_PATHS[name] || ICON_PATHS.info}"/></svg>`;
  }

  function cardioGlyphRing(size = 42, isRide = false) {
    const inner = isRide
      ? `<path transform="translate(13 13) scale(0.92)" d="${ICON_PATHS.bike}" fill="none" stroke="currentColor" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round"/>`
      : `<path transform="translate(13.5 13.5) scale(0.88)" d="${ICON_PATHS.heart}" fill="currentColor"/>`;
    return `<svg aria-hidden="true" width="${size}" height="${size}" viewBox="0 0 48 48" class="cardio-fg">
      <circle cx="24" cy="24" r="20" stroke="var(--hf-strain-track)" stroke-width="4.4" fill="none"/>
      <circle cx="24" cy="24" r="20" stroke="currentColor" stroke-width="4.4" fill="none" pathLength="100" stroke-dasharray="3.6 1.4" transform="rotate(-90 24 24)"/>
      ${inner}
    </svg>`;
  }

  /* ==========================================================================
     App State
     ========================================================================== */
  const app = {
    device: 'iphone',
    theme: 'dark',
    state: 'outdoor',
    from: 'today',
    scale: '100',
    unit: 'mi', // 'mi' | 'km'
    maxHr: 190,
    age: 30,
    selectedSplit: 0, // 1-indexed split or 0
    splitsExpanded: false,
    dupResolution: null, // null | 'both' | 'first' | 'second' | 'linked'
    sheet: 'none', // 'none' | 'menu' | 'today' | 'rpe' | 'maxhr'
    draftMaxHr: 190,
    draftRpe: 4,
    toast: null, // { message, undoType }
    transitionDir: '' // 'detail' | 'back' | ''
  };

  let svgSerial = 0;

  /* ==========================================================================
     Helpers & Derived Math
     ========================================================================== */
  const els = {
    device: document.getElementById('device'),
    navBar: document.getElementById('navBar'),
    offlineSlot: document.getElementById('offlineSlot'),
    appViewport: document.getElementById('appViewport'),
    toastSlot: document.getElementById('toastSlot'),
    sheetSlot: document.getElementById('sheetSlot'),
  };
  function formatDuration(sec) {
    sec = Math.round(sec);
    const h = Math.floor(sec / 3600);
    const m = Math.floor((sec % 3600) / 60);
    const s = Math.round(sec % 60);
    if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
    return `${m}:${String(s).padStart(2, '0')}`;
  }

  function formatMinSec(sec) {
    sec = Math.round(sec);
    const m = Math.floor(sec / 60);
    const s = Math.round(sec % 60);
    return `${m}:${String(s).padStart(2, '0')}`;
  }

  function getEffectiveRpe(w) {
    if (w.defaultRpe !== null && w.defaultRpe !== undefined) return { value: w.defaultRpe, isDefault: false };
    return { value: 5, isDefault: true };
  }

  function computeStrain(w) {
    const rpe = getEffectiveRpe(w);
    const added = Math.round((w.durationSec / 60 * rpe.value) / 5);
    const total = w.beforeStrain + added;
    return { rpe: rpe.value, isDefault: rpe.isDefault, added, before: w.beforeStrain, total, target: w.targetStrain };
  }
  function computeZones(w, maxHr) {
    const bounds = [
      { z: 1, name: 'Easy', lo: Math.round(maxHr * 0.50), hi: Math.round(maxHr * 0.60) - 1 },
      { z: 2, name: 'Aerobic', lo: Math.round(maxHr * 0.60), hi: Math.round(maxHr * 0.70) - 1 },
      { z: 3, name: 'Tempo', lo: Math.round(maxHr * 0.70), hi: Math.round(maxHr * 0.80) - 1 },
      { z: 4, name: 'Threshold', lo: Math.round(maxHr * 0.80), hi: Math.round(maxHr * 0.90) - 1 },
      { z: 5, name: 'Peak', lo: Math.round(maxHr * 0.90), hi: maxHr }
    ];
    const zones = bounds.map((b, i) => ({
      ...b, seconds: Math.round(w.zones?.[i]?.[0] || 0),
      pct: Math.round(100 * (w.zones?.[i]?.[1] || 0))
    }));
    return { bounds, avg: w.avg, peak: w.peak, zones };
  }

  function zoneForBpm(bpm, bounds) {
    for (let i = 4; i >= 0; i--) {
      if (bpm >= bounds[i].lo) return i + 1;
    }
    return 1;
  }

  function computeSplits(w) {
    const list = w.splits?.[app.unit] || [];
    if (!list.length) return [];
    const totalSec = w.elapsed || w.durationSec;
    let cursor = 0;
    const minSec = Math.min(...list.map(x => x.sec));
    const maxSec = Math.max(...list.map(x => x.sec));
    const span = Math.max(8, maxSec - minSec);
    return list.map((item, i) => {
      const startFrac = cursor / totalSec;
      cursor += item.duration;
      const endFrac = Math.min(1, cursor / totalSec);
      const hr = item.hr == null ? null : Math.round(item.hr);
      // Speed (mph or km/h) for rides, pace (mm:ss) for runs
      const speed = (3600 / item.sec).toFixed(1);
      // Faster split = longer bar (62% to 100%)
      const barPct = Math.round(100 - ((item.sec - minSec) / span) * 38);
      return {
        ...item, num: i + 1,
        startFrac,
        endFrac,
        hr,
        speed,
        barPct,
        isBest: item.sec === minSec
      };
    });
  }

  function buildTakeaway(w, hrStats, strain) {
    if (!w.zones?.some(z => z[0] > 0)) {
      const distance = w.distanceMi * (app.unit === 'km' ? 1.609344 : 1);
      const pace = !distance ? formatDuration(w.durationSec) :
        w.isRide ? `${(distance * 3600 / w.durationSec).toFixed(1)} ${app.unit === 'km' ? 'km/h' : 'mph'}` :
        `${formatMinSec(w.durationSec / distance)} /${app.unit} average pace`;
      const speeds = (w.splits?.[app.unit] || []).map(row => row.sec);
      const even = speeds.length > 1 && Math.max(...speeds) / Math.min(...speeds) < 1.04;
      const summary = even && distance && !w.isRide ? `Even pace across ${+distance.toFixed(1)} ${app.unit === 'mi' ? 'miles' : 'km'}` : pace;
      return { tone: 'accent', html: `<strong>${summary}</strong> · <b>+${strain.added}</b> strain` };
    }
    if (strain.total > strain.target) {
      return { tone: 'caution', html: `<strong>${formatDuration(w.durationSec)} of activity</strong> · <b>+${strain.added}</b> strain` };
    }
    const topZone = [...hrStats.zones].sort((a, b) => b.seconds - a.seconds)[0];
    const zMin = Math.round(topZone.seconds / 60);
    const spoken = `Steady Zone ${topZone.z} for ${zMin} of ${w.activeMin} minutes. Adds ${strain.added} to today’s strain.`;
    return {tone:'success', spoken,
      html:`<strong>Zone ${topZone.z} for ${zMin} of ${w.activeMin} min</strong> · <b>+${strain.added}</b> strain`};
  }

  function renderNavBar(w) {
    const isPixel = app.device === 'pixel';
    const fromLabel = app.from === 'journal' ? 'Journal' : app.from === 'week' ? 'Week' : 'Today';

    els.navBar.innerHTML = `
      <button class="nav-back" data-action="back-to-timeline" aria-label="Back to ${fromLabel}">
        ${icon(isPixel ? 'backAndroid' : 'backIos', 20)}
        <span>${fromLabel}</span>
      </button>
      <span class="nav-title">${app.state === 'loading' ? 'Workout' : w.title}</span>
      <button class="nav-more" data-action="open-menu" ${app.state === 'loading' ? 'disabled' : ''} aria-label="Workout options">
        <span class="nav-more-ring">${icon(isPixel ? 'moreV' : 'moreH', isPixel ? 20 : 16)}</span>
      </button>`;
  }

  function renderOfflineBanner(w) {
    if (app.state !== 'offline') {
      els.offlineSlot.innerHTML = '';
      return;
    }
    els.offlineSlot.innerHTML = `
      <div class="offline-banner" role="status">
        <div>
          <strong>Offline</strong> · showing saved data from ${w.offlineSavedAt || 'last sync'}
        </div>
        <button class="offline-retry" data-action="retry-offline">Retry</button>
      </div>`;
  }

  /* ==========================================================================
     Detail Section Renderers
     ========================================================================== */
  function renderTitleBlock(w) {
    const src = w.source;
    const indoorBadge = w.isIndoor ? `<span class="indoor-pill">Indoor · No map</span>` : '';
    return `
      <header class="title-block">
        ${cardioGlyphRing(42, w.isRide)}
        <div style="min-width:0">
          <h2>${w.title}${indoorBadge}</h2>
          <p class="title-sub"><span class="nowrap">${w.dateShort} · ${w.timeRange}</span><span class="title-sub-src">· ${src}</span></p>
        </div>
      </header>`;
  }

  function renderTakeaway(w, hrStats, strain) {
    const tk = buildTakeaway(w, hrStats, strain);
    const cls = tk.tone === 'accent' ? 'takeaway--accent' : tk.tone === 'caution' ? 'takeaway--caution' : '';
    return `<p class="takeaway ${cls}" ${tk.spoken ? `aria-label="${tk.spoken}"` : ''}>${tk.html}</p>`;
  }

  function renderDuplicateCard(w) {
    if (!w.duplicateSource) return '';
    if (app.dupResolution) {
      const labels = {
        'both': 'Keeping both imports.',
        'first': `Counting ${w.source} only. Both originals stay available.`,
        'second': `Counting ${w.duplicateSource} only. Both originals stay available.`,
        'linked': 'Linked as one workout (counts once). Both originals stay available.'
      };
      return `
        <div class="dup-resolved" role="status">
          <div><strong>Resolved ·</strong> ${labels[app.dupResolution]}</div>
          <button class="inline-link-btn" data-action="undo-dup">Undo</button>
        </div>`;
    }
    return `
      <section class="dup-card" aria-label="Possible duplicate workout">
        <div class="dup-head">
          <span class="caution-fg" style="margin-top:1px">${icon('copy', 17)}</span>
          <div>
            <div class="dup-title">Possible duplicate · also imported from ${w.duplicateSource}</div>
            <p class="dup-desc">${w.source} and ${w.duplicateSource} recorded overlapping workouts. Both originals stay available.</p>
          </div>
        </div>
        <div class="dup-actions">
          <button class="dup-btn" data-action="resolve-dup" data-choice="both">Keep both</button>
          <button class="dup-btn" data-action="resolve-dup" data-choice="first">Count ${w.source} only</button>
          <button class="dup-btn" data-action="resolve-dup" data-choice="second">Count ${w.duplicateSource} only</button>
          <button class="dup-btn dup-btn--primary" data-action="resolve-dup" data-choice="linked">Link as one workout (counts once)</button>
        </div>
      </section>`;
  }

  function renderMetricGrid(w, hrStats) {
    const isKm = app.unit === 'km';
    const distVal = isKm ? (w.distanceMi * 1.609344).toFixed(2) : Number(w.distanceMi).toFixed(2);
    const distUnit = isKm ? 'km' : 'mi';

    let paceLabel, paceVal, paceUnit;
    if (w.isRide) {
      const mph = w.distanceMi / (w.durationSec / 3600);
      paceLabel = 'Avg speed';
      paceVal = isKm ? (mph * 1.609344).toFixed(1) : mph.toFixed(1);
      paceUnit = isKm ? 'km/h' : 'mph';
    } else {
      const secPerUnit = isKm ? w.durationSec / (w.distanceMi * 1.609344) : w.durationSec / w.distanceMi;
      paceLabel = 'Avg pace';
      paceVal = formatMinSec(secPerUnit);
      paceUnit = isKm ? '/km' : '/mi';
    }

    const cal = w.calories || {};
    const hasDistance = w.distanceMi > 0;
    const calLabel = !cal.value ? 'Calories' : cal.kind === 'total' ? 'Calories (total)' : 'Active calories';
    const calUnit = `kcal · ${cal.kind}`;

    const cells = [
      { ico: 'time', label: 'Duration', val: formatDuration(w.durationSec), unit: '', cls: '' },
      { ico: 'route', label: 'Distance', val: distVal, missing: !hasDistance, unit: distUnit, cls: '' },
      { ico: 'pace', label: paceLabel, val: paceVal, missing: !hasDistance, unit: paceUnit, cls: '' },
      { ico: 'energy', label: calLabel, val: cal.value?.toLocaleString('en-US'), missing: !cal.value, unit: calUnit, cls: cal.fallbackApplied ? 'caution-fg' : '' },
      { ico: 'heart', label: 'Avg HR', val: hrStats.avg, missing: !hrStats.avg, unit: hrStats.avg ? 'bpm' : '', cls: 'cardio-fg' },
      { ico: 'pulse', label: 'Peak HR', val: hrStats.peak, missing: !hrStats.peak, unit: hrStats.peak ? 'bpm' : '', cls: 'cardio-fg' }
    ];

    // Elevation gain and cadence appear ONLY when recorded
    const extras = [];
    if (w.elevationFt !== null && w.elevationFt !== undefined) {
      const elevText = isKm ? `+${Math.round(w.elevationFt * 0.3048)} m` : `+${w.elevationFt} ft`;
      extras.push(`<span>Elev. gain <strong>${elevText}</strong></span>`);
    }
    if (w.cadence !== null && w.cadence !== undefined) {
      extras.push(`<span>Cadence <strong>${w.cadence} ${w.cadenceUnit || 'spm'}</strong></span>`);
    }

    const calNoteHtml = cal.fallbackApplied ? `
      <div class="cal-note" role="note">
        ${icon('info', 15)}
        <span><strong>Active calories looked incomplete, so total calories are shown.</strong></span>
      </div>` : '';

    return `
      <section class="card metric-card block" aria-label="Workout summary metrics">
        <dl class="metric-grid">
          ${cells.map(c => `
            <div class="metric-cell" role="group" aria-label="${metricLabel(c)}">
              <dt class="metric-label">${icon(c.ico, 13, c.cls)}${c.label}</dt>
              <dd class="metric-val">${c.missing
                ? `<span class="missing-dash" aria-label="dash, ${c.label.includes('HR') ? 'no heart rate recorded' : 'no data'}">—</span><span class="missing-label">no data</span>`
                : `${c.val}${c.unit ? ` <small>${c.unit}</small>` : ''}`}</dd>
            </div>`).join('')}
        </dl>
        ${extras.length ? `<div class="metric-extras">${extras.join('')}</div>` : ''}
        ${calNoteHtml}
      </section>`;
  }

  function renderStrainRingSvg(strain, size = 56) {
    const r = 21.5;
    const C = 2 * Math.PI * r;
    const isOver = strain.total > strain.target;
    const overBy = Math.max(0, strain.total - strain.target);
    const beforeFrac = Math.min(1, strain.before / strain.target);
    const totalFrac = Math.min(1, strain.total / strain.target);
    const addFrac = Math.max(0, totalFrac - beforeFrac);
    const beforeLen = beforeFrac * C;
    const addLen = addFrac * C;

    // Hatched cardio arc matching Week rings
    let cardioHatch = '';
    const pitch = 5.2;
    const dash = 3.1;
    for (let pos = 0; pos < addLen; pos += pitch) {
      const len = Math.min(dash, addLen - pos);
      if (len > 0.3) {
        cardioHatch += `<circle cx="29" cy="29" r="${r}" fill="none" stroke="var(--hf-activity-cardio)" stroke-width="4.6" stroke-dasharray="${len.toFixed(2)} ${C.toFixed(2)}" stroke-dashoffset="${(-(beforeLen + pos)).toFixed(2)}"/>`;
      }
    }

    // Thin outer overflow arc when strain exceeds daily target
    let overflowArc = '';
    if (isOver) {
      const outerR = 26.8;
      const outerC = 2 * Math.PI * outerR;
      const overFrac = Math.min(1, overBy / strain.target);
      overflowArc = `
        <circle cx="29" cy="29" r="${outerR}" fill="none" stroke="var(--hf-strain-track)" stroke-width="2" opacity="0.55"/>
        <circle cx="29" cy="29" r="${outerR}" fill="none" stroke="var(--hf-caution)" stroke-width="2.1" stroke-linecap="round" stroke-dasharray="${(overFrac * outerC).toFixed(2)} ${outerC.toFixed(2)}"/>`;
    }

    const centerText = isOver
      ? `<text x="29" y="34.5" text-anchor="middle" fill="var(--hf-text)" font-size="15.5" font-weight="800">${strain.total}</text>`
      : `<text x="29" y="29.5" text-anchor="middle" fill="var(--hf-text)" font-size="16" font-weight="800">${strain.total}</text>
         <text x="29" y="40.5" text-anchor="middle" fill="var(--hf-secondary)" font-size="9.5" font-weight="650">of ${strain.target}</text>`;

    const ariaText = isOver
      ? `Today's strain ${strain.total}, exceeding target ${strain.target} by ${overBy}, up from ${strain.before}`
      : `Today's strain ${strain.total} of ${strain.target}, up from ${strain.before}`;

    return `
      <svg width="${size}" height="${size}" viewBox="0 0 58 58" role="img" aria-label="${ariaText}">
        <g transform="rotate(-90 29 29)">
          ${overflowArc}
          <circle cx="29" cy="29" r="${r}" fill="none" stroke="var(--hf-strain-track)" stroke-width="4.6"/>
          ${beforeLen > 0.4 ? `<circle cx="29" cy="29" r="${r}" fill="none" stroke="var(--hf-accent)" stroke-width="4.6" stroke-dasharray="${beforeLen.toFixed(2)} ${C.toFixed(2)}"/>` : ''}
          ${cardioHatch}
        </g>
        ${centerText}
      </svg>`;
  }

  function renderStrainStrip(w, strain) {
    const noun = w.isRide ? 'ride' : /run|treadmill/i.test(w.title) ? 'run' : 'workout';
    const isOver = strain.total > strain.target;
    const overBy = Math.max(0, strain.total - strain.target);
    const rpeBtnLabel = strain.isDefault ? 'Classify & rate' : `RPE ${strain.rpe}/10`;
    const formulaHtml = strain.isDefault
      ? `<span class="nowrap">${w.activeMin} min × effort 5 (default) ÷ 5</span>`
      : `<span class="nowrap">${w.activeMin} min × ${strain.rpe} RPE ÷ 5</span> · <span class="nowrap">Raw load</span>`;

    return `
      <section class="card strain-strip block" aria-label="Strain contribution">
        <div class="strain-ring-col">
          ${renderStrainRingSvg(strain, 56)}
        </div>
        <div class="strain-info">
          <div class="strain-top">
            <span class="strain-delta">+${strain.added} from ${noun}</span>
            <button class="rpe-pill" data-action="open-rpe" aria-label="${strain.isDefault ? 'Classify and rate workout effort' : `Edit workout effort, currently ${strain.rpe} of 10`}">${rpeBtnLabel}</button>
          </div>
          <div class="strain-meta-row">
            <span class="nowrap">Before this ${noun} ${strain.before}</span>${isOver ? ` · <strong class="strain-over-cap">+${overBy} over target ${strain.target}</strong>` : ''}
          </div>
          <div class="strain-formula">${formulaHtml}</div>
        </div>
      </section>`;
  }

  function renderZones(hrStats) {
    if (!hrStats.zones.some(z => z.seconds > 0)) return '';
    return `
        <div class="zones-list" role="list" aria-label="Time in heart rate zones">
          ${hrStats.zones.map(z => `
            <div class="zone-row" role="listitem" style="--z-col:var(--hf-zone-${z.z})"
              aria-label="Zone ${z.z} ${z.name}, ${z.lo} to ${z.hi} beats per minute, ${speakTime(z.seconds)}, ${z.pct} percent">
              <span class="zone-label">Z${z.z}</span>
              <span class="zone-bpm">${z.lo}–${z.hi}</span>
              <span class="zone-track" aria-hidden="true"><i class="zone-fill" style="width:${z.pct}%"></i></span>
              <span class="zone-dur">${formatMinSec(z.seconds)}</span>
              <span class="zone-pct">${z.pct}%</span>
            </div>`).join('')}
        </div>

        <div class="hr-footer">
          <span>Max ${app.maxHr} bpm ${app.maxHr === 220 - app.age ? `(220 − age ${app.age})` : '(custom)'}</span>
          <button class="hr-edit-btn" data-action="open-maxhr">Edit max HR</button>
        </div>`;
  }

  function renderHeartSection(w, hrStats, splits) {
    if (!w.hasHr) {
      const partial = w.avg || w.peak || w.zones?.some(z => z[0] > 0);
      const reason = partial ? 'Heart rate trace unavailable.' : `No heart rate recorded by ${w.source} for this workout.`;
      return `
        <section class="card hr-card block" aria-label="${partial ? 'Heart rate summary' : 'Heart rate unavailable'}">
          <div class="section-head">
            <h3 class="section-title">${icon('pulse', 17, 'cardio-fg')} Heart rate</h3>
            <span class="section-meta">${partial ? 'Summary only' : 'No HR · —'}</span>
          </div>
          <div class="hr-empty">
            <span class="hr-empty-dash" aria-hidden="true">—</span>
            <span>${reason}</span>
          </div>
          ${renderZones(hrStats)}
        </section>`;
    }

    const id = 'hrGrad' + (++svgSerial);
    const height = 98;
    const minBpm = Math.min(...w.samples, hrStats.bounds[0].lo);
    const maxBpm = Math.max(app.maxHr, hrStats.peak + 6);
    const span = Math.max(40, maxBpm - minBpm);
    const x = i => 26 + 278 * w.offsets[i] / w.elapsed;
    const y = v => (height - 6) - ((v - minBpm) / span) * (height - 14);
    const pts = w.samples.map((v, i) => `${x(i).toFixed(1)},${y(v).toFixed(1)}`).join(' ');
    const peakIdx = w.samples.indexOf(Math.max(...w.samples));
    const px = x(peakIdx);
    const py = y(hrStats.peak);

    // Highlight the selected split using the same time window as the route.
    let splitRect = '';
    if (app.selectedSplit > 0 && splits[app.selectedSplit - 1]) {
      const sp = splits[app.selectedSplit - 1];
      const rx = 26 + sp.startFrac * 278;
      const rw = Math.max(4, (sp.endFrac - sp.startFrac) * 278);
      splitRect = `<rect x="${rx.toFixed(1)}" y="4" width="${rw.toFixed(1)}" height="${height - 10}" rx="3" fill="var(--hf-accent-subtle)" stroke="var(--hf-accent-border)" stroke-width="1" stroke-dasharray="3 2"/>`;
    }

    const gradStops = hrStats.bounds.map((b, i) => {
      const o1 = Math.max(0, Math.min(1, (b.lo - minBpm) / span));
      const nextLo = i < 4 ? hrStats.bounds[i + 1].lo : maxBpm;
      const o2 = Math.max(0, Math.min(1, (nextLo - minBpm) / span));
      return `<stop offset="${o1.toFixed(3)}" stop-color="var(--hf-zone-${b.z})"/><stop offset="${o2.toFixed(3)}" stop-color="var(--hf-zone-${b.z})"/>`;
    }).join('');

    const timeTicks = [0, 1, 2, 3].map(i => ({
      x: (26 + (i / 3) * 278).toFixed(1),
      label: formatDuration(Math.round((w.elapsed * i) / 3))
    }));

    const summaryAria = `Heart rate over ${formatDuration(w.durationSec)}. Average ${hrStats.avg}, peak ${hrStats.peak} beats per minute. ` +
      hrStats.zones.filter(z => z.seconds > 0).map(z => `Zone ${z.z} ${formatMinSec(z.seconds)}`).join(', ') + '.';

    return `
      <section class="card hr-card block" aria-label="Heart rate and zones">
        <div class="section-head">
          <h3 class="section-title">${icon('pulse', 17, 'cardio-fg')} Heart rate</h3>
          <span class="section-meta">${hrStats.avg} avg · ${hrStats.peak} peak bpm</span>
        </div>

        <div class="hr-plot" id="hrPlot">
          <svg class="hr-svg" viewBox="0 0 330 ${height + 16}" role="img" aria-label="${summaryAria}" font-size="10" fill="var(--hf-secondary)">
            <defs>
              <linearGradient id="${id}" gradientUnits="userSpaceOnUse" x1="0" y1="${height - 6}" x2="0" y2="8">${gradStops}</linearGradient>
              <linearGradient id="${id}fill" x2="0" y2="1">
                <stop offset="0" stop-color="var(--hf-zone-2)" stop-opacity="0.22"/>
                <stop offset="1" stop-color="var(--hf-zone-2)" stop-opacity="0"/>
              </linearGradient>
            </defs>
            ${splitRect}
            ${hrStats.bounds.map(b => {
              const yy = y(b.lo);
              const labelY = y(Math.min(maxBpm - 4, b.lo + (b.hi - b.lo) * 0.45));
              return `
                <text x="21" y="${(yy + 3.2).toFixed(1)}" text-anchor="end">${b.lo}</text>
                <line x1="26" y1="${yy.toFixed(1)}" x2="304" y2="${yy.toFixed(1)}" stroke="var(--hf-separator)" stroke-dasharray="3 3" stroke-width="0.9"/>
                <text x="311" y="${(labelY + 3.2).toFixed(1)}" font-weight="700" fill="var(--hf-zone-${b.z})">Z${b.z}</text>`;
            }).join('')}
            ${timeTicks.map(t => `<text x="${t.x}" y="${height + 12}" text-anchor="middle">${t.label}</text>`).join('')}
            <polygon points="26,${height - 6} ${pts} 304,${height - 6}" fill="url(#${id}fill)"/>
            <polyline points="${pts}" fill="none" stroke="url(#${id})" stroke-width="2.25" stroke-linecap="round" stroke-linejoin="round"/>
            <g class="hr-peak-badge">
              <circle cx="${px.toFixed(1)}" cy="${py.toFixed(1)}" r="3.5" fill="var(--hf-zone-${zoneForBpm(hrStats.peak, hrStats.bounds)})" stroke="var(--hf-surface)" stroke-width="1.5"/>
              <text x="${Math.min(286, Math.max(44, px)).toFixed(1)}" y="${Math.max(12, py - 8).toFixed(1)}" text-anchor="middle" fill="var(--hf-text)" font-size="11" font-weight="750">${hrStats.peak}</text>
            </g>
            <g class="hr-readout">
              <line x1="0" y1="4" x2="0" y2="${height - 6}" stroke="var(--hf-text)" stroke-width="1.2" stroke-dasharray="2 2"/>
              <circle cx="0" cy="40" r="4" fill="var(--hf-text)" stroke="var(--hf-canvas)" stroke-width="1.5"/>
              <g class="hr-tooltip">
                <rect x="-64" y="0" width="128" height="20" rx="5" fill="var(--hf-text)"/>
                <text x="0" y="13.5" text-anchor="middle" font-size="10.5" font-weight="700" fill="var(--hf-canvas)"></text>
              </g>
            </g>
          </svg>
          <input class="hr-scrubber" type="range" min="0" max="${w.samples.length - 1}" value="0"
            aria-label="Scrub heart rate timeline"
            aria-valuetext="0:00, ${w.samples[0]} bpm, Zone ${zoneForBpm(w.samples[0], hrStats.bounds)}"
            data-height="${height}" data-min="${minBpm}" data-max="${maxBpm}">
        </div>

        ${renderZones(hrStats)}
      </section>`;
  }

  function renderSplitsSection(w, splits) {
    if (!splits.length) return '';
    const unitLabel = app.unit === 'km' ? 'Km' : 'Mi';
    const colLabel = w.isRide
      ? (app.unit === 'km' ? 'Speed · km/h' : 'Speed · mph')
      : (app.unit === 'km' ? 'Pace / km' : 'Pace / mi');

    const best = splits.find(s => s.isBest) || splits[0];
    const bestCaption = w.isRide
      ? `Fastest · ${unitLabel} ${best.num} · ${best.speed} ${app.unit === 'km' ? 'km/h' : 'mph'}`
      : `Fastest · ${unitLabel} ${best.num} · ${formatMinSec(best.sec)}`;

    const showLimit = splits.length > 10 && !app.splitsExpanded ? 10 : splits.length;
    const visibleSplits = splits.slice(0, showLimit);

    const selectedInfo = app.selectedSplit > 0 && splits[app.selectedSplit - 1]
      ? `<div class="mile-banner" role="status">
           <span><strong>${app.unit === 'mi' ? 'Mile' : 'Kilometer'} ${app.selectedSplit}</strong> highlighted${w.hasHr ? ' on HR trace' : ''}${w.routeMode === 'map' ? (w.hasHr ? ' and route' : ' on route') : ''}</span>
           <button class="mile-clear" data-action="clear-split">Clear</button>
         </div>`
      : '';

    return `
      <section class="card block" id="splitsSection" aria-label="${unitLabel} splits">
        <div class="section-head">
          <div>
            <h3 class="section-title">${unitLabel} splits</h3>
            <span class="section-meta">${bestCaption}</span>
          </div>
          <div class="unit-toggle" role="group" aria-label="Distance units">
            <button class="unit-btn" data-action="set-unit" data-unit="mi" aria-pressed="${app.unit === 'mi'}">mi</button>
            <button class="unit-btn" data-action="set-unit" data-unit="km" aria-pressed="${app.unit === 'km'}">km</button>
          </div>
        </div>
        ${selectedInfo}
        <table class="splits-table" aria-label="Splits table. Tap a row to highlight on heart rate and route.">
          <thead>
            <tr>
              <th scope="col">${unitLabel}</th>
              <th scope="col">${colLabel}</th>
              ${w.hasHr ? '<th scope="col">HR</th>' : ''}
            </tr>
          </thead>
          <tbody>
            ${visibleSplits.map(sp => {
              const sel = app.selectedSplit === sp.num;
              const valText = w.isRide ? sp.speed : formatMinSec(sp.sec);
              const ariaRow = `${app.unit === 'km' ? 'Kilometer' : 'Mile'} ${sp.num}, ${w.isRide ? sp.speed + ' ' + (app.unit === 'km' ? 'km per hour' : 'miles per hour') : formatMinSec(sp.sec) + (app.unit === 'mi' ? ' per mile' : ' per kilometer')}${sp.hr ? `, average heart rate ${sp.hr} bpm` : ''}${sp.isBest ? ', fastest split' : ''}. Tap to highlight on chart and route.`;
              return `
                <tr class="${sp.isBest ? 'best' : ''} ${sel ? 'selected' : ''}" data-action="select-split" data-split="${sp.num}">
                  <td>
                    <button class="split-idx-btn" aria-pressed="${sel}" aria-label="${ariaRow}">${sp.num}</button>
                  </td>
                  <td>
                    <div class="split-bar-cell">
                      <span class="split-bar-track" aria-hidden="true"><i class="split-bar-fill" style="width:${sp.barPct}%"></i></span>
                      <span class="split-pace">${valText}</span>
                    </div>
                  </td>
                  ${w.hasHr ? `<td>${sp.hr ?? '—'}</td>` : ''}
                </tr>`;
            }).join('')}
          </tbody>
        </table>
        ${splits.length > 10 ? `
          <button class="splits-expand-btn" data-action="toggle-splits" aria-expanded="${app.splitsExpanded}">
            ${app.splitsExpanded ? `Show first 10 splits ${icon('chevUp', 15)}` : `Show all ${splits.length} splits ${icon('chevDown', 15)}`}
          </button>` : ''}
        <p class="card-footnote">${w.hasHr || w.routeMode === 'map' ? 'Tap any split to highlight it on ' + [w.hasHr && 'the heart rate trace', w.routeMode === 'map' && 'the route'].filter(Boolean).join(' and ') + '. ' : ''}Longer bars mean faster splits.</p>
      </section>`;
  }

  function renderRouteSection(w, splits) {
    // Indoor: NO map at all (hidden, not shown as empty box)
    if (!w.routeMode || w.routeMode === 'indoor' || w.isIndoor) return '';

    if (w.routeMode === 'route-off') {
      return `
        <section class="card block" id="routeSection" aria-label="Route access">
          <div class="route-notice">
            ${icon('mapPin', 18, 'muted-fg')}
            <button style="min-height:44px;text-align:left" data-action="route">Route hidden. Allow route access in Health settings to show your map.</button>
          </div>
        </section>`;
    }

    if (w.routeMode === 'offline') {
      return `
        <section class="card block" id="routeSection" aria-label="Route unavailable offline">
          <div class="section-head" style="margin-bottom:6px">
            <h3 class="section-title">${icon('mapPin', 16, 'cardio-fg')} Route</h3>
            <span class="section-meta">Not cached</span>
          </div>
          <div class="route-notice">
            ${icon('info', 17, 'caution-fg')}
            <span>Route map unavailable offline.${splits.length && w.hasHr ? ' Saved splits and heart rate remain available.' : ''}</span>
          </div>
        </section>`;
    }

    // Render the recorded route locally, without external map tiles.
    const id = 'mapPat' + (++svgSerial);
    const loopPath = w.route?.path || w.fixturePath;
    if (!loopPath) return '';
    const totalSplits = splits.length;
    const activeSplit = app.selectedSplit > 0 && app.selectedSplit <= totalSplits ? app.selectedSplit : 0;
    const distDisplay = !w.distanceMi ? '' : app.unit === 'km' ? `${(w.distanceMi * 1.609344).toFixed(2)} km` : `${Number(w.distanceMi).toFixed(2)} mi`;

    return `
      <section class="card block" id="routeSection" aria-label="Outdoor workout route map">
        <div class="section-head">
          <h3 class="section-title">${icon('mapPin', 16, 'cardio-fg')} Route</h3>
          <span class="section-meta">${w.routeName || 'Outdoor route'} · ${distDisplay}</span>
        </div>
        <div class="route-frame">
          <svg class="route-svg" viewBox="0 56 393 216" preserveAspectRatio="xMidYMid slice"
            role="img" aria-label="Stylized vector loop map for ${w.routeName || 'Outdoor route'}, ${distDisplay}, start and finish at ${w.routeStart || 'recorded positions'}${activeSplit ? `, split ${activeSplit} highlighted` : ''}">
            <defs>
              <pattern id="${id}" width="72" height="52" patternUnits="userSpaceOnUse" patternTransform="rotate(-24)">
                <rect width="72" height="52" fill="var(--map-land)"/>
                <path d="M0 0H72V52H0ZM0 26H72M36 0V52" fill="none" stroke="var(--map-road)" stroke-width="2"/>
                <path d="M0 13H72M0 39H72" stroke="var(--map-road)" stroke-width="0.7"/>
              </pattern>
            </defs>
            <rect x="-120" y="-40" width="660" height="420" fill="url(#${id})"/>
            ${w.fixtureLandmarks || ''}
            <g fill="none" stroke-linecap="round" stroke-linejoin="round">
              <path d="${loopPath}" stroke="var(--hf-canvas)" stroke-width="8"/>
              <path class="route-trail" d="${loopPath}" stroke="var(--hf-route-line)" stroke-width="4.4"
                data-total="${totalSplits}" data-active="${activeSplit}"/>
            </g>
            <g class="route-markers"></g>
            ${w.route ? `<circle cx="${w.route.end[0]}" cy="${w.route.end[1]}" r="6" fill="var(--hf-danger)" stroke="var(--hf-canvas)" stroke-width="2"/>` : ''}
            <circle cx="${w.route?.start[0] ?? 96}" cy="${w.route?.start[1] ?? 244}" r="7.5" fill="var(--hf-success)" stroke="var(--hf-canvas)" stroke-width="2.6"/>
            <circle cx="${w.route?.start[0] ?? 96}" cy="${w.route?.start[1] ?? 244}" r="2.6" fill="var(--hf-canvas)"/>
          </svg>
        </div>
        <p class="card-footnote">Start &amp; finish · ${w.routeStart || 'recorded positions'}${activeSplit ? ` · Highlighting ${app.unit === 'km' ? 'km' : 'mile'} ${activeSplit}` : ''}</p>
      </section>`;
  }

  function hydrateRouteMarkers(container) {
    container.querySelectorAll('.route-trail').forEach(path => {
      const svg = path.closest('svg');
      const markerGroup = svg.querySelector('.route-markers');
      const total = Number(path.dataset.total);
      const active = Number(path.dataset.active) || 0;
      const len = path.getTotalLength();

      if (active > 0) {
        const seg = document.createElementNS('http://www.w3.org/2000/svg', 'path');
        const steps = 40;
        const f0 = (active - 1) / total;
        const f1 = active / total;
        const segment = workout.route?.segments[active - 1];
        const d = segment ?? Array.from({ length: steps + 1 }, (_, n) => {
          const p = path.getPointAtLength((f0 + (f1 - f0) * (n / steps)) * len);
          return `${n === 0 ? 'M' : 'L'}${p.x.toFixed(1)} ${p.y.toFixed(1)}`;
        }).join(' ');
        seg.setAttribute('d', d);
        seg.setAttribute('fill', 'none');
        seg.setAttribute('stroke', 'var(--hf-route-highlight)');
        seg.setAttribute('stroke-width', '7');
        seg.setAttribute('stroke-linecap', 'round');
        path.parentElement.appendChild(seg);
      }

      // Show up to 4 evenly spaced numbered mile/km markers
      const markerNums = total <= 6
        ? Array.from({ length: total - 1 }, (_, i) => i + 1)
        : [Math.round(total * 0.2), Math.round(total * 0.4), Math.round(total * 0.6), Math.round(total * 0.8)];

      markerGroup.innerHTML = markerNums.map(num => {
        const p = workout.route?.markers[num - 1] ?? path.getPointAtLength((num / total) * len);
        return `<g transform="translate(${p.x.toFixed(1)} ${p.y.toFixed(1)})">
          <circle r="9" fill="var(--hf-text)" stroke="var(--hf-canvas)" stroke-width="1.6"/>
          <text y="3.4" text-anchor="middle" font-size="10" font-weight="800" fill="var(--hf-canvas)">${num}</text>
        </g>`;
      }).join('');
    });
  }

  const TOMORROW_TYPES = {
    strength: { label: 'Strength', detail: 'Upper strength', glyph: '◇', color: 'var(--hf-activity-upper)' },
    cardio:   { label: 'Cardio',   detail: 'Cardio',         glyph: '♥', color: 'var(--hf-activity-cardio)' },
    rest:     { label: 'Rest',     detail: 'Rest',           glyph: '☾', color: 'var(--hf-activity-rest)' }
  };

  function renderTomorrowCall(w) {
    const v = w.tomorrowVerdict;
    const t = TOMORROW_TYPES[v.type];
    const badgeCls = v.level === 'high' ? 'verdict-badge--high' : v.level === 'low' ? 'verdict-badge--low' : 'verdict-badge--moderate';
    return `
      <div class="card tomorrow-call block">
        <button class="tomorrow-line" data-action="open-today" aria-label="Tomorrow's call: ${t.detail}. Non-binding suggestion. ${v.label}. Opens Today verdict preview.">
          <span class="tomorrow-when">Tomorrow</span>
          <span class="tomorrow-type" style="color:${t.color}"><span class="activity-glyph" aria-hidden="true">${t.glyph}</span>${t.label}</span>
          <span class="tomorrow-note">Non-binding suggestion</span>
          <span class="verdict-badge tomorrow-badge ${badgeCls}"><span class="verdict-glyph" aria-hidden="true">${v.glyph}</span><span class="tomorrow-verdict-label">${v.label}</span></span>
        </button>
      </div>`;
  }

  function renderTomorrowAndEffort(w, strain) {
    const v = w.tomorrowVerdict;
    const t = TOMORROW_TYPES[v.type];
    const rateRow = strain.isDefault ? `
      <section class="card tomorrow-card block" aria-label="Workout effort">
        <button class="action-row" data-action="open-rpe" aria-label="Classify and rate effort, currently default 5 of 10">
          <div>
            <span class="action-row-title">Classify &amp; rate effort</span>
            <span class="action-row-sub">No RPE set · using default effort 5</span>
          </div>
          <span class="row-right">Rate 1–10 ${icon('next', 15)}</span>
        </button>
      </section>` : '';

    return `${rateRow}
      <section class="card tomorrow-reason block" aria-label="Why tomorrow's suggestion">
        <h3 class="section-title">Why tomorrow:&nbsp;<span class="tomorrow-type" style="color:${t.color}"><span class="activity-glyph" aria-hidden="true">${t.glyph}</span>${t.detail}</span></h3>
        <p>${v.desc}</p>
        <p><span class="verdict-badge verdict-badge--${v.level}"><span class="verdict-glyph" aria-hidden="true">${v.glyph}</span> ${v.label}</span></p>
        <p class="action-row-sub">Non-binding suggestion. Tonight’s sleep and morning HRV may update tomorrow’s call.</p>
      </section>`;
  }

  function renderSourceFooter(w) {
    return `
      <footer class="source-line">
        ${icon('watch', 14)}
        <span>Recorded by ${w.source} · ${w.dateFull}</span>
      </footer>`;
  }

  function renderLoadingDetail() {
    const leftHtml = `
      <div class="title-block" aria-busy="true" aria-label="Loading workout detail">
        <div class="skel skel--circle" style="width:42px;height:42px"></div>
        <div style="flex:1">
          <div class="skel" style="height:22px;width:54%"></div>
          <div class="skel" style="height:13px;width:72%;margin-top:6px"></div>
        </div>
      </div>
      <div class="skel" style="height:40px;width:100%;border-radius:var(--radius-md)"></div>
      <div class="card block" style="padding:12px 14px">
        <div style="display:grid;grid-template-columns:1fr 1fr;gap:14px">
          ${Array.from({ length: 6 }, () => `<div><div class="skel" style="height:11px;width:55%"></div><div class="skel" style="height:22px;width:72%;margin-top:6px"></div></div>`).join('')}
        </div>
      </div>
      <div class="card block" style="display:flex;align-items:center;gap:12px">
        <div class="skel skel--circle" style="width:58px;height:58px"></div>
        <div style="flex:1">
          <div class="skel" style="height:15px;width:62%"></div>
          <div class="skel" style="height:12px;width:84%;margin-top:7px"></div>
        </div>
      </div>
      <div class="skel block" style="height:46px;width:100%;border-radius:var(--radius-lg)"></div>`;

    const rightHtml = `
      <div class="card block">
        <div style="display:flex;justify-content:space-between;margin-bottom:10px">
          <div class="skel" style="height:16px;width:36%"></div>
          <div class="skel" style="height:13px;width:32%"></div>
        </div>
        <div class="skel" style="height:116px;width:100%;border-radius:var(--radius-sm)"></div>
        <div style="display:flex;flex-direction:column;gap:8px;margin-top:12px">
          ${Array.from({ length: 5 }, (_, i) => `<div class="skel" style="height:14px;width:${88 - i * 8}%"></div>`).join('')}
        </div>
      </div>
      <div class="card block">
        <div class="skel" style="height:16px;width:32%;margin-bottom:12px"></div>
        ${Array.from({ length: 4 }, () => `<div class="skel" style="height:26px;width:100%;margin-top:8px"></div>`).join('')}
      </div>`;

    if (app.device === 'duo-unfolded') {
      return `<div class="detail-layout"><div class="pane-scroll pane-left">${leftHtml}</div><div class="pane-scroll pane-right">${rightHtml}</div></div>`;
    }
    return `<div class="detail-layout"><div class="pane-scroll">${leftHtml}${rightHtml}</div></div>`;
  }

  function renderDetailScreen(w) {
    if (app.state === 'loading') return renderLoadingDetail();

    const hrStats = computeZones(w, app.maxHr);
    const strain = computeStrain(w);
    const splits = computeSplits(w);
    if (w.points?.length > 1) w.route = projectRoute(w.points, splits, w.elapsed);
    w.tomorrowVerdict = suggestionProvider.suggest(w, strain);

    const leftColumn =
      renderTitleBlock(w) +
      renderTakeaway(w, hrStats, strain) +
      renderDuplicateCard(w) +
      renderMetricGrid(w, hrStats) +
      renderStrainStrip(w, strain) +
      renderTomorrowCall(w);

    const rightColumn =
      renderHeartSection(w, hrStats, splits) +
      renderSplitsSection(w, splits) +
      renderRouteSection(w, splits);

    const tail =
      renderTomorrowAndEffort(w, strain) +
      renderSourceFooter(w);

    const animCls = app.transitionDir === 'detail' ? 'screen-enter-detail' : '';

    if (app.device === 'duo-unfolded') {
      // Duo unfolded two-pane: left = title, takeaway, grid, strain, tomorrow's call; right = HR + zones, splits, route
      return `
        <div class="detail-layout ${animCls}">
          <div class="pane-scroll pane-left">${leftColumn}${tail}</div>
          <div class="pane-scroll pane-right">${rightColumn}</div>
        </div>`;
    }

    return `
      <div class="detail-layout ${animCls}">
        <div class="pane-scroll" id="detailScroll">${leftColumn}${rightColumn}${tail}</div>
      </div>`;
  }

  /* ==========================================================================
     Sheets & Toast
     ========================================================================== */
  function renderSheet(w) {
    if (app.sheet === 'none') {
      els.sheetSlot.innerHTML = '';
      return;
    }
    let body = '';
    if (app.sheet === 'menu') {
      body = `
        <h3>Workout options</h3>
        <p class="sheet-sub">${w.title} · ${w.source} · ${w.timeRange}</p>
        <button class="sheet-btn" data-action="open-rpe">${icon('sliders', 16, 'accent-fg')} Classify &amp; rate effort</button>
        <button class="sheet-btn" data-action="open-maxhr">${icon('pulse', 16, 'accent-fg')} Edit max HR (${app.maxHr} bpm)</button>
        <button class="sheet-btn sheet-btn--danger" data-action="delete-workout" aria-describedby="delete-note">${icon('trash', 16)} Delete from Hearth Fit</button>
        <p class="sheet-note" id="delete-note">Deletes from Hearth Fit only. Your original stays in Apple Health / Health Connect.</p>
        <button class="sheet-btn sheet-btn--ghost" data-action="close-sheet">Cancel</button>`;
    } else if (app.sheet === 'today') {
      const v = w.tomorrowVerdict;
      const badgeCls = v.level === 'high' ? 'verdict-badge--high' : v.level === 'low' ? 'verdict-badge--low' : 'verdict-badge--moderate';
      body = `
        <span class="index-label">Today verdict preview</span>
        <div style="margin-top:8px;display:flex;align-items:center;gap:10px">
          <span class="tomorrow-type" style="font-size:16px;color:${TOMORROW_TYPES[v.type].color}"><span class="activity-glyph" aria-hidden="true">${TOMORROW_TYPES[v.type].glyph}</span>${TOMORROW_TYPES[v.type].detail}</span>
          <span class="verdict-badge ${badgeCls}" style="font-size:14px;padding:6px 12px"><span class="verdict-glyph" aria-hidden="true">${v.glyph}</span> ${v.label} tomorrow</span>
        </div>
        <p class="sheet-sub" style="margin-top:10px;color:var(--hf-text)">${v.desc}</p>
        <p class="sheet-sub">Non-medical, non-binding suggestion. Tonight’s sleep and morning HRV may update tomorrow’s call.</p>
        <button class="sheet-btn sheet-btn--accent" data-action="close-sheet">Back to workout</button>`;
    } else if (app.sheet === 'rpe') {
      const previewAdded = Math.round((w.durationSec / 60 * app.draftRpe) / 5);
      body = `
        <h3>Classify &amp; rate effort</h3>
        <p class="sheet-sub">How hard did this ${w.isRide ? 'ride' : /run|treadmill/i.test(w.title) ? 'run' : 'workout'} feel? Strain = ${w.activeMin} min × ${app.draftRpe} ÷ 5 = <strong>+${previewAdded} strain</strong>.</p>
        <div class="rpe-grid" role="radiogroup" aria-label="Rate perceived exertion 1 to 10">
          ${Array.from({ length: 10 }, (_, i) => {
            const val = i + 1;
            return `<button class="rpe-choice" data-action="pick-rpe" data-val="${val}" aria-pressed="${app.draftRpe === val}">${val}</button>`;
          }).join('')}
        </div>
        <p class="sheet-note">1–3 Easy · 4–6 Moderate · 7–8 Hard · 9–10 All-out</p>
        <button class="sheet-btn sheet-btn--accent" data-action="save-rpe">Save RPE ${app.draftRpe}/10</button>
        <button class="sheet-btn sheet-btn--ghost" data-action="close-sheet">Cancel</button>`;
    } else if (app.sheet === 'maxhr') {
      const z2Lo = Math.round(app.draftMaxHr * 0.60);
      const z2Hi = Math.round(app.draftMaxHr * 0.70) - 1;
      body = `
        <h3>Edit max heart rate</h3>
        <p class="sheet-sub">Default uses 220 − age (${app.age}) = ${220 - app.age} bpm. Zone 2 becomes ${z2Lo}–${z2Hi} bpm.</p>
        <div class="stepper-row">
          <button class="stepper-btn" data-action="maxhr-step" data-delta="-1" aria-label="Decrease max heart rate">−</button>
          <span class="stepper-val">${app.draftMaxHr} <small style="font-size:14px;color:var(--hf-secondary)">bpm</small></span>
          <button class="stepper-btn" data-action="maxhr-step" data-delta="1" aria-label="Increase max heart rate">+</button>
        </div>
        <button class="sheet-btn sheet-btn--accent" data-action="save-maxhr">Apply max HR</button>
        <button class="sheet-btn" data-action="reset-maxhr">Reset to 220 − age (${220 - app.age} bpm)</button>
        <button class="sheet-btn sheet-btn--ghost" data-action="close-sheet">Cancel</button>`;
    }

    els.sheetSlot.innerHTML = `
      <div class="sheet-backdrop" data-action="backdrop-close">
        <div class="sheet" role="dialog" aria-modal="true" aria-label="Workout dialog">
          <div class="sheet-handle" aria-hidden="true"></div>
          ${body}
        </div>
      </div>`;
  }

  function renderToast() {
    if (!app.toast) {
      els.toastSlot.innerHTML = '';
      return;
    }

    els.toastSlot.innerHTML = `
      <div class="toast-bar" role="status" aria-live="polite">
        <span>${app.toast.message}</span>
        <span class="toast-actions">
          ${app.toast.undoType ? `<button class="toast-undo" data-action="toast-undo">Undo</button>` : ''}
          <button class="toast-dismiss" data-action="toast-dismiss" aria-label="Dismiss notification">×</button>
        </span>
      </div>`;
  }

  /* ==========================================================================
     HR Scrubber Binding
     ========================================================================== */
  function bindScrubber(w) {
    const input = els.appViewport.querySelector('.hr-scrubber');
    if (!input || !w.samples?.length) return;
    const hrStats = computeZones(w, app.maxHr);
    const plot = document.getElementById('hrPlot');
    const readout = plot.querySelector('.hr-readout');
    const circle = readout.querySelector('circle');
    const tip = readout.querySelector('.hr-tooltip');
    const tipText = tip.querySelector('text');
    const h = Number(input.dataset.height);
    const minBpm = Number(input.dataset.min);
    const maxBpm = Number(input.dataset.max);
    const span = Math.max(40, maxBpm - minBpm);

    function updateScrub() {
      const idx = Number(input.value);
      const v = w.samples[idx];
      const px = 26 + 278 * w.offsets[idx] / w.elapsed;
      const py = (h - 6) - ((v - minBpm) / span) * (h - 14);
      const sec = Math.round(w.offsets[idx]);
      const z = zoneForBpm(v, hrStats.bounds);
      plot.classList.add('scrubbing');
      readout.setAttribute('transform', `translate(${px.toFixed(1)} 0)`);
      circle.setAttribute('cy', py.toFixed(1));
      const clampedOffset = Math.max(66 - px, Math.min(264 - px, 0));
      tip.setAttribute('transform', `translate(${clampedOffset.toFixed(1)} 0)`);
      const label = `${formatDuration(sec)} · ${v} bpm · Z${z}`;
      tipText.textContent = label;
      input.setAttribute('aria-valuetext', `${formatDuration(sec)}, ${v} bpm, Zone ${z}`);
    }

    input.addEventListener('input', updateScrub);
    input.addEventListener('focus', updateScrub);
    input.addEventListener('blur', () => plot.classList.remove('scrubbing'));
  }
  function render(preserveScroll = false) {
    const prevScroll = preserveScroll ? (els.appViewport.querySelector('.pane-scroll')?.scrollTop || 0) : 0;
    const prevRightScroll = preserveScroll ? (els.appViewport.querySelector('.pane-right')?.scrollTop || 0) : 0;

    document.documentElement.dataset.theme = app.theme;
    els.device.dataset.device = app.device;
    els.device.dataset.scale = app.scale;
    const w = workout;

    renderNavBar(w);
    renderOfflineBanner(w);

    els.appViewport.innerHTML = renderDetailScreen(w);
    for (const el of [els.appViewport, els.navBar, els.offlineSlot]) el.inert = app.sheet !== 'none';
    renderToast();
    renderSheet(w);
    if (app.sheet !== 'none') els.sheetSlot.querySelector('button')?.focus({preventScroll: true});
    hydrateRouteMarkers(els.appViewport);
    bindScrubber(w);

    if (preserveScroll) {
      const leftPane = els.appViewport.querySelector('.pane-scroll');
      const rightPane = els.appViewport.querySelector('.pane-right');
      if (leftPane) leftPane.scrollTop = prevScroll;
      if (rightPane) rightPane.scrollTop = prevRightScroll;
    }
    app.transitionDir = '';
  }

  document.addEventListener('click', (e) => {
    const actEl = e.target.closest('[data-action]');
    if (!actEl) return;
    const action = actEl.dataset.action;
    const w = workout;

    switch (action) {
      case 'backdrop-close':
        if (e.target === actEl) { app.sheet = 'none'; render(true); }
        break;
      case 'close-sheet':
        app.sheet = 'none';
        render(true);
        break;
      case 'open-menu':
        app.sheet = 'menu';
        render(true);
        break;
      case 'open-today':
        app.sheet = 'today';
        render(true);
        break;
      case 'open-rpe': {
        const eff = getEffectiveRpe(w);
        app.draftRpe = eff.value;
        app.sheet = 'rpe';
        render(true);
        break;
      }
      case 'pick-rpe':
        app.draftRpe = Number(actEl.dataset.val);
        renderSheet(w);
        els.sheetSlot.querySelector('[aria-pressed="true"]')?.focus();
        break;
      case 'open-maxhr':
        app.draftMaxHr = app.maxHr;
        app.sheet = 'maxhr';
        render(true);
        break;
      case 'maxhr-step':
        app.draftMaxHr = Math.max(100, Math.min(240, app.draftMaxHr + Number(actEl.dataset.delta)));
        renderSheet(w);
        els.sheetSlot.querySelector(`[data-delta="${actEl.dataset.delta}"]`).focus();
        break;
      case 'save-maxhr': send('max', app.draftMaxHr); break;
      case 'reset-maxhr': send('max', 0); break;
      case 'save-rpe': send('rate', app.draftRpe); break;
      case 'resolve-dup': send('resolve', actEl.dataset.choice); break;
      case 'undo-dup': send('resolve', 'undo'); break;
      case 'delete-workout': send('delete'); break;
      case 'back-to-timeline': send('back'); break;
      case 'route': send('route'); break;
      case 'retry-offline': send('retry'); break;
      case 'set-unit':
        app.unit = actEl.dataset.unit;
        app.selectedSplit = 0;
        app.splitsExpanded = false;
        render(true);
        break;
      case 'select-split':
        app.selectedSplit = app.selectedSplit === +actEl.dataset.split ? 0 : +actEl.dataset.split;
        render(true);
        els.appViewport.querySelector(`[data-split="${actEl.dataset.split}"] button`)?.focus({ preventScroll: true });
        break;
      case 'clear-split': app.selectedSplit = 0; render(true); break;
      case 'toggle-splits':
        app.splitsExpanded = !app.splitsExpanded;
        render(true);
        break;
      case 'toast-dismiss': app.toast = null; renderToast(); break;
    }
  });

  // Only the native host has access to the import, settings and local decision store.
  function send(action, value = '') {
    const command = action + ':' + value;
    if (window.syntheticAction) return window.syntheticAction(action, value);
    if (window.webkit) window.webkit.messageHandlers.report.postMessage(command);
    else window.ReportHost?.send(command);
  }

  function speakTime(s) {
    return [Math.floor(s / 60) + ' minutes', s % 60 ? s % 60 + ' seconds' : ''].join(' ').trim();
  }

  function metricLabel(c) {
    const name = c.label.replace('Avg', 'Average').replace('HR', 'heart rate');
    if (c.missing) return name + ', dash, ' + (c.label.includes('HR') ? 'no heart rate recorded' : 'no data');
    if (c.ico === 'time') return 'Duration, ' + speakTime(Math.round(workout.durationSec));
    const units = {mi:'miles', km:'kilometers', '/mi':'per mile', '/km':'per kilometer', bpm:'beats per minute'};
    return `${name}, ${c.val} ${units[c.unit] || c.unit.replace('kcal ·', 'kilocalories,')}`;
  }

  // Week provides activity, while the badge reflects raw strain. No plan is written.
  const suggestionProvider = {
    suggest(w, strain) {
      if (w.suggestion) return w.suggestion;
      const { before, total, target } = strain;
      const reason = `This workout brought strain from ${before} to ${total} of ${target}. `;
      const badge = total > target ? { glyph: '▼', level: 'low', label: 'Low' }
        : total < target / 2 ? { glyph: '▲', level: 'high', label: 'High' }
        : { glyph: '◆', level: 'moderate', label: 'Moderate' };
      // Week returns no prediction until three days have been recorded.
      const type = w.weekSuggestion || ({low:'rest', high:'strength', moderate:'cardio'})[badge.level];
      const activity = {rest:'a rest day', strength:'upper strength training', cardio:'light cardio'}[type];
      const basis = w.weekSuggestion ? 'Your recent training pattern suggests' : 'Based on this load alone, consider';
      return {type, ...badge, desc: reason + basis + ' ' + activity + ' tomorrow.'};
    }
  };

  // Fit a timestamped route into the local SVG. Never send locations to a map service.
  function projectRoute(points, splits, elapsed) {
    const xs = points.map(p => p[2] * Math.cos(points[0][1] * Math.PI / 180));
    const ys = points.map(p => -p[1]);
    const dx = Math.max(...xs) - Math.min(...xs), dy = Math.max(...ys) - Math.min(...ys);
    const scale = Math.min(320 / dx, 172 / dy, 1e7);
    const ox = Math.min(...xs) + dx / 2, oy = Math.min(...ys) + dy / 2;
    const xy = points.map((p,i) => [196 + (xs[i]-ox)*scale, 164 + (ys[i]-oy)*scale]);
    const line = list => 'M' + list.map(p => p.map(v => v.toFixed(2)).join(' ')).join('L');
    let cursor = 0;
    const markers = [];
    const segments = splits.map(split => {
      const start = cursor;
      while (cursor < points.length - 1 && points[cursor][0] < split.endFrac * elapsed) cursor++;
      markers.push({ x: xy[cursor][0], y: xy[cursor][1] });
      return line(xy.slice(start, cursor + 1));
    });
    return { start: xy[0], end: xy[xy.length-1], path: line(xy), markers, segments };
  }

  function escapeText(value) {
    const node = document.createElement('span');
    node.textContent = value;
    return node.innerHTML.replaceAll('"', '&quot;').replaceAll("'", '&#39;');
  }

  let workout = {};
  let android = false;
  function layout() {
    app.device = innerWidth >= 650 ? 'duo-unfolded' : android ? 'pixel' :
      innerWidth <= 388 ? 'duo-folded' : 'iphone';
    render(true);
  }
  addEventListener('resize', layout);
  addEventListener('offline', () => {
    if (app.state === 'workout') {
      app.state = 'offline';
      if (!workout.isIndoor && !workout.points?.length) workout.routeMode = 'offline';
      render(true);
    }
  });
  window.reportBack = () => {
    if (app.sheet === 'none') send('back');
    else { app.sheet = 'none'; render(true); }
  };
  document.addEventListener('keydown', e => { if (e.key === 'Escape') window.reportBack(); });
  window.reportError = () => {
    app.toast = {message: 'Couldn’t save changes. Try again.'};
    app.sheet = 'none';
    render(true);
  };
  window.showReport = (data, options = {}) => {
    android = options.android === true;
    const first = app.state === 'loading';
    workout = {...data};
    for (const key of ['source','title','dateShort','dateFull','timeRange','duplicateSource','offlineSavedAt','cadenceUnit']) {
      if (workout[key]) workout[key] = escapeText(workout[key]);
    }
    workout.activeMin = Math.round(data.durationSec / 60);
    workout.hasHr = data.samples?.length >= 2;
    app.state = data.id;
    if (data.id === 'workout' && !navigator.onLine) {
      app.state = 'offline';
      if (!data.isIndoor && !data.points?.length) workout.routeMode = 'offline';
    }
    app.unit = first ? data.unit || 'mi' : app.unit;
    app.maxHr = data.maxHr || 190;
    app.age = data.age || 30;
    app.dupResolution = data.resolution;
    app.from = options.from || 'today';
    app.theme = options.theme || 'dark';
    app.scale = options.scale || '100';
    app.sheet = 'none';
    app.toast = null;
    document.documentElement.classList.toggle('reduce', !!options.reduce);
    layout();
  };
  app.state = 'loading';
  layout();
})();
