"""Sample documents for the emulator smoke test. Usage: make_pdfs.py OUT_DIR   (needs: pip install pymupdf)"""
import sys
import pathlib
import fitz  # PyMuPDF

out = pathlib.Path(sys.argv[1])
out.mkdir(parents=True, exist_ok=True)
LOREM = ("Lorem ipsum dolor sit amet, consectetur adipiscing elit, sed do eiusmod tempor incididunt ut labore "
         "et dolore magna aliqua. Ut enim ad minim veniam, quis nostrud exercitation ullamco laboris nisi ut "
         "aliquip ex ea commodo consequat. ") * 6

doc = fitz.open()
for i in range(40):
    page = doc.new_page(width=595, height=842)
    page.insert_text((72, 100), f"Chapter {i // 10 + 1} - page {i + 1}", fontsize=24)
    page.insert_textbox(fitz.Rect(72, 140, 523, 700), LOREM, fontsize=12)
doc[0].insert_link({"kind": fitz.LINK_GOTO, "from": fitz.Rect(72, 720, 300, 750), "page": 20, "to": fitz.Point(0, 200)})
doc[0].insert_link({"kind": fitz.LINK_URI, "from": fitz.Rect(72, 760, 300, 790), "uri": "https://example.com/"})
doc[0].insert_text((72, 740), "Go to page 21 (internal link)", fontsize=12)
doc[0].insert_text((72, 780), "https://example.com/ (external link)", fontsize=12)
doc.set_toc([
    [1, "Chapter 1", 1], [2, "Section 1.1", 3], [2, "Section 1.2", 6],
    [1, "Chapter 2", 11], [2, "Section 2.1", 13],
    [1, "Chapter 3", 21], [1, "Chapter 4", 31],
])
doc.set_metadata({"title": "Smoke test sample", "author": "Dokinote CI"})
doc.save(out / "sample.pdf")
doc.save(out / "locked.pdf", encryption=fitz.PDF_ENCRYPT_AES_256, user_pw="test", owner_pw="owner")

mixed = fitz.open()
for i in range(12):
    w, h = (842, 595) if i % 3 == 1 else (595, 842)
    p = mixed.new_page(width=w, height=h)
    p.insert_text((72, 100), f"Mixed sizes - page {i + 1}", fontsize=24)
    p.draw_rect(fitz.Rect(40, 140, w - 40, h - 40), color=(0.2, 0.3, 0.8), width=3)
mixed.save(out / "mixed.pdf")
# For the mark writer self-test (pushed to Download/dokinote-selftest/ by run.sh, not to Download).
st = out / "selftest"
st.mkdir(exist_ok=True)
t = fitz.open()
for i in range(3):
    p = t.new_page(width=595, height=842)
    p.insert_text((72, 100), f"Self test page {i + 1}", fontsize=24)
    p.insert_textbox(fitz.Rect(72, 140, 523, 700), LOREM, fontsize=12)
t.save(st / "marks.pdf")
t.save(st / "locked.pdf", encryption=fitz.PDF_ENCRYPT_AES_256, user_pw="test", owner_pw="owner")
# For the outline writer self-test: a contents list with a few explicit positions on the page (kept when the outline is rewritten).
o = fitz.open()
for i in range(5):
    p = o.new_page(width=595, height=842)
    p.insert_text((72, 100), f"Outline test page {i + 1}", fontsize=24)
o.set_toc([
    [1, "Intro", 1, {"kind": fitz.LINK_GOTO, "page": 0, "to": fitz.Point(0, 100), "zoom": 0}],
    [1, "Cells", 2],
    [2, "Membrane", 2, {"kind": fitz.LINK_GOTO, "page": 1, "to": fitz.Point(0, 400), "zoom": 0}],
    [2, "Nucleus", 3],
    [3, "Pore", 3],
    [1, "Heart", 4],
])
o.save(st / "outline.pdf")
# For the page tools self-test (PdfPages): six pages A-F (C is landscape) with a contents list, another PDF to take a page from, a picture.
pg = fitz.open()
for i, label in enumerate("ABCDEF"):
    w, h = (842, 595) if label == "C" else (595, 842)
    p = pg.new_page(width=w, height=h)
    p.insert_text((72, 100), f"Page {label}", fontsize=40)
