# Status: track/pdf-notes
Updated: 2026-12-05 (phase 1: B1-B3, open-in-Obsidian / rename / move and the first brush mode are all merged into this branch; user: "everything works so far for last three builds"; brush trail added, untested).

## Done and verified on the phone
- MuPDF spike app: benchmark, Office open/convert, redaction. Results in docs/tracks/PDF_NOTES.md.
- Build 0.1.0 (user, 2026-12-02): viewer "perfect, no lag, looks good"; file browser looks great; settings and the rest work.
- File browser scroll lag fixed (user: "pretty good now without any lag").

## Verified in CI (emulator smoke test, 2026-12-02, no crash)
- Home, viewer, contents, search highlights, paged mode, sepia/night, password pane, mixed page sizes ran on an x86_64 emulator (screenshots on branch `ci-shots-track-pdf-notes`). Emulator only: says nothing about phone speed.

## Phase 1 stage A: text selection (user tested on the phone 2026-12-02: all works; Bangla is lower priority)
- Long-press selects a word, dragging extends by word, two handles adjust by character (edge drag auto-scrolls), tap or Done clears; bar: Copy, Paragraph, Whole page. One page at a time. Copied text is tidy prose (hyphenated line breaks repaired, ligatures expanded).
- Pure-Kotlin core in `annot-model` (`PageText`): 18 JVM tests pass locally; CI runs them via `annot-tests.yml`.
- Emulator smoke (verified, emulator only): long-press selects the word, `input draganddrop` extends it word-wise over several lines, bar and handles draw (`04b_selection`, `04c_selection_page`, `04d_selection_drag` on `ci-shots-track-pdf-notes`). A long press far from any text line correctly selects nothing.
- Handles are 9 dp teardrops under the line (hit radius 26 dp); size/feel is a guess until the phone test.

