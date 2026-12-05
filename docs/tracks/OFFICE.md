# Track: Office suite (Writer / .docx first)

Branch `track/office` · app `office-app` (`app.dokinote.office`, currently a placeholder) · status `status/office.md`.
Own only: `office-app/`, `office-*` modules, this file, `status/office.md`.

## Goal
A full-featured, offline, open-source Office suite for Android that is faster and better than Collabora Office mobile and a good WPS Office replacement. **Milestone 1: Word (.docx) viewing and editing with maximum performance and Microsoft-file compatibility.** PowerPoint viewing next (editing later). Spreadsheets: view-only only if nearly free; no Calc editing. Any FOSS component may be used; we are not tied to LibreOffice.

## Decisions (user-approved)
1. Engine for now: LibreOfficeKit (LOK) Writer, behind an engine-neutral page-source interface so another engine (ONLYOFFICE, our own lite engine) can be added later.
2. LOK runs in its own process (`:lok`), started on demand and killed when idle. Tiles cross via shared memory plus a small binder/message interface. Packaging (bundled / companion APK / in-app download) is decided AFTER the spike.
3. Viewing uses live LOK tiles (the user rejected a LibreOffice-to-PDF cache), but keep the page source pluggable. Fall back to a LO->PDF cache displayed by MuPDF only if tile latency on the reference device is poor.
4. Word editing offers a page-faithful view and a reflowed mobile view. Reflow is the target default but is gated on feasibility (risks R1-R3).
5. Edited .docx are saved in place after an automatic backup of the original (content-addressed snapshot; write to temp, copy, verify; journal for crash recovery; "restore original").
6. Success means measured wins on the reference device against Collabora Office, LibreOffice Viewer and WPS Office (the user can install all three).
7. Our own UI and tile pipeline. Do not reuse the LibreOffice Android app's Firefox-derived gfx layer.

## Evidence so far (V verified in source/by viewing, I inference, U unverified)
- V: LibreOffice core `android/` is actively maintained (commits through Nov 2026). The Android app is a Firefox-for-Android-derived GLES tile layer over LOK. The whole core is one native library `liblo-native-code.so`. Reusable JNI binding: `android/Bootstrap/src/org/libreoffice/kit/{Document,Office,LibreOfficeKit}.java`; `Document` has `paintTile(ByteBuffer, w, h, twipX, twipY, twipW, twipH)`, `setPart`, `saveAs`, `postUnoCommand`, `getCommandValues`. The app uses 256 px tiles in a 4-byte-per-pixel direct ByteBuffer. Its README says LOK JNI calls must come from one thread.
- V: `desktop/source/lib/init.cxx` `doc_paintTile` holds a `SolarMutexGuard`: painting is serialized with layout and edits, so extra threads cannot speed LOK up.
- V: the LOK header has 71 callback types (state changed, cursor/selection rectangles, tile invalidation, comments, redlines, content controls, form fields, search results, clipboard, hyperlink...). `postUnoCommand(command, JSON args)`. The command config lists about 550 Writer and about 1000 generic `.uno:` commands (not all enabled or sensible on mobile).
- V: dialogs/popups are exposed as "windows" (`paintWindow`, `postWindow*`, `LOK_CALLBACK_WINDOW`): bitmaps plus forwarded input. No JSON dialog protocol in the upstream header, so build our own native controls that issue commands with JSON args.
- V (weak): no LOK API found that reflows Writer to the client width; `setClientVisibleArea` only informs painting. Writer has an internal browse/web layout. Whether it reflows under tiled rendering is UNTESTED.
- V (F-Droid listing): TDF "LibreOffice Viewer" (`org.documentfoundation.libreoffice`) is on F-Droid, MPL-2.0, arm64 APK about 83 MiB, editing "experimental", front end based on Firefox for Android, regularly released (26.2.x in 2026).
- V: Android 14+ requires dynamically loaded dex to be read-only; apps targeting Android 17 must also make native libraries loaded with `System.load` read-only or loading fails. F-Droid permits downloading executable binaries only with explicit user consent.
- V (viewed rendered images): MuPDF 1.28.6 renders .docx and .pptx as TEXT ONLY (no table grid, images, bullets, shapes or backgrounds). It is not a fidelity engine for Office; usable only for text extraction/indexing.
- V: ONLYOFFICE `core`, `sdkjs`, `web-apps`, `build_tools` are AGPL-3.0 **with additional terms** (retain notices, prominent modified-version notice, show ONLYOFFICE attribution/legal notices in the UI, no trademark rights, CC BY-SA for icons/docs). Active (Oct 2026). `build_tools` has Android targets (arm64-v8a, armv7, x86, x86_64) and a mobile deploy step (x2t converter libs, `doctrenderer` JS host, PdfFile, DocxRenderer = PDF->DOCX, fonts). `X2tConverter/build/Android` is a gradle lib project. Their offline Android editor app source was not found (`editors-webview-android` is a server-based demo). The editor layout runs in JS in a WebView; performance on the reference device unknown.
- V: docxjs (`VolodymyrBaydalka/docxjs`) is Apache-2.0, updated Nov 2026: DOCX->HTML for a WebView, view-only, approximate pagination. Candidate fast-first-paint layer, UNTESTED.
- U: why Collabora mobile is slow. Their GitHub repo is issue-tracker only (development on gerrit.collaboraoffice.com) and their mobile UI is web-based. Hypotheses (WebView/JS bridge, PNG tile encoding) are unverified, so measure the baselines.
- U: LibreOffice cold start, tile latency and memory on the Snapdragon 685; whether unused modules can be stripped; which fonts the Android build bundles; DOCX round-trip changes; whether the 83 MiB can shrink.

