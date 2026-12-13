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
