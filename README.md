# Wall Scanner

Handheld climbing-wall scanner. The Android app scans a wall or boulder with the phone's ARCore depth camera,
builds a coloured point cloud on the device, finds the wall plane and the holds, groups holds into routes
according to how the gym marks them, and keeps a logbook of sends per confirmed route and location.
The longer-term plan (photoreal splats from a GPU backend) is in `ARCHITECTURE.md`.

## Install

Every merge to `main` publishes a release with the signed APK (GitHub → Releases). How to install it on a phone,
update it without losing scans, and check the download: [`docs/INSTALL-ANDROID.md`](docs/INSTALL-ANDROID.md).
Releases are built by `.github/workflows/release.yml` (pull requests run the tests and a release build only).

## What the app does (v0.1)

| Area | Feature |
|---|---|
| Locations | Register gyms and outdoor areas (name, kind, default grade scale); every capture belongs to one. |
| Scan routes | Pick the location, at a gym its wall and set, then how routes are marked on that wall: hold colour, tape, circuit, tagged, competition, free / spray wall, system board, or outdoor rock. |
| Scan | Live point overlay; Start / Pause / Resume / Finish; the screen stays on; every tracking interval is an anchored segment that is snapped onto the rest at Finish; after a tracking reset (ARCore drops its map), a segment on the other map that cannot be snapped is left out with its keyframes. |
| Processing (on device) | Wall plane fit, split into planar faces where the wall kicks back or turns a corner (each unfolded into one 2D frame) → holds as bumps in a median relief map of the wall (above the plane, or above the local rock surface for outdoor) → routes by the chosen marking type (colour groups minus the wall's own colour, colour + position for circuits, none for tape / free / board / outdoor). |
| Capture viewer | 3D point cloud with hold boxes; rename, grade (YDS, Japanese Q/D, V-scale, Font), create or delete routes; tap holds to edit membership; mark roles (start, hand, foot, zone, finish); **Confirm** a route once identified. |
| Gym walls | Register a gym's walls ("Main wall", "Cave"); a capture names the wall it scanned and the logbook groups the gym's routes by wall. Stitching captures onto a wall is the next phase (#7, #8). |
| Measure wall | A wall's shape, measured apart from route scans: **Measure wall** scans the whole wall and estimates its faces (tilt, turn, width, height), shown in a side profile; edit any face, read a panel's tilt with the phone flat on it, then **Confirm wall** to lock it (a wall that changes is deleted and registered again). Measurement scans are kept with the wall, not in the route scans list. |
| Join captures | A second scan of the same wall is registered onto the first from their holds and both become one joined capture, so a route running from one scan into the next is one route and a bend between them is a second face (needs about a metre of overlap). |
| Gym sets | A gym's routes grouped by set (the routes between two wall resets); a set covers one or more walls, or the whole gym; retire a set when the wall is reset, its routes and sends stay. |
| Logbook | Confirmed routes grouped by location with a progress line (routes, sends, flashes, locations); per route a send log (flash / send / attempt, tries, note). |
| Climb video | Film attempts per route (hands-free start/end by pose, or one at a time); playback with trim, top / fall, share, delete (`CLIMB-VIDEO.md`). |
| Face masks | Faces found while filming are hidden in playback and shared clips, the climber's and bystanders' separately (both on by default, in Settings). Scans are never masked: their keyframes are kept as shot for hold detection. |
| Caption | Route, gym, wall and set written in a corner of climb videos and shared clips (on by default; corner and font in Settings). |
| Profile | Username, height and reach; Settings chooses metric (cm) or imperial (ft, in). |
| Language | English (US) by default, English (UK) and Japanese selectable in the app; dates follow the language and are JST. |
| Diagnostics | Per-capture `scan.log` with button taps, lifecycle pauses, tracking changes, segment snaps and processing results; crash traces; **Share** zips the whole capture. |
| Keyframes | Sparse 1080p JPEG keyframes with poses for image-based tape / placard detection (`tools/tape.py`, prototype). |

Not planned: importing data into the app (backups, shared capture zips). **Share** zips and `adb` pulls are
one-way copies for keeping and offline analysis.

Usage, screen by screen, is in [`android/README.md`](android/README.md).

## Repository map

| Path | Content |
|---|---|
| `android/` | The Android app (Kotlin, ARCore). Build, usage, file formats, known limits: `android/README.md`. |
| `ARCHITECTURE.md` | Research landscape, target architecture (capture app + GPU splat backend), route definition taxonomy and the `scene.json` / `capture.json` / `sends.json` / `locations.json` schemas (§9–10). |
| `tools/snap.py` | Offline mirror of the on-device segment snap, for tuning `SNAP_*` thresholds on exported segments. |
| `tools/tape.py` | Tape detection prototype on a capture's keyframes (`--apply` rewrites the scene's routes). |
| `tools/frames_to_ppm.py` | Decodes a pulled capture's keyframes to PPM so the JVM test harness can build its orthophoto. |
| `tools/holds_model/` | Hold detector training: public datasets + corrected captures → YOLO11-seg → `assets/holds.tflite`; `eval_holds.py` scores any scene against a capture's reference (`HOLD-SEGMENTATION.md`). |
| `BOM.md` | Bill of materials for the RPLIDAR / Raspberry Pi handheld variant (not used by the app). |
| `CAPTURE.md` | Earlier capture protocol and scorecard for evaluating third-party splat captures. |
| `android/fonts/` | Licence of the bundled Atkinson Hyperlegible typeface (SIL OFL 1.1). |
| `captures/` | Local copies of captures pulled from the phone (git-ignored). |

## Quick start

```bash
cd android
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Then on the phone: **Capture** mode → **Scan routes** → pick or register the location (at a gym: wall and set) → pick the wall type →
**Start scan**, sweep the wall in slow overlapping rows from 1–3 m → **Finish & process** → identify and
**Confirm** routes in the viewer → **Save**. Switch to **Logbook** to log sends against confirmed routes.

Pull a capture for offline analysis (replace `<id>` with the capture's JST timestamp name):

```bash
mkdir -p captures/<id>
adb exec-out run-as io.github.monkut.wallscanner tar -C files/captures -cf - <id> | tar -C captures -xf -
uv run tools/snap.py captures/<id>     # segment snap check: snapped.ply, snap.png
uv run tools/tape.py captures/<id>     # tape candidates from keyframes: tape.json, tape-debug/
```

Dates and timestamps in the app and its files are JST.