## Merged from `track/pdf-notes-next` on 2026-12-05 (user tested the last three builds on the phone: "everything works", no per-feature details given; the side branch is now redundant)
- Extracts panel: "Open the note in Obsidian" (header and row menus; `obsidian://open?vault=<folder name>&file=<path>`; whether Obsidian Android resolves the vault by folder name is UNTESTED), list/line/flow **Rename**, per-text **Move up / Move down** (`Edits.rename`, `Edits.move`). 62 JVM tests pass locally.
- **Brush mode** (user asked 2026-12-04; CI build green at d350817; works per the user's 2026-12-05 summary): bottom-bar "Brush" button opens a floating ribbon above the bar. Brush chips: Scroll (hand: normal reading), Paragraph, Heading (H1-H3), Quote, List (outdent / indent, numbered), Line, Flow (top to bottom). Drag a finger over text: it paints a selection word by word (same as the long-press drag, one page at a time, edge drag auto-scrolls), lifting the finger saves it as an extract with the brush's role, no sheet. A tap on text is still a plain tap (links, bars), a touch on blank space scrolls, two fingers pinch / scroll. List / Line / Flow strokes join the last group in the chosen note; chip "New list/line/flow" starts a new one. Note chip: This PDF / a topic / "New topic..." (created at once). "Undo (n)" deletes the last brush extracts. Strokes are saved one after another in the order painted (`Channel` in `Reader`); a provisional dotted mark shows until saved. Code: `DocumentView` section "brush mode", `ui/viewer/BrushRibbon.kt`, wiring in `ViewerScreen`, `DocNotes.newTopic`. To test: tap Brush, pick Paragraph, drag over a few lines; try Line brush on three short phrases, then "New line"; Undo; Scroll chip to move around.
- **Note view + manual order** (user asked 2026-12-05; decisions: Note view panel, order also kept in the vault records, split view under the PDF; compiled in CI at 69444e8, PDF smoke test green; user tested on the phone 2026-12-05: "works", no details given, so edge cases such as long notes, very many blocks, Obsidian refresh delay are still unreported). Top-bar menu "Note view" or ribbon chip "Live note" opens a panel under the PDF (PDF shrinks; "taller" button; back closes it). It shows the blocks of this PDF's note or any topic note in FILE order, blocks of other PDFs labelled "From <book>" (dimmed), tap = flash in the PDF (own blocks). Move: drag the handle (list scrolls at the edges) or the row menu (top / up / down / bottom); written to the .md at once (Obsidian reloads it) and the full order recorded in `TopicRecord.order` / `DocRecord.order`. A block moves together with the free text written below it (up to the next block); text above the first block stays on top. List refreshes after every save and when the file changes (poll 0.8 s, so edits made in Obsidian show up). While the brush is on, the panel follows the brush's note. The record order is a snapshot written at each app move (nothing reads it back yet; it is there for rebuilding a note and for the plugin). Hand-made moves in Obsidian just change the file and show in the panel.
- **Bug fixed with it:** a PDF whose extracts all went to topic notes never got its vault record (`VaultStore.save` wrote it only for an own note), so it was not found again after reopening (its extracts looked gone, links from the note could not open it). Now always written. Vault data from before the fix may hold orphan `ann/<id>/` folders of such PDFs; tell me if a PDF seems to have lost extracts.
- **Obsidian plugin v0.1.0 + Live to Obsidian** (user chose: page picture with marks, Dokinote copies the plugin in, plus move-extract and open-in-Dokinote commands; WRITTEN, not yet built in CI, UNTESTED on the phone). Design, file format and test notes: `docs/tracks/PDF_NOTES_PLUGIN.md`. App side: `DocSession.renderPage`, `data/LiveMirror.kt` (page.jpg + state.json into `<vault>/.dokinote/live/`), `ViewerScreen` poll loop (250 ms) + top-bar menu item / Settings switch "Live to Obsidian", `data/ObsidianPlugin.kt` + Settings row "Obsidian plugin" (Install / Update). Plugin side: `obsidian-plugin/` (23 node tests green here, tsc clean). To try: install a build, Settings > Notes > Obsidian plugin > Install, in Obsidian Settings > Community plugins turn off restricted mode, reload, enable "Dokinote PDF"; in Dokinote open a PDF, menu > Live to Obsidian; in Obsidian ribbon "Dokinote live view" (or command palette) and use split-screen.
- **Tap a dotted passage** (user chose it as next 2026-12-05; built in CI at 22283c2, PDF smoke test green; user tested on the phone 2026-12-05: "works", no details given). Tap on a dotted mark (finger within 12 dp of the underlined text; page-turn edge zones in page mode excluded; links still win; tap elsewhere first closes the card) lights the passage and shows a card over the page (bottom, or top when the tap was in the lower half): role + topic note + page, quote, comment, Edit (same dialog as the Extracts panel), Show in note (opens the Note view on that note, scrolls to and tints the block for 1.8 s), Delete (confirm). Overlapping marks: up to 3, a chip steps through them. Back or X closes; starting a selection closes it. Code: `DocumentView.marksAt/setExtractions(ids)/pick`, `PassageCard.kt`, `ViewerScreen.tapped`.
- **Brush trail** (user asked 2026-12-05; user tested with the Note view build and said "works"): while a stroke paints, a blue comet (glow, blue core, white spark, bright head dot) follows the finger and thins out in 380 ms (`DocumentView.drawTrail`, ring buffer of the last 96 touch points incl. batched history; no setting yet).

## Phase 1 stage B3: topic notes (built 2026-12-04; CI green at 44c5d10: build, emulator smoke, 61 JVM tests; UNTESTED on the phone)
- Extract sheet has a **Note** row: "This PDF" (own note), an existing topic note, or "New topic" (title). The last choice is remembered (`Prefs.lastTopic`). Topic notes live at `PDF Notes/<title>.md`; new blocks go to the end, in the order extracted; other PDFs can add to the same note. Groups (list / line / flow) are per PDF and per note. The Extracts panel shows "→ topic title" on extracts that go to a topic note; delete/edit work the same.
- 61 JVM tests pass locally (new: topic note across two PDFs, foreign file protection, append order, topic JSON round trip). A test caught the topic id not being written to the sidecar; fixed.
- Not done: use an existing Obsidian note as a topic note, move an extract to another note, rename/delete a topic, cross-PDF groups.

## Phase 1 stage B1: first phone test (user, 2026-12-03, screenshots of the note and the tinted PDF)
- Verified by user: `dokinote://` links in Obsidian Android open this app (no fallback needed). Text typed in the note survives later extracts, both outside and inside managed blocks. Quote callout looks fine. Green tint shows the extracted passages. Vault picker and writing to the vault worked.
- Verified from screenshots: hyphenated line breaks are repaired in the note, two-column reading order is right, 4-level nesting (I. / A. / 1. / a)) renders with correct indents and a p.N link per item, notes are in reading order, a comment prints as its own paragraph.
- Defects seen (inferred causes, not yet fixed):
  1. `^dk-xxxx` block ids show as visible text at the end of each block (paragraph, last list item, and as a stray line under the quote callout). Likely cause: `%% dk:end %%` sits on the line right after the id, so Obsidian no longer sees the id as ending its block. Probable fix: blank line before the end marker (parser must accept both forms).
  2. Link says p.312 but the book prints 316 on that page (PDF index vs printed page label). There is no page-label support yet; MuPDF can supply labels.
  3. Quote text keeps the trailing comma of the selection ("...is heart failure,"). Nit.
  4. Bullet markers plus the printed numerals ("- I. Increased...") look doubled. Design choice, user may want the numerals stripped when Numbered is off.
