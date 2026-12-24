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
| Stage 2: animation player (timeline engine + layers + click steps) | MERGED into `track/office` 2026-12-24 (410718a, CI green) | fly-in animations work on the user's phone (confirmed 2026-12-18); everything added since (transitions, media cues, preloading) is untested on a phone |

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

## FIXED 2026-12-18 (confirmed on the phone): fly-in animations popped in without moving
Cause: the layer loader read an animated layer's rectangle from the top level of the engine's layer message, but the engine sends it in `content.bounds`. Nothing was recognised as animated, everything was merged into the background and there was nothing left to move (taps still counted steps). Fix: `slides/anim/LayerMessage.kt` (test with a real engine message: `tools/slides-tests/LayerMessageTest.kt`). The temporary "Copy log" recorder is removed. Lesson: replay REAL engine messages end to end (`tools/slides-tests/engine_probe.cpp` gives them on a desktop); comparing only ids and the timeline missed this.

## Known limits of the animation player
No animations when zoomed or outside Present mode; colour animations (`animatecolor`), click-on-shape sequences (`InteractiveSequence` / `triggers`) and word/letter builds are not played; the transition into an animated slide shows its first state only if the layers were fetched in time (neighbours are prefetched, both directions); wipes use the engine names (`BarWipe` + `LeftToRight`/`TopToBottom`, `reverse`) and are tested on the JVM but not seen on a phone. Layers are asked for at the picture width of the moment and refetched (same step kept) when the show turns the phone sideways; an answer for an old width is dropped (`SlideAnim.reqW`).

## Roadmap (agreed with the user: "full functionality, as good as PowerPoint on PC")
1. (done: fly-ins work on the phone) Verify the rest of the player on the 4 animated slides of the user's 30-slide WPS deck (Bengali text, SutonnyOMJ font; 26 morph + 56 transitions + 6 animations + 3 clips by A's compatibility scan).
2. DONE 2026-12-21 (untested on a phone): the next animated slide's layers are fetched ahead (`SlideUi.prefetchAnimation`, `SlideLayerLoader` now queues requests) and the transition into it draws its before-first-click picture (`SlideView.entryPicture`). Not done: the same for a slide entered by tapping back, or when the layers are not ready in time (then it still goes blank briefly).
3. Transitions, DONE 2026-12-21 in canvas code instead of GPU shaders (untested on a phone): `TransitionGeometry.kt` (plain Kotlin, checked on a JVM with a contact sheet) has the shapes (blinds, checker, comb, random bars, circle, diamond, plus, wedge, wheel, dissolve, strips, honeycomb, glitter) and perspective scenes (flip, switch, doors, window, cube/prism, ferris, gallery, conveyor, newsflash/vortex, fly-through/warp, flash); `SlideTransitions.kt` draws them. They imitate PowerPoint, not LibreOffice's shaders. Still a plain fade: orbit, ripple's rings, vortex/shred/honeycomb details are approximations. For a .odp / .ppt (no `PptxMeta`) transitions still come from `LoInfo` and only the old kinds are drawn. A GPU version would only matter for smoothness.
4. Media, partly DONE 2026-12-21 (untested on a phone): `PptxMeta` reads the animation timeline's "play" calls and the media nodes (`MediaCue`: auto, loop, volume/mute, trimmed start and end); in a show a clip set to start by itself starts when its slide appears (also after turning the phone), without a play button; `SlideMedia` follows loop/volume/trim. Not done: a clip that waits for a click in the timeline (it still plays by tapping its button), several clips at once (video + background music: only the first auto clip plays), audio that plays across slides, web-linked videos, fullscreen, fade in/out, bookmarks. The engine exports no media commands (`unomodel.cxx`: "Command Node not supported"), so cues come from the pptx, not from the engine's `videos`.
5. Colour animations, interactive sequences, word/letter builds; animations also on the viewer's normal slide (not only Present mode) if the user wants.
6. (done 2026-12-24: merged into `track/office`; B merges again only after a green CI run and after merging `track/office` back first.) Ask before any new visible design.

## Practical notes
- The user supplies a GitHub token per chat (used only via `git -c http.extraHeader=...`; never write it into files). The user is on a phone: short answers, one question at most, tappable options when asking.
- Clone `track/office-b`, work, `git push origin track/office-b`, then `bash tools/ci_wait.sh track/office-b` (blocks ~3 min). Builds only through CI; the Android parts cannot be compiled in the sandbox. Maven Central sometimes returns HTTP 429: re-run with an empty commit.
- JVM tests: download kotlinc 2.2.20 (github.com/JetBrains/kotlin/releases) IN THE FOREGROUND (background processes are killed when a command returns); python-pptx and PIL are available for test decks (`tools/slides-tests/gen.py`, `gen2.py`, `morph_proto.py`).
- Compile pitfalls hit: `when` over `SlideTransition.Kind` must be exhaustive; `SlideView` already has `anim` (the swipe animator): the show animation state is `slideAnim`.
- Never reuse an EngProto id outside 40..69 (A uses 11..39). Hooks in A's files are marked `office-b` (ViewerActivity x2, LokEngineService x1, EngineClient x2, Document.getHandle, build.gradle.kts externalNativeBuild).
