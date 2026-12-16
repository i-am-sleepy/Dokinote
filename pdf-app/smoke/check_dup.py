"""Duplicate page must not copy bytes. Usage: check_dup.py LABEL ORIG DUP2 DUP3
ORIG: size.pdf (12 pages, page 8 holds a heavy picture); DUP2: page 8 duplicated (13 pages); DUP3: then the original page 8
deleted (12 pages; the copy must still show the text and the picture). Prints PASS/FAIL lines; exit code 1 on any FAIL."""
import os
import sys
import warnings
warnings.filterwarnings("ignore")
import pymupdf as fitz

label, orig, dup2, dup3 = sys.argv[1:5]
bad = 0


def check(ok, text):
    global bad
    print(("PASS dup " if ok else "FAIL dup ") + f"{label}: {text}")
    if not ok:
        bad += 1


try:
    sz = {k: os.path.getsize(v) for k, v in (("orig", orig), ("dup2", dup2), ("dup3", dup3))}
except OSError as e:
    check(False, f"a file is missing ({e})")
    sys.exit(1)
print(f"INFO dup {label}: {sz}")
check(sz["dup2"] < sz["orig"] + 30_000, f"the copy of a heavy page adds almost nothing ({sz['orig']} -> {sz['dup2']})")
check(sz["dup3"] < sz["orig"] + 30_000, f"deleting the original keeps one picture, not two ({sz['dup3']})")
d2 = fitz.open(dup2)
check(d2.page_count == 13 and not d2.is_repaired, f"dup2: {d2.page_count} pages, repaired={d2.is_repaired}")
t2 = [p.get_text().strip() for p in d2]
check(t2[7] == "Size page 8" and t2[8] == "Size page 8", f"dup2: the copy shows what the page shows {t2[6:10]}")
check(len(d2[7].get_images()) == 1 and len(d2[8].get_images()) == 1, "dup2: both have the picture")
check(abs(d2[8].rect.width - 595) < 1 and abs(d2[8].rect.height - 842) < 1, "dup2: the copy has the page's size")
d3 = fitz.open(dup3)
check(d3.page_count == 12 and not d3.is_repaired, f"dup3: {d3.page_count} pages, repaired={d3.is_repaired}")
t3 = [p.get_text().strip() for p in d3]
check(t3 == [f"Size page {i}" for i in range(1, 13)], f"dup3: all the pages are there {t3[5:9]}")
check(len(d3[7].get_images()) == 1, "dup3: the copy kept the picture after the original was deleted")
toc = {e[1]: e[2] for e in d3.get_toc(simple=False)}
check(toc.get("Start") == 1 and toc.get("End") == 12, f"dup3: the contents entries of the pages that stay follow them {toc}")
sys.exit(1 if bad else 0)
