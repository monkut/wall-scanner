# Wall Scanner — Initial Architecture (in-house)

Status: draft v0 (2026-10-20 JST). Scope: Android capture app + GPU backend that turns a short capture of a climbing wall into
(1) a photoreal 3D splat, (2) wall surface geometry, (3) individually segmented holds, and (4) routes defined as sets of holds.

## 1. Problem shape

Properties of climbing walls that drive the design:

| Property | Consequence |
|---|---|
| Walls are piecewise planar panels (plus volumes); holds are 5–40 cm protrusions | Fit panel planes first; a hold = geometry above the plane + an image mask |
| Holds are saturated, distinct colors; routes are usually one color or tag | Color clustering is a strong, cheap route-grouping signal |
| Bouldering walls ~4–5 m tall, lead walls 12–15 m; capture distance 1–4 m | Metric scale required; drift over long sweeps must be corrected |
| Bare panels repeat (t-nut grid) | Weak features on blank panels; pose priors (ARCore) prevent mismatches |
| Glossy resin, spotlights, chalk | View-dependent appearance → splats over textured meshes for display |
| Walls are static; holds change weekly | Register each new capture to the existing wall frame; diff holds between sets |

## 2. Research landscape (what each family gives us)

| Family | Representative work (2024–2026) | Role here | License for commercial use |
|---|---|---|---|
| Classical SfM | COLMAP, GLOMAP (global SfM, "orders of magnitude faster", ECCV 2024) | Accurate pose refinement / bundle adjustment | BSD (COLMAP/GLOMAP) |
| Feed-forward geometry | VGGT, π³, MapAnything (metric, accepts poses + intrinsics as input), Depth Anything 3 | Seconds-scale poses + dense metric points; init for splat training | MapAnything code + `map-anything-apache` ckpt: Apache 2.0 · VGGT: `VGGT-1B-Commercial` (application, no military) · DA3: Base/Small/Metric-Large/Mono-Large Apache 2.0, Giant/Large CC BY-NC |
| Pose-free feed-forward splats | AnySplat (TOG 2025), YoNoSplat, 2Xplat | Instant low-fidelity preview | Check per repo |
| Per-scene optimized splats | gsplat (3DGS, MCMC densification, 2DGS rasterizer, depth/normal rendering), Faster-GS (CVPR 2026, 4.1× faster), FastGS (~100 s) | Final photoreal model | gsplat: Apache 2.0 · Inria reference 3DGS: **non-commercial — do not use** |
| Surface reconstruction | 2DGS, PGSR, 2D-SuGaR (EG 2026), TSDF fusion of rendered depth | Wall + hold meshes for picking, measuring, planes | Check per repo |
| 2D segmentation | SAM 3 (concept prompts, e.g. "climbing hold"); YOLO-seg / RF-DETR hold models; Roboflow hold datasets (mostly CC BY 4.0) | Per-image hold instance masks | SAM 3: SAM License (commercial with restrictions) · Ultralytics YOLO: AGPL — avoid or license |
| 2D→3D mask lifting | Lifting by Gaussians (WACV 2025), MUSplat (training-free, minutes), OP2GS (2026) | Multi-view consistent 3D hold instances | Check per repo |
| Climbing-specific | PointGrade (per-hold meshes, MoonBoard 2016, data unreleased), The Way Up (2D homography of planar wall), Environment-Scale Fabrication (MVS + climber video), Climbuddy (COLMAP + SAM + YOLO) | Validates the hold-as-unit model and planar-wall shortcut | n/a |

Conclusion: no single model does the job. The proven combination is **metric pose priors → refined poses + dense init → optimized splat → plane-aware hold segmentation lifted to 3D**.

## 3. System overview

```mermaid
flowchart LR
  subgraph Android app
    C[Capture: ARCore poses + 1080p stream + 12MP stills + IMU] --> Q[On-device QA: blur, coverage, tracking]
    Q --> U[Resumable upload]
    V[Viewer: Spark.js in WebView] --> A[Route annotation]
  end
  subgraph Backend
    API[API + DB] --> JQ[Job queue]
    JQ --> W[GPU worker pipeline]
    W --> S3[(Object storage)]
  end
  U --> S3
  U --> API
  S3 --> V
  A --> API
```

