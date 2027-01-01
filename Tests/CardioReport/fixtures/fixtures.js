(() => {
  function generateHrSeries(profile, count, seedStart) {
    const out = [];
    let seed = seedStart;
    for (const [segLen, start, end, lo, hi] of profile) {
      for (let j = 0; j < segLen; j++) {
        const t = segLen > 1 ? j / (segLen - 1) : 0;
        const k = out.length;
        seed = (seed * 16807) % 2147483647;
        const wobble = 2.8 * Math.sin(k * 0.37) + 1.9 * Math.cos(k * 0.85) + ((seed / 2147483647) - 0.5) * 4.4;
        const val = Math.round(Math.min(hi, Math.max(lo, start + (end - start) * t + (j === 0 || j === segLen - 1 ? 0 : wobble))));
        out.push(val);
      }
    }
    return out.slice(0, count);
  }

  const RUN_SAMPLES = generateHrSeries([
    [12, 98, 112, 95, 113], [38, 115, 130, 114, 132], [12, 134, 143, 133, 151],
    [40, 131, 120, 114, 132], [18, 134, 147, 133, 151], [48, 131, 129, 114, 132],
    [15, 134, 150, 133, 151], [6, 153, 164, 152, 165], [6, 161, 152, 152, 164],
    [15, 151, 134, 133, 151], [54, 131, 116, 114, 132], [6, 113, 103, 95, 113]
  ], 270, 87);

  const RIDE_SAMPLES = generateHrSeries([
    [15, 104, 124, 100, 128], [35, 128, 145, 124, 148], [28, 146, 160, 142, 162],
    [18, 134, 128, 125, 138], [38, 138, 158, 135, 164], [14, 160, 168, 155, 170],
    [32, 152, 138, 134, 156], [30, 136, 118, 114, 138]
  ], 210, 193);

  const PIXEL_SAMPLES = generateHrSeries([
    [14, 102, 118, 98, 120], [50, 122, 136, 118, 140], [56, 136, 146, 132, 150],
    [45, 144, 158, 140, 162], [20, 158, 169, 155, 171], [55, 152, 134, 130, 155],
    [30, 132, 114, 110, 134]
  ], 270, 311);

  const MARATHON_SAMPLES = generateHrSeries([
    [22, 118, 136, 115, 138], [60, 138, 147, 135, 150], [72, 147, 154, 144, 158],
    [60, 153, 162, 150, 166], [36, 162, 174, 158, 179], [20, 170, 155, 150, 175]
  ], 270, 509);

  // 26 synthetic marathon splits (seconds per mile) + split avg HR
  const MARATHON_SPLITS_SEC = [
    502, 496, 493, 490, 488, 486, 489, 485, 482, 484,
    486, 483, 480, 478, 482, 485, 487, 489, 492, 494,
    498, 501, 506, 511, 515, 474
  ];

  const WORKOUTS = {
    outdoor: {
      id: 'outdoor',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:10–7:55 AM',
      source: 'Fitbit',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 5.00,
      caloriesActive: 448,
      caloriesTotal: 526,
      caloriesFallback: false,
      elevationFt: 185,
      cadence: 168,
      cadenceUnit: 'spm',
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 4,
      hasHr: true,
      samples: RUN_SAMPLES,
      splitsSec: [563, 547, 536, 518, 536],
      routeMode: 'map',
      routeName: 'Alder Park Loop',
      routeStart: 'West Gate',
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'cardio', desc: 'This run brought today’s strain from 28 to 64 of 80. An easy walk or light cardio fits tomorrow.' }
    },
    indoor: {
      id: 'indoor',
      title: 'Indoor ride',
      isRide: true,
      isIndoor: true,
      indoorLabel: 'Indoor ride',
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '6:30–7:05 AM',
      source: 'Peloton',
      durationSec: 2100,
      activeMin: 35,
      distanceMi: 11.4,
      caloriesActive: 392,
      caloriesTotal: 448,
      caloriesFallback: false,
      elevationFt: null,
      cadence: 88,
      cadenceUnit: 'rpm',
      beforeStrain: 24,
      targetStrain: 80,
      defaultRpe: null, // Unset! Defaults to effort 5 until rated
      hasHr: true,
      samples: RIDE_SAMPLES,
      splitsSec: [194, 188, 181, 174, 186, 179, 190, 185, 180, 176, 188],
      routeMode: 'indoor',
      routeName: null,
      routeStart: null,
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'strength', desc: 'Today’s indoor ride lifted strain from 24 to 59 of 80 (using default effort 5). Upper-body strength gives your legs a break after riding. Rate your effort to refine this suggestion.' }
    },
    'missing-hr': {
      id: 'missing-hr',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:10–7:55 AM',
      source: 'Fitbit',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 5.00,
      caloriesActive: 412,
      caloriesTotal: 490,
      caloriesFallback: false,
      elevationFt: null,
      cadence: null,
      cadenceUnit: 'spm',
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 3,
      hasHr: false,
      hrMissingReason: 'No heart rate recorded by Fitbit for this workout.',
      samples: [],
      splitsSec: [544, 540, 538, 539, 539],
      routeMode: 'map',
      routeName: 'Alder Park Loop',
      routeStart: 'West Gate',
      tomorrowVerdict: { level: 'high', glyph: '▲', label: 'High', type: 'strength', desc: 'Even pace across 5 miles kept today’s strain at 55 of 80. An upper-body strength session fits tomorrow if you feel ready.' }
    },
    duplicate: {
      id: 'duplicate',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:10–7:55 AM',
      source: 'Apple Health',
      duplicateSource: 'Peloton',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 5.00,
      caloriesActive: 452,
      caloriesTotal: 530,
      caloriesFallback: false,
      elevationFt: 185,
      cadence: 168,
      cadenceUnit: 'spm',
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 4,
      hasHr: true,
      samples: RUN_SAMPLES,
      splitsSec: [563, 547, 536, 518, 536],
      routeMode: 'map',
      routeName: 'Alder Park Loop',
      routeStart: 'West Gate',
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'cardio', desc: 'Only Apple Health is counted toward today’s 64 of 80 strain while you decide how to handle the Peloton import. Easy cardio fits tomorrow. Resolving the duplicate may change today’s total.' }
    },
    long: {
      id: 'long',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Sun, Oct 11',
      dateFull: 'Sun, Oct 11, 2026',
      timeRange: '6:15–9:48 AM',
      source: 'Apple Watch',
      durationSec: 12792,
      activeMin: 213,
      distanceMi: 26.20,
      caloriesActive: 2490,
      caloriesTotal: 2785,
      caloriesFallback: false,
      elevationFt: 640,
      cadence: 174,
      cadenceUnit: 'spm',
      beforeStrain: 12,
      targetStrain: 80,
      defaultRpe: 7,
      hasHr: true,
      samples: MARATHON_SAMPLES,
      splitsSec: MARATHON_SPLITS_SEC,
      routeMode: 'map',
      routeName: 'Riverfront Marathon Course',
      routeStart: 'West Gate',
      tomorrowVerdict: { level: 'low', glyph: '▼', label: 'Low', type: 'rest', desc: 'A 26.2-mile effort pushed strain well above your 80 target (+230 over). A rest day, or light movement if you want it, fits tomorrow.' }
    },
    loading: {
      id: 'loading',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:10–7:55 AM',
      source: 'Fitbit',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 5.00,
      caloriesActive: 448,
      caloriesTotal: 526,
      caloriesFallback: false,
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 4,
      hasHr: true,
      samples: RUN_SAMPLES,
      splitsSec: [563, 547, 536, 518, 536],
      routeMode: 'map',
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'cardio', desc: '' }
    },
    offline: {
      id: 'offline',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:10–7:55 AM',
      source: 'Fitbit',
      offlineSavedAt: '7:58 AM',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 5.00,
      caloriesActive: 448,
      caloriesTotal: 526,
      caloriesFallback: false,
      elevationFt: 185,
      cadence: 168,
      cadenceUnit: 'spm',
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 4,
      hasHr: true,
      samples: RUN_SAMPLES,
      splitsSec: [563, 547, 536, 518, 536],
      routeMode: 'offline',
      routeName: 'Alder Park Loop',
      routeStart: 'West Gate',
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'cardio', desc: 'Using cached workout data from 7:58 AM. Today’s strain is 64 of 80, so easy cardio fits tomorrow.' }
    },
    'calories-fallback': {
      id: 'calories-fallback',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:05–7:50 AM',
      source: 'Pixel Watch',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 4.80,
      caloriesActive: 40, // Implausible < 2 kcal/min for a 45-min run -> triggers fallback
      caloriesTotal: 615,
      caloriesFallback: true,
      elevationFt: null,
      cadence: null,
      cadenceUnit: 'spm',
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 5,
      hasHr: true,
      samples: PIXEL_SAMPLES,
      splitsSec: [574, 566, 560, 552, 448],
      routeMode: 'map',
      routeName: 'Alder Park Loop',
      routeStart: 'West Gate',
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'cardio', desc: 'This Pixel Watch run raised today’s strain from 28 to 73 of 80. Easy cardio fits tomorrow.' }
    },
    'route-off': {
      id: 'route-off',
      title: 'Outdoor run',
      isRide: false,
      isIndoor: false,
      dateShort: 'Thu, Oct 15',
      dateFull: 'Thu, Oct 15, 2026',
      timeRange: '7:10–7:55 AM',
      source: 'Fitbit',
      durationSec: 2700,
      activeMin: 45,
      distanceMi: 5.00,
      caloriesActive: 448,
      caloriesTotal: 526,
      caloriesFallback: false,
      elevationFt: null,
      cadence: 168,
      cadenceUnit: 'spm',
      beforeStrain: 28,
      targetStrain: 80,
      defaultRpe: 4,
      hasHr: true,
      samples: RUN_SAMPLES,
      splitsSec: [563, 547, 536, 518, 536],
      routeMode: 'route-off',
      routeName: null,
      routeStart: null,
      tomorrowVerdict: { level: 'moderate', glyph: '◆', label: 'Moderate', type: 'cardio', desc: 'This run brought today’s strain from 28 to 64 of 80. An easy walk or light cardio fits tomorrow.' }
    }
  };
  window.syntheticReports = WORKOUTS;
})();

