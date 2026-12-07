# Status: track/office

> **CHECKPOINT 2026-12-05 (engine built from source and published; own-engine app untested on phone):** start a new chat from `docs/tracks/OFFICE_HANDOFF.md` (read order, repo/CI map, open problems, next steps).
Updated: 2026-11-28 (A/B on phone confirms CRC cause; 0.0.6 adds zip preflight repair, cold-start/watchdog fixes)

## Done (code written, NOT yet compiled by CI, NOT run on the phone)
- `office-app` is now the P0 spike app (versionName 0.0.2-office-p0-spike):
  - Engine = the pinned TDF LibreOffice Viewer 26.2.7.3 (versionCode 135) libs + assets. `tools/fetch_lok_apk.sh` (run by CI, pinned by sha256 in `office-app/lok-apk.lock`) unpacks `lib/arm64-v8a/*.so` and `assets/` into `office-app/src/main/{jniLibs,assets}` (git-ignored; the main .so is 196 MB).
  - `org.libreoffice.kit.*` Java bindings copied from tag libreoffice-26.2.7.3 (same package, so the JNI symbols bind); only `LibreOfficeKit.init` changed (Context instead of Activity, marked in the file).
  - Engine runs in service `:lok` (`lok/LokBenchService`), all LOK calls on one worker thread. UI process never loads LOK. Protocol: Messenger (`lok/LokProtocol`).
  - `lok/LokBench`: cold start, per-document load/first screen/256 px tile latency (p50/p90) at fit-width and 2x zoom, mid/end-of-document jump, slide sweep for presentations (twice), PDF and docx/pptx export time+size, `.uno:Web` reflow probe (R1), PSS at several points, close time, LOK callback counts, PNG of the first screen (print and web layout, slide 1).
  - Crash safety: progress journalled to disk; if the native code kills `:lok`, the UI restarts it, records "CRASH at step X" for that document and continues.
  - Report: in-app text (Copy / Share) from `ReportBuilder`.
- Test corpus: 18 docx + 7 pptx from Apache POI / LibreOffice test data (`office-app/testdata/manifest.tsv`, `tools/fetch_samples.py`). They are fixtures, not typical user files.
- Shared files touched (additive): `.github/workflows/android.yml` (fetch step + `tee -a`), `.gitignore`, `docs/THIRD_PARTY.md` (new).

## First phone report (vivo V2434, Android 16, 4 KB pages, 720x1608, 7.6 GB RAM)
- 27 documents imported, but the report had no engine start and no results: either the benchmark was not started yet or the `:lok` process died before logging (native crash in init). The 0.0.2 report could not tell which, so 0.0.3 adds app log, init step/inprogress markers, Android's process-exit records (with tombstone strings for native crashes) and own-uid logcat to the report.
- User's own test file `All_anatomy_written_questions.docx` (5 MB, 2608 paragraphs, two scanned-page PNGs 2550x3346 and 2484x3264, Google-Docs-style fonts): both stored PNG entries have CRC-32 = 0 in the zip (data-descriptor flag, PNG data itself is valid). Word accepts such files; LibreOffice's zip reader may not. A/B pair prepared (original vs same content with correct CRCs) to see whether LOK loads the original. If it fails, a tolerant zip pre-repair step is a product feature.