## 4. Android app (Kotlin)

Target design for the backend-based pipeline. The shipped v0.1 app is an on-device variant of it (ARCore raw depth instead of uploaded frames; see §9–10 and `android/README.md`); the capture bundle below is the planned upload format.

| Module | Responsibility | Key tech |
|---|---|---|
| `capture` | ARCore session in Shared Camera mode; per-frame pose, intrinsics, timestamp, tracking state; 1920×1080 GPU stream recorded as frames/video; periodic 12 MP JPEG stills on high-end devices; raw IMU | ARCore `SharedCamera`, `Camera.getPose()`, Camera2 `ImageReader` via `setAppSurfaces()` (no `setRepeatingRequest`) |
| `guide` | Detect the vertical wall plane; overlay coverage heat-map; prompt passes (close rows, ±30° angled, wide arc, from below); reject blurry frames (Laplacian variance) | ARCore plane detection, OpenGL overlay |
| `upload` | Chunked resumable upload of a capture bundle; retry on bad gym Wi-Fi | tus or S3 multipart |
| `viewer` | Load splat (SPZ/SOG) + scene manifest; highlight holds of a route; tap-to-pick holds | WebView + Spark.js (proven in `viewer/index.html`); native renderer later if needed |
| `routes` | Create/edit routes (holds + roles: start, hand, foot, top), color, grade, setter | Room cache + API sync |

Capture bundle (one upload):

```
capture-<uuid>/
  manifest.json      # device, ARCore version, intrinsics, stream sizes, wall plane estimate
  frames/            # 1080p keyframes (JPEG)
  stills/            # 12 MP stills (JPEG), when supported
  poses.jsonl        # per image: timestamp, pose (ARCore world-from-camera, meters), tracking state
  imu.jsonl          # accelerometer + gyroscope samples
```

## 5. Backend pipeline (GPU worker)

| Stage | Input → Output | Default choice | Fallback / alternative |
|---|---|---|---|
| 1. Frame selection | bundle → 150–400 sharp, well-spread images | Blur score + pose-delta spacing + stills preferred | — |
| 2. Pose refinement | ARCore poses (metric priors) → refined poses + sparse points | MapAnything (Apache ckpt) with pose + intrinsics inputs → metric dense points | SuperPoint/LightGlue matching + COLMAP/GLOMAP bundle adjustment seeded with ARCore poses |
| 3. Wall frame | dense points → panel planes, wall coordinate frame (up = gravity from ARCore, normal = dominant plane) | RANSAC multi-plane fit | — |
| 4. Splat training | posed images + dense init → splat | gsplat, MCMC strategy, depth supervision from stage 2, 7–15k iterations | 2DGS rasterizer when surface quality matters more than appearance |
| 5. Surface | splat → wall + hold meshes | Render depth → TSDF fusion → mesh | PGSR / 2D-SuGaR if TSDF is too noisy |
| 6. Hold masks (2D) | keyframes → per-image hold instances | Fine-tuned hold segmentation model (permissive license, trained on CC BY datasets + own labels) | SAM 3 with "climbing hold" prompt (bootstraps labeling) |
| 7. Lift to 3D | masks + poses + mesh/splat → hold instances | Multi-view voting onto mesh faces / Gaussians (Lifting by Gaussians / MUSplat style), constrained to "above panel plane" | — |
| 8. Hold attributes | instances → centroid, normal, bbox, size, dominant color (CIELAB), mesh crop | Deterministic geometry + color stats | — |
| 9. Route suggestions | holds → color clusters as candidate routes | Color clustering per hold set | Setter confirms in app |
| 10. Registration & diff | new capture ↔ previous wall version | Align via wall planes + static features → same wall frame; mark holds added/removed | — |
| 11. Packaging | → SPZ/SOG splat (+ LoD), meshes (GLB), `scene.json` | Compress, upload, notify app | — |

Quality gates (fail fast, jidoka): stage 2 reprojection error, stage 3 plane residual, stage 4 held-out PSNR, stage 7 holds-per-m² sanity range.
A failed gate returns a specific recapture hint to the app (e.g. "left third under-covered").