(() => {
  let report, options;
  function update() {
    const w = report;
    if (w.routeMode === 'map') {
      w.fixturePath = 'M96 244 L76 206 Q72 200 79 195 L116 174 Q122 170 119 163 L102 132 Q99 126 106 123 L162 98 Q169 95 174 100 L185 111 Q192 118 202 110 L224 94 Q233 88 242 93 L268 106 Q282 114 274 127 C264 143 242 150 244 168 Q246 181 262 182 L288 180 Q300 180 307 190 L320 214 Q325 224 312 230 L282 244 Q276 247 268 242 L242 223 Q233 215 220 220 L194 231 Q182 235 170 229 L152 221 Q145 218 139 223 L105 244 L96 244';
      w.fixtureLandmarks = `<g fill="var(--map-park)">
              <path d="M70 198 L112 174 L92 128 L168 90 L191 108 Q224 76 250 76 L332 108 L382 188 L322 238 L270 258 L230 226 L192 244 L148 230 L98 256 Z"/>
            </g>
            <g fill="none" stroke="var(--map-road)">
              <path stroke-width="4.5" d="M-40 212 L192 68 L378 -10 M-40 330 L156 254 Q188 242 214 256 T282 262 L420 202"/>
              <path stroke-width="2.2" d="M44 48 L128 194 L184 174 L158 114 M42 216 L142 168 L206 148 L284 114"/>
              <path stroke-width="1.3" stroke-dasharray="4 3" d="M102 238 Q148 176 184 208 T242 194 Q256 188 292 206"/>
            </g>
            <path fill="var(--map-water)" stroke="var(--hf-accent-border)" stroke-width="0.7"
              d="M294 20 Q276 74 294 112 C300 132 264 138 264 156 C264 174 302 158 322 180 C346 206 364 196 420 212 V20 Z"/>
            <g fill="var(--hf-secondary)" font-weight="600" font-size="8.5" letter-spacing="0.4">
              <text transform="translate(22 178) rotate(-24)">Cedar St</text>
              <text transform="translate(132 266) rotate(-24)">Lake Blvd</text>
              <text x="164" y="144" font-weight="750" fill="var(--hf-success)" letter-spacing="1">ALDER PARK</text>
              <text x="310" y="148" fill="var(--hf-accent)" font-style="italic">Birch Cove</text>
              <text x="24" y="252">West Gate</text>
            </g>`;
    }
    w.elapsed = w.durationSec;
    w.samples ||= [];
    w.offsets = w.samples.map((v,i) => w.elapsed*i/(w.samples.length-1));
    if (w.samples.length) {
      w.avg = Math.round(w.samples.reduce((a,b) => a+b) / w.samples.length);
      w.peak = Math.max(...w.samples);
      const counts = [0,0,0,0,0];
      for (const v of w.samples) {
        const i = [.6,.7,.8,.9].filter(f => v >= Math.round((w.maxHr || 190)*f)).length;
        counts[i]++;
      }
      w.zones = counts.map(n => [n*w.elapsed/w.samples.length, n/w.samples.length]);
    }
    const fallback = w.caloriesFallback;
    w.calories = { value: fallback ? w.caloriesTotal : w.caloriesActive, kind: fallback ? 'total' : 'active', fallbackApplied: fallback };
    function makeSplits(durations) {
      let cursor = 0;
      return durations.map(sec => {
        const from = cursor;
        cursor += sec;
        const hr = w.samples.filter((v, i) => w.offsets[i] >= from && w.offsets[i] < cursor);
        return {sec, duration:sec, hr: hr.length ? hr.reduce((a,b) => a+b)/hr.length : null};
      });
    }
    const mi = w.splitsSec || [];
    const km = Array.from({length:Math.round(w.distanceMi*1.609344)}, (_,i) => mi[Math.floor(i/1.609344)]/1.609344);
    w.splits = {mi:makeSplits(mi), km:makeSplits(km)};
    window.showReport(w, options);
  }
  window.syntheticAction = (action, value) => {
    if (action === 'rate') { report.defaultRpe = value; report.suggestion = null; }
    if (action === 'max') report.maxHr = value || 190;
    if (action === 'resolve') report.resolution = value === 'undo' ? null : value;
    if (action === 'retry') { report.id = 'outdoor'; report.routeMode = 'map'; }
    if (action === 'delete' || action === 'back') {
      if (window.ReportHost) window.ReportHost.send(action + ':');
      else window.webkit?.messageHandlers.report.postMessage(action + ':');
      return;
    }
    update();
  };
  window.__setView = (opts = {}) => {
    options = opts;
    report = JSON.parse(JSON.stringify(window.syntheticReports[opts.state || 'outdoor']));
    window.showReport({id:'loading'}, opts);
    report.suggestion = report.tomorrowVerdict;
    report.unit = opts.unit || 'mi';
    update();
  };
  window.__getView = () => ({...options, state: report.id, unit: document.querySelector('.unit-btn[aria-pressed=true]')?.dataset.unit,
    mile: Number(document.querySelector('tr.selected')?.dataset.split || 0)});
  if (location.search) window.__setView(Object.fromEntries(new URLSearchParams(location.search)));
})();
