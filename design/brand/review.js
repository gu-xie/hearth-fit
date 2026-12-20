// Offline brand guide. The captures are from isolated simulator test sessions.
const byID = id => document.getElementById(id)
const palettes = JSON.parse(byID('palettes').textContent)
const directions = {
  'blue-steel': {
    name: 'Blue Steel', id: 'A', mode: 'dark',
    summary: 'A blue ribbon flame between loaded plates.',
    story: 'A loaded bar frames the blue flame. Look for the same cut corners on the plates, the H and the F.',
    headline: 'Strength<br><em>that fits.</em>',
    lettering: 'The H and F share a squared shoulder. Leave a space between Hearth and Fit in public use. Set workout text in the system font.',
    application: 'Use the full icon on the Home Screen. Beside text, use the flat mark at 20 px or larger. Leave half the height of the mark clear on each side.',
    core: ['Iron', 'Steel', 'Flame', 'Frost']
  },
  kiln: {
    name: 'Kiln', id: 'B', mode: 'dark',
    summary: 'A forward-leaning H with a spark at its center.',
    story: 'Two heavy uprights frame the ember. The bright red field makes the H easy to find among other icons.',
    headline: 'Your gym.<br><em>Your call.</em>',
    lettering: 'The slanted capitals share the angle of the H. Reserve the condensed italic style for short headlines. Keep numbers upright.',
    application: 'The heavy H holds up at small sizes. Keep the full name nearby on first use so the initial reads as Hearth Fit.',
    core: ['Coal', 'Oak', 'Ember', 'Ivory']
  },
  chalk: {
    name: 'Chalk', id: 'C', mode: 'light',
    summary: 'A violet plate and the feel of a training journal.',
    story: 'The three grips echo Push, Pull, and Legs. The warm paper and serif lettering give the training log the feel of a personal journal.',
    headline: 'Every set,<br><em>yours to keep.</em>',
    lettering: 'Curved serifs and a round dot give the name a quieter rhythm. Use a system serif for titles and the system sans for controls.',
    application: 'At small sizes the grip slots make the plate recognizable. Leave the openings clear on patterned or colored backgrounds.',
    core: ['Ink', 'Slate', 'Iris', 'Paper']
  }
}
const labels = {
  canvas: 'Canvas', surface: 'Surface', raised: 'Raised', text: 'Text', secondary: 'Secondary',
  separator: 'Divider', control: 'Control edge', accent: 'Action', onAccent: 'On action',
  success: 'Complete', caution: 'Caution', danger: 'Error', push: 'Push', pull: 'Pull', legs: 'Legs'
}
const screens = {
  setup: ['Getting started', 'Setup with a training goal, days per week, suggested split and workout length'],
  plan: ['Today', 'Push workout with a bench press ramp and a dumbbell shoulder press'],
  sets: ['Logging a set', 'Bench press demonstration, a 45 lb warm-up for 10 reps and the Log set button'],
  week: ['Week', 'A seven-day grid with 24 of 36 working sets for Push, Pull and Legs'],
  muscles: ['Muscles', 'Front and back muscle diagrams with recovery estimates, a sore chest and triceps marked fine'],
  journal: ['Journal', 'Review of a strength workout with a push focus, muscle feedback and Apple Health readings']
}
const downloads = [
  ['icon.png', 'App icon', '1024 px PNG'], ['icon.svg', 'Icon source'],
  ['lockup.svg', 'Logo on light'], ['reverse.svg', 'Logo on dark'],
  ['mark.svg', 'One-color mark'], ['wordmark.svg', 'Wordmark'], ['joined.svg', 'One-word study']
]
const pngDownloads = [
  ['lockup.png', 'Logo on light', 'Transparent PNG'], ['reverse.png', 'Logo on dark', 'Transparent PNG'],
  ['mark.png', 'One-color mark', 'Transparent PNG'], ['wordmark.png', 'Wordmark', 'Transparent PNG']
]
const symbol = id => `<svg class="ic" aria-hidden="true"><use href="#${id}"/></svg>`
const study = byID('study')
let active, appearance, screenName = 'plan'
let chosenMode = null

