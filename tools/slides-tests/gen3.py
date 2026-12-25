"""Desktop-parity animation test deck: text builds (paragraph / word / letter), emphasis effects (spin, grow,
colours, transparency), exits, motion path and an interactive (click-on-shape) sequence."""
from pptx import Presentation
from pptx.util import Emu, Pt
from pptx.dml.color import RGBColor
from pptx.enum.shapes import MSO_SHAPE
from pptx.oxml import parse_xml

NS = 'xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"'
W, H = 12192000, 6858000


class Ids:
    def __init__(self):
        self.n = 2

    def __call__(self):
        self.n += 1
        return self.n


def tgt(spid, para=None):
    if para is None:
        return f'<p:tgtEl><p:spTgt spid="{spid}"/></p:tgtEl>'
    return f'<p:tgtEl><p:spTgt spid="{spid}"><p:txEl><p:pRg st="{para}" end="{para}"/></p:txEl></p:spTgt></p:tgtEl>'


def setvis(ids, spid, para=None, val="visible", delay=0):
    return (f'<p:set><p:cBhvr><p:cTn id="{ids()}" dur="1" fill="hold"><p:stCondLst><p:cond delay="{delay}"/></p:stCondLst></p:cTn>'
            f'{tgt(spid, para)}<p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr>'
            f'<p:to><p:strVal val="{val}"/></p:to></p:set>')


def fx(ids, spid, para, filt, trans="in", dur=500):
    return (f'<p:animEffect transition="{trans}" filter="{filt}"><p:cBhvr><p:cTn id="{ids()}" dur="{dur}"/>{tgt(spid, para)}</p:cBhvr></p:animEffect>')


def anim_num(ids, spid, para, attr, a, b, dur=500):
    return (f'<p:anim calcmode="lin" valueType="num"><p:cBhvr additive="base"><p:cTn id="{ids()}" dur="{dur}" fill="hold"/>{tgt(spid, para)}'
            f'<p:attrNameLst><p:attrName>{attr}</p:attrName></p:attrNameLst></p:cBhvr><p:tavLst><p:tav tm="0"><p:val><p:strVal val="{a}"/></p:val></p:tav>'
            f'<p:tav tm="100000"><p:val><p:strVal val="{b}"/></p:val></p:tav></p:tavLst></p:anim>')


def effect(ids, preset, cls, sub, node, inner, grp=None, iterate=None, delay=0):
    g = f' grpId="{grp}"' if grp is not None else ''
    it = ''
    if iterate:
        typ, pct = iterate
        it = f'<p:iterate type="{typ}"><p:tmPct val="{pct}"/></p:iterate>'
    return (f'<p:par><p:cTn id="{ids()}" presetID="{preset}" presetClass="{cls}" presetSubtype="{sub}" fill="hold"{g} nodeType="{node}">'
            f'<p:stCondLst><p:cond delay="{delay}"/></p:stCondLst>{it}<p:childTnLst>{inner}</p:childTnLst></p:cTn></p:par>')


def fade_in(ids, spid, para=None, node="clickEffect", grp=0, iterate=None, delay=0):
    inner = setvis(ids, spid, para) + fx(ids, spid, para, "fade")
    return effect(ids, 10, "entr", 0, node, inner, grp, iterate, delay)


def appear(ids, spid, para=None, node="clickEffect", grp=0, iterate=None):
    return effect(ids, 1, "entr", 0, node, setvis(ids, spid, para), grp, iterate)


def wipe_in(ids, spid, para=None, node="clickEffect", grp=0, iterate=None):
    inner = setvis(ids, spid, para) + fx(ids, spid, para, "wipe(left)")
    return effect(ids, 22, "entr", 8, node, inner, grp, iterate)


def fade_out(ids, spid, node="clickEffect"):
    inner = fx(ids, spid, None, "fade", "out") + setvis(ids, spid, None, "hidden", 499)
    return effect(ids, 10, "exit", 0, node, inner, 0)


def spin(ids, spid, node="clickEffect"):
    inner = (f'<p:animRot by="21600000"><p:cBhvr><p:cTn id="{ids()}" dur="2000" fill="hold"/>{tgt(spid)}'
             f'<p:attrNameLst><p:attrName>r</p:attrName></p:attrNameLst></p:cBhvr></p:animRot>')
    return effect(ids, 8, "emph", 0, node, inner, 0)


