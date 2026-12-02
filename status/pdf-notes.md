# Status: track/pdf-notes
Updated: 2026-12-02 (first viewer + file browser build, see "Compiles / untested").

## Done and verified on the phone
- MuPDF spike app: benchmark, Office open/convert, redaction. Results in docs/tracks/PDF_NOTES.md.

## Written, being compiled in CI, NEVER run on a device (everything below is untested)
- Viewer: continuous + page-by-page, pinch / double-tap zoom, fling, scroll handle, page slider, contents, search with highlights, links, password files, page colours (white / sepia / night), keep screen on, share, print, details, go to page, immersive reading.
- File browser: one home page (search, continue reading with progress, folders, all PDFs with sort and list/grid), folder browser with breadcrumbs, first-page covers, All-files-access flow, open-from-other-apps (VIEW intent), settings with true black / Material You / custom accent hue.
- Code map: `pdf-app/README.md`.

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
1. Fix whatever CI reports; install `nightly-track-pdf-notes` on the phone; user tests (open, scroll, zoom, search, password, sort, folders, access prompt).
2. Fix what the user finds; measure memory.
3. Then see "Next tasks" in docs/tracks/PDF_NOTES.md (selection, annotations, notes platform).