pg.set_toc([[1, "Alpha", 1], [1, "Bravo", 2], [1, "Charlie", 3], [1, "Echo", 5]])
pg.save(st / "pages.pdf")
# For the import self-test (ForeignMarks / DocNotes.importExternal): annotations as another PDF app writes them (no Dokinote /NM).
fo = fitz.open()
texts = [
    ["The quick brown fox jumps over the lazy dog.", "Second line of the first page for marks."],
    ["Page two has a picture below and more words here."],
    ["Third page text to delete a mark from."],
]
for lines in texts:
    p = fo.new_page(width=595, height=842)
    for j, line in enumerate(lines):
        p.insert_text((72, (400 if lines is texts[0] else 100) + 30 * j), line, fontsize=14)  # page 1 lower: clear of the viewer's top bar
p1, p2, p3 = fo[0], fo[1], fo[2]


def tag(a, colour, content=None, opacity=None):
    a.set_colors(stroke=colour)
    a.set_info(title="Xodo", content=content or "")
    if opacity is not None:
        a.set_opacity(opacity)
    a.update()


tag(p1.add_highlight_annot(quads=p1.search_for("quick brown fox", quads=True)), (1, 0.84, 0), "check this", 0.5)
tag(p1.add_highlight_annot(quads=p1.search_for("quick brown fox", quads=True)), (1, 0.84, 0), None, 0.5)  # the same mark twice: one mark
tag(p1.add_underline_annot(quads=p1.search_for("lazy dog", quads=True)), (0, 0.7, 0))
tag(p1.add_strikeout_annot(quads=p1.search_for("Second line", quads=True)), (1, 0, 0))
tag(p1.add_squiggly_annot(quads=p1.search_for("first page", quads=True)), (0, 0, 1))
hid = p1.add_highlight_annot(quads=p1.search_for("marks", quads=True))
tag(hid, (0, 1, 1))
hid.set_flags(fitz.PDF_ANNOT_IS_HIDDEN)
hid.update()
tag(p1.add_ink_annot([[(300, 300), (350, 330), (400, 300)]]), (0, 0, 0))
tag(p1.add_text_annot((450, 60), "a sticky note"), (0.6, 0.2, 0.8))  # not yellow: check_round.py looks for the yellow highlight
p2.draw_rect(fitz.Rect(72, 200, 372, 400), color=(0.5, 0.5, 0.5), fill=(0.8, 0.8, 0.8))  # a picture-like block with no words
tag(p2.add_highlight_annot(fitz.Rect(72, 220, 300, 260)), (1, 0.5, 0))  # over a picture: no words under it, stays as it is
tag(p3.add_highlight_annot(quads=p3.search_for("Third page", quads=True)), (0.5, 1, 0.5))
fo.save(st / "foreign.pdf")
ot = fitz.open()
for i in (1, 2):
    p = ot.new_page(width=400, height=500)
    p.insert_text((40, 80), f"Other X{i}", fontsize=30)
ot.save(st / "other.pdf")
pix = fitz.Pixmap(fitz.csRGB, fitz.IRect(0, 0, 400, 300), False)
pix.clear_with(180)
pix.save(st / "pic.png")
# For the size check: deleting pages must give their bytes back. Twelve pages; page 8 holds a heavy picture and is the target of a
# contents entry and of a link on page 1 (those used to keep a deleted page alive). One file keeps its objects in object streams.
import os
heavy = fitz.Pixmap(fitz.csRGB, 600, 800, os.urandom(600 * 800 * 3), False)
heavy_jpeg = heavy.tobytes("jpeg", jpg_quality=80)
heavy.save(st / "bigpic.png")
for name, objstms in (("size.pdf", False), ("size_o.pdf", True)):
    d = fitz.open()
    for i in range(12):
        p = d.new_page(width=595, height=842)
        p.insert_text((72, 100), f"Size page {i + 1}", fontsize=24)
        if i == 7:
            p.insert_image(fitz.Rect(40, 150, 555, 700), stream=heavy_jpeg)
    d[0].insert_link({"kind": fitz.LINK_GOTO, "from": fitz.Rect(72, 60, 300, 90), "page": 7, "to": fitz.Point(0, 0)})
    d.set_toc([[1, "Start", 1], [1, "Heavy", 8], [1, "End", 12]])
    d.save(st / name, deflate=True, use_objstms=1 if objstms else 0)
print("wrote", sorted(x.name for x in out.iterdir()))
