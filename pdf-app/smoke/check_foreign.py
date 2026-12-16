"""Checks the import of other apps' annotations (self-test steps fscan / fimport / fedit).
Usage: check_foreign.py STAGE ARGS...
  scan     FILE = foreign.pdf.found.txt   what ForeignMarks.scan found
  import   FILE = foreign.pdf as it is on the phone now, ORIG = as made, VAULT_DIR   records were made, the PDF is byte-for-byte as it was, nothing is in the note yet
  again    VAULT_DIR                      a second import makes nothing new
  tonotes  VAULT_DIR                      with the notes switch on the imported marks are in the note
  nonotes  VAULT_DIR                      ... and off again they leave it
  edited   FILE = foreign.pdf after fedit  the changed mark replaced its original, the deleted one is gone, the rest is untouched
Prints PASS/FAIL lines; exit code 1 on any FAIL."""
import json
import pathlib
import sys
import warnings
warnings.filterwarnings("ignore")
import pymupdf as fitz

stage = sys.argv[1]
bad = 0


def check(ok, text):
    global bad
    print(("PASS " if ok else "FAIL ") + f"foreign {stage}: {text}")
    if not ok:
        bad += 1


def records(vault):
    out = []
    for f in pathlib.Path(vault).rglob("*.json"):
        if "history" in f.parts:
            continue
        try:
            m = json.loads(f.read_text())
        except Exception:
            continue
        if isinstance(m, dict) and "mark" in m and "anchor" in m:
            out.append(m)
    return out


def note_text(vault):
    return "\n".join(f.read_text() for f in (pathlib.Path(vault) / "PDF Notes").glob("*.md"))


EXPECTED = {"quick brown fox": "highlight", "lazy dog": "underline", "Second line": "strike", "first page": "squiggly", "Third page": "highlight"}

if stage == "scan":
    rows = [dict(kv.split("=", 1) for kv in line.replace(" c=", " c=").split(" ", 6)) for line in open(sys.argv[2]).read().splitlines() if line]
    check(len(rows) == 6, f"six marks found (the repeated one once, the hidden one not, the pen and the sticky note not): {len(rows)}")
    types = sorted(r["t"] for r in rows)
    check(types == ["highlight", "highlight", "highlight", "squiggly", "strike", "underline"], f"types {types}")
    first = [r for r in rows if r["p"] == "0" and r["t"] == "highlight"]
    check(len(first) == 1 and first[0]["c"] == "check this", "the comment of the repeated highlight is kept")
    rgb = int(first[0]["rgb"], 16) if first else -1
    check(first and first[0]["op"] == "0.50" and abs((rgb >> 16) - 255) <= 1 and abs(((rgb >> 8) & 255) - 214) <= 2 and (rgb & 255) <= 1, f"colour and strength read: {first and (first[0]['rgb'], first[0]['op'])}")
    check(all(len(r["sig"]) == 16 for r in rows) and len({r["sig"] for r in rows}) == 6, "every mark has its own signature")
elif stage == "import":
    check(open(sys.argv[2], "rb").read() == open(sys.argv[3], "rb").read(), "the PDF is byte-for-byte as it was (importing does not write into it)")
    vault = sys.argv[4]
    recs = records(vault)
    quotes = {r["anchor"]["quote"]["exact"]: r for r in recs}
    check(len(recs) == 5, f"five records: {sorted(quotes)}")
    for q, t in EXPECTED.items():
        r = next((v for k, v in quotes.items() if k.startswith(q)), None)
        check(r is not None and r["mark"]["type"] == t, f"{q!r} is a {t} mark")
        if r:
            check(r["mark"].get("pdf") == "adopted" and len(r["mark"].get("src", "")) == 16, f"{q!r} is adopted with its source")
            check(r["mark"].get("note") is False, f"{q!r} is not in the note (the switch is off)")
    fox = next((v for k, v in quotes.items() if k.startswith("quick brown fox")), None)
    check(fox is not None and fox["content"]["markdown"] == "check this", "the comment became the note of the mark")
    check(fox is not None and fox["mark"]["color"].lower().startswith("#ffd") and fox["mark"].get("opacity") == 50, f"colour/strength {fox and (fox['mark']['color'], fox['mark'].get('opacity'))}")
    check("quick brown fox" not in note_text(vault), "nothing in the note yet")
elif stage == "again":
    check(len(records(sys.argv[2])) == 5, f"still five records: {len(records(sys.argv[2]))}")
elif stage == "tonotes":
    recs = records(sys.argv[2])
    check(len(recs) == 5 and all(r["mark"].get("note") is not False for r in recs if r["mark"]["type"] != "strike"), "imported marks are in the note now (the strikethrough only if strikethroughs are allowed there)")
    text = note_text(sys.argv[2])
    check("quick brown fox" in text, "the highlighted words are in the note")
    check("lazy dog" in text, "the underlined words are in the note")
elif stage == "nonotes":
    recs = records(sys.argv[2])
    check(len(recs) == 5 and all(r["mark"].get("note") is False for r in recs), "imported marks are out of the note again")
    text = note_text(sys.argv[2])
    check("quick brown fox" not in text and "lazy dog" not in text, "their blocks left the note")
elif stage == "edited":
    doc = fitz.open(sys.argv[2])
    pages = [doc[i] for i in range(doc.page_count)]
    ann = {i: [(a.type[1], a.info.get("id") or "", a.info.get("title"), a.info.get("content"), a.colors.get("stroke")) for a in (p.annots() or [])] for i, p in enumerate(pages)}
    p1 = ann[0]
    hl = [a for a in p1 if a[0] == "Highlight" and a[1].startswith("dokinote:")]
    check(len(hl) == 1, f"the changed highlight is Dokinote's own now: {hl}")
    check(hl and hl[0][3] == "check this", "... and keeps its comment")
    check(hl and hl[0][4] and abs(hl[0][4][0] - 1) < 0.01 and hl[0][4][1] < 0.01, f"... in the new colour {hl and hl[0][4]}")
    other = [a for a in p1 if a[0] == "Highlight" and not a[1].startswith("dokinote:")]
    check(len(other) == 1 and other[0][4][0] == 0 and other[0][4][1] == 1, f"the hidden highlight of the other app is untouched: {other}")
    check(not any(a[0] == "StrikeOut" for a in p1), "the deleted strikethrough is out of the PDF")
    check(any(a[0] == "Underline" and not a[1].startswith("dokinote:") and a[2] == "Xodo" for a in p1), "the underline is still the other app's own")
    check(any(a[0] == "Squiggly" and not a[1].startswith("dokinote:") for a in p1), "the squiggly is still the other app's own")
    check(any(a[0] == "Ink" for a in p1) and any(a[0] == "Text" for a in p1), "the pen and the sticky note are untouched")
    check(any(a[0] == "Highlight" for a in ann[1]) and any(a[0] == "Highlight" for a in ann[2]), "the marks on the other pages are untouched")
    check(not doc.is_repaired, "the file opens without repair")
sys.exit(1 if bad else 0)