## 6. Backend services

| Component | Choice | Notes |
|---|---|---|
| API | Python, FastAPI, uv | Auth, captures, walls, holds, routes, job status |
| DB | PostgreSQL | Relational model below; `scene.json` generated from it |
| Storage | S3-compatible object storage | Bundles, intermediate artifacts, published splats |
| Queue | SQS (or Redis-backed queue on-prem) | One job per capture; stages checkpointed to storage for resume |
| GPU worker | Container: CUDA, PyTorch, gsplat, MapAnything, COLMAP/GLOMAP, segmentation model | Single 24 GB-class GPU target (L4/4090) |

Data model:

```
Gym 1─* Wall 1─* WallVersion (one per hold set / reset date)
WallVersion 1─* Capture        (raw bundles; several may merge)
WallVersion 1─1 Reconstruction (splat, meshes, wall frame, metrics)
WallVersion 1─* Hold           (geometry, color, mesh crop, status: new|kept|removed)
WallVersion 1─* Route 1─* RouteHold (role: start|hand|foot|top, order)
```

## 7. Delivery phases

| Phase | Goal | Exit criterion |
|---|---|---|
| M0 Spike (offline) | Phone video (stock camera) → VGGT/MapAnything → gsplat → `viewer/index.html` | Scorecard ≥ 6/8 (see `CAPTURE.md` §5) on 3 routes |
| M1 Capture app | ARCore capture bundle + upload; pipeline uses pose priors | Metric scale within ±2% on reference; < 15 min capture-to-view |
| M2 Holds | Plane fit + 2D masks + 3D lifting + attributes | ≥ 95% of route holds detected as distinct instances on test walls |
| M3 Routes | Annotation, color suggestions, sharing, wall versions + diff | Setter can publish a route in < 2 min after processing |
| M4 Optimize | On-device preview (feed-forward), LoD/compression, native viewer if WebView is too slow | Smooth viewing on a mid-tier Android phone |

## 8. Risks and open questions

| Risk | Mitigation |
|---|---|
| 1080p ARCore frames too soft for small holds | 12 MP stills on high-end devices; closer capture passes; M0 measures this first |
| ARCore drift over long walls | Bundle adjustment in stage 2; loop-closing capture path (return to start) |
| License contamination (Inria 3DGS, AGPL YOLO, NC checkpoints) | Allow-list: gsplat, COLMAP/GLOMAP, MapAnything-apache, DA3 Apache variants, VGGT-Commercial; legal review of SAM License |
| Hold segmentation on unseen gyms | Own labeled set from M0–M2 captures; SAM 3-assisted labeling |
| GPU cost per capture | Faster-GS / FastGS-style training budgets; cache stages; batch overnight for full quality |
| Volumes vs holds ambiguity | Size + plane-residual thresholds; manual override in app |

## 9. Route definition types and route detection

A gym's marking system decides what "route" means for post-processing. The type is chosen on **Scan routes**, stored in `capture.json` and copied into `scene.json`, and selects the detection path at Finish.

