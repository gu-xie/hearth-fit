# Exercise previews

Hearth Fit includes 100 exercise demos lasting 2.6 to 7.2 seconds. Every exercise has two silent camera angles, a thumbnail, a two-part cue and a path traced from the same 3D scene. The movies play offline. Their speed is illustrative and has no effect on the workout estimate, rest timer or journal.

The studio stays light gray (`#C8CDD3` in sRGB) in both light and dark mode. To change it for every iOS preview, edit `MovementStagePalette.studioBackdrop` in [MovementStage.swift](../../HearthFit/UI/MovementStage.swift). SwiftUI draws that color behind transparent videos and thumbnails at playback time. The figure, equipment and soft contact shadows travel with the foreground. Color changes require no Blender work or video encoding.

- Tap **Today → Guide** for one cycle of each lift in the current order. The filmstrip reflects swaps and changes to the draft. A focused preview starts on the selected lift and repeats it.
- Use the camera button to switch angles at the same point in the rep. Drag the progress bar to inspect a pose. The path button hides or shows the trace. Choose **0.5×** to slow down.
- Tap a play button beside a swap candidate, in weight review or in the muscle list. During a workout the current lift loops inline. Pause, switch cameras, choose half speed or expand the demo. Moving to a different lift or undoing the last set of a lift updates the film automatically. The live rest countdown continues while you watch. Closing the player returns you to the same screen.
- Tap an image in **Training settings → Exercise preferences** to watch any exercise. Watching leaves ratings, notes and selections intact.
- Revisit a logged exercise from a day in **Week**, a muscle's history or a **Journal** entry. Use **Use again** separately to bring the session back to Today.

With Reduce Motion turned on, the player waits for Play. VoiceOver can adjust the progress bar in 0.2-second steps. Backgrounding the app pauses the player. Bicycle crunches, dead bugs, mountain climbers, plank shoulder taps, cross-body hammer curls, side lunges, bird dogs and prone swimmers show both sides in one loop. **1/2** and **2/2** mark the active side. Other single-side exercises can show a representative side. These are visual examples without camera tracking or personalized feedback.

