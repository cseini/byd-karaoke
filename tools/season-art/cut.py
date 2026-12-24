"""생성한 원본 그림 → 앱에 넣을 배경·장식(webp)과 전구 자리표(SeasonLights.kt).
사용: python3 cut.py <원본 폴더> <저장소 뿌리>"""
import sys,os,json
import numpy as np
from PIL import Image,ImageFilter
SRC,ROOT=sys.argv[1:3]; OUT=f'{ROOT}/app/src/main/res/drawable-nodpi'; os.makedirs(OUT,exist_ok=True)
load=lambda n:Image.open(f'{SRC}/{n}.png').convert('RGB')
def key(im):
    a=np.asarray(im).astype(float)/255; r,g,b=a[...,0],a[...,1],a[...,2]
    al=1-np.clip(b-np.maximum(r,g),0,1); al=np.clip((al-.08)/.84,0,1)
    out=np.zeros(a.shape[:2]+(4,)); k=np.maximum(al,1e-3)
    out[...,0]=np.clip(r/k,0,1); out[...,1]=np.clip(g/k,0,1); out[...,2]=np.clip(np.minimum(b-(1-al),np.maximum(r,g)*1.12)/k,0,1); out[...,3]=al
    return Image.fromarray((out*255).round().astype('uint8'),'RGBA')
def bbox(im,th=40):
    m=np.asarray(im)[...,3]>th; ys=np.where(m.sum(1)>2)[0]; xs=np.where(m.sum(0)>2)[0]; return xs[0],ys[0],xs[-1]+1,ys[-1]+1
def save(im,n,q=82): im.save(f'{OUT}/{n}.webp',quality=q,method=6); print(n,im.size,os.path.getsize(f'{OUT}/{n}.webp')//1024,'KB')
def bulbs(im,box,count,gap,size,score):
    """box(0~1) 안에서 가장 밝은 점들을 서로 gap(폭 비율) 이상 떼어 고른다 → (x,y,색)"""
    w,h=im.size; a=np.asarray(im.convert('RGB').filter(ImageFilter.GaussianBlur(w*size))).astype(float)/255; s=score(a).copy()
    x0,y0,x1,y1=[int(v) for v in(box[0]*w,box[1]*h,box[2]*w,box[3]*h)]; m=np.zeros_like(s); m[y0:y1,x0:x1]=1; s*=m; out=[]; g=int(gap*w)
    for _ in range(count):
        y,x=np.unravel_index(s.argmax(),s.shape)
        if s[y,x]<=.05: break
        c=a[y,x]; c=c/c.max(); out.append((x/w,y/h,int(c[0]*255)<<16|int(c[1]*255)<<8|int(c[2]*255)))
        s[max(0,y-g):y+g,max(0,x-g):x+g]=0
    return out
warm=lambda a:a[...,0]*.6+a[...,1]*.4-a[...,2]*.35
sat=lambda a:(a.max(2)-a.min(2))*.7+a.max(2)*.5
L={}
bg=load('bg_xmas_wide').resize((1920,1080),Image.LANCZOS); save(bg,'season_xmas_wide',80); L['XMAS_WIDE']=bulbs(bg,(.78,.46,.96,.96),34,.011,.0012,warm)+bulbs(bg,(.2,.72,.78,.88),7,.03,.002,warm)
bg=load('bg_xmas_tall').resize((1080,1920),Image.LANCZOS); save(bg,'season_xmas_tall',80); L['XMAS_TALL']=bulbs(bg,(.68,.7,1,.98),30,.022,.002,warm)+bulbs(bg,(.1,.82,.68,.95),6,.06,.003,warm)
bg=load('bg_winter_wide').resize((1920,1080),Image.LANCZOS); save(bg,'season_winter_wide',80)
s=key(load('sleigh')); w,h=s.size; a=np.asarray(s).copy(); a[int(h*.78):,int(w*.86):,3]=0; n=a[:,int(w*.86):]; n[...,2]=np.minimum(n[...,2],(n[...,1]*1.05).clip(0,255).astype('uint8'));  # 코의 붉은 빛에 섞인 파란 바탕을 뺀다
s=Image.fromarray(a); s=s.crop(bbox(s)); save(s.resize((760,int(760*s.height/s.width)),Image.LANCZOS),'season_sleigh',86)
o=key(load('ornaments')); w,h=o.size
for i,n in enumerate(['ball_red','ball_gold','ball_green','holly','gift_red','gift_green','snowman','bow']):
    c=o.crop((w*(i%4)//4,h*(i//4)//2,w*(i%4+1)//4,h*(i//4+1)//2)); c=c.crop((0,0,int(c.width*.8),c.height)) if n=='bow' else c; c=c.crop(bbox(c)); H=260 if n=='snowman' else 170; save(c.resize((max(1,int(H*c.width/c.height)),H),Image.LANCZOS),'season_'+n,86)
for n in('xmas','winter'):
    g=key(load('garland_'+n)); g=g.crop(bbox(g)); small=g.resize((640,360),Image.LANCZOS); save(small,f'season_frame_{n}',84)
    flat=Image.new('RGB',small.size); flat.paste(small,mask=small.split()[3]); L[f'FRAME_{n.upper()}']=[b for b in bulbs(flat,(0,0,1,1),50,.026,.003,sat if n=='xmas' else warm) if not(b[0]>.84 and b[1]<.3)]
    W,H=g.size; strip=g.crop((int(W*.14),0,int(W*.80),int(H*.14))); strip=strip.crop((0,)+(bbox(strip)[1],)+(strip.width,bbox(strip)[3])); save(strip.resize((int(64*strip.width/strip.height),64),Image.LANCZOS),f'season_strip_{n}',84)
hdr=open(f'{ROOT}/app/src/main/java/com/cseini/byd/karaoke/ui/Seasons.kt').read().split('package ')[0]
t=hdr+'package com.cseini.byd.karaoke.ui\n\n/** 배경·테두리 그림 속 전구 자리 — (가로 비율, 세로 비율, 색) 묶음. tools/season-art/cut.py 가 만든다. */\ninternal object SeasonLights {\n'
for k,v in L.items(): t+=f'    val {k} = floatArrayOf(\n'+''.join('        '+' '.join(f'{x:.4f}f, {y:.4f}f, {c}f,' for x,y,c in v[i:i+3])+'\n' for i in range(0,len(v),3))+'    )\n'
open(f'{ROOT}/app/src/main/java/com/cseini/byd/karaoke/ui/SeasonLights.kt','w').write(t.rstrip()+'\n}\n')
