# Claude B handoff: home screen, slides viewer, slide-show engine (checkpoint 2026-12-15)

Read first: `CLAUDE.md`, `docs/tracks/OFFICE_COORDINATION.md` (ownership, hot-spot rules, message board), `status/office-b.md` (running log).
Claude B owns: `office-app/.../home/**`, `slides/**`, `lok/EngineB.kt`, `lok/SlideshowNative.kt`, `office-app/src/main/cpp/**`, `tools/slides-tests/**`.
Claude A owns editing/saving and the LibreOffice build; B touches A's files only through the hook lines listed on the board.

## Where everything is

| What | Branch / commit | Status |
|---|---|---|
| Home screen (file browser, recents, search, stars, new Word doc, settings) | in `track/office` | merged; user: "works" |
| Slides viewer v1 (pager, zoom with sharp re-render, thumbnails, overview, notes, Present mode, canvas transitions) | in `track/office` | merged; user: "pretty good actually" |
| Morph (object cut-outs), video/audio playback | in `track/office` (merged 2026-12-13) | user has not reported on these yet |
| Stage 1: native bridge to LibreOffice's slide-show API | in `track/office` (9fe04a5) | VERIFIED on device: "Engine slide data: 30 slides · 28 with a transition · 4 with animations · 3 clips" |
| Stage 2: animation player (timeline engine + layers + click steps) | ONLY on `track/office-b` (e58acec) | built (CI green), first device test done, one bug (below). NOT merged: the user said to merge only once it works |

`track/office` was at 8ce88d5 (A's 0.7.0 font strip) when this was written; merge it into `track/office-b` first (`git merge origin/track/office`; only `docs/tracks/OFFICE_COORDINATION.md` ever conflicts: keep both sides' messages).
APK of the unmerged branch: https://github.com/i-am-sleepy/Dokinote/releases/download/nightly-track-office-b/Dokinote-office-dev.apk

## The key finding (why there is no engine rebuild)
The engine in the APK (LibreOffice 26.2.7.3, TDF viewer libs) already contains Collabora's slide-show backend:
`getPresentationInfo()` (JSON: per slide hash/hidden/notes/transition type+subtype+direction+duration/next-slide duration/videos/`animations` SMIL tree), `createSlideRenderer()` + `renderNextSlideLayer()` (slide as layers: background, master, static content merged, and one full-size transparent bitmap per animated object or paragraph, each with JSON `type:"animated"`, `content.hash`, `content.initVisible`, `bounds` in twips).
The Java binding does not expose them; `office-app/src/main/cpp/slideshow_jni.cpp` calls them through the C API (headers vendored from tag `libreoffice-26.2.7.3`, MPL-2.0), loaded in the `:lok` process. Messages 40..46 (`lok/EngineB.kt`). Layer contract: `done=true` on the call that produces no layer; the pixels are in the shared 8 MB big buffer and must be copied out before any other engine request (hence `SlideRenderer.runExclusive`).
Source reading: `https://raw.githubusercontent.com/LibreOffice/core/libreoffice-26.2.7.3/<path>`; code search `api.github.com/search/code?q=...+repo:LibreOffice/core`. Useful files: `sd/source/ui/unoidl/unomodel.cxx` (getPresentationInfo, `AnimationsExporter` = the JSON format, lines ~560-1450), `sd/source/ui/tools/SlideshowLayerRenderer.cxx`, `include/animations/animationnodehelper.hxx` (target encoding "hash" / paragraph), `xmloff/source/draw/animationexport.cxx`.

## Architecture of `slides/`
`SlideUi` (controller, replaces DocView for presentations via two hook lines in `ViewerActivity`) -> `SlideView` (canvas: pager, zoom, Present mode, taps/keys) + `SlideChrome.kt` (Compose bars, filmstrip, overview, notes) + `SlideRenderer` (one engine request at a time, caches) + `SlideLayers.kt` (layer loader, `LayerSet`, `SlideAnim`) + `anim/` (plain Kotlin: `MiniJson`, `AnimTree`, `AnimExpr`, `AnimPlayer`) + `PptxMeta` (reads the .pptx itself: titles, notes, hidden, objects, morph, media paths) + `MorphPlanner`/`SlideMorph` + `SlideMedia` + `SlideTransitions` (canvas transitions) + `LoInfo` (engine JSON -> meta, used for .ppt/.odp).
Tests (plain JVM, `tools/slides-tests/README.md`): PptxMeta, SlideGeometry, Morph planner, AnimPlayer (32 checks).

