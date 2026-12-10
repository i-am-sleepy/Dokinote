# Design: unified annotation engine + Obsidian integration (track/pdf-notes)

Status: DRAFT 2026-12-02, approved in direction by the user, details open to review. Nothing here is implemented unless it says so.
Source of the requirements: the user's spec (bidirectional PDF <-> Obsidian, invisible semantic annotations, lists, Excalidraw, custom tools). This file supersedes "Markdown is source of truth" and "plugin deferred" in `PDF_NOTES.md`.
Labels: **verified** (read in MuPDF 1.28.5 Java sources or run), **inferred**, **untested**.

## 1. Decisions (user, 2026-12-02)
- Canonical store = plain-file JSON **sidecar in the vault**. PDF annotations, Obsidian Markdown and Excalidraw scenes are projections of it. SQLite is only a rebuildable index.
- Invisible/semantic annotations (extractions, lists) live only in the sidecar and Markdown. The PDF stays byte-identical. Embedding a marker in the PDF is an opt-in later.
- Build order: Phase 1 = text selection, invisible extraction, lists -> Markdown (no PDF writes). See section 12.
- Drawings are edited with Obsidian's **Excalidraw plugin**; the app writes/reads the scenes. No in-app Excalidraw editor.
- No cloud sync. The vault is a folder on the phone, shared with Obsidian Android. Other writers can touch the same files at any time.

## 2. Modules (create when first needed)
| Module | Contents | Depends on |
|---|---|---|
| `annot-model` | Pure Kotlin/JVM: model, ids, anchors, ops, merge, tool definitions | nothing (JVM unit tests in CI) |
| `annot-vault` | Sidecar, Markdown block, Excalidraw readers/writers | annot-model |
| `annot-pdf` | MuPDF adapter: PDF annotations <-> model, preserve unknown | annot-model, pdf-engine |
| `annot-sync` | Journal, three-way reconcile, history | annot-model, vault, pdf |
| `pdf-app` | UI: selection, tools, panels | all |
| `obsidian-plugin/` | TypeScript (mobile-safe, no Node APIs) | `schema/` |
| `schema/` | JSON Schemas + golden files shared by Kotlin and TypeScript tests | - |
The renderer stays MuPDF: it draws the PDF's own `/AP`, so the app shows what other viewers show. Only in-progress strokes are overlay.

## 3. Vault layout (ordinary files)
```
<vault>/.dokinote/            plain files; hidden from Obsidian's file list (inferred)
  docs/<docId>.json           document record (identity, paths seen, fingerprint)
  ann/<docId>/<annId>.json    one small file per annotation (one writer per file)
  journal/<deviceId>.jsonl    append-only operation log
  assets/<sha1>.<ext>         images, content-addressed (never conflict)
  history/<annId>/<rev>.json  previous revisions (capped)
  tools/<toolId>.json         custom tool definitions
<vault>/PDF Notes/<title>.md              companion note(s), managed blocks
<vault>/PDF Notes/<title>.excalidraw.md   drawing scenes (flavour: decide in the spike)
```

## 4. Data model (annotation record, schema v1)
```json
{ "schema": 1, "id": "uuid", "doc": "docId", "deleted": false,
  "kind": "highlight|underline|strike|ink|shape|freetext|note|stamp|image|drawing|bookmark|extract|list",
  "visibility": "visible|semantic",
  "anchor": { "page": 12,
              "quads": [[x,y, x,y, x,y, x,y]],          // page-normalised 0..1, origin top-left
              "quote": { "exact": "...", "prefix": "...", "suffix": "..." },
              "position": { "start": 1234, "end": 1290 }, // offsets in normalised page text
              "bbox": [x0,y0,x1,y1] },
  "style": { "color": "#ffd600", "opacity": 0.4, "width": 2 },
  "content": { "markdown": "...", "role": "paragraph|heading:2|quote|item", "tags": [], "props": {} },
  "pdf": { "objRef": "12 0 R" },                          // hint only, never identity
  "tool": { "id": "exam-important", "rev": 3 },
  "rev": { "n": 7, "hash": "sha1 of canonical fields", "by": "deviceId", "at": "ISO-8601" } }
```
- **List**: `{kind:"list", ordered, start, items:[{ref: annId | text, note, level}]}` (Phase 1 stores flat items with a `level`; nesting is derived from it, children arrays may come later). Numbers are computed when rendering. Each item references its source extract, so navigation back to the passage always works.
- **Drawing**: `{kind:"drawing", scene:"path.excalidraw.md", map:[{elementId, annId}], transform:{page, origin, scale}}`.