def grow(ids, spid, node="clickEffect", pct=150000):
    inner = (f'<p:animScale><p:cBhvr><p:cTn id="{ids()}" dur="2000" fill="hold"/>{tgt(spid)}</p:cBhvr><p:by x="{pct}" y="{pct}"/></p:animScale>')
    return effect(ids, 6, "emph", 0, node, inner, 0)


def teeter(ids, spid, node="clickEffect"):
    inner = (f'<p:animRot by="-300000"><p:cBhvr><p:cTn id="{ids()}" dur="250" autoRev="1" repeatCount="3000" fill="hold"/>{tgt(spid)}'
             f'<p:attrNameLst><p:attrName>r</p:attrName></p:attrNameLst></p:cBhvr></p:animRot>')
    return effect(ids, 32, "emph", 0, node, inner, 0)


def clr(ids, spid, attr, rgb, dur=1000, para=None):
    return (f'<p:animClr clrSpc="rgb" dir="cw"><p:cBhvr override="childStyle"><p:cTn id="{ids()}" dur="{dur}" fill="hold"/>{tgt(spid, para)}'
            f'<p:attrNameLst><p:attrName>{attr}</p:attrName></p:attrNameLst></p:cBhvr><p:to><a:srgbClr val="{rgb}"/></p:to></p:animClr>')


def setattr_(ids, spid, attr, val, para=None):
    return (f'<p:set><p:cBhvr><p:cTn id="{ids()}" dur="1" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst></p:cTn>{tgt(spid, para)}'
            f'<p:attrNameLst><p:attrName>{attr}</p:attrName></p:attrNameLst></p:cBhvr><p:to><p:strVal val="{val}"/></p:to></p:set>')


def fill_colour(ids, spid, rgb, node="clickEffect"):
    inner = setattr_(ids, spid, "fill.type", "solid") + setattr_(ids, spid, "fill.on", "true") + clr(ids, spid, "fillcolor", rgb)
    return effect(ids, 19, "emph", 0, node, inner, 0)


def font_colour(ids, spid, rgb, node="clickEffect", para=None):
    return effect(ids, 3, "emph", 0, node, clr(ids, spid, "style.color", rgb, 1000, para), 0)


def complementary(ids, spid, node="clickEffect"):
    inner = (f'<p:animClr clrSpc="hsl" dir="cw"><p:cBhvr override="childStyle"><p:cTn id="{ids()}" dur="2000" fill="hold"/>{tgt(spid)}'
             f'<p:attrNameLst><p:attrName>fillcolor</p:attrName></p:attrNameLst></p:cBhvr><p:by><p:hsl h="10800000" s="0" l="0"/></p:by></p:animClr>')
    inner = setattr_(ids, spid, "fill.type", "solid") + setattr_(ids, spid, "fill.on", "true") + inner
    return effect(ids, 21, "emph", 0, node, inner, 0)


def transparency(ids, spid, val="0.5", node="clickEffect"):
    inner = (f'<p:set><p:cBhvr><p:cTn id="{ids()}" dur="500" fill="hold"/>{tgt(spid)}<p:attrNameLst><p:attrName>style.opacity</p:attrName></p:attrNameLst></p:cBhvr>'
             f'<p:to><p:strVal val="{val}"/></p:to></p:set>')
    return effect(ids, 9, "emph", 0, node, inner, 0)


def bold(ids, spid, node="clickEffect", para=None):
    inner = setattr_(ids, spid, "style.fontWeight", "bold", para)
    return effect(ids, 15, "emph", 0, node, inner, 0)


def motion(ids, spid, path, node="clickEffect"):
    inner = (f'<p:animMotion origin="layout" path="{path}" pathEditMode="relative" rAng="0" ptsTypes="AA"><p:cBhvr><p:cTn id="{ids()}" dur="2000" fill="hold"/>'
             f'{tgt(spid)}<p:attrNameLst><p:attrName>ppt_x</p:attrName><p:attrName>ppt_y</p:attrName></p:attrNameLst></p:cBhvr><p:rCtr x="0.1" y="0.1"/></p:animMotion>')
    return effect(ids, 0, "path", 0, node, inner, 0)


