# Office compatibility layer (design, short)

**Goal (user, 2026-11-29):** open documents made by Microsoft Office (and WPS, Google Docs...) so they look right; find out by
itself what a document needs and ask the user for exactly that (fonts first); when editing, keep the document's formatting
and make sure everything we cannot process yet survives the round trip; keep adding the Office features 95 % of users use.
Anything that is slow or awkward as an outer layer may be done inside LibreOffice, every such change is logged in
`docs/LIBREOFFICE_CHANGES.md`.

## Layers (code in `office-app/.../compat/`, engine patches in `office-lo/`)
| Layer | What | Status |
|---|---|---|
| L0 Analyzer | `CompatAnalyzer`: reads the package before the engine starts: generator app, Word compat mode, every font used (theme fonts resolved) vs the fonts on the phone (`FontCatalog` reads the font files' name tables), features LibreOffice cannot do (extended charts, VBA, SmartArt, 3D, morph...). UI: "Fonts are missing" dialog, "i" button | built (0.2.0), untested on the phone |
| L1 Repair | `ZipPreflight`: fixes zip entries with a wrong CRC before LibreOffice sees them (Word accepts them, LibreOffice refuses/blocks) | working |
| L2 Fonts | `FontInstaller`: user adds .ttf/.otf into `<dataDir>/user/fonts`; later: licence-checked fallback fonts + substitution table, per-script fallback (Bengali first) | add-fonts built; pptx effect NOT yet confirmed |
| L3 Preservation | keep the ORIGINAL package as the source of truth, merge only what the user changed (below) | v1 built (0.4.0): `DocxMerge.kt`, paragraph level; see status/office.md |
| L4 Engine patches | LibreOffice source changes: rendering gaps (list numbering across tables, text boxes in tile rendering, extended charts, SmartArt), generic pass-through of unknown OOXML | needs the source build (probe workflow `lo-build.yml`) |

## L3 Preservation: merge, not export
LibreOffice's own export drops what it does not model. Instead of trusting it:
1. `B0 = LO.save(original)` right after load (before any edit). `B1 = LO.save(edited)`. Both come from the same exporter, so what LibreOffice loses is lost in both and cancels in the diff.
2. Align blocks (paragraphs, tables, drawings) original `O` <-> `B0` <-> `B1` by order and text (use `w14:paraId` / `a16:` ids when present).
3. Blocks unchanged between `B0` and `B1` stay **byte-identical from `O`**. Changed/new blocks are taken from `B1` (or, for pure text/inline-format edits, patched into `O`'s runs by character offset). Deleted blocks are removed from `O`.
4. Styles, numbering, relationships (images, hyperlinks) needed by taken blocks are copied from `B1` into `O` with id remapping. Parts we do not understand (customXml, vbaProject, chartEx, diagrams, theme, settings, headers of untouched sections) are never touched.
5. Result is re-opened by LibreOffice and checked against the package rules before it replaces the file; on any doubt keep a backup and fall back to LibreOffice's export with a warning.
Invariants: never drop a part or relationship that `O` had; never change an untouched block; validate before overwrite.

## Rules for contributors
- Test on the user's reference phone (vivo V2434, Snapdragon 685); the user's own files are private: analyse in the sandbox, never commit or upload them.
- A feature is "done" only when checked against a real document, not only a LibreOffice fixture.