## First task: P0 spike (measure LOK on the reference device)
Needs from the user: the proper F-Droid LibreOffice Viewer APK (arm64-v8a, `org.documentfoundation.libreoffice`; the first upload was corrupted) and about 10 real .docx files they care about, plus a 30-slide .pptx.
Plan: spike app in `office-app` that bundles the `org.libreoffice.kit` Java classes (copy from LO core `android/Bootstrap`, MPL-2.0; keep the package so the JNI symbols bind), the APK's `lib/arm64-v8a/liblo-native-code.so` and assets, replicating what the Viewer's `LibreOfficeKit.init` does to unpack assets/config; run LOK in a `:lok` process. Measure: process cold start to init done; `documentLoad` time; first tile; per-256px `paintTile` latency (median/p90) at several zooms; concurrency (confirm parallel calls serialize); PSS peak and after close; kill/restart time; `saveAs` docx and pdf time; `.uno:Web` (browse layout) reflow test; typing latency (`postKeyEvent` -> invalidate callback -> tile).
Baselines on the same docs: Collabora Office, LibreOffice Viewer, WPS (time to first page, scroll smoothness by screen recording or `dumpsys gfxinfo` framestats via Termux adb over wireless debugging (unverified), memory via `dumpsys meminfo`).
Cheap extra: docxjs-in-WebView fast-open experiment on the same corpus.
Deliver a numbers table plus a recommendation: bundle vs companion APK vs download, page source choice, reflow R1/R2/R3.

