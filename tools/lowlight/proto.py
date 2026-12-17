import numpy as np, cv2
from scipy.ndimage import convolve1d, uniform_filter, gaussian_filter, minimum_filter, maximum_filter

def smoothstep(e0,e1,x):
    t=np.clip((x-e0)/(e1-e0),0,1); return t*t*(3-2*t)

# ---------------- helpers: RGB <-> (Y, Cb=B-Y, Cr=R-Y) giống code app ----------------
def to_ycc(rgb):
    r,g,b=[rgb[...,i].astype(np.float32) for i in range(3)]
    y=(299*r+587*g+114*b)/1000.0
    return y,b-y,r-y
def from_ycc(y,cb,cr):
    r=np.clip(y+cr,0,255); b=np.clip(y+cb,0,255)
    g=np.clip((y*1000-299*r-114*b)/587.0,0,255)
    return np.stack([r,g,b],-1)

# ---------------- thuật toán MỚI ----------------
B3=np.array([1,4,6,4,1],np.float32)/16
def atrous(a,s):
    k=np.zeros(1+4*s,np.float32); k[::s]=B3
    t=convolve1d(a,k,axis=1,mode='nearest'); return convolve1d(t,k,axis=0,mode='nearest')

def mad_sigma(w, step=3):
    v=np.abs(w[::step,::step]).ravel(); return float(np.median(v)/0.6745)

def core_gain(u, lo, hi, floor):
    return floor+(1-floor)*smoothstep(lo,hi,u)