| ID | Type | Physical marking | Start / finish | Hold sharing | Detection path |
|---|---|---|---|---|---|
| `mono_color` | Hold colour | One hold colour per route on a wall section (US default since the 2010s) | Start tag / placard at the base; finish = top hold, tag, or top-out | None; volumes usually on for all | Colour grouping (current `RouteGrouper`) |
| `color_taped` | Hold colour, taped start and finish | One hold colour per route; tape on the start hold(s) and the finish hold (common in Japanese gyms) | Taped start and finish holds; grade often on the start tape | None | Colour grouping (as `mono_color`); start / finish roles from tape detection in keyframes later |
| `tape` | Tape | Tape strip beside each hold; tape colour = route, hold colours mixed | Two strips / "start" label; taped bracket at the top; grade on the start tape | Yes, one hold on several routes | Tape detection in keyframes → holds grouped by tape colour |
| `circuit` | Circuit | Hold (or tape) colour = grade band; several problems share a colour (FR/UK gyms, Bouldering Project) | Ribbon, start marker or number per problem | Within a colour, separated only by position | Colour grouping, split by position (`MAX_ROUTE_HOLD_GAP`), later by start markers |
| `tagged` | Tagged | Placard with number, grade, setter (sometimes QR) at the base; holds by colour | Placard marks the start | As `mono_color` | Colour grouping + placard OCR/QR for grade, setter, start |
| `comp` | Competition | Tape marks start hands/feet, zone(s), top | Explicit start, zone, top | None | Tape detection with role classification |
| `free` | Free / spray wall | No set routes; dense mixed holds; climbers define problems (Stōkt-style) | Chosen by the climber | Every hold, any number of problems | No automatic routes; manual editing in the viewer |
| `board` | System board | Fixed layout lit by LEDs (Kilter, MoonBoard, Tension); colour = role | Lit start / hand / foot / finish | Full sharing | No detection; layout known |
| `outdoor` | Outdoor rock | Boulder or route on natural rock: no colour, tape or placards; the line comes from a guidebook / topo | Sit or stand start on named features; top-out or anchor | Every feature, any number of lines | No automatic routes; the line is marked by hand in the viewer. Processing differs: coarse reference plane (`OUTDOOR_PLANE_INLIER_DIST`, slabs allowed by `OUTDOOR_MAX_WALL_NORMAL_Y`) and hold relief measured against the local rock surface (`OUTDOOR_RELIEF_CELL` median grid) instead of the plane |

Rule modifiers (stored in `definition.rules`, orthogonal to the type): feet policy (`follow` = feet follow hands, `open`, `chips` = foot chips only), volumes on/off, start rule (matched, two-hand, hand+foot), finish rule (match top, touch tag, top-out), hold roles and eliminates.

### scene.json v3 / v4 schema additions

```
definition: { type: <id above>, rules: { feet: follow|open|chips, volumesOn: bool } }
holds[]:    { ..., routeId: <primary or -1>, routeIds: [..], role: any|start|hand|foot|zone|finish,
              tape: [r, g, b] | null,           colour of the start tape from this hold to its placard (the gym's grade colour)
              outline: [[u, v], ...] }          closed polygon in the wall plane: segmented on the orthophoto when there is
                                                 one, else traced from the hold's relief cells; voxels: 0 marks an image-only hold (photo search, colour split, or added by hand in the viewer)
wall:       { origin, normal, up, right, inliers, color: [r, g, b], extent: [minU, minV, maxU, maxV],
              photo: { file: "wall.png", bounds: [minU, minV, maxU, maxV], px, relief: "relief.png" } }
                                                 color = mean surface colour; extent = scanned area (1st..99th percentile);
                                                 photo = orthophoto from the keyframes (px metres per pixel, top row = maxV), absent when none
                                                 relief = each photo pixel's height off the wall in mm (red × 256 + green), from the point cloud; the viewer shows the wall in 3D with it
steps:      [[[u, v], ...], ...]                   # outlines of the wall's steps the hold detector set aside (#28): a boxed-out section, a hangboard panel
quality:    { planeShare, holdDensity, ghostShare?, ghostCells?: [[row, col]], drifted: bool }
                                                 share of the cloud within 2 cm of the wall surface (all faces), holds per m² of extent, share of the
                                                 wall where two keyframe views disagree and the 3 × 3 cells where that share is high; drifted = the first
                                                 two past their thresholds, or the ghost share and a cell past theirs (core/ScanQuality.kt, #35)
routes[]:   { id, name, color, grade, gradeSystem: yds|kyu_dan|v|font|null, holdIds: [..], confirmed: bool,
              kind: route|downclimb }   # a hold may appear in several routes; a downclimb group (the grey down-climb holds of a tall wall) is never confirmed nor in the logbook; absent = route
nextRouteId: int   # kept by the viewer so a deleted route's id is never reissued (sends.json keys by route id)
wall.faces[]: { origin, normal, up, right, map: [cos, sin, tu, tv], seam: [u, v, du, dv], side: ±1 }   # v4, only when the wall is several planar faces (#8 phase 2)
```

