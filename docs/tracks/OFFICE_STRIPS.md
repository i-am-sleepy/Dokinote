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
| Home > Paragraph | bullets, numbering, multilevel list, indent, sort, show marks, align, line spacing, space before / after, shading, borders | align, indent, line spacing, list level done 0.5.2; **bullets / numbering (needs numbering.xml merge), space before / after, shading, borders not started** |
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

## Strip 1: Home > Font (specified, to build next)

```
### Home > Font
Functions:
  font name            .uno:CharFontName (args CharFontName.FamilyName)            <w:rFonts w:ascii w:hAnsi w:eastAsia w:cs>
  case                 .uno:ChangeCaseToUpper / ToLower / SentenceCase / CapitalizeEveryWord / ToggleCase   changes the TEXT (a text edit)
  all caps / small caps .uno:CaseMapAllCaps (SmallCaps)                             <w:caps/> / <w:smallCaps/>
  double strikethrough .uno:DoubleStrikeout                                          <w:dstrike/>
  underline styles     .uno:UnderlineDouble / UnderlineDotted ...                     <w:u w:val="double|dotted|dash|wave ..."/>
  character spacing    CharKerning property (the command is to be confirmed with the UNO script)  <w:spacing w:val="..."/>
  shadow / outline     .uno:Shadowed / .uno:OutlineFont                               <w:shadow/> / <w:outline/>
  clear formatting     .uno:ResetAttributes                                           removes the direct run properties
Merge:   make EVERY run property (all children of w:rPr) tracked, not only b i u sz color highlight shd strike vertAlign:
         `EXT_PROPS` becomes the whole schema list; clear formatting then falls out (all removed).
Phone UI: Text tab, grouped: Font name (window with a searchable list: the document's fonts first, then installed, recent fonts),
         Case (window with 5 choices), Effects (window: small caps, all caps, double strike, shadow, outline), Underline style
         (window), Spacing (window with expanded / condensed / normal), Clear formatting (button).
Tests:   merge tests per property, real MRCP.docx via UNO script, font list = FontScan names with original case.
Status:  not started (waiting for the user's confirmation of the choices below)
```