ROLL=(30,90); TOL=4.0; WIN=5
PARAMS=dict(f1=0.25,b1=1.1,k1=1.0,f2=0.40,b2=0.9,k2=1.0,rlo=1.3,rhi=2.8)
def new_pipeline(rgb, iso=800, sharp=1.0, detail=1.0, strength=1.0, dbg=None, lv=3, cstr=1.0, clev=None):
    h,w=rgb.shape[:2]
    y,cb,cr=to_ycc(rgb)
    # ---- Luma: starlet 3 mức ----
    c1=atrous(y,1); w1=y-c1
    c2=atrous(c1,2); w2=c1-c2
    c3=atrous(c2,4) if lv==3 else c2; w3=c2-c3
    s1,s2,s3=mad_sigma(w1),mad_sigma(w2),mad_sigma(w3)
    s1=max(s1,0.8); s2=max(s2,0.4); s3=max(s3,0.2)
    nk=np.clip(np.sqrt(iso/200.0),1,2.8)
    # độ ồn theo độ sáng vùng: tối ồn hơn
    fy=1.15-0.45*np.clip(c3,0,255)/255.0
    def box5(a):
        return uniform_filter(a,5,mode='nearest')
    def band(wj,sj,floor,boost,lo,hi,rlo,rhi,keep,bl,bh):
        T=np.maximum(sj*fy*strength,1e-3)
        u=np.abs(wj)/T
        r=np.sqrt(box5(wj*wj))/T                 # năng lượng cục bộ so với mức nhiễu (cấu trúc thật >> 1)
        sup=core_gain(u,lo,hi,floor)
        tex=keep*smoothstep(rlo,rhi,r)           # vùng có họa tiết: giữ lại hệ số nhỏ, không làm mịn
        g=np.maximum(sup,tex)
        bump=smoothstep(2.0,4.5,u)*(1-smoothstep(ROLL[0],ROLL[1],u))*smoothstep(bl,bh,r)
        return wj*g*(1+boost*bump)
    P=PARAMS
    o1=band(w1,s1,P['f1'],P['b1']*sharp,1.0,3.2, P['rlo'],P['rhi'],P['k1'], 2.0,4.0)
    o2=band(w2,s2,P['f2'],P['b2']*detail,1.0,3.2, P['rlo'],P['rhi'],P['k2'], 2.0,4.0)
    yn=c3+o1+o2
    # chặn quầng: không vượt min/max 3x3 của ảnh gốc (+dung sai)
    mn=minimum_filter(y,WIN,mode='nearest'); mx=maximum_filter(y,WIN,mode='nearest')
    yn=np.clip(yn,mn-TOL,mx+TOL)
    # ---- Chroma: hạ mẫu f×f, starlet + coring, rồi phóng lại + giữ phần dư lớn ----
    f=4 if w>=2400 else 2
    hh,ww=h//f*f,w//f*f
    def down(a): return a[:hh,:ww].reshape(hh//f,f,ww//f,f).mean((1,3))
    cbl,crl=down(cb),down(cr)
    levels=clev if clev else (3 if iso>=800 else 2)
    def chroma_dn(c):
        cur=c; bands=[]
        for j in range(levels):
            nxt=atrous(cur,2**j); bands.append(cur-nxt); cur=nxt
        s_w1=max(mad_sigma(bands[0],1),0.5)
        out=cur
        # tỉ lệ nhiễu trắng theo mức starlet (bảo thủ): 1, .23, .096, .046
        ratios=[1.0,0.30,0.16,0.09]
        for j,bj in enumerate(bands):
            T=s_w1*ratios[j]*3.0*cstr*(1.0+0.15*(nk-1))
            u=np.abs(bj)/max(T,1e-3)
            out=out+bj*core_gain(u,0.8,2.6,0.0 if j==0 else 0.05)
        return out
    cbd,crd=chroma_dn(cbl),chroma_dn(crl)
    def up(a):
        return cv2.resize(a,(w//f*f,h//f*f),interpolation=cv2.INTER_LINEAR)
    def pad(a):
        o=np.zeros((h,w),np.float32); u=up(a); o[:u.shape[0],:u.shape[1]]=u
        o[u.shape[0]:,:]=o[u.shape[0]-1:u.shape[0],:]; o[:,u.shape[1]:]=o[:,u.shape[1]-1:u.shape[1]]
        return o
    def merge(c,cl,cd,nsig):
        base=pad(cd); orig=pad(cl)
        res=c-orig                    # chi tiết màu mịn so với bản hạ mẫu
        Tc=nsig*2.2*cstr
        keep=core_gain(np.abs(res)/Tc,1.0,3.0,0.0)
        return base+res*keep
    nsig_b=mad_sigma(cb-pad(cbl),3); nsig_r=mad_sigma(cr-pad(crl),3)
    cbn=merge(cb,cbl,cbd,max(nsig_b,0.8)); crn=merge(cr,crl,crd,max(nsig_r,0.8))
    if dbg is not None: dbg.update(dict(s1=s1,s2=s2,s3=s3,nb=nsig_b,nr=nsig_r))
    return from_ycc(yn,cbn*1.02,crn*1.02)

# ---------------- thuật toán CŨ (mô phỏng gần đúng code app) ----------------
def bil_sep(a,guide,taps,sig_s,sig_r):
    # lọc song phương tách 2 chiều giống app
    h,w=a.shape
    def pass1(a,g,axis):
        num=np.zeros_like(a); den=np.zeros_like(a)
        for d in range(-taps,taps+1):
            sh=np.roll(a,-d,axis=axis); gs=np.roll(g,-d,axis=axis)
            ws=np.exp(-(d*d)/(2*sig_s*sig_s))*np.exp(-((gs-g)**2)/(2*sig_r*sig_r))
            num+=sh*ws; den+=ws
        return num/den
    t=pass1(a,guide,1); return pass1(t,guide,0)
def est_noise(y):
    k=np.array([[1,-2,1],[-2,4,-2],[1,-2,1]],np.float32)
    v=cv2.filter2D(y,-1,k)[1:-1:2,1:-1:2]; v=np.abs(v); v=v[v<90]
    return float(np.clip(np.sqrt(np.pi/2)*v.mean()/6,1.5,9))
def old_pipeline(rgb, iso=800, sharp=0.5):
    y,cb,cr=to_ycc(rgb)
    nk=float(np.clip(np.sqrt(iso/200.0),1,2.8))
    for _ in range(2 if iso>=400 else 1):
        cb=bil_sep(cb,y,4,2.5,20); cr=bil_sep(cr,y,4,2.5,20)
    rgb2=from_ycc(y,cb,cr); y=to_ycc(rgb2)[0]
    sg=min(est_noise(y)*nk,12); sr=np.clip(sg*2.6,8,28)
    den=bil_sep(y,y,3,1.6,sr); res=y-den; a=np.abs(res)
    t1,t2=sg*0.8,sg*3.2
    k=0.1+(1-0.1)*smoothstep(t1,t2,a)
    yn=den+res*k
    rgb3=rgb2+(yn-y)[...,None]
    # refine (unsharp có cổng) x2
    def refine(yy,amount,thr,kern):
        bl=convolve1d(convolve1d(yy,kern,axis=1,mode='nearest'),kern,axis=0,mode='nearest')
        dl=yy-bl; ad=np.abs(dl); add=amount*dl*(ad/(ad+thr))
        mn=minimum_filter(yy,5,mode='nearest'); mx=maximum_filter(yy,5,mode='nearest')
        return np.clip(yy+add,mn-2,mx+2)-yy
    K7=np.array([1,6,15,20,15,6,1],np.float32)/64
    KF=np.array([0.0002,0.0220,0.2282,0.4992,0.2282,0.0220,0.0002],np.float32)
    yy=to_ycc(np.clip(rgb3,0,255))[0]
    d1=refine(yy,0.5,10+4*(nk-1),K7); rgb4=np.clip(rgb3+d1[...,None],0,255)
    yy=to_ycc(rgb4)[0]; d2=refine(yy,0.8/nk,10,KF); rgb5=np.clip(rgb4+d2[...,None],0,255)
    # sharpen Laplace
    kk=sharp*0.9/nk
    lap=cv2.filter2D(rgb5.astype(np.float32),-1,np.array([[0,-1,0],[-1,4,-1],[0,-1,0]],np.float32))
    return np.clip(rgb5+lap*kk,0,255)
