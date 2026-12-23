# Office editor: porting the PC functions strip by strip

Owner of this list: Claude A (editing). The user wants every function of the PC office suite, adapted to the phone UI, built in small
segments ("strips": one group of a PC ribbon, such as Word's Home > Font) so each one is done properly and so other agents can take one
each later. The user decides the order and every important design choice (ask first, discuss options).

## Rules for every strip

1. **Round trip first.** A change must survive being saved into the ORIGINAL file and opened in MS Office and WPS. The editor never
   re-writes the whole file: it takes LibreOffice's export of the edited document (B1) and of the document as loaded (B0), and writes only
   the differences into the original (`lok/DocxMerge.kt`). A strip is not done until its change is carried by the merge, in OOXML schema
   order, with tests.
2. **When a change cannot be carried** the app asks the user each time (decision of 2026-12-13): "Save with LibreOffice" (lossy, shown with
   the reason) or "Don't save". Never save lossy silently.
3. **One strip = one pull request-sized change**: ribbon buttons (phone UI in `ui/editor`), UNO commands, merge support, JVM tests, a line
   in `status/office.md`.
4. **Phone UI**: a tab of the bottom ribbon shows the strip's tools on the vertical ribbon; each button has a long-press hint with the
   function name; options with several choices open a window next to the button (`ui/kit/Ribbon.kt`: `RibbonButton`, `WindowButton`).
5. **State**: buttons show their on/off state from the engine's state callbacks (`ViewerActivity.onState`).

## Strip template (copy for each new strip)

```
### <Ribbon> > <Strip>
Functions:      PC function -> LibreOffice command (UNO) -> OOXML element(s) it changes
Merge:          what DocxMerge must carry (run / paragraph property, numbering.xml, styles.xml, a new part ...)
Phone UI:       which tab, which buttons / windows
Tests:          JVM tests (tools/jvm-tests), real-file check with tools/ UNO script
Status:         not started / in progress / done (version)
```

## Map of the PC ribbon (Word / LibreOffice Writer) and where we are

| Ribbon > strip | Functions | State |
|---|---|---|
| Home > Clipboard | cut, copy, paste, paste special, format painter | cut / copy / paste (plain text) done 0.6.0; paste special, format painter not started |
| Home > Font | font name, size, bold, italic, underline (+styles, colour), strikethrough, double strikethrough, super / subscript, case, small caps, all caps, text colour, highlight, character spacing, text effects, clear formatting | size, bold, italic, underline, strikethrough, super / subscript, colour, highlight done (0.5.0 / 0.6.0); **font name, case, caps / small caps, double strike, underline styles, spacing, clear formatting: next strip** |
| Home > Paragraph | bullets, numbering, multilevel list, indent, sort, show marks, align, line spacing, space before / after, shading, borders | align, indent, line spacing, list level done 0.5.2; space before / after (`.uno:ParaspaceIncrease` / `Decrease`) and shading (`.uno:BackgroundColor`) done 0.7.1; the merge carries EVERY paragraph property except style / section; bullets, numbering and multilevel presets (LibreOffice's 7 + 7 + 7, `.uno:SetBullet` / `SetNumber` / `SetOutline`, remove with `.uno:RemoveBullets`) built 0.8.0 with the numbering.xml merge; **per-level list editor, restart / continue numbering and border buttons not started** |
| Home > Styles | apply a style, style gallery, modify a style | not started (needs styles.xml merge) |
| Home > Editing | find, replace, select all | select all done; find / replace not started (find is Claude B's search) |
| Insert > Pages | page break, cover page, blank page | not started |
| Insert > Tables | insert table, rows / columns, merge cells, borders, shading, table styles | not started (large) |
| Insert > Illustrations | picture, shapes, chart, SmartArt | not started (large) |
| Insert > Links | hyperlink, bookmark, cross-reference | not started |
| Insert > Header & Footer | header, footer, page number | not started |
| Insert > Text | text box, WordArt, date / time, fields, equation | not started |
| Insert > Symbols | special characters, equation | not started |
| Layout > Page setup | margins, orientation, size, columns, breaks, line numbers | not started |
| Layout > Arrange | wrap text, position, order | not started |
| References | table of contents, footnote, endnote, citations, captions | not started |
| Review > Proofing | spell check, word count, language | not started |
| Review > Comments | new / delete / reply | not started |
| Review > Tracking | track changes, accept / reject | not started (large; changes the whole save model) |
| View | zoom, page layout, ruler, navigation pane | zoom by pinch; rest not started |
| Calc / Impress | spreadsheet and slide editing | out of scope until Writer is in good shape |

## Strip 1: Home > Font (built in 0.7.0, untested on the phone)

What it does (commands verified with desktop LibreOffice 24.2 through a UNO script on the real MRCP.docx):

| Function | Command | Written into the original as |
|---|---|---|
| font name (searchable list, each name in its own font, document fonts first, recent, all installed) | `.uno:CharFontName` (`CharFontName.FamilyName`) | `<w:rFonts>` replaced by LibreOffice's attributes (theme attributes of that run go away so the new name wins); a font the original's `fontTable.xml` lacks is added there, charset hint changes are ignored |
| size (list, larger, smaller) | `.uno:FontHeight`, `.uno:Grow`, `.uno:Shrink` | `<w:sz>` |
| bold, italic, underline | `.uno:Bold`, `.uno:Italic`, `.uno:Underline` | `<w:b>`, `<w:i>`, `<w:u>` |
| underline styles: double, dotted | `.uno:UnderlineDouble`, `.uno:UnderlineDotted` | `<w:u w:val="double|dotted">` |
| strikethrough, superscript, subscript | `.uno:Strikeout`, `.uno:SuperScript`, `.uno:SubScript` | `<w:strike>`, `<w:vertAlign>` |
| small capitals, shadow, outline | `.uno:SmallCaps`, `.uno:Shadowed`, `.uno:OutlineFont` | `<w:smallCaps>`, `<w:shadow>`, `<w:outline>` |
| case: UPPERCASE, lowercase, Sentence, Capitalize Each Word, tOGGLE | `.uno:ChangeCaseToUpper` / `ToLower` / `ToSentenceCase` / `ToTitleCase` / `ToToggleCase` | a text edit (the formatting of the original runs is kept) |
| character spacing (-1, -0.5, 0, +1, +3 pt) | `.uno:Spacing` (`Spacing` in 1/100 mm) | `<w:spacing w:val>` (twips) |
| text colour, highlight | `.uno:Color`, `.uno:BackColor` | `<w:color>`, `<w:shd>` |
| clear formatting | `.uno:ResetAttributes` | every run property removed (all of them are compared) |

Merge: `EXT_PROPS` is now every child of `w:rPr` except the style reference, b, i, u (35 names), so ANY run property change is carried and clear formatting works.

Not possible with LibreOffice commands (checked): double strikethrough (`.uno:DoubleStrikeout` does nothing), all capitals as a property (`.uno:Caps`, `.uno:UpperCase` do nothing; use "UPPERCASE" which changes the text), underline styles other than double / dotted (`.uno:UnderlineDash` did nothing). Not built: underline colour, text effects (glow, reflection), character scale, kerning, emboss / engrave.
