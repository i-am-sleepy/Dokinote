# Rendering repros for LibreOffice patches

- `lokpaint.c`: paints one page of a document with LibreOfficeKit tiles (the same call the viewer uses) into a raw BGRA file.
  `LOK_PROGRAM_DIR=<libreoffice>/program ./lokpaint file:///path/doc.docx <page> out.raw`, then `raw2png.py out.raw out.png`.
- `box-over-shapes.docx`: synthetic stand-in (dummy text, no real content) for a WPS-made page: a shaded rectangle with two
  transparent text boxes on top. Desktop LibreOffice 24.2 draws the text; the Android 26.2 engine on the phone shows an empty box.
- `.github/workflows/lo-repro.yml` renders it with desktop 24.2 (apt) and the latest desktop 26.2 (TDF deb) and publishes the
  PNGs to branch `ci-log-lo-repro`, to tell a 26.2 regression from an Android-only problem.

## Phone experiment pack (`box-variants.zip`, sources in `variants/`)
Open each file in the viewer on the reference phone and note whether the box text shows. Desktop 24.2 and 26.2 show the text for `v0`.
`v0` as is - `v1` no grey rectangle (text boxes only) - `v2` rectangle only - `v3` rectangle behind text - `v4` text boxes with white
fill instead of no fill - `v5` wrap square instead of none - `v6` no VML fallback. Which ones show text tells what the Android engine trips on.
