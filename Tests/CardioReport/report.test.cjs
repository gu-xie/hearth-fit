// Run from the repo root with puppeteer-core 26 on NODE_PATH and CHROME_PATH set.
const {test} = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const {pathToFileURL} = require('node:url');
const puppeteer = require('puppeteer-core');

const states = ['outdoor', 'indoor', 'missing-hr', 'duplicate', 'long', 'loading', 'offline', 'calories-fallback', 'route-off'];
const layouts = [[393,852], [412,915], [360,780], [720,960], [382,644]];
const expected = path.join(__dirname, 'snapshots.json');

test('Cardio report', async t => {
  const browser = await puppeteer.launch({executablePath:process.env.CHROME_PATH, headless:true});
  t.after(() => browser.close());
  const page = await browser.newPage();
  const errors = [];
  page.on('pageerror', e => errors.push(e.message));
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
  page.on('request', r => { if (!r.url().startsWith('file:')) errors.push(r.url()); });
  await page.goto(pathToFileURL(path.resolve('HearthFit/CardioReport.bundle/index.html')).href);
  await page.evaluate(fs.readFileSync(path.join(__dirname, 'fixtures/fixtures.js'), 'utf8'));
  const display = async options => page.evaluate(async opts => {
    window.__setView(opts);
    await document.fonts.ready;
    await new Promise(resolve => requestAnimationFrame(resolve));
  }, {reduce:true,...options});
  const snapshots = {};
  for (const state of states) {
    await t.test(state, async () => {
      for (const [width, height] of layouts) {
        await page.setViewport({width, height});
        for (const [theme,scale,unit] of [['dark','100','mi'],['light','100','km'],['light','ax3','mi'],['dark','200','km']]) {
          await display({state, theme, unit, scale, android:width===412});
          const result = await page.evaluate(() => {
            const all = s => Array.from(document.querySelectorAll(s));
            const box = e => e.getBoundingClientRect();
            const info = s => all(s).map(e => e.textContent.trim().replace(/\s+/g,' '));
            const call = document.querySelector('.tomorrow-line');
            return {
              smallTargets:all('button').filter(e => {
                const after = getComputedStyle(e, '::after');
                const inset = after.position === 'absolute' ? parseFloat(after.top) + parseFloat(after.bottom) : 0;
                return e.offsetWidth < 44 || e.offsetHeight - (inset || 0) < 44;
              }).map(e => e.className),
              overflow:all('.pane-scroll,.tomorrow-line,.metric-cell,.strain-strip,.strain-top,.dup-card,.zone-row,.split-bar-cell')
                .filter(e=>e.scrollWidth>e.clientWidth+1).map(e=>e.className),
              call:call && [box(call).bottom, box(call).height],
              zones:all('.zone-row').map(e=>box(e).bottom),
              panes:all('.pane-scroll').length,
              snapshot:{
                metrics:info('.metric-cell'), extras:info('.metric-extras'), strain:info('.strain-info'),
                call:info('.tomorrow-line'), zones:info('.zone-row'), splits:info('tbody tr'),
                note:info('.cal-note,.route-notice,.hr-empty,.offline-banner'), route:info('.route-frame').length,
                choices:info('.dup-btn'), skeleton:all('.skel').length, footer:info('.source-line'),
                colors:all('.zone-fill,.tomorrow-type').map(e=>getComputedStyle(e)[e.matches('.zone-fill')?'backgroundColor':'color'])
              }
            };
          });
          const key = [state,width,theme,scale].join('/');
          assert.deepEqual(result.overflow, [], key);
          assert.deepEqual(result.smallTargets, [], key);
          assert.equal(result.panes, width===720 ? 2 : 1, key);
          if (scale === '100' && state !== 'loading') {
            assert.ok(result.call[0] <= height && result.call[1] <= 45, key + ' ' + result.call);
            if (state === 'outdoor' && width === 393) assert.ok(result.zones[4] <= height-64, key);
          }
          if (width===393 && scale==='100') snapshots[key] = result.snapshot;
          if (state==='loading') assert.ok(result.snapshot.skeleton >= 20);
          else assert.equal(result.snapshot.metrics.length, 6);
        }
      }
    });
  }
  if (process.env.UPDATE_SNAPSHOTS) fs.writeFileSync(expected, JSON.stringify(snapshots,null,2)+'\n');
  else assert.deepEqual(snapshots, JSON.parse(fs.readFileSync(expected)));

  await page.setViewport({width:393,height:852});
  const click = selector => page.$eval(selector, e => e.click());
  const action = name => click(`[data-action="${name}"]`);
  const count = selector => page.$$eval(selector, list => list.length);
  await display({state:'outdoor'});
  await click('[data-split="4"]');
  assert.equal(await count('.hr-svg rect[stroke-dasharray]'),1);
  assert.equal(await count('.route-svg path[stroke="var(--hf-route-highlight)"]'),1);
  await click('[data-unit=km]');
  assert.equal(await count('tr.selected'),0);
  assert.equal(await count('tbody tr'),8);
  await action('open-today');
  assert.match(await page.$eval('.sheet',e=>e.innerText),/Today verdict preview/i);
  await action('close-sheet');
  await action('open-maxhr');
  await click('[data-delta="1"]');
  await action('save-maxhr');
  assert.match(await page.$eval('.hr-footer',e=>e.innerText),/191/);
  await page.focus('.hr-scrubber');
  await page.keyboard.press('ArrowRight');
  assert.match(await page.$eval('.hr-scrubber',e=>e.getAttribute('aria-valuetext')),/bpm, Zone/);
  await display({state:'long'});
  await action('toggle-splits');
  assert.equal(await count('tbody tr'),26);
  await action('toggle-splits');
  assert.equal(await count('tbody tr'),10);
  await display({state:'indoor'});
  await action('open-rpe');
  await click('[data-val="7"]');
  await action('save-rpe');
  assert.match(await page.$eval('.strain-delta',e=>e.innerText),/\+49/);
  await display({state:'duplicate'});
  for (const choice of ['both','first','second','linked']) {
    await click(`[data-choice=${choice}]`);
    assert.equal(await count('[data-action=undo-dup]'),1);
    await action('undo-dup');
    assert.equal(await count('.dup-btn'),4);
  }
  await display({state:'offline'});
  await action('retry-offline');
  assert.equal(await count('.offline-banner'),0);
  await page.evaluate(()=>{ window.syntheticAction = a => window.lastAction = a; });
  await action('open-menu');
  await action('delete-workout');
  assert.equal(await page.evaluate(()=>window.lastAction),'delete');
  // A missing Week prediction never becomes a local suggestion, even over target.
  await page.evaluate(() => {
    const data = {
      id:'offline', title:'Outdoor run', source:'Test <watch>', dateShort:'Thu', dateFull:'Thu, Oct 15', timeRange:'7–8',
      beforeStrain:10, targetStrain:80, durationSec:2700, elapsed:2700, avg:125, samples:[],
      zones:[[0,0],[2700,1],[0,0],[0,0],[0,0]], routeMode:'map'
    };
    window.showReport(data);
    window.testReport = data;
  });
  assert.equal(await count('.zone-row'),5);
  assert.equal(await count('.hr-svg,.route-svg,watch'),0);
  assert.doesNotMatch(await page.$eval('main',e=>e.innerText),/NaN|undefined|No HR/);
  await t.test('Tomorrow renders only the Week activity directly below strain', async () => {
    for (const weekSuggestion of [null,'Push','Pull','Legs','Upper','Lower','Full body','Cardio','Rest']) {
      for (const beforeStrain of [0, 300]) {
        await page.evaluate((weekSuggestion, beforeStrain) => {
          window.showReport({...window.testReport, weekSuggestion, beforeStrain});
        }, weekSuggestion, beforeStrain);
        const row = '.strain-strip + .tomorrow-call .tomorrow-line';
        assert.equal(await count(row), 1);
        if (!weekSuggestion) {
          assert.match(await page.$eval(row,e=>e.textContent), /No suggestion yet/);
          assert.equal(await count('.tomorrow-type,.tomorrow-reason,[data-action=open-today]'), 0);
          continue;
        }
        const activity = selector => page.$eval(selector + ' .tomorrow-type',e=>e.lastChild.textContent);
        assert.equal(await activity(row), weekSuggestion);
        assert.equal(await activity('.tomorrow-reason'), weekSuggestion);
        await action('open-today');
        assert.equal(await activity('.sheet'), weekSuggestion);
        await action('close-sheet');
      }
    }
  });
  await page.evaluate(() => window.showReport({...window.testReport, id:'workout',
    points:[[0,0,0],[1350,0.001,0.002],[2700,0.002,0.001]],
    distanceMi:2, splits:{mi:[{sec:1350,duration:1350},{sec:1350,duration:1350}]}}));
  await click('[data-split="2"]');
  assert.match(await page.$eval('.route-svg path[stroke="var(--hf-route-highlight)"]',e=>e.getAttribute('d')),/^M[^L]+L[^L]+$/);
  assert.deepEqual(errors,[]);
});
