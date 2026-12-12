"""Checks the PDFs written by the PdfOutline self-test with PyMuPDF (an independent reader).
Usage: check_outline.py STAGE FILE ORIGINAL   (STAGE: edited | edited2 | untouched)
Prints PASS/FAIL lines; exit code 1 on any FAIL."""
import sys
import warnings
warnings.filterwarnings("ignore")
import pymupdf as fitz

stage, path, orig = sys.argv[1:4]
bad = 0


def check(ok, text):
    global bad
    print(("PASS outline " if ok else "FAIL outline ") + text)
    if not ok:
        bad += 1


data = open(path, "rb").read()
before = open(orig, "rb").read()
if stage == "untouched":
    check(data == before, "the encrypted file is byte-for-byte unchanged")
    sys.exit(1 if bad else 0)

check(data[:len(before)] == before, "the original bytes are kept (incremental update)")
doc = fitz.open(path)
check(not doc.is_repaired, "the file opens without repair")
check(doc.page_count == 5, "5 pages")
toc = doc.get_toc(simple=False)
got = [(e[0], e[1], e[2]) for e in toc]
last = "Appendix A" if stage == "edited2" else "Appendix"
want = [(1, "Cells and tissues", 2), (2, "Membrane", 2), (2, "Nucleus", 3), (3, "Pore", 5), (1, "Intro", 1), (1, last, 3)]
check(got == want, f"entries {got}")
# an entry whose page was not touched keeps the exact position on the page it had
was = {e[1]: e[3] for e in fitz.open(orig).get_toc(simple=False)}
now = {e[1]: e[3] for e in toc}
for title in ("Membrane", "Intro"):
    a, b = was.get(title, {}).get("to"), now.get(title, {}).get("to")
    check(a is not None and b is not None and abs(a.y - b.y) < 1.0 and abs(a.x - b.x) < 1.0, f"{title} keeps its position {b} (was {a})")
check(abs(now["Membrane"]["to"].y - 400) < 1.0, "Membrane is still at y=400")
orig_doc = fitz.open(orig)
check(all(doc[i].get_text() == orig_doc[i].get_text() for i in range(5)), "page text unchanged")
sys.exit(1 if bad else 0)