The parallel bars and both dip movements are original 3D scenes. Both hands stay fixed on the rails through the whole rep. Compare the forward lean in the [chest dip](https://www.muscleandstrength.com/exercises/chest-dip.html) with the more upright [triceps dip](https://www.muscleandstrength.com/exercises/tricep-dip.html). Both tracks follow a shoulder.

## Try it locally

Open `HearthFit.xcodeproj` and run **HearthFit** in an iPhone simulator. The iOS target bundles the resources in [HearthFit/Motion](../../HearthFit/Motion). No asset generation is needed to build the app.

For a standalone review, run either of these commands at the repository root with Python 3 and the Swift toolchain. The first export of each angle needs macOS 26 or later, the Xcode 26 toolchain and FFmpeg with libx264. [native.py](native.py) caches H.264 copies in `build/motion-web` for browsers that ignore video transparency. The exported background uses `STUDIO_COLOR` in [assets.py](assets.py). Open the resulting HTML file directly in a browser. Each file contains its own clips, covers, controls and paths.

```sh
python3 design/motion/pack.py build/Hearth-Fit-Library.html --library
python3 design/motion/pack.py build/Hearth-Fit-Routine.html
```

The library offers search and Push, Pull and Legs filters. The smaller file shows an example 30-minute Full body workout with five lifts. Use `--exercises pullUp backSquat birdDog` to review a subset. The native app builds the actual routine from the current workout.

## How a rep works

1. [studio.py](studio.py) builds the figure, equipment, materials, lighting and cameras. [push.py](push.py), [pull.py](pull.py), [legs.py](legs.py), [stations.py](stations.py) and [core.py](core.py) extend the original five scenes. [assets.py](assets.py) maps scene names to stable Swift exercise IDs. In particular, the original `squat` scene is the goblet squat, and `bodySquat` is the bodyweight squat.
2. [timeline.py](timeline.py) defines the frame rate, side and phase of each pose. Fifteen scenes have separately timed outward and return phases. Eight of these include a second pair of phases on the other side. The remaining 85 scenes use a symmetric four-second loop.
3. [track.py](track.py) projects one or two equipment or body landmarks into each camera for every source frame. It writes normalized coordinates, view labels, cues and any custom timing to `ExerciseGuides.json`.
4. [matte.py](matte.py) projects the meshes into both cameras. [silhouette.c](silhouette.c) samples each pixel 16 times to find the outline and converts floor shading to shadow opacity. The mesh keeps highlights and gray equipment opaque even where they match the studio color.
5. [encode.py](encode.py) and [encode-alpha.swift](encode-alpha.swift) make two 960 × 800 HEVC movies with alpha and a 360 × 300 RGBA PNG per exercise. Mountain climbers use 60 fps and the others use 30 fps. Timed scenes play every frame in order. For symmetric loops, the encoder plays 55 poses in each direction and adds five held frames at each end.
6. [MovementGuide.swift](../../HearthFit/Core/MovementGuide.swift) maps time to the same frame sequence and snapshots the plan without editing it. [MovementPlayer.swift](../../HearthFit/UI/MovementPlayer.swift) owns one AVPlayer per open preview. [RoutinePreview.swift](../../HearthFit/UI/RoutinePreview.swift) uses the player's current time for both the cue and the overlay in [MovementStage.swift](../../HearthFit/UI/MovementStage.swift).

## Regenerate and verify

Regenerate the foreground only when changing scenes. The production renders used Python 3.11, Blender 4.5 LTS with EEVEE, macOS 26 or later, Xcode 26, Clang, libpng and FFmpeg. Install libpng with `libpng-config` or `pkg-config`. Set `FF` to the path to FFmpeg if it is outside the shell path. The renderer and matte generator resume by skipping finished frames. Use fresh frame and RGBA directories after editing the materials, lighting, rig or cameras.

```sh
cd design/motion
uv venv --python 3.11 ../../build/motion-venv
source ../../build/motion-venv/bin/activate
uv pip install bpy==4.5.18 numpy==1.26.4 scipy==1.17.1
export PYTHONDONTWRITEBYTECODE=1
python track.py
python continuity.py
python studio.py --out ../../build/motion-frames --lifts all --view 0,1 --width 960 --samples 24 --engine EEVEE --production
python matte.py ../../build/motion-frames ../../build/motion-rgba
python encode.py ../../build/motion-rgba
python verify.py --frames ../../build/motion-frames
python verify.py --background 82B6B1
```

Use `--lifts press,squat` to render selected scenes. For that subset, run `python continuity.py press squat` and append `--only press squat` to the track, matte and encode commands. Verification uses the app's exercise IDs, so run `python verify.py --frames ../../build/motion-frames --only shoulderPress gobletSquat`. For a pose study, replace `--production` with `--poses 0,.5,1` and use a separate output directory. Add `--side -1` for the second side or `--returning` for the recovery. Full regeneration creates 13,698 source frames. Only the encoded resources and manifest belong in the app.

- `continuity.py` checks joint lengths, finite coordinates, vertex continuity, camera framing and alignment with the saved paths. Timed poses also have checks for movement range, contact points and transitions between sides.
- `verify.py` uses [composite.swift](composite.swift) to check transparency and timestamps with Apple's decoder. It checks the backdrop along all four edges and inside each frame, matches each cover with its intended pose and checks motion, loop seams and distinct views. Use `--frames` to compare every decoded frame with its source pose on gray. Run a second pass with `--background RRGGBB` to exercise the same files against another color.
- Run `swift test` from the repository root for catalog coverage, plan integrity and frame alignment. The **MovementPreviewTests** UI tests exercise the player inside the app.

## Recovery map

The **Muscles** tab uses a separate standing pose of the exercise rig. [recovery.py](recovery.py) shapes the neutral, female and male models in 3D before joining the articulated surfaces. Each model has a front and rear view and eleven transparent muscle layers. The abdominals and obliques share a single Core layer. Both sides use the same shoulder estimate. The 39 PNGs in [HearthFit/Recovery](../../HearthFit/Recovery) are sufficient to build the app.

Blender renders the training gear and each muscle from the same mesh and camera. A separate pass for the fabric keeps highlights visible across the top and shorts. The hairstyles stop above the shoulders to leave the neck and back visible. The adult figures have a slight weight shift and head turn. The neutral figure faces straight ahead. A change to this artwork leaves the exercise movies and recovery calculations alone.

[RecoveryMap.swift](../../HearthFit/UI/RecoveryMap.swift) applies the current recovery colors, draws the legend and crops the same layers for the row portraits. A missing estimate leaves the figure gray. [RecoveryRegions.swift](../../HearthFit/Core/RecoveryRegions.swift) uses each layer’s alpha for hit testing. Changing the colors only requires editing the SwiftUI palette.

To change the pose, use the Python environment described above. From the repository root, run the following commands and inspect the output before replacing the app assets.

```sh
build/motion-venv/bin/python -B design/motion/recovery.py build/recovery
cp build/recovery/recovery-*.png HearthFit/Recovery/
swift test --filter 'anatomy|sortingRecovery|coreCoversAbs|independentlyColoredMuscles'
```

The tests check the file inventory, layer dimensions and sorting. On macOS they also decode the masks, verify that adjacent regions can be colored independently and test taps at five display sizes for all three figures. The Core coverage test follows the visible waist from the abs to both obliques, accounting for each stance. **RecoveryMapUITests** covers both views, switching profiles, logging a Core workout, Week and Journal, adjustment and reset, large text and the enlarged map. It also sets all ten estimates by tapping the figures and checks their colors and saved values after relaunch.

## Comparing motion

The build 16 review compared both local camera views with pose landmarks from public MoveKit previews where a similar exercise was available. A projected angle depends on the camera. We checked the joint angles in the 3D scene before changing the rig. Hearth Fit keeps a standing overhead extension and a braced kettlebell row. The [seated extension](https://movekit.com/exercises/dumbbell-seated-overhead-tricep-extension) and [wide-stance row](https://movekit.com/exercises/kettlebell-single-arm-row) use different setups.

The local checks run offline. `continuity.py` measures the seven revised ranges at both ends of the rep and checks the working limbs at both peaks of each alternating exercise. For example, a [dead bug](https://movekit.com/exercises/dead-bug) needs to extend each hand with the opposite foot. `verify.py` also checks that the two encoded peaks look different. This catches an export that repeats the first side even if the cue says to switch.

## Movement references

The geometry, materials and animation are original. The following references informed the poses and short cues.

**Presses and arms.** ACE illustrates the [chest press](https://www.acefitness.org/resources/everyone/exercise-library/5/chest-press/), [shoulder press](https://www.acefitness.org/continuing-education/prosource/research-special-issue-2015/5320/dynamite-delts-ace-research-identifies-top-shoulder-exercises/), [chest fly](https://www.acefitness.org/resources/everyone/exercise-library/21/lying-chest-fly/), [lateral raise](https://www.acefitness.org/resources/everyone/exercise-library/26/lateral-raise/) and [triceps extension](https://www.acefitness.org/resources/everyone/exercise-library/74/triceps-extension/). Other examples include the [overhead press](https://www.strengthlog.com/overhead-press/), [floor press](https://www.muscleandfitness.com/exercise/workouts/chest-exercises/dumbbell-floor-press/) and [kickback](https://www.muscleandstrength.com/exercises/tricep-kickback.html).

**Push-ups.** See the NASM [push-up](https://www.nasm.org/resource-center/exercise-library/push-up) and [pike push-up](https://www.nasm.org/resource-center/exercise-library/pike-push-up), Mayo Clinic [modified push-up](https://www.mayoclinic.org/healthy-lifestyle/fitness/multimedia/modified-pushup/vid-20084674), NHS [wall press-up](https://www.nhs.uk/live-well/exercise/strength-exercises/) and examples of [close-grip](https://www.strengthlog.com/close-grip-push-up/), [scapular](https://ca.physitrack.com/home-exercise-video/scapula-push-up---straight-body) and [wall extension](https://www.physioprint.org/en/exercise/wall-triceps-extension) variations.

**Pulls.** Mayo Clinic demonstrates the [bent-over row](https://www.mayoclinic.org/healthy-lifestyle/fitness/multimedia/bent-over-row/vid-20084680) and [dumbbell curl](https://www.mayoclinic.org/healthy-lifestyle/fitness/multimedia/biceps-curl/vid-20084675). ACE covers the [row](https://www.acefitness.org/resources/everyone/exercise-library/12/bent-over-row/), [pull-up](https://www.acefitness.org/resources/everyone/exercise-library/191/pull-ups/), [reverse fly](https://www.acefitness.org/resources/everyone/exercise-library/353/reverse-fly/), [hammer curl](https://www.acefitness.org/resources/everyone/exercise-library/10/hammer-curl/) and [shrug](https://www.acefitness.org/resources/everyone/exercise-library/75/standing-shrug/). The [dumbbell pullover](https://www.self.com/story/dumbbell-pullover-exercise) and [self-resisted curl](https://www.movejot.com/blogs/bodyweight-biceps-exercises/) have separate movement patterns.

**Floor movements.** See the ACE [prone series](https://www.acefitness.org/resources/everyone/exercise-library/249/prone-scapular-shoulder-stabilization-series-i-y-t-w-o-formation/) and [bird dog](https://www.acefitness.org/resources/everyone/exercise-library/14/bird-dog/), [reverse snow angel](https://theprehabguys.com/vimeo-video/reverse-snow-angel/), [prone pull-down](https://www.bodyofevidence.com.au/blog/Prone%20Lat%20Pulldown), [elbow row](https://tonis.ai/exercises/supine-elbow-push-up) and [NHS Pilates guide](https://www.leicspart.nhs.uk/wp-content/uploads/2024/08/608-Physio-based-pilates.pdf).

**Lower body.** ACE covers [back](https://www.acefitness.org/resources/everyone/exercise-library/11/back-squat/), [goblet](https://www.acefitness.org/resources/everyone/exercise-library/362/goblet-squat/) and [bodyweight squats](https://www.acefitness.org/resources/everyone/exercise-library/135/bodyweight-squat/), [deadlift](https://www.acefitness.org/resources/everyone/exercise-library/6/deadlift/), [Romanian deadlift](https://www.acefitness.org/continuing-education/prosource/january-2016/5767/ace-technique-series-romanian-deadlift/), [single-leg hinge](https://www.acefitness.org/resources/everyone/exercise-library/127/single-arm-single-leg-romanian-dead-lift/), [glute bridge](https://www.acefitness.org/resources/everyone/exercise-library/49/glute-bridge/), [reverse lunge](https://www.acefitness.org/resources/everyone/exercise-library/319/reverse-lunge/), [lateral lunge](https://www.acefitness.org/resources/everyone/exercise-library/364/lateral-lunge/) and [bent-knee hip extension](https://www.acefitness.org/resources/everyone/exercise-library/270/quadruped-bent-knee-hip-extensions/). Mayo Clinic illustrates the [calf raise](https://www.mayoclinic.org/healthy-lifestyle/fitness/multimedia/calf-raise/vid-20084681), and PhysiTrack shows the [hamstring walkout](https://us.physitrack.com/home-exercise-video/hamstring-walkout).

**Additional equipment.** [Kettlebell fundamentals](https://www.acefitness.org/resources/pros/expert-articles/5269/how-to-get-started-with-kettlebells/), [seated chest press](https://www.acefitness.org/resources/everyone/exercise-library/188/seated-chest-press/), [seated row](https://www.acefitness.org/resources/everyone/exercise-library/48/seated-row/), [leg press](https://www.mayoclinic.org/healthy-lifestyle/fitness/multimedia/leg-press/vid-20084684) and [lat pulldown](https://www.mayoclinic.org/healthy-lifestyle/fitness/multimedia/lat-pull-down/vid-20084683) informed the motion studies. The model, equipment geometry, camera angles and clips are generated locally. Station dimensions and adjustments vary by manufacturer.