## 5. Identity
- **Annotation**: UUID v4. Visible annotations carry it in the PDF `/NM`. Semantic ones never touch the PDF.
- **Document**: our `docId` (UUID) in the sidecar. Resolve a PDF to it in order: remembered path+size+mtime, then PDF `/ID[0]`, then a content fingerprint (page count + text shingles of a few pages), then title+size. Ambiguous means ask the user to relink. A whole-file hash is only a cache key, never the identity.
- Foreign annotations without `/NM` (made in other viewers) are adopted: assigned an NM on the next save and given a sidecar record.

## 6. Anchoring and re-anchoring
Selectors in the W3C Web Annotation style (text quote + prefix/suffix, text position, page + quads). Text is normalised first (NFC, ligatures, de-hyphenation, whitespace). Re-anchor when a page's text changes:
1. exact quote near the stored position, prefix/suffix verified;
2. fuzzy match on the same page (bitap-style threshold);
3. nearby pages, then the whole document;
4. geometry: quads still overlap text boxes with similar text;
5. otherwise mark **orphaned** and list it for relinking with the last known snippet. Never auto-delete.
A confidence score is stored; low confidence asks for confirmation. Scanned PDFs and complex scripts extract unreliably (inference), so geometry leads there. OCR is out of scope.

## 7. PDF mapping (visible annotations)
MuPDF 1.28.5 Java **verified**: `PDFPage.createAnnotation(type)` for every standard type (Text, FreeText, Line, Square, Circle, Polygon, PolyLine, Highlight, Underline, Squiggly, StrikeOut, Stamp, Caret, Ink, FileAttachment, ...); setters for flags, contents, rich contents, colour, opacity, author, line endings, border, quad points, vertices, ink list, icon, popup, line; `update()`, `requestSynthesis()`; `setAppearance(...)` with our own content stream; raw `getObject()` / trailer access; `PDFDocument.save(path, options)`, `canBeSavedIncrementally()`, journal/undo. **Untested:** how the synthesised appearance looks in Acrobat/Foxit/Xodo/PDF.js.
| Kind | PDF subtype | Notes |
|---|---|---|
| highlight / underline / strike | Highlight / Underline / StrikeOut | QuadPoints, `/C`, `/CA`; MuPDF synthesises `/AP` |
| ink | Ink | `setInkList` |
| rectangle, circle | Square, Circle | |
| line, arrow | Line | `setLine`, line endings |
| polygon | Polygon / PolyLine | `setVertices` |
| freetext | FreeText | default appearance; rich text support limited (inference) |
| note, comment | Text | icon; replies via raw `/IRT`+`/RT` (no reply API seen, inference) |
| image, stamp | Stamp | own `/AP` with an image XObject via `setAppearance` |
| bookmark | `/Outlines` | document structure, not an annotation; edit via raw objects |
Rules: always set `/NM`, `/M`, `/T`, creation date; let MuPDF synthesise `/AP` and use our own only for drawings and stamps; **never touch annotations we do not own**; save **incrementally** to a temp copy, then rename atomically; flattening is an explicit export option only.

