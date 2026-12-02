# Changes to LibreOffice (structural log)

Baseline: LibreOffice **26.2.7.3** (git tag `libreoffice-26.2.7.3` of https://github.com/LibreOffice/core). Until the first patch
below exists, the app uses the unmodified TDF Viewer libraries (see `docs/THIRD_PARTY.md`).

## How we change LibreOffice
- Every change is ONE patch file `office-lo/patches/NNNN-short-name.patch` (`git format-patch` style) against the baseline tag, applied in order by `.github/workflows/lo-build.yml` after cloning. Never edit the clone by hand.
- Every patch gets an entry below, kept to this shape (max ~8 lines): **what / why / files / how to test / performance / upstreamable (yes, no, maybe)**.
- Prefer small, upstream-shaped patches (MPL-2.0; the Java binding file `LibreOfficeKit.java` is already modified, see `docs/THIRD_PARTY.md`).
- Build/run: edit `office-lo/trigger.txt` (`stage=configure` or `stage=build`), push, read the log from branch `ci-log-lo-build` (`tools/lo_build_wait.sh`).

## Build facts (2026-11-29)
- The unmodified 26.2.7.3 tag builds for Android arm64 on a free GitHub runner (ubuntu-24.04, NDK 27, 4 cores) in about 1 h 50 min cold, including the Android app APK; configure worked on the first try with `--with-distro=LibreOfficeAndroid --host=aarch64-linux-android`. ccache (8 GB) is saved after every run, also failed or timed-out ones.
- `.github/workflows/lo-build.yml` publishes the engine APK (libs + assets) to the release `lo-engine` (`lo-engine.apk`, `.sha256`, `lo-engine.info.txt` listing the patches) and builds the Dokinote office app with it into the pre-release `nightly-office-own` (same package/signature as the normal dev build, installs over it). `tools/fetch_lok_apk.sh` takes `LOK_APK_LOCAL` and `LOK_SKIP_SHA=1`; the app re-unpacks its engine data when `assets/engine-id.txt` changes.

## Log
(no patches yet; the first own-engine build is unmodified and exists to prove the pipeline)

## Planned patches (priority order, from real documents)
1. **Generic OOXML pass-through** (`writerfilter`, `oox`, `sw/source/filter/ww8/docxattributeoutput`): capture unknown elements/attributes as serialized XML attached to the nearest model object (paragraph, run, table, section, drawing) in the existing InteropGrabBag, re-emit them on DOCX export. Biggest round-trip gain.
2. **List numbering across separate one-cell tables** continues like Word/WPS (seen: 8-12, 13-16 in Word/WPS, 4-8, 5-8 in LibreOffice).
3. **Shapes/text boxes anchored to paragraphs in tile rendering** (shaded box with two transparent text boxes shows empty on the phone, correct in desktop 24.2).
4. **Extended charts (chartex)** import, **SmartArt** better fallback.
5. **Per-script font fallback** for Bengali and other complex scripts, metric-aware.
6. Android specifics: startup time (service registration), memory (cache limits), first-page-early API for very long documents.