def click_group(ids, effects):
    """effects: list of (xml, mode) where mode 'with' stays in the group; 'after' opens a new inner par."""
    outer = f'<p:par><p:cTn id="{ids()}" fill="hold"><p:stCondLst><p:cond delay="indefinite"/></p:stCondLst><p:childTnLst>'
    inner_delay = 0
    inner = f'<p:par><p:cTn id="{ids()}" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>'
    body = ''
    for xml, mode in effects:
        if mode == 'after':
            body += '</p:childTnLst></p:cTn></p:par>'
            inner_delay += 500
            body += f'<p:par><p:cTn id="{ids()}" fill="hold"><p:stCondLst><p:cond delay="{inner_delay}"/></p:stCondLst><p:childTnLst>'
        body += xml
    return outer + inner + body + '</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>'


def interactive(ids, trigger_spid, effects_xml):
    return (f'<p:seq concurrent="1" nextAc="seek"><p:cTn id="{ids()}" restart="whenNotActive" fill="hold" evtFilter="cancelBubble" nodeType="interactiveSeq">'
            f'<p:stCondLst><p:cond evt="onClick" delay="0"><p:tgtEl><p:spTgt spid="{trigger_spid}"/></p:tgtEl></p:cond></p:stCondLst>'
            f'<p:endSync evt="end" delay="0"><p:rtn val="all"/></p:endSync><p:childTnLst>'
            f'<p:par><p:cTn id="{ids()}" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>'
            f'<p:par><p:cTn id="{ids()}" fill="hold"><p:stCondLst><p:cond delay="0"/></p:stCondLst><p:childTnLst>'
            f'{effects_xml}</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn>'
            f'<p:nextCondLst><p:cond evt="onClick" delay="0"><p:tgtEl><p:spTgt spid="{trigger_spid}"/></p:tgtEl></p:cond></p:nextCondLst></p:seq>')


def timing(ids, groups_xml, extra_seqs='', bld=''):
    return (f'<p:timing {NS}><p:tnLst><p:par><p:cTn id="1" dur="indefinite" restart="never" nodeType="tmRoot"><p:childTnLst>'
            f'<p:seq concurrent="1" nextAc="seek"><p:cTn id="2" dur="indefinite" nodeType="mainSeq"><p:childTnLst>{groups_xml}</p:childTnLst></p:cTn>'
            f'<p:prevCondLst><p:cond evt="onPrev" delay="0"><p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:prevCondLst>'
            f'<p:nextCondLst><p:cond evt="onNext" delay="0"><p:tgtEl><p:sldTgt/></p:tgtEl></p:cond></p:nextCondLst></p:seq>'
            f'{extra_seqs}</p:childTnLst></p:cTn></p:par></p:tnLst>{bld}</p:timing>')


prs = Presentation()
prs.slide_width, prs.slide_height = Emu(W), Emu(H)
blank = prs.slide_layouts[6]


def textbox(s, x, y, w, h, paras, size=32, color=None):
    tb = s.shapes.add_textbox(Emu(x), Emu(y), Emu(w), Emu(h))
    tf = tb.text_frame
    tf.word_wrap = True
    for i, t in enumerate(paras):
        p = tf.paragraphs[0] if i == 0 else tf.add_paragraph()
        r = p.add_run()
        r.text = t
        r.font.size = Pt(size)
        if color:
            r.font.color.rgb = RGBColor.from_string(color)
    return tb


def box(s, x, y, w, h, rgb, text=''):
    sh = s.shapes.add_shape(MSO_SHAPE.ROUNDED_RECTANGLE, Emu(x), Emu(y), Emu(w), Emu(h))
    sh.fill.solid()
    sh.fill.fore_color.rgb = RGBColor.from_string(rgb)
    sh.text_frame.text = text
    return sh


def put(s, xml):
    s._element.append(parse_xml(xml))


# 0: by paragraph (three clicks)
s = prs.slides.add_slide(blank)
tb = textbox(s, 900000, 900000, 10000000, 4000000, ["First point", "Second point", "Third point"], 40)
ids = Ids()
g = ''.join(click_group(ids, [(fade_in(ids, tb.shape_id, i), 'with')]) for i in range(3))
put(s, timing(ids, g, bld=f'<p:bldLst><p:bldP spid="{tb.shape_id}" grpId="0" build="p"/></p:bldLst>'))

