# Status: track/pdf-notes
Updated: 2026-12-02 (first viewer + file browser build, see "Compiles / untested").

## Done and verified on the phone
- MuPDF spike app: benchmark, Office open/convert, redaction. Results in docs/tracks/PDF_NOTES.md.
- Build 0.1.0 (user, 2026-12-02): viewer "perfect, no lag, looks good"; file browser looks great; settings and the rest work. Only complaint: file browser laggy when scrolling fast through many files.

## Verified in CI (emulator smoke test, 2026-12-02, no crash)
- Home, viewer, contents, search highlights, paged mode, sepia/night, password pane, mixed page sizes ran on an x86_64 emulator (screenshots on branch `ci-shots-track-pdf-notes`). Emulator only: says nothing about phone speed.

## Changed after that, NOT yet tested on the phone
- Scroll-lag fix (inferred causes): cover thumbs no longer use Crossfade and wait 90 ms before loading (fast flings cost nothing), row strings computed once per item, cover cache 24 -> 40 MB, dev APK now non-debuggable (`isDebuggable=false` in the debug build type; debuggable apps run Compose much slower). If lag remains: LazyColumn for list mode, baseline profile, R8 release build.

## Shared files touched (additive)
- `gradle/libs.versions.toml`: coroutines + compose foundation/animation (block commented `track/pdf-notes`).
- `docs/THIRD_PARTY.md` created here too (the office branch has its own; merge by combining the tables).
- `CLAUDE.md`: one-line documentation rule.
- `.github/workflows/pdf-smoke.yml` + `tools/smoke_wait.sh` (new files): emulator smoke test; scripts in `pdf-app/smoke/`. Output (screenshots, UI text dumps, logcat) on branch `ci-shots-track-pdf-notes`. UNTESTED until its first run passes.

## Known gaps / ideas
- No text selection / copy, no thumbnails grid, no bookmarks, no rename/delete in the file browser (ask the user first).
- Reflowable formats (docx/epub) only render as MuPDF lays them out; not a goal of this app.
- Tile and gesture tuning, memory use and smoothness on the vivo Y29 are unmeasured.

## Next
1. User re-tests scroll speed in the file browser.
2. Annotation + Obsidian system: design in `docs/tracks/PDF_NOTES_DESIGN.md` (DRAFT, user approved the direction). Start Phase 1: text selection, invisible extraction, lists -> Markdown (no PDF writes).
