"""uiautomator helper for the smoke test.   ui.py list | ui.py tap <text-or-description> [--contains]"""
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True).stdout


def dump():
    for _ in range(6):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        text = adb("exec-out", "cat", "/sdcard/ui.xml")
        if "<hierarchy" in text:
            return ET.fromstring(text)
        time.sleep(1.5)  # "could not get idle state": an animation is running
    return None


def nodes(root):
    for n in root.iter("node"):
        text = n.get("text") or ""
        desc = n.get("content-desc") or ""
        if text or desc:
            yield text, desc, n.get("bounds") or ""


def center(bounds):
    l, t, r, b = [int(v) for v in bounds.replace("][", ",").strip("[]").split(",")]
    return (l + r) // 2, (t + b) // 2


def main():
    cmd = sys.argv[1]
    root = dump()
    if root is None:
        print("NO-DUMP")
        return 1
    if cmd == "list":
        for text, desc, bounds in nodes(root):
            print(f"{bounds}\t{text}\t{desc}")
        return 0
    if cmd == "tap":
        want = sys.argv[2]
        contains = "--contains" in sys.argv
        for text, desc, bounds in nodes(root):
            hit = (want in (text, desc)) if not contains else (want in text or want in desc)
            if hit:
                x, y = center(bounds)
                adb("shell", "input", "tap", str(x), str(y))
                print(f"tapped {want!r} at {x},{y}")
                return 0
        print(f"NOT-FOUND {want!r}")
        return 1
    return 2


sys.exit(main())
