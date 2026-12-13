# Prototype of the planned Android morph compositor, on synthetic slides (same steps as MorphScene).
import numpy as np
from PIL import Image, ImageDraw, ImageFont
W,H=960,540
def background():
    y=np.linspace(0,1,H)[:,None]; x=np.linspace(0,1,W)[None,:]
    r=(40+60*x+0*y); g=(70+80*y); b=(110+60*(1-x))
    img=np.stack([np.broadcast_to(r,(H,W)),np.broadcast_to(g,(H,W)),np.broadcast_to(b,(H,W))],-1).astype(np.uint8)
    return Image.fromarray(img)
def slide(boxes, extra=None):
    im=background(); d=ImageDraw.Draw(im)
    f=ImageFont.load_default()
    for (x,y,w,h,col,txt) in boxes:
        X,Y,Ww,Hh=int(x*W),int(y*H),int(w*W),int(h*H)
        d.rounded_rectangle([X,Y,X+Ww,Y+Hh],radius=14,fill=col,outline=(255,255,255),width=3)
        d.text((X+10,Y+10),txt,fill=(255,255,255),font=f)
    if extra:
        for (x,y,w,h,col,txt) in extra:
            X,Y,Ww,Hh=int(x*W),int(y*H),int(w*W),int(h*H)
            d.ellipse([X,Y,X+Ww,Y+Hh],fill=col)
    return im
# matched objects: "Box" moves+grows, "Pic" moves; "Static" stays; B has a new object, A has a leaving one
A=slide([(0.10,0.18,0.20,0.18,(200,50,50),"Box"),(0.60,0.18,0.18,0.22,(40,120,200),"Pic"),(0.75,0.75,0.15,0.12,(230,200,40),"Static")],extra=[(0.4,0.7,0.1,0.15,(255,255,255),"")])
B=slide([(0.50,0.55,0.30,0.27,(200,50,50),"Box"),(0.08,0.62,0.12,0.15,(40,120,200),"Pic"),(0.75,0.75,0.15,0.12,(230,200,40),"Static")],extra=[(0.35,0.10,0.2,0.2,(120,255,160),"")])
pairs=[((0.10,0.18,0.20,0.18),(0.50,0.55,0.30,0.27)),((0.60,0.18,0.18,0.22),(0.08,0.62,0.12,0.15))]
def px(b,pad=6): return (max(0,int(b[0]*W)-pad),max(0,int(b[1]*H)-pad),min(W,int((b[0]+b[2])*W)+pad),min(H,int((b[1]+b[3])*H)+pad))
a=np.array(A).astype(np.int32); b=np.array(B).astype(np.int32)
aC=a.copy(); bC=b.copy()
for (pa,pb) in pairs:
    ra=px(pa); rb=px(pb)
    # A-clean: inside rect A show B content, except inside any B rect
    m=np.zeros((H,W),bool); m[ra[1]:ra[3],ra[0]:ra[2]]=True
    for (_,pb2) in pairs:
        r=px(pb2); m[r[1]:r[3],r[0]:r[2]]=False
    aC[m]=b[m]
    m=np.zeros((H,W),bool); m[rb[1]:rb[3],rb[0]:rb[2]]=True
    for (pa2,_) in pairs:
        r=px(pa2); m[r[1]:r[3],r[0]:r[2]]=False
    bC[m]=a[m]
def patch(src,ref,rect):
    x0,y0,x1,y1=rect; s=src[y0:y1,x0:x1]; r=ref[y0:y1,x0:x1]
    d=np.abs(s-r).max(-1); alpha=np.clip((d-6)*255/40,0,255).astype(np.uint8)
    out=np.dstack([s.astype(np.uint8),alpha]); return Image.fromarray(out,"RGBA")
items=[]
for (pa,pb) in pairs:
    items.append((px(pa),px(pb),patch(a,aC,px(pa)),patch(b,bC,px(pb))))
def frame(t):
    e=t*t*(3-2*t)
    base=Image.fromarray(aC.astype(np.uint8)).convert("RGBA")
    bc=Image.fromarray(bC.astype(np.uint8)).convert("RGBA"); bc.putalpha(int(255*e))
    base=Image.alpha_composite(base,bc)
    for (ra,rb,pa,pb) in items:
        L=[ra[i]+(rb[i]-ra[i])*e for i in range(4)]
        w=max(1,int(L[2]-L[0])); h=max(1,int(L[3]-L[1]))
        layer=Image.new("RGBA",(W,H),(0,0,0,0))
        A_=pa.resize((w,h)); A_.putalpha(A_.getchannel("A").point(lambda v:int(v*(1-e))))
        B_=pb.resize((w,h)); B_.putalpha(B_.getchannel("A").point(lambda v:int(v*e)))
        layer.paste(A_,(int(L[0]),int(L[1])),A_); layer.alpha_composite(B_,(int(L[0]),int(L[1])))
        base=Image.alpha_composite(base,layer)
    return base.convert("RGB")
ts=[0,0.25,0.5,0.75,1.0]
frames=[frame(t).resize((480,270)) for t in ts]
sheet=Image.new("RGB",(480*3,270*2),(0,0,0))
for i,f in enumerate(frames): sheet.paste(f,((i%3)*480,(i//3)*270))
# last cell: plain cross-fade at t=.5 for comparison
cf=Image.blend(A,B,0.5).resize((480,270)); sheet.paste(cf,(480*2,270))
sheet.save("morph_sheet.png"); print("saved")
