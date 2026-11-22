# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

YF Paint is a drawing app for Android tablets with a stylus. It is built and tested on a Samsung Galaxy Tab S7+ (SM-T970, Android 13) with S Pen. Kotlin, no UI framework: one `Activity`, one custom `View`, and only two AndroidX libraries (`graphics-core` for front-buffered rendering, `input-motionprediction`).

## Build and run

Requirements: JDK 17, Android SDK platform 36. `local.properties` (gitignored) holds `sdk.dir`, or set `ANDROID_HOME`.

```powershell
.\gradlew.bat assembleDebug      # APK in build/outputs/apk/debug/
.\gradlew.bat installDebug       # build + install on the connected device
.\gradlew.bat installRelease     # release build, same signature
```

Signing: debug and release both use the release key when `keystore.properties` (gitignored, holds the passwords and `storeFile`, the key is `~/.android/yfpaint-release.jks`) exists, so builds install over each other. Without that file debug falls back to the default debug key and release is unsigned. Never commit the properties file or the key.

There are no tests and no lint setup. To verify a change, install it on the tablet. adb is at `$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe` (not on PATH).

- Before reinstalling, leave the app once (Home) so autosave runs. `adb install` kills the app without saving.
- `INSTALL_FAILED_UPDATE_INCOMPATIBLE` means the installed build was signed with a different key (e.g. built without `keystore.properties`). Uninstalling deletes all gallery pictures in `files/pictures/`. Only a debug build is debuggable, so back them up first with a debug build installed, e.g. `adb exec-out run-as de.yf.paint tar c files/pictures > backup.tar`. `run-as` does not work on the release build.
- The launcher icon is an adaptive vector icon in `src/main/res` (the only resources in the project).

## Project layout

Single-module project: the root `build.gradle.kts` is the app module (no `app/` folder), sources are in `src/main/kotlin/de/yf/paint/`. AGP 9 compiles Kotlin itself, so there is no `kotlin-android` plugin. The UI is built in code in `MainActivity`; there are no XML layouts (the only resources are the launcher icon). It uses the plain `Activity` API (`startActivityForResult`), not AppCompat or Jetpack.

UI strings and the README are German; code comments are English.

## Architecture

**Coordinates.** The document has a fixed size, set at first layout (screen size). `PaintView.docToScreen` / `screenToDoc` map between document and screen. Zoom, pan, rotation and DeX resizing only change this matrix. All stroke points are stored in document coordinates.