- User decisions on the above: visible ids must be fixed (done in code, see below); wrong page number and doubled numerals are accepted for now.
- Fixed 2026-12-03 (CI build + phone check pending): block layout now has a blank line before `%% dk:end %%`; `NoteMarkdown.normaliseLayout` and `VaultStore.tidyNote` (called from `DocNotes.refresh`) migrate old notes on open. 49 JVM tests pass locally. Verify on the phone: ids hidden in reading view.

## User requests after the first phone test (2026-12-03; details in design doc section 15)
- Quick (B2): delete one extract / clear a PDF's extracts / hide marks; marker = grey dotted underline instead of green tint (real highlights come with annotations); per-PDF "no notes" switch.
- Design change (B3): topic notes fed by several books (note record + assignment). User chose: topic-note order = order extracted (single-book notes stay in PDF order). Build order chosen by user: B2 (delete/hide) first, then topic notes (B3).
- Brushes: first version built on the side branch (see above); a highlight brush and user-defined brush presets come with annotations (phase 2 / 6). Later: live manual ordering from Obsidian (plugin phase).

## Phase 1 stage B2 (built 2026-12-03 evening; CI green at 4137774: Android build, emulator smoke, 57 JVM tests; UNTESTED on the phone; APK on the nightly pre-release)
- Top-bar menu "Extracts": list of this PDF's extracts and lists in note order; tap jumps and flashes; per-row menu edits (comment, role, nesting) or deletes; "Clear all"; "Notes for this PDF" switch (Extract button disappears); "Dotted marks" switch (also in Options / Settings). Deleting removes the note block even if the user edited it (user asked for this after the phone test, 2026-12-04); the edited text is saved to `.dokinote/history/<id>/removed-<hash>.md`. Editing from the app still leaves a user-edited block alone.
- Marks are now a grey dotted underline, not a tint (real highlights come with annotations).
- New list styles via the Extract sheet kinds **Line** (texts side by side with a gap), **Flow** (side by side with arrows, optional "Top to bottom" = vertical flow), only the first text carries the p.N link. Same list records (`Annotation.style` = "" | line | flow | vflow), so delete/edit/jump work the same.
- Phone test 2026-12-04: delete works, Line / Flow → / Flow ↓ render right in Obsidian, other things fine; deleting an edited block did not work (fixed, see above, untested). Open question to user: last item in his flow began "fficient" (selection start or ligature bug?).
- 57 JVM tests pass locally (new: Edits, chains, delete with edited block, layout migration).
- Not done: tap a dotted passage to act on it, rename a list/line, reorder items, printed page labels, topic notes (B3).

