# pdf-app: code map (PDF viewer + file browser)

Package root `app.dokinote` (`pdf-app/src/main/java/app/dokinote/`), engine in `pdf-engine` (`app.dokinote.engine`).
Read this first, then only the file you need. Status and next steps: `status/pdf-notes.md`.

## Flow
`MainActivity` -> `AppViewModel` (navigation stack of `Screen`s, opens documents) -> `ui/AppRoot` (animated screen switch).
Process-wide state lives in `data/Stores` (settings, recents, file index, cover loader) so several activities share it.

## pdf-engine
| File | Role |
|---|---|
| `PageTextLoader` | MuPDF `StructuredText.walk` -> `annot-model` `PageText` (query thread). `DocSession.pageText(page)` caches 8 pages. |
| `DocSession` | One open document: page sizes (filled in background), outline, links, search (per page), page text, info. Owns a `TileRenderer` and one "query" thread. `DocSession.open(file, password)` blocks; throws `PasswordRequired`. |
| `TileRenderer` | Worker pool, one MuPDF `Document` per worker. `submit(batch)` replaces pending work and aborts stale jobs. Results arrive on the main thread via `Listener`. |
| `PdfOutline` | Writes an edited outline (contents list) into a PDF: whole tree as new objects, unchanged entries keep their destination; same copy / verify / atomic-rename pipeline and write lock as `PdfMarks`. `objectNumbers(doc)` maps entries to PDF object numbers. |
| `OutlineReader` | Reads the outline (title, page, position, level, object number) from an open `Document` or a file. |
| `PdfPages` | Page tools on the PDF file: `apply(file, plan)` changes the pages in place (delete, turn via `/Rotate`, reorder, add blank / lined / grid pages, pages of another PDF, pictures) and `extract(src, pages, out)` makes a new PDF of some pages. A duplicated page is a new page object sharing the original's contents and resources (`copyOf`). Same pipeline as `PdfMarks` (copy, edit, reopen and compare page count / page sizes / rotations, atomic rename, shared write lock). Save: edits that delete pages write the whole file with `garbage=compact` (+ `objstms` if the original used them) after emptying the deleted pages, so the file shrinks; turn / reorder / add-only edits are an incremental update. Order kept -> pages are deleted / inserted in the existing page tree; order changed -> kept pages are re-appended in the new order and the old entries dropped (page objects stay, so contents entries still resolve). Not done: `PageLabels`, outline entries of deleted pages, a password-protected file. |
| `PageThumbs` | Small page pictures for the grid: two worker threads each with their own `Document` per file (also other PDFs and picture files), 24 MB bitmap cache; `DocSession.thumbs`. |
| `Pictures` | Reads a picture (JPEG/PNG...) upright (EXIF) as JPEG bytes for a new page. |
| `PdfMarks` | Writes marks (highlight, underline, strike, squiggly) into a PDF as real annotations: copy next to the file, incremental update on the copy, reopen and verify, atomic rename; skips encrypted/damaged/changed-meanwhile files; only touches `/NM dokinote:<id>`. `hideOurs(page)` hides those annotations in render documents (the viewer paints marks itself). |
| `Tiles` | `TileKey`, `RenderJob`, `TileCache` (bitmap LRU, never `recycle()`). |
| `CoverRenderer` | First-page preview for lists (null = password protected). |
| `DocSource` | Content Uri -> cached local file (keeps the extension for MuPDF). |
| `Hash` | `sha1Hex`, `ReflowLayout` (fixed page size for reflowable formats). |

