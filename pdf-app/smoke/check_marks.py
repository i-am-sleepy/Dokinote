"""Checks the PDFs written by the PdfMarks self-test with PyMuPDF (an independent reader).
Usage: check_marks.py STAGE FILE ORIGINAL   (STAGE: added | removed | rewritten | untouched)
Prints PASS/FAIL lines; exit code 1 on any FAIL."""
import sys
import fitz

stage, path, orig = sys.argv[1:4]
bad = 0


def check(ok, text):
    global bad
    print(("PASS " if ok else "FAIL ") + text)
    if not ok:
        bad += 1


data = open(path, "rb").read()
before = open(orig, "rb").read()
if stage == "untouched":
    check(data == before, "the file is byte-for-byte unchanged")
    sys.exit(1 if bad else 0)

check(data[:len(before)] == before, "the original bytes are kept (incremental update)")
doc = fitz.open(path)
check(not doc.is_repaired, "the file opens without repair")
check(doc.page_count == 3, "3 pages")
marks = {}  # NM -> facts, read while the page object is alive (an annotation is invalid once its page is gone)
pages_alive = [doc[i] for i in range(doc.page_count)]
for pno, page in enumerate(pages_alive):
    for a in page.annots() or []:
        nm = a.info.get("id") or ""
        marks[nm] = dict(
            page=pno, type=a.type[0], colour=tuple(a.colors.get("stroke") or ()), author=a.info.get("title"),
            content=a.info.get("content"), vertices=list(a.vertices or []), opacity=a.opacity,
        )
names = sorted(marks)
want = {"added": ["dokinote:hl-0001", "dokinote:st-0003", "dokinote:sq-0004", "dokinote:ul-0002"],
        "rewritten": ["dokinote:hl-0001", "dokinote:sq-0004", "dokinote:ul-0002"],
        "removed": ["dokinote:hl-0001", "dokinote:sq-0004", "dokinote:ul-0002"]}[stage]
check(names == sorted(want), f"marks present {names}")
types = {"dokinote:hl-0001": fitz.PDF_ANNOT_HIGHLIGHT, "dokinote:ul-0002": fitz.PDF_ANNOT_UNDERLINE,
         "dokinote:st-0003": fitz.PDF_ANNOT_STRIKE_OUT, "dokinote:sq-0004": fitz.PDF_ANNOT_SQUIGGLY}
cols = {"dokinote:hl-0001": (1.0, 0xd6 / 255, 0.0), "dokinote:ul-0002": (0x29 / 255, 0x79 / 255, 1.0),
        "dokinote:st-0003": (1.0, 0x17 / 255, 0x44 / 255), "dokinote:sq-0004": (0.0, 0xe6 / 255, 0x76 / 255)}
pages = {"dokinote:sq-0004": 1}
for nm in want:
    if nm not in marks:
        continue
    m = marks[nm]
    check(m["type"] == types[nm], f"{nm} has type {m['type']}")
    check(m["page"] == pages.get(nm, 0), f"{nm} is on page {m['page'] + 1}")
    c = m["colour"]
    check(len(c) == 3 and all(abs(x - y) < 0.01 for x, y in zip(c, cols[nm])), f"{nm} colour {c}")
    check(m["author"] == "Dokinote", f"{nm} author {m['author']!r}")
    v = m["vertices"]
    w, h = pages_alive[m["page"]].rect.width, pages_alive[m["page"]].rect.height
    xs = [p[0] for p in v]
    ys = [p[1] for p in v]
    check(bool(v) and abs(min(xs) - 0.12 * w) < 1.0 and abs(min(ys) - 0.20 * h) < 1.0,
          f"{nm} sits where it was asked ({min(xs):.1f},{min(ys):.1f})" if v else f"{nm} has no quad points")
    if nm == "dokinote:hl-0001":
        check(len(v) == 8, f"hl has two quads ({len(v)} points)")
        check(abs(m["opacity"] - 0.4) < 0.01, f"hl opacity {m['opacity']}")
        want_text = "an edited comment" if stage == "rewritten" else "a comment on the highlight"
        check(m["content"] == want_text, f"hl comment {m['content']!r}")
# nothing but the marks changed: the page text is the same as in the original
orig_doc = fitz.open(orig)
check(all(doc[i].get_text() == orig_doc[i].get_text() for i in range(3)), "page text unchanged")
sys.exit(1 if bad else 0)