## Phase 1 stage B1: extract to Obsidian notes (CI build, 45 JVM tests and emulator smoke green at 91d7672)
- Selection bar has "Extract to notes": sheet picks paragraph / heading (H1-3) / quote / list item (existing or new list, numbered or not, nesting level 0-4) plus an optional comment. First use asks for the vault folder (in-app picker: detected vaults with `.obsidian`, or browse; also Settings > Notes).
- Writes `<vault>/.dokinote/{docs,ann,history}` (canonical JSON, atomic writes, old revisions kept) and `<vault>/PDF Notes/<title>.md` (managed blocks `%% dk:begin ... %%`, reading order, text outside blocks never touched, a block the user edited is left alone and reported). Extracted passages are tinted green in the viewer.
- Note links `[p.12](dokinote://open?doc=<docId>&page=12&ann=<annId>)` open this app at the passage (manifest intent filter, `AppViewModel.openNoteLink`, `DocumentView.flash`). The PDF is found through the doc record's `paths` (paths seen when the PDF was opened).
- Document identity = fingerprint (page count + first/last page text); scans without text only match by file name.
- 45 JVM tests pass locally (`annot-model` 36, `annot-vault` 9): JSON, records with unknown-field preservation, Markdown render/escape/upsert/conflict/remove, vault IO.
- NOT built yet: editing/deleting extracts in the app (data layer supports it), tapping a tinted passage, list reordering, reading Markdown edits back (sync), Obsidian plugin.
- Still untested on the phone: escaped special characters in real notes, a second PDF in the same vault, a scanned PDF without text, extracting after the PDF was moved (paths/fingerprint match).

## Shared files touched (additive)
- `.github/workflows/android.yml`: one Node step (guarded by `hashFiles('obsidian-plugin/package-lock.json')`) that tests/builds the plugin and copies it into the PDF app's assets; `.gitignore`: generated assets + plugin build log.
- `gradle/libs.versions.toml`: coroutines + compose foundation/animation (block commented `track/pdf-notes`).
- `docs/THIRD_PARTY.md` created here too (the office branch has its own; merge by combining the tables).
- `CLAUDE.md`: one-line documentation rule.
- `.github/workflows/pdf-smoke.yml` + `tools/smoke_wait.sh` (new files): emulator smoke test; scripts in `pdf-app/smoke/`. Output (screenshots, UI text dumps, logcat) on branch `ci-shots-track-pdf-notes`. `smoke_wait.sh` takes an optional workflow name.
- `.github/workflows/annot-tests.yml` (new): runs `:annot-model:test :annot-vault:test`; summary on branch `ci-tests-track-pdf-notes`.
- `pdf-app/src/main/AndroidManifest.xml`: second VIEW intent filter for `dokinote://open` (app-track file).
- `settings.gradle.kts` (`include(":annot-model")`, `include(":annot-vault")`), root `build.gradle.kts` (`kotlin.jvm` plugin, apply false), `gradle/libs.versions.toml` (`kotlin-test`, `kotlin-jvm`), new modules `annot-model` and `annot-vault` (pure Kotlin/JVM, no Android).

## Known gaps / ideas
- No thumbnails grid, no bookmarks, no rename/delete in the file browser (ask the user first).
- Reflowable formats (docx/epub) only render as MuPDF lays them out; not a goal of this app.
- Tile and gesture tuning, memory use and smoothness on the vivo Y29 are unmeasured.

## Next
1. Waits for the Obsidian plugin: mirroring the current page / selection / brush live inside Obsidian, recording hand-made moves from Obsidian in the vault records, per-note indent overrides.
2. Candidates, ask the user which first (user said: continue; picked the Obsidian plugin 2026-12-05): existing-note topics, printed page labels, brush refinements (unit line / paragraph per stroke, highlight brush, trail setting), cross-page strokes, Excalidraw bridge.
