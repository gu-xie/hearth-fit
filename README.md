# Hearth Fit

**Status: Product Discovery.** No app code yet. This repo holds the product definition for Hearth Fit, the third app in the Hearth family after [Hearth Mail](https://github.com/gu-xie/hearth-mail) and [Hearth Money](https://github.com/gu-xie/hearth-money).

Hearth Fit is an iPhone-first strength training app. It builds each session around the equipment you actually have, tracks how recovered each muscle is, and generates workouts that mix fresh variety with the routines you want to keep. Your training history stays on your devices.

## The Hearth philosophy

Every Hearth app follows the same rules:

- **Local-first.** Your data lives on your devices, not on a vendor's servers.
- **No subscription lock-in.** Core features are not rented month to month.
- **Bring your own systems.** Sync uses your own private iCloud. Optional smart features later call a model endpoint you choose, with your own key, directly from the device.
- **You own your data.** Full export in open formats, and importers so you can bring history in and take it out again.
- **Open source.** Licensed AGPL-3.0, like Hearth Mail and Hearth Money.

## Core pillars

1. **Gym and equipment profiles.** Multiple locations (home gym, commercial gym, hotel, bodyweight only), with the weights and increments each one has. Every generated exercise and swap respects the active profile.
2. **Muscle recovery and readiness.** A recovery estimate per muscle group, shown on a body map, that shapes what gets trained next. Two-way Apple Health sync in v1: strength workouts are written out, and cardio or other workouts are pulled in and woven into the log and recovery (a long run lowers leg recovery).
3. **Randomized and sticky routines.** Generate a fresh workout on demand, save the ones you like, pin exercises, and mix a saved template with generated fill. One tap switches today's split or mood (Push/Pull/Legs, Upper/Lower, Full Body, Light/Recovery day) without changing long-term settings.
4. **Exercise preferences.** One tap marks an exercise Preferred, Neutral, Deprioritize, or Exclude, with an optional short tag or note. Excluded exercises never appear. Filtering related movements for an injury comes later.
5. **Effort, warm-ups, and progression.** Exercises are tiered as Heavy Compound, Secondary Compound, or Isolation. Heavy compounds get automatic warm-up ramp sets and progressive loading schemes (ramp or pyramid, top set plus back-off, double progression) instead of flat straight sets. Reps in reserve or RPE per set, plate math.
6. **Native iPhone experience.** Fast set logging, rest timer on the Lock Screen and in the Dynamic Island, haptics, full offline use. Apple Watch live logging is deferred to Phase 2.
7. **Data ownership.** Purely iOS: on-device database plus private iCloud sync in v1, no Hearth server, no accounts, no web app, zero external data retention. Open JSON and CSV export and import, importers from other workout apps, and optional own-key coaching later that can never change a prescription without confirmation.
8. **Analytics and Apple Health.** Weekly sets per muscle, strength trends, body metrics, and a combined training log of strength sessions and imported Apple Health activities.

## Documents

| Doc | What it covers |
| --- | --- |
| [docs/VISION.md](docs/VISION.md) | Thesis, philosophy applied to fitness, target user, design principles, anti-goals |
| [docs/COMPETITIVE_ANALYSIS.md](docs/COMPETITIVE_ANALYSIS.md) | Teardown of leading workout apps, comparison matrix, what to take, improve, and cut |
| [docs/CAPABILITIES.md](docs/CAPABILITIES.md) | Full capability inventory by pillar, each marked v1, later, or cut |
| [docs/PRD.md](docs/PRD.md) | Problem, metrics, v1 scope and non-goals, dependencies, risks, acceptance criteria, open questions |
| [docs/ROADMAP.md](docs/ROADMAP.md) | Phased plan ordered by value over effort, with explicit cuts |

## License

[AGPL-3.0](LICENSE).
