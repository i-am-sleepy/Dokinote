# Office track handoff (checkpoint 2026-12-04)

Read order for a new chat: `CLAUDE.md` (shared rules) -> this file -> `status/office.md` (long dated log; newest block is the last one above "## Verified") -> `docs/OFFICE_COMPAT_LAYER.md` and `docs/LIBREOFFICE_CHANGES.md`.
First action: ask the user for a fresh GitHub token (they paste one per chat, tokens expire). Never write it into files, commits or memory.

## Who / how
- User works **phone-only** (no PC), limited usage: short answers, one question at most, say what is untested, never claim a fix works before they tested it, attach deliverables, no Termux commands for trivial things (unzip).
- Reference device: **vivo V2434**, Snapdragon 685, 7.6 GB, Android 16, 4 KB pages, 720x1608.
- The user's own files (MRCP.docx, Bengali deck Jogot.pptx) are PRIVATE: analyse in the sandbox only, never commit/upload, delete the copies. Synthetic stand-ins live in `office-lo/repro/`.

## Goal
Offline, open-source Office suite for Android better than the alternatives. Now: a compatibility layer around (and where needed inside) LibreOffice: detect what a document needs and ask for it (fonts), keep formatting, preserve what we cannot process yet, add the features most users need. Changing LibreOffice is allowed; every change is logged in `docs/LIBREOFFICE_CHANGES.md`. Decisions made with the user: bundle the engine in the app; live LibreOfficeKit tiles as page source; page-faithful first (reflow later); LibreOffice may be patched/built from source.

## Repo and CI
- Repo `github.com/i-am-sleepy/Dokinote` (public). Work branch `track/office`; scratch branch `track/office-wip` (does not trigger the long builds). Logs live on branches `ci-log-<branch>`, `ci-log-lo-build`, `ci-log-lo-repro` (job logs/artifacts are NOT readable from the sandbox, only these branches via the contents API).
- `android.yml`: every push builds both apps and publishes the dev APK to pre-release `nightly-<branch>`; install link: https://github.com/i-am-sleepy/Dokinote/releases/download/nightly-track-office/Dokinote-office-dev.apk . `tools/ci_wait.sh` waits for it (needs `GH_TOKEN`).
- Engine = the TDF Viewer 26.2.7.3 libs+assets pinned in `office-app/lok-apk.lock`, unpacked by `tools/fetch_lok_apk.sh` into git-ignored `office-app/src/main/{jniLibs,assets}` (196 MB .so; app re-unpacks data when `assets/engine-id.txt` changes).
- `lo-build.yml` (stage in `office-lo/trigger.txt`): builds LibreOffice 26.2.7.3 from source for Android arm64 (+ patches in `office-lo/patches/`), publishes the engine to release `lo-engine` and an app using it to `nightly-office-own`; `tools/lo_build_wait.sh`. History: a clean run succeeded in 1 h 50 min (2026-11-30, all steps green); a second run failed in `make` after 2 h 09 min, cause unknown, so progress snapshots are now pushed to `ci-log-lo-build` every 10 min. The retry (run 47460895819, 2026-12-05, 2 h) SUCCEEDED: engine published to release `lo-engine`, own-engine app (unmodified LibreOffice, same code as the normal build) published to `nightly-office-own` (https://github.com/i-am-sleepy/Dokinote/releases/download/nightly-office-own/Dokinote-office-own.apk). NOT yet tried on the phone.
- `lo-repro.yml`: renders `office-lo/repro/box-over-shapes.docx` with desktop 24.2 and 26.2 (both correct) using `office-lo/repro/lokpaint.c`.
- Push pattern: `git -c http.extraHeader="Authorization: Basic $(printf 'x-access-token:%s' "$GH_TOKEN" | base64 -w0)" push origin track/office`.

## App map (`office-app/src/main/java/app/dokinote/office/`)
`MainActivity` (menu: open viewer, add/remove fonts, spike tools) - `viewer/ViewerActivity` (open flow, analyzer dialog, toolbar Edit/B/I/U/Undo/Redo/Save, save-a-copy) - `viewer/DocView` (own scroll/zoom, 256 px tiles, LRU cache, edit epochs, caret/selection, IME) - `viewer/EngineClient` (UI side, shared memory slots) - `lok/LokEngineService` (`:lok` process, one worker thread, all LOK calls) - `lok/LokInit`, `EngProto`, `ZipPreflight` (zip CRC repair) - `compat/CompatAnalyzer`, `FontCatalog`, `FontInstaller` - `LokBench`, `SpikeController`, `ReportBuilder` (P0 spike tools) - `org/libreoffice/kit/*` (JNI bindings from the same tag, `LibreOfficeKit.init` takes a Context).

## Facts learned (keep)
- The engine boots only after `assets/unpack/**` is copied to the app data dir. LOK does NOT erase the tile buffer (zero it before every paintTile or margins show ghost pages). Tile invalidation callbacks arrive only for painted areas and not reliably; the viewer refreshes by epoch/debounce. `documentLoad` blocks forever on zips with wrong CRC (our preflight fixes it). One engine thread only; Android may kill `:lok` any time (viewer reopens once).
- Numbers (P0, reference phone): engine start 0.55-2 s, typical docx open 0.1-2.8 s, 178-page stress file 17-22 s, tiles 0.4-12 ms, slides open 1-11 s, PDF export of an image-heavy 59-page file 175-193 s, memory 160-680 MB. Full table in `status/office.md`.
- Fonts: confirmed by the user that installing the real SutonnyOMJ fixes the Bengali deck; the analyzer names missing fonts (bug fixed in 0.3.1: only real font elements, scripts really used).
- Editing v0 works on the phone (type, bold, underline, save copy). Fixed in 0.3.2 (UNTESTED): underline sometimes invisible until another command (now UNO-result callback + debounced refresh).

## Open problems
1. **Empty shaded box** (rectangle + two transparent text boxes, WPS-made) on the phone; correct in desktop 24.2 and 26.2 as PDF and as tiles. Android-specific or content-specific. Next: user opens `office-lo/repro/box-variants.zip` (7 variants) on the phone and reports which show text; synthetic originals only, no real content.
2. List numbering across separate one-cell tables continues in Word/WPS (8-12, 13-16) but not in LibreOffice (4-8, 5-8); same on desktop. Needs a LibreOffice patch or pre-pass.
3. Round-trip preservation (L3 merge design in `docs/OFFICE_COMPAT_LAYER.md`) not built; the plain saved copy loses what LibreOffice drops. User asked what the other apps show for a saved copy: not yet reported.
4. Table header cells/box structure not editable (no table UI), PDF export slowness, pptx open slowness, memory.

## Next steps (suggested order)
1. Ask the user to install `nightly-office-own` (built from source) and confirm it opens/edits like the normal build (same package, installs over it). Then first LibreOffice patch.
2. Get the box-variants results, decide the first LibreOffice patch (`office-lo/patches/0001-*.patch`, log entry in `docs/LIBREOFFICE_CHANGES.md`); numbering across tables is the other candidate.
3. Prototype L3 merge on the user's saved copies (B0/B1 alignment), measure what is lost.
4. Viewer features: page jump, search, selection handles, slide strip, engine pre-warm at start, font manager screen.

## Sandbox gotchas
No sudo (root is fine for apt), `create_file` cannot overwrite (rm first), Kotlin block comments nest (`/**` inside a comment opens a new one), never name a View property `scrollX`, `pip install --break-system-packages`, GitHub release/blob downloads work via github.com but job logs do not.
