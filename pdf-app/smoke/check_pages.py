"""Checks the PDFs written by the PdfPages self-test and by the page grid UI with PyMuPDF (an independent reader).
Usage: check_pages.py STAGE FILE [ORIGINAL]   (STAGE: pages1 | pages2 | extract | pages3 | dup1 | ui | ui-extract | untouched)
Pages are named by the text on them ("Page A"; "Other X2"); a new blank page has none.
Prints PASS/FAIL lines; exit code 1 on any FAIL."""
import re
import sys
import warnings
warnings.filterwarnings("ignore")
import pymupdf as fitz

stage, path = sys.argv[1:3]
orig = sys.argv[3] if len(sys.argv) > 3 else None
bad = 0


def check(ok, text):
    global bad
    print(("PASS pages " if ok else "FAIL pages ") + f"{stage}: {text}")
    if not ok:
        bad += 1


def name(page):
    m = re.search(r"Page ([A-F])|Other (X\d)", page.get_text())
    if m:
        return m.group(1) or m.group(2)
    return "IMG" if page.get_images() else "-"


try:
    data = open(path, "rb").read()
except OSError as e:
    check(False, f"the file is not there ({e})")
    sys.exit(1)
if stage == "untouched":
    check(data == open(orig, "rb").read(), "the encrypted file is byte-for-byte unchanged")
    sys.exit(1 if bad else 0)

doc = fitz.open(path)
check(not doc.is_repaired, "the file opens without repair")
names = [name(p) for p in doc]
rot = [p.rotation for p in doc]
toc = {e[1]: e[2] for e in doc.get_toc(simple=False)}
print(f"INFO pages {stage}: pages {names} rotation {rot} outline {toc} size {len(data)} (original {len(open(orig, 'rb').read()) if orig else '-'})")

if stage == "pages1":
    check(names == ["F", "A", "C", "D", "E"], f"order {names}")
    check(rot == [0, 0, 0, 90, 0], f"rotation {rot}")
    check(abs(doc[2].rect.width - 842) < 1 and abs(doc[2].rect.height - 595) < 1, "the landscape page keeps its size")
    check((toc.get("Alpha"), toc.get("Charlie"), toc.get("Echo")) == (2, 3, 5), "the contents entries follow their pages")
    check(doc[1].get_text().count("Page A") == 1, "page text intact")
elif stage == "pages2":
    check(names == ["F", "A", "-", "IMG", "C", "D", "E", "X2"], f"order {names}")
    check(rot[5] == 90 and sum(rot) == 90, f"rotation {rot}")
    blank = doc[2]
    check(abs(blank.rect.width - 595.28) < 1.5 and abs(blank.rect.height - 841.89) < 1.5, f"the new page is A4 ({blank.rect})")
    px = blank.get_pixmap(dpi=36).pixel(2, 2)
    check(all(abs(a - b) <= 3 for a, b in zip(px, (227, 242, 253))), f"the new page is light blue {px}")
    check(len(doc[3].get_images()) == 1, "the picture page holds a picture")
    check((toc.get("Alpha"), toc.get("Charlie"), toc.get("Echo")) == (2, 5, 7), "the contents entries follow their pages")
elif stage == "extract":
    check(names == ["F", "C", "D"], f"order {names}")
    check(rot == [0, 0, 90], f"rotation {rot}")
    check(abs(doc[1].rect.width - 842) < 1, "the landscape page keeps its size")
elif stage == "pages3":
    check(names == ["F", "A", "IMG", "C", "D", "E", "X2"], f"order {names}")
    check(rot[4] == 90, f"rotation {rot}")
    check((toc.get("Alpha"), toc.get("Charlie"), toc.get("Echo")) == (2, 4, 6), "the contents entries follow their pages")
elif stage == "ui-extract":
    check(names == ["A", "C"], f"the extracted pages came out of the Dokinote folder: {names}")
elif stage == "ui":
    # B deleted, D turned and duplicated (the copy is turned as D is): A C D D' E F
    check(names == ["A", "C", "D", "D", "E", "F"], f"order {names}")
    check(rot == [0, 0, 90, 90, 0, 0], f"rotation {rot}")
    check((toc.get("Alpha"), toc.get("Charlie"), toc.get("Echo")) == (1, 2, 5), "the contents entries follow their pages")
elif stage == "dup1":
    # B and a turned D copied, the original B deleted: A B' C D D' E F
    check(names == ["A", "B", "C", "D", "D", "E", "F"], f"order {names}")
    check(rot == [0, 0, 0, 90, 90, 0, 0], f"rotation {rot}")
    check(abs(doc[2].rect.width - 842) < 1 and abs(doc[2].rect.height - 595) < 1, "the landscape page keeps its size")
    check((toc.get("Alpha"), toc.get("Charlie"), toc.get("Echo")) == (1, 3, 6), "the contents entries follow the original pages")
else:
    check(False, "unknown stage")
sys.exit(1 if bad else 0)