## pdf-app
| Path | Role |
|---|---|
| `AppViewModel.kt` | `Screen`s, `ViewerModel` (state, reading position), `load()` on a plain thread (a session that opens must always be closed). |
| `data/Prefs` | All settings as Compose state. Add a setting here, then a row in `ui/Options` or `ui/SettingsScreen`. |
| `data/Storage` | All-files access check/request, volume roots. |
| `data/FileIndex` | Scans storage for PDFs, TSV cache, `files`/`scanning` state. |
| `data/Recents` | Recently opened + reading position (`recents.json`). |
| `data/Thumbnails` | Cover loader: memory + disk cache, 2 threads, crash guard. |
| `data/DocActions` | Resolve incoming Uris to a real file path when there is one (file, storage / downloads / media providers, `_data`, file descriptor), share (FileProvider), print. |
| `data/Storage` | All-files access, volume roots, and the Dokinote folder (`/storage/emulated/0/Dokinote`, `appFolder()` / `prepareAppFolder()`) where PDFs Dokinote makes (extracts, edited copies of PDFs from other apps) are saved. |
| `ui/viewer/DocumentView.kt` | The document surface (custom View): continuous + paged layout, tiles, pinch/double-tap/fling, scroll handle, search highlights, text selection (section "text selection": long-press, handles, auto-scroll; in the continuous view it runs over page breaks: `Sel` = first page's part + `more` pieces; `currentSelection()` joins them into one `SelectionData` (`rest` = later pages) that becomes ONE record with `Anchor.more`; `editMark(id, spans)` handles likewise; API `selectedText`, `selectParagraph`, `selectWholePage`, `clearSelection`, `onSelectionChanged`, `onSelectionBox` for the menu beside it). Mark handles: `editMark` / `endMarkEdit` reuse the selection and its handles for the tapped mark, `onMarkResize` reports the new extent. Frames (page rectangles on screen) are the one abstraction draw and taps use. |
| `ui/viewer/ViewerScreen.kt` | Compose chrome around it: bars, immersive mode, search, links, sheets, brush mode wiring (`BrushState`, `openBrush(family)`, bottom ribbon in the bottom stack, side ribbon on the right edge centred above it, `splashes` channel saved in order). |
| `ui/viewer/OutlineScreen.kt` | Full-screen Outline + Bookmarks (tabs, search, collapse, edit mode with Add / Edit / Move / Delete / drag). Outline edits live in `ViewerModel.outlineRows` and are written with `PdfOutline` on DONE; bookmarks go straight to `data/Bookmarks.kt` (`BookmarkStore`). `ui/viewer/ListReorder.kt` = shared hold-and-drag reorder for lazy lists. |
| `ui/viewer/PagesScreen.kt` | Full-screen page grid with three modes: BROWSE (tap = go), EDIT (check boxes, undo/redo, turn, delete, drag reorder, Duplicate, Move to..., + menu: blank page, pages of another PDF, pictures; DONE asks before changing the file), EXTRACT (range field + presets + "EXTRACT (N)"). Edits are a `PagePlan` + `PageHistory` in memory. `PageGrid.kt` = `PageCell`, `PageThumb` (draws the picture turned, blank pages drawn directly), `GridReorder` (hold-and-drag in a lazy grid). `AddPageDialog.kt` = Xodo-style Add Page dialog. Entry points: viewer top-bar menu > Edit pages ▸ (Page thumbnails / Rearrange pages / Extract pages). |
| `data/PageEdits.kt` | Runs a plan against the open PDF outside any screen: `syncPdf` -> `PdfPages.apply` -> new fingerprint -> `DocNotes.pagesChanged` (extracts/marks follow their pages; on deleted pages: keep text or delete) -> bookmarks follow -> reader reopens (`AppViewModel.reload`). A PDF that is only a cache copy (`DocSource.isCached`) is first copied into the Dokinote folder and the edit runs on that copy (the reader switches to it). `extract` writes into the Dokinote folder. |
| `data/OutlineWrite.kt` | Engine outline entries <-> editable `OutlineRow`s. |
| `ui/viewer/ViewerPanels.kt` | Bars, `SelectionPopup` (icon menu beside a selection: copy, extract, paragraph, page, four marks; only Extract needs notes), options sheet, dialogs, password/failed panes. |
| `ui/home/*` | Home (search, continue reading, folders, all PDFs), folder browser, file rows/cards/actions. |
| `ui/theme/Theme.kt` | Material 3: wallpaper or custom accent hue, light/dark/true black. |
| `ui/Icons.kt` | Icons from Material Symbols path data (add by copying the SVG `d`). |

## annot-model (module `annot-model`, pure Kotlin/JVM, shared with the future vault/sync code)
| File | Role |
|---|---|
| `PageEdit.kt` | Page tools without PDF code: `PageRanges` (parse / format "1-5, 8, 10-", odd, even), `BlankPage`, `PageSource` (Original / Copy / Blank / FromPdf / FromImage), `PagePlan` (immutable: delete, rotate, move, insert, duplicate, describe), `PageHistory` (undo/redo), `PageMap` (old page -> new page + turn), `PageRemap` (moves extracts, marks and bookmarks with their pages; quads are turned with the page). JVM-tested (`PageEditTest`). |
| `OutlineEdit.kt` | Outline editing on a flat list of `OutlineRow`s (`OutlineOps`: visible/collapse, search, add, edit, delete, move into, swap, current) and bookmarks (`Bookmark`, `BookmarkOps`). Pure, JVM-tested (`OutlineEditTest`). |
| `Marks.kt` | Mark types, palette, default colours, MuPDF-free helpers and the plain Obsidian twin of each type (`==x==`, `<u>`, inline code for squiggly, `~~x~~` kept out of notes by default; no colours). `Annotation` has `mark`, `color`, `pdf` (pending/written/removed), `inNote`, `opacity` (percent, 0 = old record: 40 % highlight, 100 % lines). Strong palette (yellow, green, cyan, pink, orange, red), `defaultOpacity` (highlight 65), `opacityOf`, `tight(quads)` (shortens each quad along its own height so lines above and below do not overlap; used for painting and for the PDF write, the record keeps the full anchor), colour list helpers (`colorList`, `addRecentColor`, `toggleColor`, `colorName`). |
| `PageText.kt` | One page's text with per-character quads (page-normalised, top-left origin): `charAt`/`charNear`/`caretAt` hit-tests, `wordAt`, `blockAt`, `quadsOf(span)`, `proseOf(span)` (tidy copy text), `contextOf` (prefix/suffix for anchors); `PageTextBuilder`. Tests: `src/test/.../PageTextTest.kt` (CI: `annot-tests.yml`). |

## annot-vault (module `annot-vault`, pure Kotlin/JVM)
| File | Role |
|---|---|
| `VaultStore.kt` | Vault files: `.dokinote/{docs,ann,history}` JSON (atomic temp+rename, old revisions kept), companion note choice (`PDF Notes/<title>.md`, never takes over a foreign note), `save(doc, pdfName, changed)` = sidecar then note projection, `findDoc` by `Fingerprint`. |

`annot-model` `Merge.kt`: a mark inside an extract of the same note (same page, offsets inside, text found in it, no comment) is shown inside that extract's block (`pieces`, `hostOf`, `blockOf`), not as a block of its own; `affected` lists the records to project again when one side changes (`VaultStore.save` does it, quietly). `NoteMarkdown.renderExtract(a, all)` / `renderList` apply the pieces.
`annot-model` `ListShape.kt`: finds a printed list in a selection (`detect(page, span)` -> items with level, marker, text, ranges; `markerOf(line)`); `Quote.layout` holds its lines (a tab per level) and `NoteMarkdown.listLines` renders them; `DocNotes.addSplit` makes one list item per printed item (Settings `splitLists`).
`annot-model` also holds `TopicRecord` (in `Records.kt`; vault files `.dokinote/notes/<id>.json`), `Edits.kt` (delete / clear / edit as records to write; items leave their list), `Json.kt` (tiny JSON, keeps unknown fields), `Records.kt` (`Annotation`, `DocRecord`, `Anchor`, `Quote`; page is 1-based) and `NoteMarkdown.kt` (block render/escape/parse/upsert/remove). Block layout ends with a blank line before `%% dk:end %%` (else Obsidian shows the `^dk-` id); `normaliseLayout` / `VaultStore.tidyNote` migrate old notes.

## Notes in the app (annotation track)
| File | Role |
|---|---|
| `data/Notes.kt` | `DocNotes` (per open document: finds the vault record, keeps extracts for the overlay, `add` saves an extract/list item; `addSplit` one item per printed list item, `persist` writes + publishes), `SelectionData` (+ `layout`, `parts: SelectionPart`), `ListChoice`, `ExtractDefaults`. Prefs: `vaultPath`, `deviceId`. |
| `ui/viewer/ExtractSheet.kt` | Bottom sheet: kind (paragraph / heading / quote / list / line / flow), heading level, group (the last one used is preselected, so the next text joins it), numbered / top-to-bottom, nesting level, comment. |
| `DocNotes.topics` / `NoteTarget` | Topic notes: `add(..., target)` creates a topic (`VaultStore.newTopic`) or reuses one; `Annotation.topic` routes the block to the topic note. |
| `data/LiveMirror.kt`, `data/ObsidianPlugin.kt`, `DocSession.renderPage` | Live to Obsidian: `LiveMirror.write(vault, LiveSnap)` writes `.dokinote/live/page.jpg` + `state.json` (loop in `ViewerScreen`, switch `Prefs.liveObsidian`); `ObsidianPlugin.state/install` copies the bundled plugin (`assets/obsidian-plugin/`, built by CI from `obsidian-plugin/`) into the vault; Settings row `PluginRow`. Format and plugin: `docs/tracks/PDF_NOTES_PLUGIN.md`. |
| `DocNotes.syncPdf`, `pdfNote`, `add(..., mark, color)` | Marks: `add` stores an extract with `mark`/`color`/`pdf=pending`; `syncPdf` (debounced 2.5 s from `ViewerScreen`, again on leaving) writes pending marks and removes deleted ones through `PdfMarks`; refusal reasons land in `pdfNote` (toast once). Only PDFs opened from a real path are written. |
| `ui/viewer/DocumentView.kt` `setMarkup`, `drawMarkup` | Paints marks from vault records (highlight multiplies into the page; lines for the rest); `setExtractions(..., quiet)` skips the dotted underline for marks but keeps them tappable. |
| `src/debug/.../SelfTestReceiver.kt`, `smoke/check_marks.py` | CI only: the smoke test broadcasts to the debug receiver, which runs `PdfMarks` on files under `Download/dokinote-selftest/`; `check_marks.py` verifies the result with PyMuPDF. |
| `ui/viewer/PassageCard.kt` | Card shown when a dotted passage or a mark is tapped (quote, role, comment, Edit / Show in note / Delete; for a mark also four type icons (highlight / underline / squiggly / strike), a colour button and a strength button that open `ColorWindow` / `OpacityWindow` above them, saved through `DocNotes.style` = `Edits.style`, which writes the mark into the PDF again). Hit-test in `DocumentView.marksAt` (ids passed via `setExtractions(marks, ids)`, `onTap(point, x, y, hits)`), lit with `DocumentView.pick`; state and dialogs in `ViewerScreen` (`passageIds`, reuses `EditDialog`/`ConfirmDialog` from ExtractionsSheet). `NotePanel(focusId, onFocused)` scrolls to and tints a block. |
| `ui/viewer/ExtractionsSheet.kt` | Building blocks of the "Everything from this PDF" view (no sheet any more): `entries(notes)` (extracts and lists in page order), `ExtractsList` (rows: tap = jump, menu = edit / rename / move / open note / delete), `ExtractDialogState` + `ExtractDialogs` (delete confirm, edit, rename, delete-all), `ConfirmDialog`, `EditDialog`, `RenameDialog`, `roleLabel/groupLabel/topicSuffix`. Used by `NotePanel` and `ViewerScreen` (passage card). |
| `ui/viewer/NotePanel.kt` | Notes view under the PDF (one "Notes" entry in the top-bar menu and the ribbon; drag = finger-based edge scroll by time, an edge counting only after the finger moves towards it (`EdgeScroll`), scroll position held while rows swap, edge-vs-middle swap, `Sync` guard against stale re-reads, settle glide): `NotePanel` (header with note chooser incl. target `ALL_EXTRACTS` = "All from this PDF", taller, "⋮" menu with open in Obsidian / notes-on-off / dotted marks / clear all, close), `BlockRow` (drag handle via `detectDragGestures`, row menu: moves, Show in the PDF, Edit/Rename/Delete for own blocks), swap logic against `LazyColumn` layout info (`layoutInSync`), edge auto-scroll, `commit` -> `DocNotes.arrange`. Layout split lives in `ViewerScreen` (`Column { Box(weight 1) PDF + bars ; NotePanel }`, `noteOpen/noteTall/noteTarget`; the chip picks `ALL_EXTRACTS`). |
| `DocNotes.readNoteView/noteStamp/arrange` | Note view data: blocks of a note in file order (`NoteBlock`, `NoteView`), file stamp for polling, reorder. Backed by `VaultStore.readNoteBlocks/noteStamp/reorder/reorderTopic`, `NoteMarkdown.reorder/preview/docOf`; `order` in `DocRecord`/`TopicRecord`. |
| `DocNotes.delete/clear/edit/setEnabled` | Go through `annot-model` `Edits` and `VaultStore.save` (note block removed, a user-edited block is backed up to the vault history first; `DocRecord.noNotes`). |
| `ui/viewer/BrushRibbon.kt` | Brush mode UI + logic: `BrushFamily` (EXTRACT / ANNOTATE, the two bottom-bar buttons), `BrushKind`, `BrushState(prefs)` (open family, kind per family, scroll mode, minimised, colours/strengths kept in `Prefs`, Undo stack), `Splash` (a stroke with its settings), `Splash.plan`, `BrushBottomRibbon` (kind icons, hand, minimise, close) and `BrushSideRibbon` (right edge, options of the open brush + note window + Live note + Undo). |
| `ui/viewer/RibbonParts.kt` | `RibbonButton` (tap, long press = name hint beside it), `SideWindow` / `WindowButton` (nested window opening left of its button), `MarkIcons` (own vector icons for the four marks). |
| `ui/viewer/ColorWindow.kt` | `ColorWindow` (pages: recent + favourites, colour grid, custom hex + hue wheel + saturation square), `OpacityWindow`. Recent / favourite colours live in `Prefs.recentColors` / `favoriteColors`. |
| `DocumentView` "brush mode" | `brushing`, `onBrush(SelectionData)`, `brushDone`, `brushInset`; touch: `handleBrush` waits for movement (stroke) or lift (tap), a second finger replays the touch to the normal gesture code; a stroke reuses the long-press word drag (`Press.WORDS`, `dragSelection`, `autoScroll`) and `commitBrush` on lift; `pending` = provisional dotted marks; `drawTrail` = the blue comet following a stroke (`trailAdd/trailFeed`, 380 ms life). |
| `DocumentView.setExtractions`, `drawDots` | Grey dotted underline per passage, placed just under the text baseline (`PageText.underlinesOf`), dot size follows the zoom; hidden by `Prefs.showMarks`. |
| `ui/viewer/VaultPicker.kt` | Vault folder dialog (`VaultScan` finds `.obsidian` folders; browse otherwise). Also used in Settings. |
| `AppViewModel.openNoteLink` | Handles `dokinote://open?doc&page&ann`; `ViewerModel.reveal` is picked up by `Reader`, which scrolls and calls `DocumentView.flash`. |

## Testing
- JVM tests for `annot-*`: `.github/workflows/annot-tests.yml` (summary on branch `ci-tests-track-pdf-notes`, wait with `tools/smoke_wait.sh track/pdf-notes "Annotation model tests"`).
- Emulator smoke test: `.github/workflows/pdf-smoke.yml`, scripts in `pdf-app/smoke/` (`run.sh` drives the UI via `ui.py`, `make_pdfs.py` builds samples). Screenshots, UI text dumps and logcat land on branch `ci-shots-track-pdf-notes` (raw files via raw.githubusercontent.com). Wait for it with `tools/smoke_wait.sh`.
- Dev APKs are non-debuggable on purpose (speed tests on the phone).

## Rules of thumb
- MuPDF objects are not thread-safe: one `Document` per thread, never share a `Page`.
- Native resources are freed on the thread that owns them; `DocSession.close()` is idempotent.
- No INTERNET permission, ever (the manifest removes it even if a library adds it).
- Build only in CI (see `CLAUDE.md`); pip `tree_sitter_kotlin` is a useful pre-push syntax check
  (it reports false positives on annotated `var`s and some generics).
