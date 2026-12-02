# Status: track/pdf-notes
Updated: 2026-12-02 (phase 1 stage A: text selection built, awaiting phone test).

## Done and verified on the phone
- MuPDF spike app: benchmark, Office open/convert, redaction. Results in docs/tracks/PDF_NOTES.md.
- Build 0.1.0 (user, 2026-12-02): viewer "perfect, no lag, looks good"; file browser looks great; settings and the rest work.
- File browser scroll lag fixed (user: "pretty good now without any lag").

## Verified in CI (emulator smoke test, 2026-12-02, no crash)
- Home, viewer, contents, search highlights, paged mode, sepia/night, password pane, mixed page sizes ran on an x86_64 emulator (screenshots on branch `ci-shots-track-pdf-notes`). Emulator only: says nothing about phone speed.

## Phase 1 stage A: text selection (CI build + 18 JVM tests green; emulator smoke shows it working; NOT yet tested on the phone)
- Long-press selects a word, dragging extends by word, two handles adjust by character (edge drag auto-scrolls), tap or Done clears; bar: Copy, Paragraph, Whole page. One page at a time. Copied text is tidy prose (hyphenated line breaks repaired, ligatures expanded).
- Pure-Kotlin core in `annot-model` (`PageText`): 18 JVM tests pass locally; CI runs them via `annot-tests.yml`.
- Emulator smoke (verified, emulator only): long-press selects the word, `input draganddrop` extends it word-wise over several lines, bar and handles draw (`04b_selection`, `04c_selection_page`, `04d_selection_drag` on `ci-shots-track-pdf-notes`). A long press far from any text line correctly selects nothing.
- Handles are 9 dp teardrops under the line (hit radius 26 dp); size/feel is a guess until the phone test.
- Ask the user to test: long-press on text, handle dragging, copy, Bengali/other scripts, two-column pages, zoomed-in selection, paged mode.

## Shared files touched (additive)
- `gradle/libs.versions.toml`: coroutines + compose foundation/animation (block commented `track/pdf-notes`).
- `docs/THIRD_PARTY.md` created here too (the office branch has its own; merge by combining the tables).
- `CLAUDE.md`: one-line documentation rule.
- `.github/workflows/pdf-smoke.yml` + `tools/smoke_wait.sh` (new files): emulator smoke test; scripts in `pdf-app/smoke/`. Output (screenshots, UI text dumps, logcat) on branch `ci-shots-track-pdf-notes`. `smoke_wait.sh` takes an optional workflow name.
- `.github/workflows/annot-tests.yml` (new): runs `:annot-model:test`; summary on branch `ci-tests-track-pdf-notes`.
- `settings.gradle.kts` (`include(":annot-model")`), root `build.gradle.kts` (`kotlin.jvm` plugin, apply false), `gradle/libs.versions.toml` (`kotlin-test`, `kotlin-jvm`), new module `annot-model` (pure Kotlin/JVM, no Android).

## Known gaps / ideas
- No thumbnails grid, no bookmarks, no rename/delete in the file browser (ask the user first).
- Reflowable formats (docx/epub) only render as MuPDF lays them out; not a goal of this app.
- Tile and gesture tuning, memory use and smoothness on the vivo Y29 are unmeasured.

## Next
1. User tests selection from nightly-track-pdf-notes (CI is green; re-run on Maven 429 if it recurs).
2. Phase 1 stage B (design in `docs/tracks/PDF_NOTES_DESIGN.md`): Extract sheet (paragraph / heading / quote / list item + level), vault folder + sidecar JSON, companion Markdown note with managed blocks, `dokinote://` navigation back to the passage.