v4 faces: `core/Facets.kt` bins the points near the fitted plane into 10 cm cells, gives each a local normal from
its 3 × 3 neighbourhood, grows regions of normals within 10° and keeps regions of at least 1 m² whose plane turns
at least 10° from the largest one (the primary face, which keeps the fitted plane and so the (u, v) every
single-plane scene already uses). `core/WallSurface.kt` unfolds each secondary face about its seam with the
primary (the planes' intersection line), so every hold, outline and photo pixel keeps one 2D (u, v) while being
measured against the face it lies on: `map` turns the unfolded (u, v) back into the face's own frame, and a
secondary face owns the `side` of its `seam` line. The orthophoto projects each pixel through its face; the viewer
places the photo mesh and holds through the faces (`wallPoint`). On the Oct 23 2:00 PM wall (top section kicked
back 20°) the depth stage finds 63 holds instead of 33, and reference holds matched by 3D centre within 8 cm go
from 35 to 39 of 68.

`capture.json` (written at Scan routes, before any data): `{ version, createdAt, location, wall, set, definition, gps?, joined?: [captureId, captureId], registration?: { yawDeg, rmse, holdMatches, icpPairs, transform: { r, t } } }` (`joined` and `registration` on a capture made by **Join with…**: the second capture registered onto the first, `core/CaptureRegistration.kt`) where `location` is a `locations.json` id (empty for captures made before locations existed; assignable later from the capture list), `set` the id of the gym set the wall was scanned in (empty outdoors or when scanned without one) and `gps` is `{ lat, lon, accuracyM, at }`, recorded when the scan requested a position fix.

### Keyframes for image-based detection

The depth cloud cannot resolve tape (≈ 2 cm wide) or placard text, so the scanner saves sparse colour keyframes during the scan: `frames/frame-NNNN.jpg` (1080p, every ≥ 0.7 s when the camera moved ≥ 0.25 m or turned ≥ 15°) and `frames.jsonl` (segment id, segment-local pose, intrinsics). At Finish, after segment snapping, `frames.json` resolves every frame to a world-from-camera pose, so a pixel detection can be lifted onto the wall plane by ray–plane intersection and matched to holds by (u, v).

Detection stages (prototyped in `tools/tape.py`, to be ported on-device once validated):
1. Tape candidates per keyframe: saturated, thin, elongated blobs (HSV threshold, connected components, aspect ratio and area limits), excluding pixels inside projected hold footprints.
2. Lift each candidate centroid to the wall plane; cluster across frames (2 cm cells); keep clusters seen in ≥ 2 frames.
3. Assign clusters to the nearest hold within `TAPE_HOLD_RADIUS`; group holds by tape hue → routes (`tape`, `comp`); tape pairs / labelled tape → `start`, bracket at the top → `finish`.
4. Placards (`tagged`, `mono_color`): bright rectangular regions near the wall base; OCR (ML Kit on-device, Tesseract offline) for grade and number; QR via ML Kit barcode.

## 10. Locations, captures, routes and sends (v0.1 data)

```
Location 1─* Capture 1─* Route 1─* Send
```

A **location** (`files/locations.json`: `{ version, nextId, locations: [{ id, name, kind: gym|outdoor, gradeSystem, coords?, walls: [{ id, name }], sets: [{ id, name, createdAt, retiredAt?, walls: [wallId] }] }] }`) is a gym or an outdoor area; it is picked or registered at Scan routes (and stored in `capture.json`), or added from the Logbook without scanning. `coords` (`{ lat, lon, accuracyM, at }`) is filled by scans made there: a location without coordinates makes the scan ask for location permission and take fixes from the network and GPS providers (`scan/GpsFix.kt`); each fix is written to that capture's `gps`, and the location keeps the most accurate device fix (`accuracyM` 0 marks a hand-entered position, which is never replaced). `nextId` in `locations.json` only grows, so a deleted location's id is never reissued. Locations are listed in the Logbook (tap one for its routes) and edited from the header there: name, kind, grade scale, coordinates (typed as decimal degrees, stored with `accuracyM` 0, or taken from the phone with its accuracy) and delete, which leaves captures pointing at the removed id as "No location". It is the v0.1 stand-in for `Gym` in the §6 data model. A gym's **sets** ("October Set": the routes on the wall between two resets) are the stand-in for `WallVersion`: Scan routes at a gym asks for the set (the last used one is preselected, else the newest open one; **New set…** opens one named after the month, unique among the open sets), the id goes into `capture.json`, the Logbook groups a gym's routes by set (open sets first, retired ones after, routes outside every set under "No set"), and a set header's **Edit** renames or retires it (`retiredAt`); retiring keeps its routes and sends, and an empty set still gets a header so it can be retired. Set location on a capture offers its own set even when retired. Outdoor areas have no sets. A gym's **walls** (`walls: [{ id, name }]`: "Main wall", "Cave", the fixed structures that outlive resets) are the first phase of the `Wall` entity (#8): Scan routes at a gym asks for the wall before the set (last used preselected; **New wall…** registers one; a gym without walls goes straight to that form, whose **Without a wall** carries on with none), the id goes into `capture.json` as `wall`, and a set lists the walls it covers (`walls: [wallId]`, empty = the whole gym, which is what every set made before walls existed means, so there is no migration) — the set picker shows the sets covering the chosen wall, and a new set covers that wall unless the climber unticks it. In the Logbook a gym with walls groups its routes by wall first (a wall header shows its open sets and route count; **Edit** renames or deletes it, and its captures then fall under "No wall" with the routes scanned without a wall), then by set inside each wall; a gym without walls looks as before. A wall's **map** (#8 phase 4; `files/walls/<wallId>/wall.json`: `{ version: 1, map?: { width, height, sheetWidth, sheetHeight, pitch, pattern: square|staggered, offsetU, offsetV }, measurement?: { faces: [{ name, tilt, turn, width, height, tiltMeasured? }], source?, updatedAt?, confirmedAt? } }`, metres from the wall's bottom-left corner, u across and v up) is entered by hand from the wall's **Edit** form: the wall's size, the plywood sheets it is built from (910 × 1820 or 1220 × 2440 mm, standing or lying, tiled from that corner) and the T-nut lattice per sheet (first hole's offset from the sheet corner, pitch, square or staggered rows). `core/WallMap.kt` lays out the sheets and holes and `WallMapView` draws them to scale in the form. The holes are not extractable from the scan images (the measurements on #8). Its **measurement** (#74) is its own input, apart from route scans: **Measure wall** on the home screen, beside **Scan routes** (its own pickers: gyms only, then the wall, with no "Without a wall"), starts a measurement scan of a wall never measured (`ScanActivity` with `measure`: the screen's top line says "Wall measurement · <wall>" where a route scan says "Route scan · <wall>", the guide line asks for the whole wall, floor to top and edge to edge, Finish reads "Finish and measure"; no route definition, set or GPS; the scan is kept in `walls/<wallId>/scans/<timestamp>/`, out of the captures list and the logbook; Finish fits the plane and faces only, no holds or images) and opens the **Measure wall** screen (`measure/WallMeasureActivity`), also reached from the Edit wall form. The screen draws the faces in a side profile (`WallProfileView`: chained bottom to top at their tilt, side walls listed apart) over a list of faces: tilt from vertical (+ overhang, − slab), turn from the wall's main face about the vertical (counterclockwise seen from above), width, and height along the slope. Faces come from a measurement scan of the wall (**Scan wall**, or one of its **Past scans**; route scans play no part) or by hand (`core/FaceEstimate.kt`: each face of the scan's `WallSurface`, bottom to top with side walls last, its normal against ARCore gravity and the extent of the surface points it owns; sizes carry ARCore's scale error of a few %); tapping a face edits it, and **Measure tilt with the phone** reads its tilt with the screen flat on the panel (`TiltMeter`, `core/Inclinometer.kt`: a timed 2 s accelerometer mean, ≈ 0.3° with a one-time screen up / screen down calibration of the z offset). Every edit saves the draft. **Confirm wall** stamps `confirmedAt` and locks it: the screen only shows it, `WallStore.writeMeasurement` refuses changes, and a wall that changes is deleted and registered again. A route still lives with the capture it was identified in; placing a capture on its wall map is the next phase (#8 phase 4b).

A capture is the identification workspace: its viewer edits holds, routes and roles and ends with **Confirm** per route. Confirmed routes are the records the app lists in **Logbook** mode, grouped by location, and only they take send data, which lives beside the capture in `sends.json` (`{ version: 2, sends: [{ id, routeId, at, result: flash|send|attempt, attempts, note, clips: [{ id, attempt, file, durationMs, trimStartMs, trimEndMs, outcome: top|fall|null, auto, at }] }], ratings: { "<routeId>": 0..5 }, comments: { "<routeId>": text } }`; a rating is the climber's optional 0–5 stars for the route, a comment the climber's note on the route itself; clips are filmed attempts under `climbs/<sendId>/`, several of them playing from one hands-free session file, each video with a `<name>.faces.json` sidecar of the faces seen while filming (climber / bystander boxes per sample) that playback and shared copies mask by the Settings switches (CLIMB-VIDEO.md § Face masks); version-1 files read unchanged) so that re-editing the identification never touches the log. Earlier `scene.sends` entries are migrated into `sends.json` on first read.

Grades are chosen from a scale (`core/GradeSystem.kt`): YDS (5.5–5.15d), Japanese Q/D (10Q … 1Q, 1D … 6D), V-scale (VB–V17) or Font (3–9A). A location carries its default scale (`locations.json`, `gradeSystem`), the viewer lists that scale first and stores the choice per route as `grade` + `gradeSystem`.

## TODO

- TODO: Confirm minimum supported Android devices (ARCore + Shared Camera + 12 MP still support).
- TODO: Legal review of SAM License and VGGT-Commercial terms before shipping.
- TODO: Decide on-prem GPU vs cloud for M0–M1.
- TODO: Validate tape detection thresholds on real keyframes; port `tools/tape.py` to Kotlin.
- TODO: Placard OCR/QR (ML Kit) for `tagged` walls.
- TODO: Outdoor: validate the local-relief grid on a real boulder (ARCore depth in sunlight, ground and vegetation in front of the face); multi-face boulders still get one reference plane, so the thumbnail and (u, v) layout follow the dominant face.

## Sources

- MapAnything: https://github.com/facebookresearch/map-anything · https://arxiv.org/pdf/2509.13414
- VGGT: https://github.com/facebookresearch/vggt
- Depth Anything 3: https://github.com/ByteDance-Seed/Depth-Anything-3 · https://arxiv.org/pdf/2511.10647
- Feed-forward review: https://arxiv.org/pdf/2507.08448
- AnySplat: https://huggingface.co/papers/2505.23716
- GLOMAP: https://arxiv.org/abs/2407.20219v1
- gsplat: https://github.com/nerfstudio-project/gsplat · https://docs.gsplat.studio/main/apis/rasterization.html
- Faster-GS (CVPR 2026): https://openaccess.thecvf.com/content/CVPR2026/papers/Hahlbohm_Faster-GS_Analyzing_and_Improving_Gaussian_Splatting_Optimization_CVPR_2026_paper.pdf
- 2DGS: https://arxiv.org/pdf/2403.17888 · 2D Triangle Splatting: https://arxiv.org/pdf/2506.18575
- SAM 3: https://docs.ultralytics.com/models/sam-3 · license: https://huggingface.co/facebook/sam3/blob/main/LICENSE
- Mask lifting: https://openaccess.thecvf.com/content/WACV2025/supplemental/Chacko_Lifting_by_Gaussians_WACV_2025_supplemental.pdf · https://www.emergentmind.com/topics/musplat · https://www.alphaxiv.org/abs/2605.20044
- Inria 3DGS license note: https://cdn.jsdelivr.net/npm/gsplat@1.2.9/README.md
- ARCore shared camera: https://developers.google.com/ar/develop/java/camera-sharing
- PointGrade: https://arxiv.org/abs/2609.17770 · The Way Up: https://arxiv.org/pdf/2505.12854
- Environment-Scale Fabrication: https://web.ics.purdue.edu/~cmousas/papers/conf17-CHI.pdf
- Climbuddy: https://www.webgpu.com/showcase/climbuddy-3d-climbing-wall-photogrammetry-webgl/
