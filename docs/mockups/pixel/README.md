# Hearth Fit on Pixel

Open [the static prototype](index.html) locally in Chrome. These are synthetic design studies at 412 × 915 CSS pixels, rendered at 3×. No health store, account, or network access is needed. The five tabs, chevrons, and review actions link to fixed examples. Training controls and permission switches are illustrative. Reloading a screen never changes a record.

The ride contributes 54 load units and walking contributes 8. Yesterday’s run and walk illustrate a separate unresolved overlap. The light-day and limited-data screens show alternate scenarios.

## Health and activity

[health](health.png) · [readiness](readiness.png) · [sleep](sleep.png) · [goal](goal.png) · [strain](strain.png) · [hrv](hrv.png) · [resting](resting.png) · [activity](activity.png)

## Timeline and original recordings

[timeline](timeline.png) · [night](night.png) · [nap](nap.png) · [workout](workout.png) · [peloton](peloton.png) · [pixel](pixel.png) · [manual](manual.png)

## Review and undo

[triage](triage.png) · [merge](merge.png) · [separate](separate.png) · [split](split.png)

## Workout destinations

[today](today.png) · [light](light.png) · [week](week.png) · [muscles](muscles.png) · [journal](journal.png)

## Availability and access

[empty](empty.png) · [baseline](baseline.png) · [permissions](permissions.png) · [missing](missing.png) · [offline](offline.png)

## Reproduce the captures

With Node and Google Chrome installed, run these commands from this directory.

```sh
npm install --no-save --no-package-lock playwright-core@1.66.1
node render.cjs
```

The renderer checks the displayed readiness and strain, follows the primary selection, split and review flows, verifies all link targets and five tabs, and rejects viewport overflow before saving PNGs.
