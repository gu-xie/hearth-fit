# Live Coach

Live Coach is an optional voice interface for Hearth Fit. The first release uses [Gemini Live 1](https://aistudio.google.com/docs/models/gemini-live-1) for conversational audio and structured requests. The iPhone owns the workout and every decision about equipment, progression and timing.

The [interactive walkthrough](../design/hearth-fit-coach-concept.html) runs offline. Open the HTML file locally and try **Start demo**, a suggested follow-up, and **Stop Live**. It uses sample values and bundled media. It never asks for a key, microphone access or a network connection.

## Set up one iPhone

1. An adult with a supported Google account can create a dedicated project under [Google AI Studio → API keys](https://aistudio.google.com/api-keys). Follow [Google’s billing instructions](https://aistudio.google.com/docs/billing#setup-billing) to enable paid usage and fund prepaid credits if prompted. Check that the project shows the paid tier.
2. In [Spend](https://aistudio.google.com/spend), choose the project and edit **Monthly spend cap**. Start low. [Billing updates can lag](https://aistudio.google.com/docs/billing#project-spend-caps), so the cap can be exceeded. Streaming silence also costs money.
3. Create a new Gemini API authorization key for that project. Keep the [Gemini API restriction](https://aistudio.google.com/docs/api-key). Keep this personal key out of source code, Xcode build settings, TestFlight notes, screenshots, chat and issue reports.
4. In Hearth Fit, open **Today → Training settings → Live Coach**. Enter the key in the masked field. Read the disclosure, confirm that you are at least 18 and using your own paid project, then tap **Save key on this iPhone**. Saving checks local storage only. The app cannot verify billing tier or quota.
5. Tap the waveform on Today, during a workout or in the saved recap. The microphone starts off. In a private space, tap **Start Live** and allow microphone access. Wait for **Mic on · Google Gemini**. Ask for a demo or a weight explanation to check the connection without changing the log.
6. Tap **Stop Live** or **Done** when finished. Closing the app ends the connection. Restart explicitly for another conversation.

Each installation supplies its own credential. Installing the pilot build grants no access to the developer’s billing. To rotate, save a new key, test it, then revoke the old key in AI Studio. **Forget key** and **Reset app & clear local data** remove the local copy. Deleting an app can leave Keychain items behind. Revoke a lost device’s key in AI Studio immediately.

## Eight requests to try

| Where | Say | What to review |
| --- | --- | --- |
| Today | “I have 20 minutes. Keep bench and triceps. No cables.” | Compare plans. The planner respects pins and estimates all warm-ups and rests. Applying affects Today only. Undo restores the previous time and lineup. |
| Workout | “The bench is busy. What can I pair at the cable?” | Two unstarted lifts that can share a station. Undo before logging the first set in the pair. |
| Workout | “155 pounds for four. Actually five, two left.” | Check the current exercise, warm-up status, units, load per hand or total bar, reps and reserve. Tap **Log set** once. Only then does the normal timer start. |
| Workout | “Show the lowering phase from overhead at half speed.” | The local video plays that segment when the angle and phase exist. Switch to a full rep. The countdown continues. |
| Today or workout | “Why this weight for dumbbell shoulder press?” | Compare saved gyms without switching gyms. A 10% cap explanation only appears for an otherwise eligible increase. The suggestion can differ from a manual target. |
| Recap | “Move lateral raises up on my next Push day.” | Review recent completion when the lift came last. A single priority applies to generated days and clears after matching work is saved. Saved routines and replays stay intact. |
| Today | “Help me check a hotel dumbbell rack.” | Live stops when you open Photos. Select a photo or enter weights. Confirm each actual pair, units and working weights. The travel gym lasts until you end this workout. |
| At a saved gym | “Machine chest press by the window, seat four, middle grip.” | Edit and save the setup. Matching notes appear before the first set. Different locations and gyms have separate entries. Remove notes in Live Coach settings. |

Start with a regular generated plan for time or travel changes. A replay, a saved routine, an existing superset or conflicting pins can prevent an adaptation. In a workout you can also ask for 15 seconds more or less rest, or to skip it. Check the card and tap to confirm. A stale card cannot adjust a later rest.

## Privacy and controls

- The key is a nonsynchronizing [Keychain](https://support.apple.com/guide/security/keychain-data-protection-secb0694df1a/web) item accessible only while this device is unlocked. The app uses it to authenticate directly to Google over TLS. There is no Hearth service, shared developer key or provider fallback.
- Live sends microphone audio, including any nearby speech, a fixed command vocabulary and short function acknowledgments. Do not say sensitive information or record other people. The app does not attach your log, gym names, profile, Apple Health data, imported reviews, saved notes or photos. Details you say aloud are part of the audio.
- Google processes the audio and returns speech, transcripts and proposed requests. Read the [Gemini API terms](https://aistudio.google.com/docs/terms) for age, region and data-use restrictions. Google says paid prompts and replies are excluded from product improvement and may be retained for abuse monitoring and legal requirements. Use a paid project.
- Audio and transcripts stay transient in the app and clear on stop. A pending card can remain for local review. Confirmed sets, priorities, machine notes and the active travel inventory are part of the local JSON backup. Exported files deserve the same care as your workout log.
- Stop, dismissal, backgrounding, audio interruption, disconnection, 90 seconds without recognized speech or the 12-minute session limit end streaming. A slow connection stops instead of silently dropping speech. Manual controls remain available. Live Coach cannot provide medical care or evaluate your form.
- For connection errors check the paid project, key restrictions, available balance, Gemini Live availability and network. For permission errors open **iPhone Settings → Apps → Hearth Fit → Microphone**. Retry explicitly. Never post the key in a support request.

## Integration and verification

1. **Connection** — `LiveAccess` retrieves the personal credential when starting. `GeminiSocket` uses a fixed secure host, a request header, an ephemeral session and no redirects. `LiveConversation` waits for the [Live WebSocket setup acknowledgment](https://aistudio.google.com/docs/live-api/get-started-websocket) before opening audio.
2. **Audio** — `CoachAudio` resamples to 16 kHz mono PCM16 and plays 24 kHz replies. Server interruption stops queued playback. A bounded microphone stream and per-session identity keep canceled tasks from resuming the mic.
3. **Requests** — `GeminiLiveProtocol` accepts a closed list of typed [function calls](https://aistudio.google.com/docs/live-api/tools). It rejects malformed arguments and tracks canceled and duplicate IDs. Displayed text cannot run actions. Calls return a review status without local workout values.
4. **Review** — `CoachReview` creates a new local identifier for each card and invalidates replaced drafts. Local controls alone can confirm. `WorkoutStore` and `TrainingLog` apply ordinary inventory and stale-position checks, atomic file writes, timer coordination and session rotation. Vision reads rack labels locally. The guide uses bundled timing metadata.
5. **Pilot checks** — Run `swift test` and the `LiveCoachUITests` target in Debug. These use fixtures and an isolated placeholder key. Separately, on an iPhone with your own paid project, verify first-use permission, denied permission, number corrections in gym noise, headphones, interruptions, backgrounding, loss of connectivity, and API usage after stopping. Compare spoken numbers with the review card before saving.

Gemini Live is the first provider because a single connection covers conversational corrections, audio and tool calls. A future comparison with [OpenAI Realtime](https://developers.openai.com/api/docs/guides/realtime-conversations) should measure exact weights, units, reps, interruption handling, latency and actual billed session costs on the same synthetic requests. This build has one provider. No second account is needed.