> Marks as built (2026-12-06, UNTESTED on the phone): a mark is an **extract** record with `mark` (highlight|underline|strike|squiggly), `color` (#rrggbb) and `pdf` (pending|written|removed); JSON key `"mark":{type,color,pdf}`. Same-on-both-sides rule (user): the note block shows the Obsidian twin of the PDF mark, plain syntax only, never a colour or style (user 2026-12-06: "use things already existing in Obsidian"): highlight `==x==`, underline `<u>x</u>`, squiggly inline code `` `x` `` (user's idea; `Marks.markdown` is the one place to change it), strike `~~x~~` but NOT written to notes by default (record flag `inNote` = false, JSON `"mark":{...,"note":false}`; Settings switch "Strikethroughs in notes"; the mark is still painted, written into the PDF and deletable); the colour lives in the PDF and the record only; the comment is the PDF `/Contents`. Dokinote paints marks itself from the vault (instant, no reload; the highlight uses `BlendMode.MULTIPLY`, NOT `PorterDuff.Mode.MULTIPLY`, which is [Sa*Da, Sc*Dc] and darkened the page under the see-through colour: the first build looked like opaque dark paint) and hides its own `/NM dokinote:<id>` annotations from MuPDF rendering; other readers see the real annotations. Writing is reconciled from records (`pdf != written` -> write, deleted + `written` -> remove), so a failed or skipped write is retried next time. Round 3 (2026-12-07, UNTESTED): record key `"mark":{...,"opacity":65}` (percent; absent = legacy 40 % highlight / 100 % lines); painting and the PDF write use `Marks.tight(quads)` so stacked lines do not overlap (anchors untouched; marks already written into a PDF keep their old quads); strong default palette; per-mark colour + opacity chosen in the annotate ribbon (colour window with recent / favourites, grid, custom hex + wheel; opacity slider), remembered per mark type in `Prefs`. UI: two bottom-bar buttons (Extract, Annotate), each with a bottom ribbon (kinds, scroll mode, minimise, close) and a vertical ribbon on the right edge with that brush's options; long press on any ribbon button shows its name. Editing a mark (2026-12-07): colour and strength of an existing mark are changed from the tap card (`Edits.style`: new colour / opacity, `pdf` back to pending so it is written into the PDF again; the note is not affected, it never shows colours). Type change (2026-12-08, UNTESTED): the same card has four type icons; `Edits.style(type, inNote)` sets the new type, moves the strength to the new type's default only if it was still the old default, and sets `inNote` from `Marks.inNoteByDefault` (strike: off unless `strikeInNotes`); the vault projection then rewrites the block or inline twin, or removes it when the mark leaves notes. Merge (2026-12-07, user: a highlight inside an extracted text must not be exported again): a mark that lies inside one extract of the same note shows as its Obsidian twin inside that extract's block and gets no block of its own, whichever was made first; deleting either side restores the other (`annot-model` `Merge.kt`, projection in `VaultStore.save`). A mark with a comment, partly outside the extract, in another note or overlapping an earlier mark keeps its own block. A block the user edited is left as it is, so a mark inside it shows only on the page. Overlaps (2026-12-09, UNTESTED): overlapping marks inside an extract nest (outer to inner highlight, strike, underline, squiggly; same kind merges); marks in no extract that share text form a `Merge.Group` (one block, held by the first, text combined by aligning the prose of the members; unalignable ones keep their block). Extracts take the same end handles as marks (`Edits.resize`). Printed lists (2026-12-10, UNTESTED): `annot-model` `ListShape.detect(page, span)` finds items (markers `1.` `1)` `-` `•` `(a)` …, wrapped lines joined, levels from marker columns); the extract keeps the flat prose in `Quote.exact` and the printed lines in `Quote.layout` (JSON `layout`, a tab per level), `NoteMarkdown` writes the list as nested Markdown with marks inside, and with Settings `splitLists` (default on) extracting such a selection as a list creates one item extract per printed item (new list ordered when most top-level markers are numbers). Selections over page breaks (2026-12-10, UNTESTED; continuous scroll view only): ONE record whose `Anchor.more` lists the later pages (`Span`: page, quads, start, end); `Quote.exact` holds all the text. The note block links `p.3–4`; a mark is written as one PDF annotation per page, same `/NM`; `Annotation.pdfPages` remembers them. Such records are not merged with marks (Merge ignores them). Not done: ink/shapes/sticky notes (no clean Markdown twin), reading edits made to the Markdown twin back, importing foreign PDF highlights.

> Selection menu and mark handles (2026-12-08, UNTESTED): a text selection gets a small icon popup beside it (copy, extract, paragraph, page; highlight, underline, squiggly, strike made at once with the Annotate colours). A tapped mark shows selection handles at its ends; letting go saves the new extent (`Edits.resize`: new anchor, `pdf = pending`). `VaultStore.save` also re-projects the place the mark left (the extract that showed it inline), so the old text loses the markup and the mark gets its own block, or the reverse. Plain (dotted) extracts do not get handles yet.

> Phase 1 as built (B1): record `page` is 1-based; list records hold `items:[{ref,level,note}]` and `title`, `ordered`; item extracts have `role:"item"` and appear only inside their list block; `content` = `{markdown, role, tags}`. Block header: `%% dk:begin id rev h p o %%` (h = first 8 hex of sha1 of the body, p = page, o = text offset, used for reading order). Links are `dokinote://open?doc=<docId>&page=<n>&ann=<annId>`. Fingerprint = sha1(pageCount | alnum-lowercase text of first and last page, 1500 chars each); fewer than 80 text characters = weak (needs matching file name). Not done yet: journal, wiki links to the PDF, tags UI.

## 8. Markdown projection
Per document a companion note; more notes can link into it. Managed block (Obsidian `%% %%` comments are hidden in reading view; callouts and `^block-id` are standard Obsidian syntax):
```
%% dk:begin id=<annId> rev=<n> h=<hash> %%
> [!quote] p.12 #exam-important
> exact quoted text
Comment text (Markdown-owned)   ^dk-<short>
[[file.pdf#page=12&dk=<annId>|p.12]]  [open](dokinote://open?doc=<docId>&ann=<annId>)
%% dk:end %%
```
- Outside blocks nothing is ever touched. A user edit inside a block is detected by the stored hash. A block the user moves is found by its id. A block the user deletes is a tombstone: ask (soft-delete with history), never silently delete the PDF annotation.
- Lists are one managed block of `-` / `1.` items, each ending in its own `^dk-id` and a source link. Nesting follows the model.
- Frontmatter: `dk-doc`, `pdf: [[file.pdf]]`, tags. Colours are written as a property/callout type and read back.
- Obsidian understands `#page=N`; whether it tolerates the extra `dk=` parameter is **untested**.

## 9. Ownership (one owner per field)
| Data | Owner |
|---|---|
| anchor, geometry | app / PDF (Markdown cannot change it) |
| quoted text | extracted from the PDF; edits to it inside Markdown are notes, not source |
| comment text | shared: three-way merge against the base revision |
| tags, properties | Markdown (Obsidian is the better editor) |
| colour / style | shared, field-level, last writer with a base check |
| drawing objects | Excalidraw scene |
| images | `assets/` (content-addressed) |
| identity, revisions | sidecar |

## 10. Synchronization
Each projection remembers the base (rev + hash) it last wrote or read. Per annotation compare PDF-derived, sidecar and Markdown-derived hashes against the base:
- one side changed: apply it to the others;
- both changed different owned fields: merge field by field;
- both changed the same field: keep the sidecar value, store the other as a **conflict** revision, write a `[!warning]` callout, list it in the app. Nothing is overwritten silently;
- delete vs edit: keep the annotation and flag it.
Duplicates: ids in `/NM` and block ids; a copied annotation gets a fresh id. History: the old record goes to `history/` before every overwrite (capped), recoverable per annotation. Triggers: document open/close, file mtime change on resume, plugin vault events. Writes are temp-file + rename in the same folder after a compare-and-swap check of mtime/hash. The plugin uses Obsidian's atomic read-modify-write for notes (inference, verify in the spike). No background daemon.

## 11. Excalidraw bridge, custom tools, testing
**Excalidraw.** Scene = `{type:"excalidraw", version:2, elements, appState, files}` (inference from memory, verify). One PDF annotation per top-level element, mapped by `elementId <-> annId`; `/AP` drawn by our code from the element geometry (freedraw -> ink path, shapes/arrows -> vector, text -> FreeText, image -> Stamp). Scene space maps to page space by the stored transform. Rough.js "hand-drawn" strokes and fonts cannot be reproduced exactly in a PDF: the PDF side is an approximation and the scene stays canonical. Flow: "Edit in Obsidian" opens the scene; a changed scene regenerates the PDF annotations of the changed elements. Never flatten automatically.
**Custom tools.** Declarative JSON, same format for built-in tools:
```json
{ "id":"exam-important","name":"Exam Important","icon":"star","input":"text-selection",
  "pdf":{"visible":true,"type":"highlight","color":"#ff5252","opacity":0.35},
  "note":{"target":"[[Exam notes]]","section":"## Important","tags":["exam-important"],
          "template":"> [!important] p.{{page}}\n> {{quote}}\n> {{comment}}","mode":"append"},
  "sync":{"markdown":"two-way","pdf":"two-way"} }
```
Templates are plain substitution (no logic, no code). Scripted tools come much later, sandboxed with explicit capabilities (engine undecided). Annotations store `tool.id` + `tool.rev`.
**Testing.** (a) JVM tests in CI: model, anchoring on perturbed text, merge/conflict (property-based), Markdown block round-trip, Excalidraw round-trip, golden files shared with the TypeScript plugin tests. (b) Emulator (extend `pdf-app/smoke`): create annotations, save incrementally, reopen, compare; fixture PDFs with unsupported objects (polygons, widgets, signatures) must keep their bytes. (c) Cross-viewer in CI: render with PDF.js, poppler, mutool and diff. (d) Acrobat/Foxit/Xodo: manual checklist for the user (cannot be automated here). The spec's round trips (PDF->Obsidian->PDF, Obsidian->PDF->Obsidian, drawing->AP->scene, extraction, lists, re-anchoring, conflicts, preservation) each get a test as their phase lands.

## 12. Phases (each shippable on the phone)
1. **Selection + semantic extraction + lists -> Markdown.** MuPDF `StructuredText.highlight/snapSelection/copy` exist (**verified API**, behaviour untested). Steps: (a) long-press selection with handles in `DocumentView`; (b) `annot-model` + sidecar writer + doc identity; (c) Extract as paragraph / heading / quote / list item, list builder with nesting and ordering; (d) companion note writer with managed blocks; (e) vault folder setting. Spikes written into this file: Obsidian API behaviour, Excalidraw file flavours. Works with plain Obsidian, no plugin.
2. Visual annotations via MuPDF (section 7), incremental save, unknown objects preserved, cross-viewer render tests.
3. Sync engine: journal, three-way merge, conflicts, history, re-anchoring.
4. Obsidian plugin: live change detection, navigation back to the annotation, tool settings.
5. Drawings: Excalidraw bridge, images, stamps.
6. Custom-tool UI; scripting design.

## 13. Limits and risks
- MuPDF: no reply API seen, limited rich-text FreeText, appearance fidelity unverified. Raw object editing covers gaps at the cost of care.
- Excalidraw look cannot be matched exactly in PDF (section 11).
- Text extraction is weak on scans and some scripts; anchors fall back to geometry.
- Sidecar-only semantic annotations are invisible to other PDF apps by design.
- Obsidian behaviour (hidden folder access, atomic edits, URI handlers, Excalidraw formats) must be checked against current versions before relying on it.
- Obsidian on the same phone can write the same files at any time; the design only reduces the window (small files, compare-and-swap, managed blocks).
- The plugin cannot be run in Obsidian from CI; it is built in CI and tested by the user in Obsidian Android.
- This is a large program; the phases keep every step usable.

## 14. Open questions
- Where the vault folder is chosen and where companion notes live per document.
- Excalidraw flavour: `.excalidraw.md` (plugin default) vs plain `.excalidraw`.
- Whether the PDF should ever carry the `docId` (default: no, file stays untouched).

## 15. Requests from the first phone test (user, 2026-12-03)
- Fixed: visible `^dk-` ids (blank line before `%% dk:end %%`; notes from older builds are tidied when the PDF opens). Accepted as is: links use the PDF page index (no printed page labels), numerals shown next to bullets.
- **Topic notes (several books, one note), built in B3.** `.dokinote/notes/<id>.json` (`TopicRecord`: title, file) and `Annotation.topic` (empty = the PDF's own note). The note file is `PDF Notes/<title>.md` with frontmatter `dk-note: <id>`; block links already carry the source `doc`, so blocks from any PDF sit side by side. Order inside a topic note (user, 2026-12-03): in the order extracted (`upsert(append = true)`: after the last block, so text the user wrote after the blocks stays below), not page order; a PDF's own note keeps PDF order. A list / line / flow belongs to one PDF and one note (texts from another book start their own group). `VaultStore.save` groups the changed records by target note. Not built: choosing an existing Obsidian note as the topic note, moving an extract between notes, renaming or deleting a topic.
- **Delete and hide.** Per-extract delete (sidecar tombstone, block removed if unedited), "clear this PDF's extracts", hide-marks toggle. The extraction mark is NOT an annotation: grey dotted underline; a coloured highlight is reserved for real highlight annotations (phase 2).
- **Per-PDF "no notes" switch** (doc record flag): annotations stay in the sidecar/PDF, no Markdown is written.
- **Brushes.** Tools = declarative presets (action extract / list / highlight; options unit word|line|paragraph, role, level). Applied by dragging over text; a floating options ribbon sits above the bottom bar. The Extract sheet options become the brush options (phase 6 custom tools). **First version built (side branch, 2026-12-04):** brushes = the Extract sheet kinds (Paragraph, Heading H1-3, Quote, List, Line, Flow) plus a hand (Scroll) that leaves the page alone. A stroke = word-wise drag selection on one page, saved on lift without a sheet. A tap on text stays a tap, so links and the bars keep working. Strokes are queued and saved in painted order; list-like brushes continue the last group of the chosen note until "New ..." is switched on. Undo deletes the last brush extracts. Not yet: unit per stroke (line / paragraph / sentence), highlight brush, user-defined presets, strokes across pages, brushing the same text again to un-extract it.
- **Manual order.** Default stays (document, page, offset; topic notes: order extracted). **Built (2026-12-05):** the order of blocks in the note FILE is what counts and what Obsidian shows. The app's Note view moves blocks (drag / menu) by rewriting the file (`NoteMarkdown.reorder`: a block travels with the free text below it, the part above the first block stays) and records the full order in `TopicRecord.order` (topic notes, all PDFs) or `DocRecord.order` (own note). The record is a snapshot for rebuilding / the plugin; moves made by hand in Obsidian are only in the file until the next app move. New extracts after a move: own note = reading-order insert as before, topic note = appended. Still for the plugin: live drag ordering inside Obsidian that is recorded, per-note `level` (indent) overrides.
- **Line / flow (user, 2026-12-03, built in B2).** A list record with `style` line | flow | vflow: items in the order added, joined by a gap, ` -> ` or stacked with arrows; only the first item carries the page link. Reuses list refs, so delete/edit/links are unchanged. Vertical flow was nearly free with this design; richer flow charts (branches, boxes) would be an Excalidraw/canvas feature, not Markdown.
