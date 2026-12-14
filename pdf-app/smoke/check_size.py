"""Deleting pages must give their bytes back. Usage: check_size.py LABEL ORIG ADDED DELETED HEAVY
ORIG: the 12-page file; ADDED: after two heavy picture pages were added (14 pages); DELETED: after those two were deleted (12);
HEAVY: after the 8th page (a heavy picture, the target of a contents entry and of a link on page 1) was deleted (11).
Prints PASS/FAIL lines; exit code 1 on any FAIL."""
import os
import sys
import warnings
warnings.filterwarnings("ignore")
import pymupdf as fitz

label, orig, added, deleted, heavy = sys.argv[1:6]
bad = 0


def check(ok, text):
    global bad
    print(("PASS size " if ok else "FAIL size ") + f"{label}: {text}")
    if not ok:
        bad += 1


try:
    sz = {k: os.path.getsize(v) for k, v in (("orig", orig), ("added", added), ("deleted", deleted), ("heavy", heavy))}
except OSError as e:
    check(False, f"a file is missing ({e})")
    sys.exit(1)
print(f"INFO size {label}: {sz}")
check(sz["added"] > sz["orig"] + 150_000, f"adding two picture pages makes the file bigger ({sz['orig']} -> {sz['added']})")
check(sz["deleted"] < sz["added"] - 150_000, f"deleting them again gives the bytes back ({sz['added']} -> {sz['deleted']})")
check(sz["deleted"] <= sz["orig"] * 1.4 + 8_000, f"... down to about the size it was ({sz['deleted']} vs {sz['orig']})")
check(sz["heavy"] < sz["deleted"] - 100_000, f"a deleted page that the contents and a link point at gives its bytes back too ({sz['deleted']} -> {sz['heavy']})")
for key, pages in (("orig", 12), ("added", 14), ("deleted", 12), ("heavy", 11)):
    d = fitz.open({"orig": orig, "added": added, "deleted": deleted, "heavy": heavy}[key])
    check(d.page_count == pages and not d.is_repaired, f"{key}: {d.page_count} pages, repaired={d.is_repaired}")
    if key in ("deleted", "heavy"):
        texts = [p.get_text().strip() for p in d]
        want = [f"Size page {i}" for i in range(1, 13) if not (key == "heavy" and i == 8)]
        check(texts == want, f"{key}: the pages are the right ones {texts[:3]}...")
d = fitz.open(heavy)
toc = {e[1]: e[2] for e in d.get_toc(simple=False)}
check(toc.get("Start") == 1 and toc.get("End") == 11, f"the contents entries of the pages that stay follow them {toc}")
sys.exit(1 if bad else 0)