function paint(element, id, mode) {
  element.dataset.brand = id
  element.dataset.mode = mode
  for (const [color, value] of Object.entries(palettes[id][mode])) {
    element.style.setProperty('--' + color, value)
  }
  element.style.setProperty('--highlight', palettes[id].dark.accent)
}

for (const [id, d] of Object.entries(directions)) {
  const tile = document.createElement('a')
  tile.className = 'poster'
  tile.href = '#' + id
  paint(tile, id, d.mode)
  const palette = palettes[id][d.mode]
  const colors = [palettes[id].dark.canvas, palette.secondary, palette.accent, palette.pull, palette.legs, palettes[id].light.surface]
  tile.innerHTML = `
    <div class="cover">
      <span class="cover-code">${d.id}</span>
      <img class="masked" src="${id}/icon.png" alt="">
      <img class="logo" src="${id}/${d.mode === 'dark' ? 'reverse' : 'lockup'}.svg" alt="Hearth Fit">
      <div class="ribbon">${colors.map(value => `<i style="background:${value}"></i>`).join('')}</div>
    </div>
    <span class="poster-link">${d.name}${symbol('arrow')}</span>
    <p>${d.summary}</p>`
  byID('posters').append(tile)
}

function syncControls(container, key, value) {
  for (const button of byID(container).querySelectorAll('button')) {
    button.setAttribute('aria-pressed', button.dataset[key] === value)
  }
}

function swatch(name, value) {
  return `<button type="button" class="swatch" data-color="${value}" aria-label="Copy ${name} ${value}">
    <i class="chip" style="--value:${value}"></i><span>${name}</span><small>${value}</small>
  </button>`
}

function changeAppearance(mode) {
  appearance = mode
  paint(study, active, mode)
  syncControls('appearances', 'mode', mode)
  syncControls('paletteMode', 'mode', mode)
  byID('mainLogo').src = `${active}/${mode === 'dark' ? 'reverse' : 'lockup'}.svg`
  const colors = palettes[active][mode]
  const core = mode === 'dark' ? ['canvas', 'secondary', 'accent', 'text'] : ['text', 'secondary', 'accent', 'canvas']
  byID('corePalette').innerHTML = core.map((k, i) => swatch(directions[active].core[i], colors[k])).join('')
  byID('uiColors').innerHTML = Object.entries(colors).map(([k,v]) => swatch(labels[k], v)).join('')
  if (active === 'blue-steel') changeScreen(screenName)
}

function changeScreen(key) {
  screenName = key
  syncControls('screens', 'screen', key)
  byID('actualScreen').src = `screens/${appearance}-${key}.png`
  byID('actualScreen').alt = screens[key][1] + ' in ' + appearance + ' mode'
  byID('screenName').textContent = screens[key][0]
}

function showDirection() {
  const hash = location.hash.slice(1)
  active = hash === 'compare' || Object.hasOwn(directions, hash) ? hash : 'blue-steel'
  const overview = active === 'compare'
  const archived = active !== 'blue-steel'
  study.hidden = overview
  byID('phoneStudy').hidden = archived
  byID('typeStudy').hidden = archived
  byID('archive').hidden = !archived
  byID('overview').hidden = !overview
  for (const item of document.querySelectorAll('nav a')) {
    if (item.hash === (archived ? '#compare' : '#blue-steel')) item.setAttribute('aria-current', 'page')
    else item.removeAttribute('aria-current')
  }
  document.title = 'Hearth Fit · ' + (overview ? 'Early concepts' : directions[active].name)
  if (!overview) {
    const d = directions[active]
    if (archived) {
      byID('archiveIcon').src = active + '/icon.png'
      byID('archiveLogo').src = active + (d.mode === 'dark' ? '/reverse.svg' : '/lockup.svg')
    }
    byID('studyId').textContent = d.id
    byID('studyName').textContent = d.name
    byID('campaignLogo').src = active + '/reverse.svg'
    byID('headline').innerHTML = d.headline
    byID('story').textContent = d.story
    byID('mainIcon').src = active + '/icon.png'
    byID('mainIcon').alt = d.name + ' app icon'
    byID('lettering').textContent = d.lettering
    byID('application').textContent = d.application
    byID('spaced').src = active + '/wordmark.svg'
    byID('joined').src = active + '/joined.svg'
    byID('iconSizes').innerHTML = [96, 60, 40, 29, 20].map(size =>
      `<figure><img class="masked" src="${active}/icon.png" width="${size}" height="${size}" alt=""><figcaption>${size} px</figcaption></figure>`
    ).join('') + `<figure><img src="${active}/mark.svg" width="32" height="32" alt=""><figcaption>Mono</figcaption></figure>`
    const files = archived ? downloads : downloads.concat(pngDownloads)
    byID('artFiles').innerHTML = files.map(([path, title, type]) =>
      `<a download="hearth-fit-${active}-${path}" href="${active}/${path}">${title}<small>${type || 'SVG'}</small>${symbol('download')}</a>`
    ).join('') + `<a href="art/before-the-set.jpg" download>Campaign still<small>JPEG</small>${symbol('download')}</a>`
    if (!archived) {
      byID('artFiles').insertAdjacentHTML('beforeend', `
        <a href="art/strength-that-fits.png" download>Campaign cover<small>1280 × 640 PNG</small>${symbol('download')}</a>
        <a href="../../output/pdf/Hearth-Fit-Blue-Steel.pdf" download>Brand guide<small>PDF</small>${symbol('download')}</a>
      `)
    }
    changeAppearance(chosenMode || d.mode)
  }
  window.scrollTo(0,0)
}

