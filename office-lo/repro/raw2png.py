#!/usr/bin/env python3
"""Turns the raw BGRA output of lokpaint into a PNG over a grey background (like the viewer). Usage: raw2png.py in.raw out.png"""
import sys
from PIL import Image
f = open(sys.argv[1], "rb")
w, h = map(int, f.readline().split())
im = Image.frombuffer("RGBA", (w, h), f.read(), "raw", "BGRA", 0, 1)
bg = Image.new("RGBA", (w, h), (84, 86, 92, 255))
bg.alpha_composite(im)
bg.convert("RGB").save(sys.argv[2])