# 1: by word (one click)
s = prs.slides.add_slide(blank)
tb = textbox(s, 900000, 1500000, 10000000, 3000000, ["The quick brown fox jumps over the lazy dog"], 44)
ids = Ids()
g = click_group(ids, [(fade_in(ids, tb.shape_id, 0, iterate=("wd", 10000)), 'with')])
put(s, timing(ids, g, bld=f'<p:bldLst><p:bldP spid="{tb.shape_id}" grpId="0" build="p"/></p:bldLst>'))

# 2: by letter (one click), whole shape target
s = prs.slides.add_slide(blank)
tb = textbox(s, 900000, 1500000, 10000000, 3000000, ["Hello letters"], 60)
ids = Ids()
g = click_group(ids, [(wipe_in(ids, tb.shape_id, None, iterate=("lt", 5000)), 'with')])
put(s, timing(ids, g, bld=f'<p:bldLst><p:bldP spid="{tb.shape_id}" grpId="0"/></p:bldLst>'))

# 3: emphasis effects
s = prs.slides.add_slide(blank)
a = box(s, 500000, 500000, 2200000, 1300000, "3366CC", "Spin")
b = box(s, 3300000, 500000, 2200000, 1300000, "33AA55", "Grow")
c = box(s, 6100000, 500000, 2200000, 1300000, "CC6633", "Fill")
d = textbox(s, 8900000, 500000, 2800000, 1300000, ["Font colour"], 32, "000000")
e = box(s, 500000, 2700000, 2200000, 1300000, "AA33AA", "Alpha")
f = box(s, 3300000, 2700000, 2200000, 1300000, "888800", "Compl")
g_ = box(s, 6100000, 2700000, 2200000, 1300000, "0099AA", "Teeter")
h = textbox(s, 8900000, 2700000, 2800000, 1300000, ["Bold"], 32)
ids = Ids()
groups = ''.join(click_group(ids, [(x, 'with')]) for x in [
    spin(ids, a.shape_id), grow(ids, b.shape_id), fill_colour(ids, c.shape_id, "FF0000"),
    font_colour(ids, d.shape_id, "FF0000"), transparency(ids, e.shape_id), complementary(ids, f.shape_id),
    teeter(ids, g_.shape_id), bold(ids, h.shape_id)])
put(s, timing(ids, groups, bld=f'<p:bldLst><p:bldP spid="{d.shape_id}" grpId="0"/><p:bldP spid="{h.shape_id}" grpId="0"/></p:bldLst>'))

# 4: interactive sequence: click the button to reveal the answer; main sequence shows a heading on click
s = prs.slides.add_slide(blank)
btn = box(s, 900000, 3000000, 3000000, 1200000, "3366CC", "Show answer")
ans = box(s, 6000000, 3000000, 4500000, 1200000, "33AA55", "Forty-two")
head = textbox(s, 900000, 700000, 10000000, 1000000, ["Question"], 40)
ids = Ids()
main = click_group(ids, [(fade_in(ids, head.shape_id, None), 'with')])
inter = interactive(ids, btn.shape_id, fade_in(ids, ans.shape_id, None, grp=0))
put(s, timing(ids, main, inter, bld=f'<p:bldLst><p:bldP spid="{head.shape_id}" grpId="0"/></p:bldLst>'))

# 5: exit, after-previous, motion path
s = prs.slides.add_slide(blank)
a = box(s, 900000, 900000, 2400000, 1300000, "3366CC", "Exit")
b = box(s, 900000, 3000000, 2400000, 1300000, "33AA55", "Path")
c = box(s, 5000000, 900000, 2400000, 1300000, "CC6633", "After")
ids = Ids()
g1 = click_group(ids, [(fade_out(ids, a.shape_id), 'with'), (motion(ids, b.shape_id, "M 0 0 L 0.35 0.0 E"), 'with'), (spin(ids, c.shape_id, "afterEffect"), 'after')])
put(s, timing(ids, g1))

prs.save("anim3.pptx")
print("saved", len(prs.slides))