let clearNotice
study.addEventListener('click', async event => {
  const button = event.target.closest('button')
  if (!button) return
  const {mode, screen, color} = button.dataset
  if (mode) {
    chosenMode = mode
    changeAppearance(mode)
  }
  if (screen) changeScreen(screen)
  if (color) {
    const notice = byID('notice')
    try {
      await navigator.clipboard.writeText(color)
      notice.textContent = 'Copied ' + color
    } catch {
      const range = document.createRange()
      range.selectNodeContents(button.querySelector('small'))
      window.getSelection().removeAllRanges()
      window.getSelection().addRange(range)
      notice.textContent = color + ' selected for copying'
    }
    clearTimeout(clearNotice)
    clearNotice = setTimeout(() => { notice.textContent = '' }, 1900)
  }
})
// Use the same bench example as the simulator walkthrough. The guide only
// illustrates loading and never reads or writes a person's training history.
const ramp = [
  [45, 10], [70, 6], [105, 4], [140, 2], [175, 5], [180, 4], [185, 3]
]
function rampStep(i) {
  return i < 4 ? 'Warm-up ' + (i + 1) + ' of 4' : 'Work set ' + (i - 3) + ' of 3'
}

function inspectStep(index) {
  const [load, reps] = ramp[index]
  const delta = index === 0 ? 0 : (load - ramp[index - 1][0]) / 2
  byID('rampStep').textContent = rampStep(index)
  byID('rampValue').textContent = load + ' lb × ' + reps
  byID('rampCue').textContent = index === 0 ? 'Start with the empty bar' : 'Add ' + delta + ' lb per side'
  for (const [i, button] of Array.from(byID('rampBars').children).entries()) {
    button.setAttribute('aria-pressed', String(i === index))
    button.classList.toggle('logged', i < index)
    button.querySelector('i').textContent = i < index ? '✓' : i === index ? '•' : ''
  }
}

ramp.forEach(([load, reps], i) => {
  const button = document.createElement('button')
  button.className = i < 4 ? 'warm' : 'work'
  button.setAttribute('aria-label', rampStep(i) + ', ' + load + ' pounds for ' + reps + ' reps')
  const bar = document.createElement('i')
  bar.style.height = 10 + Math.round(load * 62 / 185) + 'px'
  bar.setAttribute('aria-hidden', 'true')
  const count = document.createElement('small')
  count.textContent = '×' + reps
  button.append(bar, String(load), count)
  button.addEventListener('click', () => inspectStep(i))
  button.addEventListener('keydown', event => {
    const next = { ArrowRight: i + 1, ArrowLeft: i - 1, Home: 0, End: ramp.length - 1 }[event.key]
    if (next === undefined) return
    event.preventDefault()
    const step = Math.min(ramp.length - 1, Math.max(0, next))
    byID('rampBars').children[step].focus()
    inspectStep(step)
  })
  byID('rampBars').append(button)
})
inspectStep(5)

window.addEventListener('hashchange', showDirection)
showDirection()
