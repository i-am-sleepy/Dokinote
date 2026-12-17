"""Looks at a screenshot of the viewer showing foreign.pdf (page 1) after the import.
The highlight over "quick brown fox" (yellow, 50 %) must be there, must have ROUNDED corners (none of the four corners of its
bounding box is coloured; a square one would colour all four) and the other app's own square original must not show through it.
Usage: check_round.py SCREENSHOT.png"""
import sys
import warnings
warnings.filterwarnings("ignore")
import pymupdf as fitz

pix = fitz.Pixmap(sys.argv[1])
if pix.alpha:
    pix = fitz.Pixmap(pix, 0)
w, h, n, s = pix.width, pix.height, pix.n, pix.samples


def px(x, y):
    i = (y * w + x) * n
    return s[i], s[i + 1], s[i + 2]


def yellow(c):  # (255, 214, 0) at 50 % multiplied into white = (255, 235, 128)
    return c[0] >= 240 and 205 <= c[1] <= 250 and 100 <= c[2] <= 165


xs, ys, count = [], [], 0
for y in range(h):
    row = [x for x in range(w) if yellow(px(x, y))]
    if len(row) >= 3:
        xs += [row[0], row[-1]]
        ys.append(y)
        count += len(row)
bad = 0


def check(ok, text):
    global bad
    print(("PASS " if ok else "FAIL ") + "round: " + text)
    if not ok:
        bad += 1


check(len(ys) >= 8 and count > 400, f"a yellow highlight is painted ({count} pixels, {len(ys)} rows)")
if len(ys) >= 8 and xs:
    x0, x1, y0, y1 = min(xs), max(xs), min(ys), max(ys)
    corners = [yellow(px(x0, y0)), yellow(px(x1, y0)), yellow(px(x0, y1)), yellow(px(x1, y1))]
    check(not any(corners), f"its four corners are rounded (box {x0},{y0}-{x1},{y1}; corner pixels coloured: {corners})")
    check(x1 - x0 > 60 and 10 < y1 - y0 < 60, f"one line of text, one highlight (box {x1 - x0} x {y1 - y0})")
sys.exit(1 if bad else 0)