## OPEN BUG (first thing to fix): fly-in animations pop in without moving
**Update 2026-12-18: cause found** (layer loader read `bounds` from the wrong place, so no object was ever animated; see the last section of `status/office-b.md`). The hypotheses below were wrong. Fix is in, awaiting a phone test; a temporary "Copy log" recorder is still in the show's long-press bar.
User screenshots (slide with a forest photo, Bengali title, Tom & Jerry picture that should fly in from below): before the tap the slide correctly shows WITHOUT Tom & Jerry (layers + initial visibility work); after a tap they are simply there, no motion; "after some tapping goes to next slide".
So: layer loading, initVisible, set-visibility and click steps work; the MOVEMENT (animate x / y) is not applied. Hypotheses, in order:
1. The attribute names or value strings in the real JSON differ from my assumptions. `AnimPlayer.animate()` only knows `x, y, width, height, rotate, skewx, skewy, *opacity, *visibility`. The exporter writes ODF tokens via `constAttributeNameToXMLEnum` (`unomodel.cxx` ~558) and values via `convertValue` (~1215); PowerPoint fly-in values come from the pptx import as formulas like `1+height/2;y` or `#ppt_y` (check what exactly arrives: `AnimExpr` accepts x,y,width,height,pi and strips `#`/`ppt_`).
2. The movement is an `AnimateMotion` or `AnimateTransform(translate)` with units that differ from "fractions of the slide".
3. `dur` / `begin` formats (e.g. "0.5s" vs other) so the leaf is skipped; or `fill` handling.
4. Semantics: x / y as object CENTRE (assumed) vs top-left.
FIRST ACTION in the new chat: add a diagnostic, not a guess. E.g. a "Copy animation data" button in the slide Info sheet or a long-press in Present mode that puts `lo.slides[i].raw.optJSONObject("animations")` plus the layer list (hash, bounds, initVisible) on the clipboard / share sheet; ask the user to send it for the Tom & Jerry slide; then replay it in `tools/slides-tests` (JVM) until `AnimPlayer` moves the object, then fix and re-test on device.

## Known v1 limits of the animation player
Transition INTO an animated slide uses the complete picture, then the slide goes blank ~0.2-0.5 s until its layers arrive; no animations when zoomed or outside Present mode; colour animations (`animatecolor`), click-on-shape sequences (`InteractiveSequence` / `triggers`), word/letter builds are not played; the Wipe sub-type strings and the pixel format/alpha of layers are unverified (animations that fade/wipe may look off).

## Roadmap (agreed with the user: "full functionality, as good as PowerPoint on PC")
1. Fix the bug above, then verify the rest of the player on the 4 animated slides of the user's 30-slide WPS deck (Bengali text, SutonnyOMJ font; 26 morph + 56 transitions + 6 animations + 3 clips by A's compatibility scan).
2. Prefetch the next slide's layers so the transition into an animated slide shows its FIRST state (build the initial composite from the layers), removing the blank moment.
3. GPU transitions: LibreOffice's own ~50 OpenGL transitions (type/subtype/direction/duration are in the presentation info, `slideshow/opengl` shaders) in a GLSurfaceView, replacing the canvas ones; keep my Morph (LibreOffice has none).
4. Engine media: `videos` in the presentation info carry temporary URLs (no zip copy needed).
5. Colour animations, interactive sequences, word/letter builds; animations also on the viewer's normal slide (not only Present mode) if the user wants.
6. Ask the user whether to merge Stage 2 into `track/office` after a successful device test. Also ask before any new visible design.

## Practical notes
- The user supplies a GitHub token per chat (used only via `git -c http.extraHeader=...`; never write it into files). The user is on a phone: short answers, one question at most, tappable options when asking.
- Clone `track/office-b`, work, `git push origin track/office-b`, then `bash tools/ci_wait.sh track/office-b` (blocks ~3 min). Builds only through CI; the Android parts cannot be compiled in the sandbox. Maven Central sometimes returns HTTP 429: re-run with an empty commit.
- JVM tests: download kotlinc 2.2.20 (github.com/JetBrains/kotlin/releases) IN THE FOREGROUND (background processes are killed when a command returns); python-pptx and PIL are available for test decks (`tools/slides-tests/gen.py`, `gen2.py`, `morph_proto.py`).
- Compile pitfalls hit: `when` over `SlideTransition.Kind` must be exhaustive; `SlideView` already has `anim` (the swipe animator): the show animation state is `slideAnim`.
- Never reuse an EngProto id outside 40..69 (A uses 11..39). Hooks in A's files are marked `office-b` (ViewerActivity x2, LokEngineService x1, EngineClient x2, Document.getHandle, build.gradle.kts externalNativeBuild).
