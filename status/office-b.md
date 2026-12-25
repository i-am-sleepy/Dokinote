# Status: Claude B (office track, viewer / app shell)

Coordination rules: `docs/tracks/OFFICE_COORDINATION.md`. Claude A's log: `status/office.md`.

## 2026-12-12: home screen 0.1.0 (branch `track/office-b`, not merged into `track/office` yet)
Task from the user: a fast, feature-rich home / file browser like a PC office suite; the old spike page hidden or removed.
Decisions by the user: one page like the PDF app (search, Continue row, folders, list/grid) + type chips; list Word, Slides, Sheets and PDF (what the app cannot open goes to another app); New button creates a blank Word document.
My decision (user's rule "useless -> remove, else hide"): the spike page is still how we measure speed, so it is kept and moved to Settings > Developer tools. `MainActivity.kt` is unchanged.

Built (all new files in `home/`): `HomeActivity` (launcher), `HomeModel`, `data/` (file index with saved list shown at once + background scan, recents, stars, previews, file actions, blank .docx writer), `ui/` (theme + icons copied from the PDF app, home, folder browser, file menu, settings), `CoverCapture` (saves the first page the viewer paints as the preview).
Previews: picture inside the file (Word/PowerPoint/Excel/OpenDocument), first PDF page (PdfRenderer), else the first page captured when the document is opened.

NOT verified on a device yet (no Android SDK here, CI only). Not built yet: multi-select, move/copy to folder, recycle bin, home-screen widgets, slide/sheet thumbnails for old binary formats (.doc/.ppt/.xls/.rtf show a type tile until opened once).

## Shared files touched (additive, announced on the board)
AndroidManifest.xml, office-app/build.gradle.kts (office-b dependency block), res/xml/file_paths.xml (new), docs/THIRD_PARTY.md, CLAUDE.md, `ViewerActivity.onOpened` (one line).

## Next
CI result, fix compile errors, then merge into `track/office` and hand the APK to the user. Then the next task from the user.

## 2026-12-13: slides (presentation viewer), branch `track/office-b`
Task from the user: nail the pptx view mode, as complete as possible. The home screen is merged into `track/office` (user: "merge now"; the not-built extras are not wanted).
New package `slides/`: `SlideView` (finger-following pager, pinch / double-tap zoom with sharp re-render of the zoomed part, slide-show mode with tap / keys / clicker keys, the file's own transitions: fade, push, wipe, cover, pull, split, zoom, others as fade), `SlideRenderer` (one engine request at a time, priority: this slide, sharp zoom detail, next/previous, previews), `SlideUi` + `SlideChrome.kt` (top bar, thumbnail strip, all-slides grid, speaker notes, full screen with landscape lock, hidden slides skipped in a show), `PptxMeta` (titles, notes, hidden, transitions, auto-advance from the file), `SlideGeometry`, `SlideTransitions`.
JVM tests (kotlinc here): PptxMeta 21 checks and SlideGeometry 22 checks pass against a generated 7-slide deck (see tools/slides-tests/). Android parts compile only in CI and are NOT yet verified on a device.
Shared files touched: `ViewerActivity` (two hook lines, see the board), `home/CoverCapture` + `home/ui/Common` (own files), `docs/THIRD_PARTY.md`.
Not supported on purpose: object animations and Morph (shown as a plain change; the compatibility dialog already says so), embedded video (poster only), .ppt/.odp metadata (no notes/titles/transitions for old binary formats), pictures cached between opens.

## 2026-12-13 (later): morph, video, audio (user: "focus on morph / videos / animations, whatever you want")
- Slides merged into `track/office` (user: "pretty good actually"); then built on `track/office-b`.
- Morph: `PptxMeta` now reads each slide's positioned objects (`ShapeBox`: name, kind, position as fractions, picture file / text as match key, media path); `MorphPlanner` pairs objects the way PowerPoint does (same content, or the same name starting with `!!`; see 2026-12-26) and skips unchanged, rotated, full-slide and media objects; `MorphScene` cuts the objects out of the two slide pictures (background removed by comparing with the other slide), cleans both slides of them and glides the cut-outs while cross-fading. Falls back to a slow fade when nothing matches. Prototype frames: tools/slides-tests/morph_proto.py.
- Video / audio: a play button over each embedded clip (tap to play / pause); the clip is copied from the file to the cache, videos play in a VideoView laid over the slide, audio in MediaPlayer. Stops on slide change, zoom, rotation, leaving. Web-linked videos stay pictures (no internet permission).
- Animations (fly-in, appear, emphasis): NOT done, on purpose. The engine paints a slide only in its final state, so a slide "before" an object appears cannot be shown, and objects cannot be painted one by one. The slide is shown complete.
- Tests: PptxMeta (deck 1: 21 checks, deck 2: 16 checks) and SlideGeometry (22) pass here. Android parts are compiled by CI only and are NOT verified on a device.

## 2026-12-13 (later still): the engine already has a full slide-show; bridge added (user: "full functionality, port it properly")
Finding (read from the LibreOffice source at the exact tag in use, libreoffice-26.2.7.3): the engine we already ship contains Collabora's slide-show backend: `getPresentationInfo()` (slides, notes, transitions with type/subtype/direction/duration, auto-advance, media, and the animation timeline as JSON), `createSlideRenderer()` + `renderNextSlideLayer()` (a slide painted as background + master + one bitmap per animated object / paragraph, with JSON per layer). The Java binding just does not expose them, and NO engine rebuild is needed.
Stage 1 (done here): `office-app/src/main/cpp/slideshow_jni.cpp` (+ vendored LOK headers of the same tag) calls those functions through the engine's C API; `lok/SlideshowNative.kt`, `lok/EngineB.kt` (messages 40..46); hooks: `Document.getHandle()`, one `in 40..69` branch in `LokEngineService`, `extraHandler`/`sendExtra` + one early-return in `EngineClient.onReply`, `externalNativeBuild` in `office-app/build.gradle.kts`. `slides/LoInfo.kt` parses the info; .ppt/.odp now get notes, hidden flags, transitions from it; every deck shows a 7 s line "Engine slide data: N slides ...".
Next stages: (2) animation timeline player (SMIL: entrance/emphasis/exit/motion path, click/with/after sequencing, text builds) on the engine's layers, (3) OpenGL ES transitions (LibreOffice's own ~50 shader transitions) replacing the canvas ones, (4) engine media (temp URLs) instead of copying from the zip.

## 2026-12-14: Stage 1 verified on the user's phone; Stage 2 core done
- User confirmed the bridge on device: "Engine slide data: 30 slides · 28 with a transition · 4 with animations · 3 clips". Merged into `track/office` (9fe04a5).
- Stage 2 core (`slides/anim/`, plain Kotlin, 32 checks pass on a desktop): `MiniJson`, `AnimTree` (the engine's SMIL JSON: par/seq/iterate/set/animate/animateMotion/animateTransform/transitionFilter, begin/dur/fill/repeat/autoreverse/accelerate/decelerate/keyTimes), `AnimExpr` (formulas like "0-width/2"), `AnimPlayer` (click steps from the main sequence, with-previous / after-previous groups, held states of earlier steps, text builds by paragraph, motion paths, scale/rotate/skew transforms, fade/wipe filter state, easing).
- Not done in the core: colour animations, interactive (click-on-shape) sequences, iteration by word/letter.
- NEXT (integration, not yet written): fetch layers through the bridge (SS_BEGIN / SS_NEXT: each layer is a full-size picture, animated ones carry `content.hash`, `initVisible` and twip `bounds`), build `Box`/initVisible maps from them, draw layers with the player's state (visibility, offset, scale, rotation, opacity, fade/wipe clip) in `SlideView` during a show, tap = next click step, automatic first step, then GL transitions. Open question to verify on a device: x / y in the engine's formulas are treated as the object's CENTRE in slide fractions.

## 2026-12-14 (later): Stage 2 integration written (animations play in Present mode)
`slides/SlideLayers.kt` (loader: SS_BEGIN / SS_NEXT* / SS_CLEANUP through the bridge; static layers merged into one picture, animated objects cropped to their bounds; the renderer is held back meanwhile because both use the engine's one shared buffer), `SlideAnim`, `SlideView` (in a show: slides with animations are drawn from layers with the player's state; a tap / key plays the next click step or finishes the running one; backwards steps; auto-start of an "after previous" first effect; going back to a slide shows its end state), `EngineB` clears the buffer before each layer.
Known v1 limits: the transition INTO an animated slide still uses the complete picture, then the slide shows blank until its layers arrive (~0.2-0.5 s) and appears in its first state; no animations when zoomed or outside Present mode; colour animations, click-on-shape triggers and word/letter builds are not played.
UNVERIFIED on a device: layer pixel format/alpha, the unit of x/y in the engine's formulas (assumed: object centre as a fraction of the slide), the wipe/filter sub-type strings.

## 2026-12-15: CHECKPOINT (user: "will start later in a new chat")
Full handoff: `docs/tracks/OFFICE_B_HANDOFF.md`. Stage 2 (animation player) is on `track/office-b` only (e58acec). First device test: layers and initial state work (Tom & Jerry hidden before the tap, visible after), but fly-in MOVEMENT is not applied. First task next time: add an "animation data" diagnostic and fix against real JSON.

## 2026-12-17: fly-in bug ("appears already placed, no animation plays")
Merged `track/office` (0.7.1) into `track/office-b` first.
Verified on a desktop (LibreOffice 26.2.5.2 from Ubuntu backports, `tools/slides-tests/engine_probe.cpp`): for PowerPoint-style fly-ins (single, after-previous, by paragraph, GIF) the timeline JSON, the layer ids and `AnimPlayer` all agree and Y moves from below the slide. So hypotheses 1-4 of the handoff do NOT reproduce; the x/y = object centre assumption holds. Cause still unknown: the user's WPS slide differs, or something on the device.
Added: TEMPORARY recorder (`anim/AnimTrace.kt`): long-press in a show -> "Copy log" puts the engine timeline, layers, taps, steps and drawn frames on the clipboard. Remove it once the bug is fixed.
Fixed (found on the way, untested on the phone): wipes were drawn as fades (engine says "BarWipe" + "LeftToRight"/"TopToBottom", not "Wipe"/"FromLeft"); auto-advance could cut a running animation step short.
Noticed, not changed (read from code, unverified): layers are rendered at the size the view has when the show starts, so entering from portrait gives soft animated slides after the rotation.
Next: read the user's log (or their .pptx through the probe), fix, then remove the recorder.

## 2026-12-18: fly-in bug, CAUSE FOUND (fix untested on the phone)
The phone test of the 12-17 build still showed only the finished slide while taps counted steps. Cause: `SlideLayerLoader.takeLayer` read an animated layer's rectangle from the top level of the engine's layer message, but the engine sends it inside `content` (`content.bounds`, next to `content.hash` / `content.initVisible`). With no rectangle every animated object was merged into the background picture, so there was nothing left to move. The 12-17 desktop check missed it because it compared ids and the timeline, not this message.
Fixed: `anim/LayerMessage.kt` parses the message (test: `tools/slides-tests/LayerMessageTest.kt`, uses a real message). Also, still objects lying above an animated one (drawn later in z-order) are now kept as their own layers ("still0", ...) instead of being painted into the background, so a fly-in no longer ends up behind text that belongs above it.

## 2026-12-18 (later): CONFIRMED on the phone ("Okay works!")
Fly-in animations now move. Removed the temporary recorder (`anim/AnimTrace.kt`, the "Copy log" button and all hooks); the wipe and auto-advance fixes stay. Still unseen on a phone: wipes, auto-advance during a running step, still objects stacked above animated ones.
Next (user asked: make transitions, videos etc. show natively): see the roadmap in `docs/tracks/OFFICE_B_HANDOFF.md`.


## 2026-12-21: transitions, media, preloading (CI builds only; none seen on a phone yet)
- Transitions: PowerPoint's other effects are drawn instead of a fade (`slides/TransitionGeometry.kt` + `SlideTransitions.kt`, parsed in `PptxMeta.effect`). 2010+ effects win over their fade fallback when we can draw them; pan = push, reveal = pull, shred = vertical random bars. Tests: `TransitionGeometryTest.kt` (areas, faces, contact sheet), `PptxMetaTest.kt` (14-slide deck).
- Media: `PptxMeta` reads `MediaCue` from the timeline; `SlideMedia` follows loop/volume/trim; `SlideView.startAutoMedia` starts automatic clips in a show (slide appears, show starts, phone turned). Test: `MorphTest.kt` + `gen2.py` slides 4 and 5.
- Preloading: `SlideLayerLoader` queues (fixes a latent bug: a second request could replace a waiting first one); `SlideUi.prefetchAnimation/preloaded/dropPrefetch`; `SlideView.entryPicture/prefetchNext`.
- To check on the phone: each new transition (esp. flip, doors, cube, wheel, dissolve) looks right and runs smoothly; a video set to "start automatically" starts by itself, loops/trims as in PowerPoint; entering an animated slide shows it before its first click with no blank moment; wipes and auto-advance (from 12-17).
- Merged into `track/office` 2026-12-24 at the user's request (see the next entry).

## 2026-12-24: merged into track/office; stage 3 started
- User said "Merge and start working on next stage". Merged `track/office` (A's 0.8.1) into `track/office-b` (clean), CI green (b7e0a33, then 410718a with a board note for A), then fast-forwarded `track/office` to 410718a. Board note for Claude A in `docs/tracks/OFFICE_COORDINATION.md`.
- Stage 3 so far (CI pending when written): (1) the layers of an animated slide were fetched at the size the view had when the show started (portrait), then stretched and soft after the show turned the phone landscape. Now `SlideView.onSizeChanged` refetches them at the new size and resumes the same step; an answer for an old width is dropped (`SlideAnim.reqW`). (2) Prefetch now holds both neighbours (`SlideUi.pres`, `keepPrefetch`), so going back into an animated slide does not wait either.


## 2026-12-25: desktop animation parity (CI only, nothing seen on a phone)
- User: "Work on adding different animation and gradual text builds" / "Bring everything from pc version already". Built a deck with every effect family (`tools/slides-tests/gen3.py`), ran it through desktop LibreOffice (`engine_probe`) and fixed the player until it matched the engine's export.
- New: text builds by word and letter (the engine paints one picture per paragraph, so `TextPieces` cuts it into words/letters from its ink), colour animations (fill, font colour, rgb/hsl), opacity and bold sets, spin / grow-shrink / teeter ("by" is relative to the neutral value now; grow by 0.5 was drawn as 0 to 0.5 before), interactive sequences (tap the trigger shape), object entrance/exit shapes (blinds, checkerboard, circle, diamond, box, plus, wedge, wheel, strips, split, random bars, dissolve, peek) reusing the transition masks.
- Bug fixed on the way: nodes under an `Iterate` carry no target of their own (the engine writes it on the iterate), so word/letter builds never showed their text.
- Engine quirk found: `iterateInterval` is exported as `""` whenever it is not 0 (cleared string buffer in `unomodel.cxx`). We read the gap from the pptx. If A ever patches `unomodel.cxx`, fix that line (`sTmp.makeStringAndClear()` should be the buffer) and the .odp/.ppt case gets exact gaps too.
- To check on the phone: by-word / by-letter builds look right; a fill / font colour change; tapping a button that reveals something (trigger); circle / diamond / blinds entrances; nothing regressed for plain fly-ins.

## 2026-12-26: morph matched unrelated pictures (fixed; CI + phone pending)
- User screenshots of a morph between two duplicated slides showed chopped text edges, a ghost man and pictures turning into each other. Cause: `MorphPlanner` paired any two objects with the same name, but duplicated slides keep default names ("Picture 4"), so unrelated pictures were cut out and glided / dissolved into each other (reproduced with a numpy copy of `MorphScene`, same artefacts). PowerPoint forces a match only for names starting with `!!`.
- Now: pair = same picture / same text, or same `!!` name (any content); a plain shared name only pairs text objects of similar shape (aspect within 1.4x); a pair whose old place is covered by another pair's new place is dropped (that place cannot be cleaned from the other slide). No pair left = the slow fade, as before.
- Still approximate: an object that moves only a little keeps a faint double image (its old place is not cleaned when old and new places overlap); text is stretched to the new box, so a text pair with a very different box looks distorted (hence the shape check).