## P0 outcome (2026-11-28; phone vivo V2434, 8 cores, 7.6 GB, Android 16; engine only: no UI, no IPC, no scrolling)
Measured (V) with the TDF Viewer 26.2.7.3 native libs inside our app, LOK in `:lok`, 25 public fixtures + the user's MRCP.docx (10 pages, 3 MB) and anatomy .docx (59 pages, 5 MB, scanned pages). Full tables: `status/office.md`.
- Start: engine init 0.55-0.8 s (about 2 s after a force stop), one-off 0.2 s asset unpack (11 MB); bind -> first screen of a 234 KB .docx 1.5-1.8 s (3 cold runs). 100 MB PSS idle, about 155 MB at first screen.
- Writer open: documentLoad 0.1-0.8 s typical, 1.3 s for 10 pages, 2.2-2.8 s for 59 pages, 17-22 s for a 178-page stress file. Layout is finished at load (jump to last page cost 1-26 ms, height never changed), so open time grows with page count and there is no early first page.
- Writer paint: 256 px tile p50 0.4-12 ms, one screen of 21 tiles 10-260 ms (image-heavy pages are the slow end). Tile latency is far below a 16 ms frame budget per tile, so live LOK tiles are viable on this phone (decision 3 stands; the PDF-cache fallback is not needed).
- Typing (30 keys, 40 ms apart): `postKeyEvent` returns in 0.2-0.4 ms; key -> cursor callback 30-38 ms p50 on small docs (nearly constant, probably LOK's callback batching timer; 62 pages: p50 35, p90 178, max 376 ms). Typed letters were visible in the thumbnails the user checked (4 docs). Tile-invalidation callbacks were NOT delivered even after priming painted tiles (cause unknown); the app can use the cursor rectangle meanwhile. End-to-end key -> pixels is therefore an estimate (about 35-50 ms on small docs), not a measurement.
- Impress: load 1-11 s (10-48 slides), then 13-73 ms p50 per slide (worst 1.1 s), revisits 2-6x faster.
- Memory: 160-330 MB loaded for Writer, 200-680 MB for Impress; 160-450 MB stays in the process after closing, so kill `:lok` when idle. Android also killed `:lok` once under low memory (phone call), so the app must restart it and reopen the document from its own journal.
- Exports: save-as docx 0.02-3 s (0.85 s for the 59-page file), PDF 0.02-3 s typical, but PDF of the image-heavy 59-page file takes 175-193 s (reproducible; desktop 24.2 does the whole file in 2.6 s) and a 48-slide deck 27-31 s: exports need background, cancellable jobs.
- Compatibility: 26/27 fixtures loaded first time; the one failure class is zip entries with a wrong CRC-32 (Word opens them, LibreOffice refuses; on Android LOK blocks forever in `documentLoad`). Our zip preflight (check 4-90 ms, rewrite only if needed) fixes it; a 120 s watchdog that kills `:lok` is the second line of defence.
- R1: `.uno:Web` did not change the document size in any of 19 Writer files (0/19), so the browse layout does not reflow through LOK this way. Not a proof that no route exists.

### Recommendation (needs the user's approval)
1. Packaging: BUNDLE the engine in the app (about 90-100 MB, like the TDF Viewer's 83-87 MB). Reasons: offline with no INTERNET permission, no companion-APK install friction or extra IPC hop, avoids the Android 14/17 read-only-library rules for downloaded code and F-Droid's consent rule for downloaded binaries. Revisit size later via module stripping or building LibreOffice from source in CI (feasibility UNVERIFIED).
2. Page source: live LOK tiles behind the pluggable interface (P1). Keep the client painting visible tiles (LOK only announces changes inside painted areas).
3. Reflow: take R3 (page-faithful viewing/editing first). Keep R1/R2 open; one more R1 experiment is cheap (page-style width / other `.uno:` routes) but not a blocker.
4. Product requirements discovered: zip preflight, watchdog + restart + reopen, open-progress UI (17 s files exist), background exports, kill-when-idle, background engine pre-warm at app start.
5. Still unmeasured: baselines against Collabora Office, LibreOffice Viewer and WPS on the same files (user-run), the reference device if it differs from the V2434, Word-side validity of saved .docx, docxjs fast-first-paint experiment, concurrency (skipped on purpose: single-threaded by design).

### Decisions after P0 (user, 2026-11-28)
- Bundle the engine in the app: APPROVED.
- The vivo V2434 (Snapdragon 685) IS the reference device, so the P0 numbers stand as reference numbers.
- No screen-recording baselines (recording loads the phone and skews the result). Our own numbers come from in-app instrumentation; other apps are compared by feel or later with a lighter method.
- User is open to modifying the engine or replacing parts with Rust "if it makes it good enough".

### Engine modification plan (assessment, in order of value for effort)
1. Do first, no engine change: P1 viewer; keep measuring on the reference device. The engine is already good enough for viewing typical documents; the weak spots are open time of large files and decks (up to 22 s), memory (160-680 MB), app size (about 100 MB) and PDF export of image-heavy files.
2. Rust where we own the code, not inside LibreOffice: tile cache and compositor, shared-memory pipeline, zip preflight, search index, a possible fast first-look preview, and later P4 (native lite engine). LibreOffice's slow paths (OOXML import -> document model -> layout -> render) are one tightly coupled C++ body; replacing parts of it with Rust means rewriting, not swapping, and would risk the compatibility that is the reason to use it.
3. Build LibreOffice from source in CI (public repo, Actions minutes are free): enables stripping unused modules (size, memory, startup), LTO/PGO, 16 KB page alignment, and small native hooks (for example an early first-page API). Cost: a cold build is hours per run (ccache chaining needed), the first configure runs will fail a few times, and the gain is UNMEASURED until tried. Start only when profiling on the phone shows what to attack. Feasibility probe = a separate workflow on its own branch.
4. Cheap experiments without a rebuild: registry/configuration tuning (spell check, caches) measured in the spike; expected gain small.

> Handoff/checkpoint for a new chat: `docs/tracks/OFFICE_HANDOFF.md`.

### Product goal (user, 2026-11-29) - see docs/OFFICE_COMPAT_LAYER.md and docs/LIBREOFFICE_CHANGES.md
A compatibility layer around (and, where needed, inside) LibreOffice: detect what a document needs and ask the user for exactly that (fonts first), keep the original formatting while editing, preserve what we cannot process yet so it survives the round trip, and keep adding the Office features most users use. Changing LibreOffice itself is allowed and each change is logged in `docs/LIBREOFFICE_CHANGES.md`. Consequence: the LibreOffice source build is now on the critical path (probe workflow `.github/workflows/lo-build.yml`).

## Risks and gated decisions
- R1: does LibreOffice's web/browse layout reflow through LOK? (test) R2: our own reflow editor from exported content (big, lossy). R3: ship page-faithful editing first, reflow later.
- Single-threaded engine, cold start, memory, size, dialogs need our own UI, DOCX round-trip fidelity, fonts (Calibri/Cambria need metric-compatible Carlito/Caladea).
- Strategic: building LibreOffice from source in CI would allow our own native entry points (structure dumps, selection->anchor, custom export), module stripping, pinned versions, reproducible FOSS builds. Feasibility on GitHub runners (6 h/job, about 14 GB disk) is UNVERIFIED.

## Roadmap
P0 spike -> P1 `:lok` process + shared-memory tile pipeline + Writer/Impress viewer with our gestures and tile cache -> P2 Impress polish (slides, notes, slideshow) -> P3 Writer editing (IME, caret/selection handles, formatting UI via `.uno:` commands with JSON, tables, images, comments, track changes, undo, safe save) -> P4 decide from numbers whether a native lite engine or ONLYOFFICE pieces earn a place (ONLYOFFICE DocxRenderer for PDF->DOCX is a WPS-style feature) -> later Calc view/edit.

## Integration notes (later)
Note/annotation anchors for Office documents must be text-quote + context selectors (pagination differs by engine and device); slide documents use slide index + shape id. Do not build the notes system in this track.