## Root cause of the first crash (found with 0.0.3 diagnostics)
- `LibreOfficeKit.initializeNative` aborted with an uncaught `com::sun::star::uno::DeploymentException` (SIGABRT in `libreofficekit_hook`). Cause: `assets/program/unorc` sets `UNO_TYPES=file://$APP_DATA_DIR/program/{udkapi,offapi,oovbaapi}.rdb`, and those files only exist in `assets/unpack/`. The TDF Viewer copies `assets/unpack/**` into the app data dir before starting LOK (`LibreOfficeMainActivity.updatePreferences` -> `copyFromAssets(assets, "unpack", dataDir)`); our spike skipped that. 0.0.4 does the same in `LokBench.unpackAssets` (once per app version, timed). Lesson: the Viewer's own init is more than `LibreOfficeKit.init`.
- Verified on the phone (screenshot): 0.0.4 gets past init (libload 154 ms, init total 1584 ms, first_ever=true).
- Then the first document (`All_anatomy_written_questions.docx`, the user's file with CRC-32 = 0 PNG entries, alphabetical first) ran for minutes with no result: unknown whether `documentLoad`, layout or a tile call. 0.0.5: UI-side watchdog kills the `:lok` process when one step exceeds 120 s, records status HANG with the step name, and continues; live "now: doc | step | seconds" line; Refresh report works while busy.

## P0 results, first full run (vivo V2434, SD-class 8 cores, 7.6 GB RAM, Android 16, 720x1608; engine-only times, no UI/IPC/scroll; user's eyes confirmed only MRCP.docx)
- Engine start: libs+init 0.8 s warm process (1.6 s the very first time), plus 0.2 s one-off unpack of 38 files / 11 MB; 103 MB PSS idle. Cold-start end-to-end test (button 3) NOT run yet.
- 26/27 documents OK, no engine crash in the run. Writer: documentLoad 0.08-0.8 s typical (MRCP 10 pages/3 MB: 1.3 s + first screen 94 ms; 62 pages: 2.3 s + initRender 0.9 s; 178 pages: 16.8 s). Layout is done at load: jumping to the end tile afterwards cost 1-26 ms and the document height never changed.
- 256 px tile paint: p50 0.4-7 ms, p90 <= 21 ms, one screen (21 tiles) 10-260 ms; single first-screen paint 6-300 ms (heaviest: image/chart docs).
- Impress: load 1-11 s (themes.pptx 11.3 s for 10 slides, 28 slides 10.3 s, 48 slides 6.7 s, 23 slides 2.5 s); per-slide paint p50 13-73 ms, worst 1.1 s; revisit sweep roughly 2-6x faster; PDF export of the 48-slide deck 30.9 s, others 0.3-2.3 s; pptx re-save 0.5-4.9 s.
- Memory (PSS): docx 180-330 MB loaded, pptx 200-535 MB; after closing a doc 250-450 MB stays in the process (supports killing :lok when idle). Not separated from accumulation across 26 documents in one process.
- Export round trips produce files of plausible size (docx 6 KB-1.5 MB); validity in Word NOT checked.
- R1 reflow probe: `.uno:Web` via postUnoCommand changed the document size in 0/19 Writer files (only +-1..18 twips on two). No reflow this way; command acceptance itself unverified.
- Anatomy docx (CRC-32 = 0 on stored PNG entries): desktop LibreOffice 24.2.7.2 in the sandbox rejects the original in 0.6 s ("source file could not be loaded") and converts the CRC-fixed copy to PDF in 2.6 s. On the phone the original blocked `documentLoad` for minutes (no error): hypothesis = LOK waits on a "repair?" interaction nobody can answer. Needs: preflight zip check/repair before handing files to LOK (Word opens such files). A/B run on the phone (0.0.5): CRC-fixed copy loads in 2.9 s (initRender 6 ms, first screen 591 ms) and renders fine by eye; the original blocks `documentLoad` for >120 s (watchdog kill) -> CRC cause confirmed, hang (not an error) is the engine's behaviour on this file. The fixed copy then stalled in `export-pdf` for >120 s (desktop LO converts it in 2.6 s; cause unknown: image re-encode? page count unknown). 0.0.6: `ZipPreflight` re-writes zips with bad CRC before load; save-as docx/pptx is now measured before PDF; exports get a 240 s limit.
- Cold-start test hung in 0.0.5: it picked the alphabetically first .docx = the hanging original, and the watchdog only covered the benchmark. 0.0.6: median-size .docx among known-good docs, watchdog covers cold mode, import is additive (+ "Clear documents" button).

## P0 results, second run (0.0.6, same phone)
- Zip preflight works: the anatomy ORIGINAL (2 stored PNG entries with CRC-32 = 0) is repaired in 92 ms and then loads in 2.2 s (hung before); the CRC-fixed copy needs no repair (check costs 25 ms for 5 MB) and loads in 2.8 s. 59 pages, first screen 0.6-0.7 s, tiles p50 ~12 ms (image-heavy), docx save 0.85-0.9 s, PSS 200-260 MB loaded, 165 MB after close. Rendering looked fine by eye (user).
- PDF export of that doc took 175-176 s on the phone (desktop LibreOffice 24.2 converted the whole file, load included, in 2.6 s). Other documents exported in 0.03-3.3 s (48-slide pptx 31 s). Hypothesis (untested): per-page re-encoding of two ~8 MP scanned-page images. Needs a background/cancellable export in the product and possibly image downscaling.
- Cold start test (3 runs, median-size docx = 234 KB): engine init 0.66-0.70 s, documentLoad 0.51-0.65 s, first screen 87-147 ms; service -> first screen 1.37-1.61 s; UI-side bind -> first screen 1.53-1.78 s (engine only; nothing drawn on screen). PSS ~155 MB. Engine init was ~2 s on the first start after a force stop and 0.55-0.7 s on later restarts (file cache), so a background pre-warm at app start is worth it.
- Watchdog confirmed on a real hang (0.0.5): killed `load` and `export-pdf` after 120 s, recorded HANG, run continued.
- Still open from the P0 list: typing latency (probe added in 0.0.7), baselines (Collabora/Viewer/WPS) on the same docs, docxjs experiment, R1 (reflow) alternatives, size/bundling recommendation. Concurrency deliberately skipped (LOK README: single thread).

## P0 results, third run (0.0.7; user took a phone call during it, so timings around 20:06 may be disturbed)
- Typing probe v1 saw NO CALLBACK_INVALIDATE_TILES after any of 30 keys in 18 Writer docs ("missed 30"), but the engine clearly processed the keys: 30 CALLBACK_INVALIDATE_VISIBLE_CURSOR callbacks per doc with the caret advancing ~120 twips per key, STATE_CHANGED callbacks ~5x higher, `postKeyEvent` call itself 0.3 ms p50 (p90 0.5-14 ms, max 134 ms on the 178-page doc). Typed text itself NOT verified yet.
- Cause (LibreOffice source, desktop/source/lib/init.cxx ~l.1735): tile invalidations are intersected with the box of tiles the client has painted; an invalidate-all (my `.uno:PrintLayout` right before typing) resets that box to empty, and nothing was painted afterwards, so every invalidation was dropped. Product consequence: the tile pipeline must keep painting visible tiles; invalidations only exist for painted areas. 0.0.8 primes one screen of tiles first, also records key -> cursor callback, saves a `.typed.png`, and adds button "4. Typing test only".
- The one CRASH (issue_51265_3.docx at typing-key24) was Android's low-memory killer (process exit record: LOW_MEMORY, rss 369 MB, during the phone call), not an engine fault. Design note: the engine process can be killed at any time while the app is in the background; the app must be able to restart it and reopen the document.
- Anatomy docx now appears 3 times (orignal name, ORIGINAL, crcfixed): all OK; the two broken-CRC copies are repaired (76-93 ms). PDF export of that doc is reproducibly slow: 175, 176, 193 s.
- Everything else matches the first run (loads, tiles, slides, exports); WordWithAttachments.docx was not reached (run interrupted), it was OK in the first run.

## P0 results, fourth run (0.0.8 typing-only, 5 Writer docs)
- Key -> cursor callback 30-38 ms p50 on 4 small/medium docs (p90 32-38), bug59058 (62 pages) p50 35 / p90 178 / max 376 ms; `postKeyEvent` 0.2-0.4 ms p50. User saw typed letters in the small `.typed.png` thumbnails (4 docs); could not tell for the anatomy file, whose probe produced no cursor callbacks at all (probably the click landed on a scanned page image; inference).
- Tile-invalidation callbacks still NOT delivered after priming (source reading: invalidations are cropped to the painted-tiles box kept per [part][mode]; painting is recorded via `updateViewsForPaintedTile` only for the current view's flush handler; root cause not found). Open item, not a blocker for P1 (use cursor rectangles / own dirty tracking meanwhile).
- Recommendation written in `docs/tracks/OFFICE.md` ("P0 outcome").

## P1 slice 1: viewer v0 (build 0.1.0-office-viewer-v0, CI green, untested on the phone)
- New: `lok/LokEngineService` (`:lok`, one worker thread; tiles painted straight into shared memory), `lok/LokInit`, `lok/EngProto`, `viewer/EngineClient` (UI side, owns 32 tile slots + 1 slide slot), `viewer/DocView` (scroll, fling, pinch zoom 1x-4x, double-tap, 64 MB LRU tile cache, scaled stand-in tiles from other zoom levels, one-slide pager for presentations), `viewer/ViewerActivity` (picker or ACTION_VIEW, copy to cache, zip preflight in the engine, 90 s open timeout, one automatic reopen if the engine process is killed).
- Main screen has "Open a document (viewer v0)"; the spike tools are below it. The app also appears in "Open with" for docx/pptx/odt/odp/doc/ppt/rtf.
- Known gaps (not bugs): no search, no page-number jump, no text selection/editing, presentations are fit-to-screen without zoom, tiles are rendered per zoom level (blurry for a moment while pinching), no pre-warm, no progress for very long opens beyond elapsed seconds.

## Viewer v0 first look (user screenshots, 2026-11-29)
- Works: opens MRCP.docx and the anatomy docx in under 5 s, pinch zoom works, pptx opens in a few seconds (30-slide Bengali deck), tile paint 0-1 ms.
- BUG (likely cause found, fix in 0.1.1, UNTESTED): ghost "second pages" behind real pages (all pages of the anatomy file, some of MRCP). LibreOfficeKit does not erase the tile buffer (init.cxx doc_paintTile only sets a transparent background), so margins/gaps keep stale pixels of earlier tiles in our reused shared-memory slots. Fix: zero the painted part of the slot before every paintTile.
- pptx titles wrap and overlap images (reference app: one line). Suspected font substitution: the engine bundles only Carlito, Caladea, Gentium Basic, Liberation (Sans/Serif/Mono/Narrow), OpenSymbol and scans /system/fonts (fonts.conf), no Bengali font. NOT confirmed: needs the pptx to read its fonts and autofit settings.
- MRCP: page breaks differ from the reference app (table row split), normal font/layout difference. "Missing charts": unknown which; candidates are chart types LibreOffice cannot draw (Word 2016+ chartex). Needs page numbers or the file.

## Fidelity findings on the user's own files (2026-11-29; the files are private, analysed only in the sandbox, never committed or uploaded, copies deleted)
- Ghost-page fix (0.1.1) looks effective in the user's next screenshot: page margins/gaps are plain gray, no stale text. User to confirm on the anatomy file.
- Bengali slide deck: nearly all text uses the font SutonnyOMJ (332 runs, 80 pt in the titles), not embedded, not on the phone. Our engine falls back to a much wider Bengali font (about 1.4x wider judging by the screenshots) so titles wrap and collide with pictures; the reference app's fallback is narrower. No autofit shrink in the file (noAutofit/spAutoFit only), so this is pure font substitution. Plan: (a) "add fonts" feature (copy user fonts into `<dataDir>/user/fonts`, which LibreOffice scans), (b) bundle licence-checked Bengali fallbacks (Noto Sans Bengali is OFL) and a substitution table; (c) if the user supplies SutonnyOMJ.ttf, test with it.
- MRCP.docx (WPS-authored: WPS compat flags, compatibilityMode 14, fonts Times New Roman/Calibri = bundled Liberation Serif/Carlito, so fonts are NOT the issue): (1) numbered items in one-cell "High Yield" tables that share one list continue as 8-12 and 13-16 in the reference app but 4-8 and 5-8 in LibreOffice, desktop 24.2 gives the same numbers as the phone, so it is LibreOffice's list handling (fix = patch LibreOffice or a docx pre-pass, not a compat switch); (2) the shaded "Must to know" box shows its two transparent text boxes on desktop 24.2 but is EMPTY on the phone (26.2 engine, tile rendering): cause unknown, needs a targeted probe on the phone; (3) page breaks differ from the reference app near that page, cause unknown.
- "Enable all Microsoft compatibility options": there is no single global switch; the DOCX import already applies the file's own Word compat settings per document. Enabling every legacy flag globally would emulate several Word versions at once and tends to break layout. Use targeted flags only when a specific difference traces to one.

## 0.1.2: "Add fonts" (untested)
- Main screen: "Add fonts (.ttf/.otf)" copies picked font files (prefix `added_`) into `<dataDir>/user/fonts`, the folder where the bundled Carlito/Caladea/Liberation live and LibreOffice scans at engine start; "Remove added fonts" deletes them. Applies the next time a document is opened (the engine process is fresh per open). UNVERIFIED that the engine picks them up.

## 2026-11-29: new goal, compat layer
- User goal recorded in `docs/OFFICE_COMPAT_LAYER.md` (layers L0-L4, merge-based preservation design) and `docs/LIBREOFFICE_CHANGES.md` (rules + planned patches). Built L0 (0.2.0): `compat/CompatAnalyzer`, `FontCatalog`, `FontInstaller`; viewer shows "Fonts are missing" before opening and an "i" button with the full report. UNTESTED on the phone.
- User reported: added font did not help the pptx but seems to work for docx. Unknown why (family-name mismatch? the analyzer now shows the exact names and what is installed).
- LibreOffice source build probe: `.github/workflows/lo-build.yml` (log on branch ci-log-lo-build, `tools/lo_build_wait.sh`). Configure stage for Android arm64 (distro LibreOfficeAndroid, NDK 27 from the runner, tag 26.2.7.3) SUCCEEDED on the first try (100 GB free after cleanup). Full build started (stage=build, make -j4, ccache saved even after a timeout so runs can chain). Expected hours; first compile errors, if any, will show in the log.

## 2026-11-30: source build works, editing v0
- LibreOffice 26.2.7.3 compiled from source for Android arm64 in CI (about 1 h 50 min, free runner), full log success, APK produced. `lo-build.yml` now also publishes it (release `lo-engine`) and an office app using it (`nightly-office-own`). The first own-engine app is unmodified LibreOffice, to prove the pipeline on the phone.
- 0.3.0 editing v0 (UNTESTED): toolbar Edit/B/I/U/Undo/Redo/Save in the viewer for text documents. Edit mode: tap = caret, long-press = select word, soft keyboard types through key events (composing text is typed and replaced in place), caret/selection drawn from engine callbacks, tiles refreshed per edit epoch (stale tiles stay visible until the new ones arrive; tile-invalidation callbacks are not relied on). Save = engine `saveAs` docx into the cache, then the user picks where to keep the copy (original is never overwritten). This is the baseline for round-trip tests; the merge-based preservation (docs/OFFICE_COMPAT_LAYER.md L3) is not built yet.
- Access tokens: the user's token expired once during this work; a new one was supplied (never stored in files or memory).

## 2026-12-02: fonts confirmed, analyzer bug
- CONFIRMED by the user: after installing the real SutonnyOMJ font with "Add fonts", the Bengali pptx scales/wraps normally. So the diagnosis (font substitution) and the add-fonts path both work for pptx.
- BUG found by the user (0.2.0-0.3.0): the analyzer reported language tags ("en-US", "zh-CN") as missing fonts for MRCP.docx, because it read `w:eastAsia`/`w:cs` attributes from every element (also `<w:lang>`). Fixed in 0.3.1: only `<w:rFonts>` / `<a:latin|ea|cs>` count, East-Asian and complex-script fonts only count when the text actually contains those scripts, language-tag-looking names are ignored. With the fix MRCP lists only Times New Roman, Symbol, Courier New, Wingdings, all of which have bundled look-alikes, so no dialog. "Remove added fonts" now lets the user pick which added fonts to delete.
- Lesson: false alarms cost the user real time. Any "you need X" message must come from a check that was tested against real files first.

## 2026-12-03: editing v0 test results, grey box investigation
- User tested editing v0 on the phone: typing, bold, underline, adding text and saving a copy all work, no errors. Table cell content is editable and cells grow with new lines; the table boxes/header cells themselves cannot be changed (no table UI yet, expected).
- BUG (fixed in 0.3.2, untested): underline sometimes did not show until italic was toggled twice. Cause: tiles were refreshed only on cursor callbacks, and formatting a selection moves no cursor. Now every command is sent with "notify when finished" (UNO result callback) and every edit schedules a debounced refresh.
- Grey box (shaded rectangle + two transparent text boxes, WPS-made) is still empty on the phone. Desktop LibreOffice 24.2 draws it correctly both as PDF and as LibreOfficeKit tiles (`office-lo/repro/lokpaint.c`, same paintTile call as the viewer), so it is not the docx and not the tile method. Open question: 26.2 regression or Android-only. `lo-repro.yml` renders the synthetic stand-in `office-lo/repro/box-over-shapes.docx` with desktop 24.2 and the latest desktop 26.2 to find out.

## 2026-12-07: blank last page fix, grey box bisect
- Grey box: R0-R3 (real MRCP page cut to the 3 box shapes) and R4 (last page cut) all show the text on the phone; only the full MRCP.docx shows the empty box. Desktop 24.2 draws the full file correctly too. Cause still unknown; lead (untested): on the phone the page break falls inside item 7 of the High Yield box, so the box splits and the grey rectangle lands on the next page.
- Blank last page (verified on desktop 24.2): MRCP.docx ends with a paragraph holding only an explicit page break plus an empty paragraph, so LibreOffice appends a blank page (10 pages; reference viewer 9). Not Android-specific. The user says other anatomy docs do the same.
- 0.3.3 (untested on phone): `DocxFixups` removes the page-break character from empty paragraphs at the very end of the body, in a copy handed to the engine (user file untouched; paragraphs stay because a table must be followed by a paragraph). Verified in the sandbox: compiles with kotlinc 2.2.20, 12 checks pass, MRCP.docx 10 -> 9 pages and R4 3 -> 2 pages on desktop 24.2, only the 21-char break element differs in document.xml. Android/CI compile and phone run not done. A copy saved after such a load has no trailing break.
- Still open: numbering restarts per box (4-8, 5-8 vs 8-12, 13-16 in the reference), empty grey box.

## 2026-12-07 (later): blank page confirmed fixed, view-mode tile refresh
- User confirmed on the phone: the extra blank last page is gone (0.3.3). Page breaks still differ from the reference and the grey box is still empty.
- Finding (code reading, not yet confirmed on the phone): `DocView.onCallback` acted on INVALIDATE_TILES (signal 0) only in edit mode, so in view mode tiles painted before the engine finished laying out (text boxes, later pages) stayed stale in the cache. This fits the symptoms: small cut-down files are fine, the full file shows the grey rectangle without its two text boxes, the overlay shows `last tile 0 ms` (served from cache).
- 0.3.4 (untested): in view mode the invalidation now bumps the tile epoch after a 400 ms coalescing delay, at most 60 times per opened document. If the box is still empty after this, the stale-tile idea is wrong and the next step is a user check at another zoom level plus the full-file bisect (earlier shapes removed).

## Verified
- (by inspection of the uploaded APK) arm64 only, versionName 26.2.7.3, 14 native libs, `extractNativeLibs=true`, no INTERNET permission, 86 asset files; the exported JNI names of `liblo-native-code.so` match 1:1 the `native` methods of the Java bindings at tag 26.2.7.3. Exact argument types are NOT verified by name matching.

## Untested / unknown (do not trust until the phone run)
- That the CI build compiles and that the app starts the engine at all (asset unpack by `initializeNative`, library loading from our APK).
- Every number in the report. First-run numbers include asset unpacking. Build is a non-debuggable debug-signed APK; whether SAL logging is compiled into the F-Droid libs is unknown.
- Not covered yet: typing latency, concurrency (LOK README says single thread; skipped on purpose), baselines in Collabora / Viewer / WPS, docxjs experiment.

## Blocked on the user
- Install `Dokinote-office-dev.apk` from pre-release `nightly-track-office`, extract the sample zip, run the app and send back the report text (Copy button) plus a screenshot of the rendered first screens.
- About 10 real .docx files and a 30-slide .pptx still wanted for decision-grade numbers.

## Next
Read the first report; fix crashes/failed loads; then the baselines and the P0 recommendation (bundle vs companion vs download, page source, reflow R1/R2/R3).