**Layers and history.** Each `Layer` is a full-size bitmap. Finished operations are drawn into it once; `onDraw` only composites the bitmaps (`composite()`: paper color, then each visible layer with opacity, blend mode and clipping via `DST_IN` against the group's base layer), plus the live stroke or floating selection in an offscreen layer. History holds operations (`Stroke`, `Clear`, `Transform`, `Structure`), not images. Undo of a drawing op clears the layer, draws the newest still-valid checkpoint (every `CHECKPOINT_EVERY` ops, at most `MAX_CHECKPOINTS` per layer) or else the layer's `base` (pixels it started with: loaded, duplicated or merged), then replays the remaining ops of that layer (`rebuild()`). `Structure` ops cover every change to the layer list (add, delete, duplicate, reorder, merge) and hold the whole list before and after; they draw nothing, and undo just swaps the list back. Layer settings (opacity, blend, name, lock, clip, visibility) are plain fields and not in the history.

**Determinism is the core invariant.** Replay and the wet layer both require that an op renders to identical pixels every time:
- Each `Stroke` has a `seed`. `StrokeRenderer.Cursor` owns the `Random`, and every stamp draws the same five random numbers in the same order, even when culled or when the brush doesn't use them.
- `Brush` and `Curves` are immutable data classes held by each `Stroke`. Editing a brush or the calibration makes new instances, so old strokes replay with the settings they were drawn with.
- Drawing a stroke in pieces through `StrokeRenderer.drawMore` with a `Cursor` must give the same pixels as `draw` at once. Keep this when changing brushes.
- `StrokeRenderer.drawFinished` applies stroke opacity, locked transparency (`SRC_ATOP`) and paper grain (`DST_OUT` with `Tips.grain`) once per stroke via one `saveLayer` over the stroke's bounds, so overlaps inside one stroke do not darken.
- Anything that changes how an op renders must be stored in the op, not read from the layer at render time. Example: `Stroke.lockAlpha` is the layer's lock when the stroke was drawn, so toggling the lock later does not change old strokes on replay.

**Low-latency path (`WetLayer`).** The stroke in progress is drawn into a front-buffered `LowLatencyCanvasView` that lies over `PaintView`. Its state lives only on the render thread; the UI thread hands data over with `view.execute { }`. Each frame it wipes the last predicted tail (pixel-aligned rect) and redraws the real ink inside it, using the same renderer with `limit` and `cull`. On stroke end, `PaintView.push` draws the stroke into the layer and `release()` calls `WetLayer.end`, which moves the overlay off screen (`translationX/Y`, applied in the same frame as PaintView's) instead of clearing it; the buffer is wiped at the next `begin()`. Clearing the front buffer shows at once while the layer lags several frames behind, so the stroke blinked out. This path is only used when `wetExact()` is true (no eraser, no stroke or layer transparency, no grain, no smudge, no symmetry, no filled shape, no blend mode, no locked transparency, no clipping, no visible layer above). Everything else falls back to `invalidate()` and normal drawing.

**Brushes.** `Brush.kt` holds the brush model, the presets (`Brushes.presets`), generated tips (`Tips`), `StrokeRenderer` and `brushPreview`. `spacing == 0` (and no smudge) draws a smooth path of quadratic curves; everything else stamps a tip along the stroke with dynamics from pressure, tilt and speed (`Point.p/tilt/v`, all 0..1) through the stroke's `Curves`. Own brushes are JSON in the `tools` SharedPreferences (`brushes`).

**Tools (`Tools.kt`).** `PaintView.tool` picks what a pen touch does in `Mode.DRAW`. Brush and shapes make `Stroke` ops (shapes via `shapePoints`, constant pressure 1; `Stroke.fill` fills the outline for filled shapes). Gradients make a `Gradient` op, previewed live through `preview`. Fill makes a `Fill` op whose mask (`floodFill`, cropped, grown 1 px) is computed once and stored, because "fill the picture as a whole" reads other layers, which replay must not depend on. Hold-to-shape (`holdToShape`, `recognizeShape`) replaces a stroke's points after the pen rests `SHAPE_HOLD_MS`. Smoothing (`PaintView.smoothing`) moves each new point only part of the way towards the pen and appends the raw end point on pen up.

**Symmetry.** `Symmetry` (type, segments, center) is stored in each `Stroke`. `drawFinished` draws the stroke once per matrix in `Symmetry.matrices`; each copy uses a fresh `Cursor`, so all copies are identical. Smudge strokes get no symmetry.

**Smudge.** A smudge stroke reads its layer's pixels, so it cannot be drawn live in `composite()` or the wet layer. `PaintView` draws it straight into the layer while the pen moves (`direct` cursor), records it on pen up without drawing again (`finishStroke`), and rebuilds the layer if the stroke is cancelled (`release`). `StrokeRenderer.smudge` blends with `getPixels`/`setPixels` and float math, because 8-bit canvas blending drifts to black over hundreds of overlapping stamps.

**Input.** After a stylus has been seen, fingers only navigate (palm rejection). Two fingers pan/zoom/rotate the view, or scale/rotate a floating selection. `trackTap` turns short, unmoved two- and three-finger taps into undo/redo. A finger long press (after a stylus was seen) or the `picking` flag picks a color with `pickAt`, which composites the picture into a 1×1 bitmap. `FLAG_CANCELED` on up discards a stroke the system decided was a palm. Historical (batched) points are used for every move. Pressure is smoothed with `PRESSURE_SMOOTHING`.

**Selection (`Selection.kt`).** The selection is `PaintView.selMask`, a document-size ALPHA_8 mask that is never changed in place (every edit makes a new one, so ops can keep a reference). `Mode.SELECT` draws a new area with `selTool`, combined via `selCombine`, then returns to `Mode.DRAW`. Strokes and gradients store the mask (`Stroke.mask`, `Gradient.mask`); `render()` draws them as plain paint into an offscreen layer, keeps only the masked part, and puts that on the layer with SRC_OVER, SRC_ATOP (lock) or DST_OUT (erase). Fill intersects its flood-fill area with the mask when it is made. Always apply a mask with `Masks.keepInside` (a shader): drawing an ALPHA_8 bitmap directly with DST_IN treats its alpha as coverage on the CPU canvas and leaves unmasked pixels untouched.

**Filters (`Filters.kt`).** `Filters.apply(src, kind, params)` is a pure function returning a new bitmap: ColorMatrix kinds (`FilterKind.matrix`) via a color filter, the rest on pixel arrays (LUTs, 3× box blur on premultiplied channels, rotate-blur-rotate for motion blur, seeded noise). A `Filter` op recomputes it from the layer's current pixels on replay, inside its selection mask. Matrix kinds also work as adjustment layers: `Layer.adjust`, applied in `composite()` by opening one `saveLayer` with the color filter per visible adjustment up front (topmost outermost) and closing it where the adjustment layer sits. Painting on an adjustment layer does nothing.

**Liquify.** `LiquifyWalker` warps the layer bitmap dab by dab (push, bloat, pinch, swirl) with alpha-weighted bilinear sampling. Like smudge it works on pixels directly: live strokes are applied as the pen moves, recorded as a `Liquify` op on pen up, and replayed by walking the same points.

**Layer masks.** `Layer.mask` is itself a `Layer` (full size ARGB, alpha = visibility) that is not in the layer list, so strokes, fills, filters, undo and checkpoints on it work unchanged. `editMask` makes `target()` return the mask instead of the layer. `composite()` applies the mask with DST_IN (and the live stroke into the mask while painting it). Masks are saved as `mask<i>.png`. Adding or deleting a mask and editing an adjustment replace the layer with a new `Layer` object through `restructure` (a `Structure` op), so undo puts the old object back with its own history; the new one gets copied pixels as `base` (`withMask`), only adjustment layers (never painted) share their bitmap.

**Background filters.** `applyFilter` computes `Filters.apply` on a thread and stores it in `Filter.result`, which the first `draw` uses once; replay recomputes on the UI thread. `MainActivity.runFilter` shows a non-cancelable dialog meanwhile, which also keeps input off the layer being read.

**Transform.** `startTransform(kind)` lifts the masked pixels (or the layer's content bounds) into `floating`; a `Placement` says where they go (FREE: matrix, DISTORT: 4 corners via `setPolyToPoly`, WARP: 4×4 `drawBitmapMesh`). `commitSelection()` pushes a `Transform` op (which lifts and redraws again on replay) and moves the selection mask the same way; undo while floating cancels. Most actions (`active =`, `undo`, `export`, `snapshot`, ...) commit floating pixels first.

**Placing pictures.** Text (`textBitmap`, via `Tool.TEXT` → `onText` → dialog in `MainActivity`) and imported images (`decodeImage`, gallery or camera) go through `placeImage`: a new layer whose `base` holds the pixels (a `Structure` op), then `startTransform(FREE, whole = true)`. Text is pixels from then on.

**Guides (`Guides.kt`).** `PaintView.guide` (1/2/3-point perspective or isometric; `pts` = vanishing points or grid origin in document coordinates) is drawn outside the doc clip so points beyond the canvas stay visible. `Mode.GUIDE` lets the pen drag the points. With `snap`, a brush stroke waits until it moved `SNAP_DECIDE_PX` on screen, picks the guide line closest to that direction (`Guide.direction`), then `add()` projects every point onto it. The guide is saved in the project, not in the history. `ColorWheel` (same file) is the color dialog's hue/saturation disc.

**UI.** `MainActivity` builds a scrolling toolbar and a layer panel (`refreshLayers()` / `layerRow()`) over the right edge of the canvas. The panel is rebuilt on every `onChange`/`onEdit` while it is open. Layer actions in `PaintView` work on the active layer, so the panel sets `active` first. The toolbar swatches are the first entries of the palette (`palette`, JSON in the `tools` prefs). The reference picture is an `ImageView` over the canvas, not part of the document; its bitmap is kept in `filesDir/reference.png`.

**Files.** `.yfpaint` is a zip with `project.json` and `layer<i>.png` (bottom first); only pixels are saved, no undo history. Fields added later (`paper`, `guide`, per-layer `lockAlpha` and `clip`) are read with defaults, so older files still open. `readProject` treats the file as untrusted and checks sizes (max 8192 px per side, every layer equal to the image size) before allocating bitmaps. File work runs on background threads; errors are caught as `Throwable` (out of memory included) so the current picture stays unchanged. **Gallery.** Every picture is `filesDir/pictures/<id>.yfpaint` (id = creation time in ms) with a thumbnail `<id>.png`, an optional name in `<id>.name` (plain text, so renaming never rewrites the picture) and timelapse frames in `<id>-frames/`. The open one is `currentId` (prefs key `current`); an old single `files/autosave.yfpaint` is moved into the gallery on first start. Autosave writes the current picture and its thumbnail via temp file and rename, on the single-thread `autosaveQueue` so saves land in order. `saveAutosave` takes the id when it snapshots, so switching pictures (save old, `setCurrent`, `load`) on the UI thread never writes a snapshot to the wrong file; gallery reads also go through the queue so they wait for pending saves. Autosave runs `AUTOSAVE_DELAY_MS` after the last `PaintView.onEdit` (debounced, deferred while a selection floats) and in `onStop`. A new kind of picture change must call `onEdit`. Autosave is blocked until the restore at startup has finished, and an unreadable picture is renamed to `<id>.yfpaint.defekt` (not listed). Brush, color, size and palette are kept in the `tools` SharedPreferences. Backup/restore (`backupGallery`, `restoreGallery`) zip the pictures folder on the save queue; restore treats the ZIP as untrusted (only names matching `BACKUP_NAME`, size cap, temp file + rename) and skips ids that already exist, so it never overwrites.

**Export (`Export.kt`).** `writePsd` writes 8-bit RGB, PackBits (RLE) channels compressed in memory first because the records need their sizes, every layer full canvas, masks baked in, adjustment layers left out, paper as bottom layer "Papier", Unicode names via `luni`. `readPsd` reads raw and PackBits layers (or the merged image if there are none), skips group dividers (`lsct`), checks sizes before allocating. Opening a file detects PSD by its `8BPS` magic. Timelapse: `captureFrame` stores a `preview(FRAME_SIDE)` JPEG `FRAME_DELAY_MS` after each edit; `encodeTimelapse` encodes them to H.264 with `MediaCodec` (YUV via `getInputImage`) and `MediaMuxer`.

## Conventions

- `ponytail:` comments mark deliberate simplifications with a known limit and upgrade path (no tiling, O(n) undo replay, O(n) wet-layer redraw). Read them before changing those areas.
- Calibration knobs are constants tuned by feel on the device: `PRESSURE_SMOOTHING`, `VELOCITY_SMOOTHING` and `VELOCITY_FULL` in `PaintView.kt`. Per-brush feel lives in the brush parameters, the pen curves in the calibration dialog.
- The README lists features, controls and known limits (`Bekannte Grenzen`). Update it when behavior changes.
