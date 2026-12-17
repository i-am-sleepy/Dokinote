#!/usr/bin/env bash
# Runs on the CI runner against the emulator (called by android-emulator-runner). Deliberately NOT `set -e`:
# a missing element must not stop the later steps. The only hard failures are a crash or a dead process.
PKG=app.dokinote.pdf
OUT=smoke-out
HERE=pdf-app/smoke
mkdir -p "$OUT/pdfs"
APK=$(ls pdf-app/build/outputs/apk/debug/*.apk | head -1)

shot() { sleep "${2:-2}"; adb exec-out screencap -p > "$OUT/$1.png"; python3 $HERE/ui.py list > "$OUT/$1.txt" 2>&1; echo "shot $1"; }
tap() { python3 $HERE/ui.py tap "$@" | tee -a "$OUT/steps.txt"; sleep "${WAIT:-1.5}"; }
swipe() { adb shell input swipe "$@"; sleep 1; }
key() { adb shell input keyevent "$1"; sleep 1; }
view() { adb shell am start -a android.intent.action.VIEW -d "file:///sdcard/Download/$1" -t application/pdf $PKG >/dev/null; }

python3 $HERE/make_pdfs.py "$OUT/pdfs"
adb shell wm size 720x1608
adb shell wm density 280
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell input keyevent 82
adb install -r "$APK" || exit 1
adb shell appops set $PKG MANAGE_EXTERNAL_STORAGE allow
for f in "$OUT"/pdfs/*.pdf; do adb push "$f" /sdcard/Download/ >/dev/null; done
adb logcat -c

# 1. Home (light), covers, then dark
adb shell am start -n $PKG/app.dokinote.MainActivity >/dev/null
shot 01_home 10
shot 01b_home_covers 6
adb shell cmd uimode night yes
shot 02_home_dark 4
adb shell cmd uimode night no
sleep 2

# 2. Viewer: open sample.pdf from the list
tap "sample.pdf" --contains
shot 03_viewer 5
swipe 360 1300 360 400 300
swipe 360 1300 360 400 300
shot 04_scrolled 2
# 2b. Text selection (annotation track, phase 1): long press on text, then use the selection bar
adb shell input swipe 300 1100 300 1100 900; sleep 1
shot 04b_selection 2
tap "Whole page"
shot 04c_selection_page 2
tap "Copy"
tap "Done"
# long press then drag (word-wise extension); `input draganddrop` holds first, then moves
adb shell input draganddrop 120 1030 520 1190 1500; sleep 1
shot 04d_selection_drag 2
tap "Copy"
tap "Done"
adb shell input tap 360 800; sleep 0.15; adb shell input tap 360 800
shot 05_double_tap_zoom 3
adb shell input tap 360 800; sleep 0.15; adb shell input tap 360 800; sleep 1
adb shell input tap 360 800
shot 06_chrome_toggled 2
adb shell input tap 360 800
sleep 1

# 3. Panels
tap "Contents"
shot 07_contents 2
key 4
tap "Options"
shot 08_options 2
key 4
tap "Search in document"
adb shell input text "Lorem"
shot 09_search 4
key 4
key 4

# 4. Page mode, swipe, colours
tap "Scroll"
shot 10_paged 3
swipe 600 800 100 800 200
shot 11_paged_next 3
tap "White"
shot 12_sepia 2
tap "Sepia"
shot 13_night 2
tap "Night"
sleep 1
tap "More"
shot 14_menu 2
tap "Go to page"
adb shell input text "30"
shot 15_jump 2
key 66
shot 16_after_jump 3

# 5. Mixed page sizes, password file
key 4; key 4
view mixed.pdf
shot 17_mixed 5
view locked.pdf
shot 18_password 5
adb shell input text "wrong"
key 66
shot 19_wrong_password 3
tap "Password"
adb shell input keyevent KEYCODE_MOVE_END
for i in 1 2 3 4 5; do adb shell input keyevent KEYCODE_DEL; done
adb shell input text "test"
key 66
shot 20_unlocked 5

# 6. Back to home, settings
key 4; key 4
tap "Settings"
shot 21_settings 3

# 6b. The Outline + Bookmarks screen on a PDF that has a contents list (outline.pdf); looked at in the screenshots.
adb push "$OUT/pdfs/selftest/outline.pdf" /sdcard/Download/outline-ui.pdf >/dev/null
view outline-ui.pdf
shot 30_outline_doc 5
tap "Bookmark this page"
shot 31_bookmarked 2
tap "Contents"
shot 32_outline_screen 3
tap "Search"
adb shell input text "mem"
shot 33_outline_search 2
key 4; key 4
tap "EDIT"
shot 34_outline_edit 2
tap "Cells"
shot 35_outline_picked 2
tap "Add"
shot 36_outline_add_dialog 2
tap "Cancel"
tap "DONE"
tap "Bookmarks"
shot 37_bookmarks_tab 2
tap "EDIT"
shot 38_bookmarks_edit 2
tap "DONE"
key 4; key 4

# 6c. The page grid on a six-page PDF: browse, edit (select, delete, turn), the Add menu and dialog, apply; the file is checked afterwards (check_pages.py ui).
adb push "$OUT/pdfs/selftest/pages.pdf" /sdcard/Download/pages-ui.pdf >/dev/null
view pages-ui.pdf
shot 40_pages_doc 5
tap "More"
shot 41_menu_with_pages 2
tap "Edit pages"
shot 41b_pages_submenu 2
tap "Page thumbnails"
shot 42_pages_grid 3
tap "Edit pages"
shot 43_pages_edit 2
tap "2"
tap "Delete"
shot 44_pages_deleted_b 2
tap "3"
tap "Turn clockwise"
shot 45_pages_turned_d 2
tap "Page options"
shot 45b_pages_menu 2
tap "Duplicate"
shot 45c_pages_duplicated_d 2
tap "Add pages"
shot 46_pages_add_menu 2
tap "Blank page"
shot 47_pages_add_dialog 2
tap "CANCEL"
key 4
shot 48_pages_apply_dialog 2
tap "APPLY"
shot 49_pages_applied 8
adb pull /sdcard/Download/pages-ui.pdf "$OUT/pages_ui_after.pdf" >/dev/null
key 4; key 4

# 6d. Extract through the real screens: the new PDF must land in the Dokinote folder (/sdcard/Dokinote), not next to the original.
view pages-ui.pdf
shot 50_extract_doc 5
tap "More"
tap "Edit pages"
tap "Extract pages"
shot 51_extract_grid 3
tap "1"
tap "2"
shot 52_extract_picked 2
tap "EXTRACT" --contains
shot 53_extract_made 6
tap "CLOSE"
adb shell ls -la /sdcard/Dokinote/ > "$OUT/dokinote_folder.txt" 2>&1
adb pull "/sdcard/Dokinote/pages-ui (pages 1, 2).pdf" "$OUT/extract_ui.pdf" >/dev/null
adb shell ls /sdcard/Download/ > "$OUT/download_listing.txt" 2>&1
key 4; key 4

# 7. Marks written into a PDF (PdfMarks, debug-only receiver): add four, take one out, rewrite one, refuse an encrypted PDF.
# Each result is checked with PyMuPDF, an independent reader; failures are listed in marks.txt and fail the run.
ST=/sdcard/Download/dokinote-selftest
adb shell mkdir -p $ST
adb push "$OUT/pdfs/selftest/marks.pdf" $ST/ >/dev/null
adb push "$OUT/pdfs/selftest/locked.pdf" $ST/ >/dev/null
adb push "$OUT/pdfs/selftest/outline.pdf" $ST/ >/dev/null
for f in pages.pdf other.pdf pic.png; do adb push "$OUT/pdfs/selftest/$f" $ST/ >/dev/null; done
selftest() { adb shell am broadcast -n $PKG/app.dokinote.SelfTestReceiver --es path "$ST/$1" --es step "$2" --ei n "${3:-6}" --ei notes "${4:-0}" >/dev/null; sleep 6; }
MARKS_BAD=0
mkdir -p "$OUT/marks"
selftest marks.pdf add
adb pull $ST/marks.pdf "$OUT/marks/after_add.pdf" >/dev/null
python3 $HERE/check_marks.py added "$OUT/marks/after_add.pdf" "$OUT/pdfs/selftest/marks.pdf" > "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest marks.pdf remove
adb pull $ST/marks.pdf "$OUT/marks/after_remove.pdf" >/dev/null
python3 $HERE/check_marks.py removed "$OUT/marks/after_remove.pdf" "$OUT/pdfs/selftest/marks.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest marks.pdf rewrite
adb pull $ST/marks.pdf "$OUT/marks/after_rewrite.pdf" >/dev/null
python3 $HERE/check_marks.py rewritten "$OUT/marks/after_rewrite.pdf" "$OUT/pdfs/selftest/marks.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest locked.pdf add
adb pull $ST/locked.pdf "$OUT/marks/locked_after.pdf" >/dev/null
python3 $HERE/check_marks.py untouched "$OUT/marks/locked_after.pdf" "$OUT/pdfs/selftest/locked.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
# 7b. Outline written into a PDF (PdfOutline): rename, delete, move, change a page, add; then once more on the result; an encrypted PDF is refused.
selftest outline.pdf outline
adb pull $ST/outline.pdf "$OUT/marks/outline_after_1.pdf" >/dev/null
python3 $HERE/check_outline.py edited "$OUT/marks/outline_after_1.pdf" "$OUT/pdfs/selftest/outline.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest outline.pdf outline2
adb pull $ST/outline.pdf "$OUT/marks/outline_after_2.pdf" >/dev/null
python3 $HERE/check_outline.py edited2 "$OUT/marks/outline_after_2.pdf" "$OUT/pdfs/selftest/outline.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest locked.pdf outline
adb pull $ST/locked.pdf "$OUT/marks/locked_after_outline.pdf" >/dev/null
python3 $HERE/check_outline.py untouched "$OUT/marks/locked_after_outline.pdf" "$OUT/pdfs/selftest/locked.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
# 7c. Page tools (PdfPages): delete + turn + move; add a blank page, a picture and a page of another PDF; extract; delete again; an encrypted PDF is refused.
selftest pages.pdf pages1 6
adb pull $ST/pages.pdf "$OUT/marks/pages_after_1.pdf" >/dev/null
python3 $HERE/check_pages.py pages1 "$OUT/marks/pages_after_1.pdf" "$OUT/pdfs/selftest/pages.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest pages.pdf pages2 5
adb pull $ST/pages.pdf "$OUT/marks/pages_after_2.pdf" >/dev/null
python3 $HERE/check_pages.py pages2 "$OUT/marks/pages_after_2.pdf" "$OUT/marks/pages_after_1.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest pages.pdf extract 8
adb pull $ST/extracted.pdf "$OUT/marks/pages_extracted.pdf" >/dev/null
python3 $HERE/check_pages.py extract "$OUT/marks/pages_extracted.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest pages.pdf pages3 8
adb pull $ST/pages.pdf "$OUT/marks/pages_after_3.pdf" >/dev/null
python3 $HERE/check_pages.py pages3 "$OUT/marks/pages_after_3.pdf" "$OUT/marks/pages_after_2.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest locked.pdf pages1 3
adb pull $ST/locked.pdf "$OUT/marks/locked_after_pages.pdf" >/dev/null
python3 $HERE/check_pages.py untouched "$OUT/marks/locked_after_pages.pdf" "$OUT/pdfs/selftest/locked.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
python3 $HERE/check_pages.py ui "$OUT/pages_ui_after.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
python3 $HERE/check_pages.py ui-extract "$OUT/extract_ui.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
if grep -q "pages-ui (page" "$OUT/download_listing.txt"; then echo "FAIL extract: a file was left next to the original" >> "$OUT/marks.txt"; MARKS_BAD=1
else echo "PASS extract: nothing was left next to the original" >> "$OUT/marks.txt"; fi

# 7e. Duplicate page: a turned page and B are copied, then the original B is deleted; the copy of a heavy page shares its picture.
adb push "$OUT/pdfs/selftest/pages.pdf" $ST/dup.pdf >/dev/null
selftest dup.pdf dup1 6
adb pull $ST/dup.pdf "$OUT/marks/dup_after.pdf" >/dev/null
python3 $HERE/check_pages.py dup1 "$OUT/marks/dup_after.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
adb push "$OUT/pdfs/selftest/size.pdf" $ST/sized.pdf >/dev/null
selftest sized.pdf dup2 12
adb pull $ST/sized.pdf "$OUT/marks/sized_dup2.pdf" >/dev/null
selftest sized.pdf dup3 13
adb pull $ST/sized.pdf "$OUT/marks/sized_dup3.pdf" >/dev/null
python3 $HERE/check_dup.py size "$OUT/pdfs/selftest/size.pdf" "$OUT/marks/sized_dup2.pdf" "$OUT/marks/sized_dup3.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1

# 7d. Deleting pages must give their bytes back (size.pdf: classic file, size_o.pdf: object streams): add two heavy picture pages,
# delete them again, then delete the heavy page that a contents entry and a link point at.
adb push "$OUT/pdfs/selftest/bigpic.png" $ST/ >/dev/null
for f in size size_o; do
  adb push "$OUT/pdfs/selftest/$f.pdf" $ST/ >/dev/null
  selftest $f.pdf size1 12
  adb pull $ST/$f.pdf "$OUT/marks/${f}_added.pdf" >/dev/null
  selftest $f.pdf size2 14
  adb pull $ST/$f.pdf "$OUT/marks/${f}_deleted.pdf" >/dev/null
  selftest $f.pdf size3 12
  adb pull $ST/$f.pdf "$OUT/marks/${f}_heavy.pdf" >/dev/null
  python3 $HERE/check_size.py $f "$OUT/pdfs/selftest/$f.pdf" "$OUT/marks/${f}_added.pdf" "$OUT/marks/${f}_deleted.pdf" "$OUT/marks/${f}_heavy.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
done
# 7e. Annotations made by other apps (foreign.pdf: highlight twice over, underline, strikethrough, squiggly, a hidden highlight, a pen
# stroke, a sticky note, a highlight over a picture, one on page 3), through ForeignMarks and the real data layer (DocNotes + a vault).
adb push "$OUT/pdfs/selftest/foreign.pdf" $ST/ >/dev/null
selftest foreign.pdf fscan 3 0
adb pull $ST/foreign.pdf.found.txt "$OUT/marks/foreign_found.txt" >/dev/null
python3 $HERE/check_foreign.py scan "$OUT/marks/foreign_found.txt" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest foreign.pdf fimport 3 0
adb pull $ST/foreign.pdf "$OUT/marks/foreign_imported.pdf" >/dev/null
adb pull $ST/vault "$OUT/marks/vault_import" >/dev/null
python3 $HERE/check_foreign.py import "$OUT/marks/foreign_imported.pdf" "$OUT/pdfs/selftest/foreign.pdf" "$OUT/marks/vault_import" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest foreign.pdf fimport 3 0
adb pull $ST/vault "$OUT/marks/vault_again" >/dev/null
python3 $HERE/check_foreign.py again "$OUT/marks/vault_again" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest foreign.pdf fimport 3 1
adb pull $ST/vault "$OUT/marks/vault_tonotes" >/dev/null
python3 $HERE/check_foreign.py tonotes "$OUT/marks/vault_tonotes" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
selftest foreign.pdf fimport 3 0
adb pull $ST/vault "$OUT/marks/vault_nonotes" >/dev/null
python3 $HERE/check_foreign.py nonotes "$OUT/marks/vault_nonotes" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
# 7f. The same file in the viewer (the vault is the one the steps above filled): the imported highlight must be painted once, with
# rounded corners; the other app's own square original must not show through (check_round.py).
adb shell am force-stop $PKG
view dokinote-selftest/foreign.pdf
shot 50_foreign_marks 9
python3 $HERE/check_round.py "$OUT/50_foreign_marks.png" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
# the same marks zoomed in (look at it next to shot 50: the lines must be the same share of the text, the squiggly smooth)
adb shell input tap 130 720; sleep 0.15; adb shell input tap 130 720
shot 50b_foreign_zoomed 3
adb shell am force-stop $PKG
selftest foreign.pdf fedit 3 0
adb pull $ST/foreign.pdf "$OUT/marks/foreign_edited.pdf" >/dev/null
python3 $HERE/check_foreign.py edited "$OUT/marks/foreign_edited.pdf" >> "$OUT/marks.txt" 2>&1 || MARKS_BAD=1
adb shell am start -n $PKG/app.dokinote.MainActivity >/dev/null; sleep 4 # the app is up again for the verdict below
# no leftover temp copy next to the PDFs
adb shell ls -a $ST > "$OUT/marks_dir.txt" 2>&1
grep -q "dokinote-tmp" "$OUT/marks_dir.txt" && { echo "FAIL a temp copy is left behind" >> "$OUT/marks.txt"; MARKS_BAD=1; }
cat "$OUT/marks.txt" | tee -a "$OUT/steps.txt"
adb logcat -d -s DK-SELFTEST:I | tee -a "$OUT/steps.txt"

# Verdict
adb logcat -d > "$OUT/logcat.txt"
grep -E "app.dokinote|AndroidRuntime|TileRenderer|libc  |DEBUG|FATAL" "$OUT/logcat.txt" | tail -300 > "$OUT/logcat_app.txt"
PID=$(adb shell pidof $PKG)
echo "pid at end: '$PID'" | tee -a "$OUT/steps.txt"
# Only a crash of the app itself counts: the emulator's own apps (quicksearchbox, when the script ends up on the launcher) crash now and then.
if grep -A1 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "Process: $PKG" || grep -qE "Fatal signal.*$PKG|ANR in $PKG" "$OUT/logcat.txt"; then
  echo "SMOKE: CRASH DETECTED" | tee -a "$OUT/steps.txt"
  grep -B2 -A25 -E "FATAL EXCEPTION|Fatal signal" "$OUT/logcat.txt" | head -80 | tee "$OUT/crash.txt"
  exit 1
fi
[ -n "$PID" ] || { echo "SMOKE: app not running at the end" | tee -a "$OUT/steps.txt"; exit 1; }
[ "$MARKS_BAD" = 0 ] || { echo "SMOKE: marks/outline self-test FAILED (see marks.txt)" | tee -a "$OUT/steps.txt"; exit 1; }
echo "SMOKE: no crash, marks and outline self-tests passed" | tee -a "$OUT/steps.txt"
