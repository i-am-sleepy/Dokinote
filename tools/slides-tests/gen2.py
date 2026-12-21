# Second test deck: objects that morph (renamed picture, moved/resized box, unchanged, rotated, new), and an embedded movie.
from pptx import Presentation
from pptx.util import Inches
from pptx.enum.shapes import MSO_SHAPE
from lxml import etree
from PIL import Image
Image.new("RGB", (200, 120), (200, 60, 60)).save("pic.png")
open("clip.mp4", "wb").write(b"\x00\x00\x00\x18ftypmp42" + b"\0" * 200)
NS = {"p": "http://schemas.openxmlformats.org/presentationml/2006/main",
      "mc": "http://schemas.openxmlformats.org/markup-compatibility/2006",
      "p14": "http://schemas.microsoft.com/office/powerpoint/2010/main",
      "p159": "http://schemas.microsoft.com/office/powerpoint/2015/09/main"}
DECL = " ".join(f'xmlns:{k}="{v}"' for k, v in NS.items())
prs = Presentation(); prs.slide_width = Inches(10); prs.slide_height = Inches(5.625)
blank = prs.slide_layouts[6]
def box(s, name, x, y, w, h, text="", rot=0):
    sh = s.shapes.add_shape(MSO_SHAPE.RECTANGLE, Inches(x), Inches(y), Inches(w), Inches(h)); sh.name = name
    if text: sh.text_frame.text = text
    sh.rotation = rot; return sh
s1 = prs.slides.add_slide(blank)
box(s1, "Box", 1, 1, 2, 1, "Hello"); box(s1, "Static", 7, 4, 1, 1, "fixed"); box(s1, "Spin", 4, 2, 1, 1, "r", rot=30)
s1.shapes.add_picture("pic.png", Inches(6), Inches(1), Inches(2), Inches(1.2)).name = "Pic"
s2 = prs.slides.add_slide(blank)
box(s2, "Box", 5, 3, 3, 1.5, "Hello"); box(s2, "Static", 7, 4, 1, 1, "fixed"); box(s2, "Spin", 6, 2, 1, 1, "r", rot=30)
s2.shapes.add_picture("pic.png", Inches(1), Inches(3), Inches(1), Inches(0.6)).name = "Other name"
box(s2, "Brand new", 2, 0.5, 1, 1, "new")
s2._element.find("p:clrMapOvr", NS).addnext(etree.fromstring(f'<mc:AlternateContent {DECL}><mc:Choice Requires="p159"><p:transition spd="slow" p14:dur="1500"><p159:morph option="byObject"/></p:transition></mc:Choice><mc:Fallback><p:transition spd="slow"><p:fade/></p:transition></mc:Fallback></mc:AlternateContent>'))
s3 = prs.slides.add_slide(blank)
s3.shapes.add_movie("clip.mp4", Inches(2), Inches(1), Inches(4), Inches(2.25), mime_type="video/mp4").name = "Movie"

# Videos with an animation timeline as PowerPoint writes it: one plays by itself (looped, trimmed, quieter), one waits for a click.
def timed_movie(x, node_type, auto, loop, vol, trim):
    sl = prs.slides.add_slide(blank)
    mv = sl.shapes.add_movie("clip.mp4", Inches(x), Inches(1), Inches(4), Inches(2.25), mime_type="video/mp4"); mv.name = "Timed"
    spid = mv.shape_id
    if trim:
        media = mv._element.find(".//p14:media", NS)
        t = etree.SubElement(media, "{%s}trim" % NS["p14"]); t.set("st", "1500"); t.set("end", "2000.5")
    begin = '<p:cond evt="onBegin" delay="0"><p:tn val="2"/></p:cond>' if auto else ""
    rep = ' repeatCount="indefinite"' if loop else ""
    sl._element.append(etree.fromstring(f'''<p:timing {DECL}><p:tnLst><p:par><p:cTn id="1" dur="indefinite" restart="never" nodeType="tmRoot"><p:childTnLst>
<p:seq concurrent="1" nextAc="seek"><p:cTn id="2" dur="indefinite" nodeType="mainSeq"><p:childTnLst>
<p:par><p:cTn id="3" fill="hold"><p:stCondLst><p:cond delay="indefinite"/>{begin}</p:stCondLst><p:childTnLst>
<p:par><p:cTn id="4" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:par><p:cTn id="5" presetID="1" presetClass="mediacall" presetSubtype="0" fill="hold" nodeType="{node_type}"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>
<p:cmd type="call" cmd="playFrom(0.0)"><p:cBhvr><p:cTn id="6" dur="1" fill="hold"/><p:tgtEl><p:spTgt spid="{spid}"/></p:tgtEl></p:cBhvr></p:cmd>
</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:seq>
<p:video><p:cMediaNode vol="{vol}" showWhenStopped="0"><p:cTn id="7"{rep} fill="hold" display="0"><p:stCondLst><p:cond delay="indefinite"/><p:cond evt="onBegin" delay="0"><p:tn val="5"/></p:cond></p:stCondLst></p:cTn><p:tgtEl><p:spTgt spid="{spid}"/></p:tgtEl></p:cMediaNode></p:video>
</p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>'''))
timed_movie(1, "afterEffect", True, True, 30000, True)
timed_movie(2, "clickEffect", False, False, 100000, False)
prs.save("deck2.pptx"); print("deck2 saved")
