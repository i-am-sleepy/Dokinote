from pptx import Presentation
from pptx.util import Inches
from lxml import etree
import copy

NS = {"p": "http://schemas.openxmlformats.org/presentationml/2006/main",
      "mc": "http://schemas.openxmlformats.org/markup-compatibility/2006",
      "p14": "http://schemas.microsoft.com/office/powerpoint/2010/main",
      "p159": "http://schemas.microsoft.com/office/powerpoint/2015/09/main",
      "a": "http://schemas.openxmlformats.org/drawingml/2006/main"}
DECL = " ".join(f'xmlns:{k}="{v}"' for k, v in NS.items())

def add_transition(slide, xml):
    el = etree.fromstring(xml.replace("<ROOT", "<ROOT " + DECL, 1) if False else xml)
    sld = slide._element
    # order: cSld, clrMapOvr, transition, timing
    anchor = sld.find("p:clrMapOvr", NS)
    if anchor is None: anchor = sld.find("p:cSld", NS)
    anchor.addnext(el)

prs = Presentation()
prs.slide_width = Inches(13.333); prs.slide_height = Inches(7.5)
title_layout = prs.slide_layouts[0]; tc_layout = prs.slide_layouts[1]; blank = prs.slide_layouts[6]

def mk(layout, title, notes=None):
    s = prs.slides.add_slide(layout)
    if s.shapes.title is not None: s.shapes.title.text = title
    if notes: s.notes_slide.notes_text_frame.text = notes
    return s

s1 = mk(title_layout, "Quarterly   review", "Welcome everyone.\nMention the budget.")          # title with extra spaces, 2-line notes
add_transition(s1, f'<p:transition {DECL} spd="med"><p:fade/></p:transition>')
s2 = mk(tc_layout, "Agenda", None)                                                              # no notes
add_transition(s2, f'<p:transition {DECL} spd="slow"><p:push dir="r"/></p:transition>')
s3 = mk(tc_layout, "Hidden backup slide", "Only if asked")                                      # hidden
s3._element.set("show", "0")
add_transition(s3, f'<p:transition {DECL} advClick="0" advTm="3000"><p:wipe dir="u"/></p:transition>')
s4 = mk(tc_layout, "Morph demo", "")
add_transition(s4, f'''<mc:AlternateContent {DECL}><mc:Choice Requires="p159"><p:transition spd="slow" p14:dur="2000"><p159:morph option="byObject"/></p:transition></mc:Choice><mc:Fallback><p:transition spd="slow"><p:fade/></p:transition></mc:Fallback></mc:AlternateContent>''')
s5 = mk(blank, "")                                                                              # blank layout: no title shape
add_transition(s5, f'<p:transition {DECL} spd="fast"><p:split orient="vert" dir="in"/></p:transition>')
s6 = mk(tc_layout, "Zoom and dissolve")
add_transition(s6, f'<p:transition {DECL} p14:dur="900"><p:zoom dir="out"/></p:transition>')
s7 = mk(tc_layout, "Dissolve")
add_transition(s7, f'<p:transition {DECL} spd="med"><p:dissolve/></p:transition>')
# 2010+ effects as PowerPoint writes them (p14 choice + fade fallback), and the old ones
def p14(slide, title, inner, attrs=""):
    sl = mk(tc_layout, title)
    add_transition(sl, f'''<mc:AlternateContent {DECL}><mc:Choice Requires="p14"><p:transition spd="slow" {attrs}>{inner}</p:transition></mc:Choice><mc:Fallback><p:transition spd="slow"><p:fade/></p:transition></mc:Fallback></mc:AlternateContent>''')
    return sl
p14(None, "Wheel", '<p:wheel spokes="8"/>')
p14(None, "Doors", '<p14:doors dir="horz"/>', 'p14:dur="1400"')
p14(None, "Cube", '<p14:prism dir="r"/>')
p14(None, "Strips", '<p:strips dir="lu"/>')
p14(None, "Orbit", '<p14:orbit dir="u"/>')
p14(None, "Reveal", '<p14:reveal dir="r"/>')
p14(None, "Shred", '<p14:shred pattern="strip" dir="out"/>')
prs.save("deck.pptx")
print("saved", len(prs.slides), "slides")
