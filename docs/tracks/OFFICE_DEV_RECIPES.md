# Office track: development recipes (what the sandbox can and cannot do)

These were worked out while building the fixups and the non-destructive save. They let an assistant without a phone
reproduce what LibreOffice 26.2 (the app's engine) does with a document.

## Run LibreOffice 26.2 on a Linux sandbox
- Download the x86_64 AppImage `LibreOffice-still-base_26.2.7-4-archimage5.0-x86_64.AppImage` from the GitHub releases of
  `ivan-hc/LibreOffice-appimage` (api.github.com lists them; github.com downloads work from the sandbox), `chmod +x`,
  then `./x.AppImage --appimage-extract`.
- Run it with `export FONTCONFIG_FILE=/etc/fonts/fonts.conf SAL_USE_VCLPLUGIN=svp` and
  `squashfs-root/AppRun --headless -env:UserInstallation=file:///tmp/profile --convert-to <fmt> --outdir <dir> <file>`.
- Works: `png` (page 1 only; the PageRange option is ignored), `fodt`/`odt`, `docx` export. Does NOT work: `pdf` (write
  error 16). For PDFs and page by page layout use the sandbox's own LibreOffice 24.2 (`/mnt/skills/public/pptx/scripts/office/soffice.py`).
- To check a page in the middle of a document, cut the document at the first element of that page (see how the status
  file's page-break section did it) and render page 1.

## Make REAL edits and exports with 26.2 (no Python in the AppImage, so use a Basic macro)
1. Initialise a profile once: `AppRun --headless --terminate_after_init -env:UserInstallation=file:///tmp/p2`.
2. Overwrite `/tmp/p2/user/basic/Standard/Module1.xba` with a macro (`Sub Run`) that loads the file (Hidden=True),
   `storeToURL("...b0.docx", FilterName="MS Word 2007 XML")`, edits through the text API (`doc.findFirst`, `r.String = ...`,
   `r.CharWeight`, `insertControlCharacter(PARAGRAPH_BREAK)`), stores `b1.docx`, closes, and calls `StarDesktop.terminate()`.
3. Run `AppRun --headless --norestore -env:UserInstallation=file:///tmp/p2 "macro:///Standard.Module1.Run"`.
This is how `DocxMerge` was checked against real exports (7 scenarios, all merged).

## JVM checks and a Kotlin compiler without Gradle
- `kotlinc` zip from github.com/JetBrains/kotlin/releases (e.g. v2.2.20) runs in the sandbox; `DocxFixups.kt` and
  `DocxMerge.kt` use only the JDK, see tools/jvm-tests/README.md.
- Android specific code (viewer, service) can only be compiled by CI: push to track/office and run `tools/ci_wait.sh`.
