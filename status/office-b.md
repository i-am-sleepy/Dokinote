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
