import java.util.stream.IntStream;
/** Port tính toán của pipeline cũ (appIsp, ISO cao): denoiseChroma x2 + denoiseLuma + refine x2 + sharpen Laplace. Chỉ để đo tốc độ. */
public class OldPipe {
    static final int CR = 4;
    static final float[] CSW = new float[2*CR+1]; static final float[] CRW = new float[256];
    static { for (int i=0;i<2*CR+1;i++) CSW[i]=(float)Math.exp(-((i-CR)*(i-CR))/(2.0*2.5*2.5)); for (int i=0;i<256;i++) CRW[i]=(float)Math.exp(-(i*i)/(2.0*20.0*20.0)); }

    static void chroma(int[] img,int w,int h,int cores){
        int step=Math.max(1,w/3000), halo=CR*step, sh=32, strips=(h+sh-1)/sh;
        IntStream.range(0,cores).parallel().forEach(core->{
          for(int si=core;si<strips;si+=cores){
            int y0=si*sh,y1=Math.min(h,y0+sh),ya=Math.max(0,y0-halo),yb=Math.min(h,y1+halo),nrA=yb-ya;
            int[] pix=new int[w*nrA]; System.arraycopy(img,ya*w,pix,0,w*nrA);
            int[] yy=new int[w*nrA]; float[] cb=new float[w*nrA],cr=new float[w*nrA];
            for(int i=0;i<pix.length;i++){int p=pix[i];int r=(p>>16)&255,g=(p>>8)&255,b=p&255;int y=(299*r+587*g+114*b)/1000;yy[i]=y;cb[i]=b-y;cr[i]=r-y;}
            float[] tCb=new float[w*nrA],tCr=new float[w*nrA];
            for(int r=0;r<nrA;r++){int ro=r*w;for(int x=0;x<w;x++){int gc=yy[ro+x];float sb=0,sr=0,sw=0;
              for(int d=-CR;d<=CR;d++){int xx=Math.min(w-1,Math.max(0,x+d*step));float wg=CSW[d+CR]*CRW[Math.abs(yy[ro+xx]-gc)];sb+=cb[ro+xx]*wg;sr+=cr[ro+xx]*wg;sw+=wg;}
              tCb[ro+x]=sb/sw;tCr[ro+x]=sr/sw;}}
            int[] out=new int[w*(y1-y0)];
            for(int row=y0;row<y1;row++){int r0=row-ya;for(int x=0;x<w;x++){int gc=yy[r0*w+x];float sb=0,sr=0,sw=0;
              for(int d=-CR;d<=CR;d++){int rr=Math.min(nrA-1,Math.max(0,r0+d*step));float wg=CSW[d+CR]*CRW[Math.abs(yy[rr*w+x]-gc)];sb+=tCb[rr*w+x]*wg;sr+=tCr[rr*w+x]*wg;sw+=wg;}
              int nr=Math.min(255,Math.max(0,(int)(gc+sr/sw)));int nb=Math.min(255,Math.max(0,(int)(gc+sb/sw)));int ng=Math.min(255,Math.max(0,(gc*1000-299*nr-114*nb)/587));
              out[(row-y0)*w+x]=0xFF000000|(nr<<16)|(ng<<8)|nb;}}
            synchronized(img){System.arraycopy(out,0,img,y0*w,(y1-y0)*w);}
          }});
    }
    static void luma(int[] img,int w,int h,float sg,int cores){
        int R=3; float[] sp=new float[2*R+1]; for(int i=0;i<2*R+1;i++) sp[i]=(float)Math.exp(-((i-R)*(i-R))/(2.0*1.6*1.6));
        float sr=Math.min(28f,Math.max(8f,sg*2.6f)); float[] rw=new float[256]; for(int i=0;i<256;i++) rw[i]=(float)Math.exp(-(i*i)/(2.0*sr*sr));
        float t1=sg*0.8f,t2=sg*3.2f,floorK=0.1f; int sh=32,strips=(h+sh-1)/sh;
        IntStream.range(0,cores).parallel().forEach(core->{
          for(int si=core;si<strips;si+=cores){
            int y0=si*sh,y1=Math.min(h,y0+sh),ya=Math.max(0,y0-R),yb=Math.min(h,y1+R),nrA=yb-ya;
            int[] pix=new int[w*nrA]; System.arraycopy(img,ya*w,pix,0,w*nrA); int[] yy=new int[w*nrA];
            for(int i=0;i<pix.length;i++){int p=pix[i];yy[i]=(299*((p>>16)&255)+587*((p>>8)&255)+114*(p&255))/1000;}
            float[] tY=new float[w*nrA];
            for(int r=0;r<nrA;r++){int ro=r*w;for(int x=0;x<w;x++){int gc=yy[ro+x];float s=0,swt=0;for(int d=-R;d<=R;d++){int xx=Math.min(w-1,Math.max(0,x+d));int v=yy[ro+xx];float wg=sp[d+R]*rw[Math.abs(v-gc)];s+=v*wg;swt+=wg;}tY[ro+x]=s/swt;}}
            int[] out=new int[w*(y1-y0)];
            for(int row=y0;row<y1;row++){int r0=row-ya;for(int x=0;x<w;x++){int gc=yy[r0*w+x];float s=0,swt=0;for(int d=-R;d<=R;d++){int rr=Math.min(nrA-1,Math.max(0,r0+d));float wg=sp[d+R]*rw[Math.abs(yy[rr*w+x]-gc)];s+=tY[rr*w+x]*wg;swt+=wg;}
              float den=s/swt,res=gc-den,a=Math.abs(res);float k;if(a<=t1)k=floorK;else if(a>=t2)k=1f;else{float u=(a-t1)/(t2-t1);k=floorK+(1f-floorK)*u*u*(3f-2f*u);}
              int delta=Math.round(den+res*k-gc);int p=pix[r0*w+x];
              int nr=Math.min(255,Math.max(0,((p>>16)&255)+delta)),ng=Math.min(255,Math.max(0,((p>>8)&255)+delta)),nb=Math.min(255,Math.max(0,(p&255)+delta));
              out[(row-y0)*w+x]=0xFF000000|(nr<<16)|(ng<<8)|nb;}}
            synchronized(img){System.arraycopy(out,0,img,y0*w,(y1-y0)*w);}
          }});
    }
    static int[] refine(int[] src,int w,int h,float amount,float thr,float[] kern,int cores){
        int[] outImg=new int[w*h]; int strip=96,strips=(h+strip-1)/strip; float k0=kern[0],k1=kern[1],k2=kern[2],k3=kern[3];
        IntStream.range(0,cores).parallel().forEach(core->{
          int[] inp=new int[w*(strip+6)];float[] hb=new float[w*(strip+6)];int[] lum=new int[w*(strip+6)],hmn=new int[w*(strip+6)],hmx=new int[w*(strip+6)];int[] res=new int[w*strip];
          for(int si=core;si<strips;si+=cores){
            int y0=si*strip,y1=Math.min(h,y0+strip),bh=y1-y0,r0=Math.max(0,y0-3),r1=Math.min(h,y1+3),nr=r1-r0;
            System.arraycopy(src,r0*w,inp,0,nr*w);
            for(int i=0;i<nr*w;i++){int p=inp[i];lum[i]=(299*((p>>16)&255)+587*((p>>8)&255)+114*(p&255))/1000;}
            for(int r=0;r<nr;r++){int ro=r*w;for(int x=0;x<w;x++){int mn=255,mx=0;for(int d=-2;d<=2;d++){int v=lum[ro+Math.min(w-1,Math.max(0,x+d))];if(v<mn)mn=v;if(v>mx)mx=v;}hmn[ro+x]=mn;hmx[ro+x]=mx;}}
            for(int r=0;r<nr;r++){int ro=r*w;for(int x=0;x<w;x++){if(x>=3&&x<w-3){int o=ro+x;hb[o]=k0*(lum[o-3]+lum[o+3])+k1*(lum[o-2]+lum[o+2])+k2*(lum[o-1]+lum[o+1])+k3*lum[o];}else{float acc=0;for(int k=0;k<7;k++)acc+=kern[k]*lum[ro+Math.min(w-1,Math.max(0,x+k-3))];hb[ro+x]=acc;}}}
            for(int j=0;j<bh;j++){int ry=y0+j-r0;
              int a0=Math.min(nr-1,Math.max(0,ry-3))*w,a1=Math.min(nr-1,Math.max(0,ry-2))*w,a2=Math.min(nr-1,Math.max(0,ry-1))*w,a3=ry*w,a4=Math.min(nr-1,Math.max(0,ry+1))*w,a5=Math.min(nr-1,Math.max(0,ry+2))*w,a6=Math.min(nr-1,Math.max(0,ry+3))*w;
              int m0=a1,m1=a2,m3=a4,m4=a5;
              for(int x=0;x<w;x++){float bl=k0*(hb[a0+x]+hb[a6+x])+k1*(hb[a1+x]+hb[a5+x])+k2*(hb[a2+x]+hb[a4+x])+k3*hb[a3+x];
                int c=inp[a3+x];float cur=lum[a3+x],dl=cur-bl,ad=dl<0?-dl:dl;float add=amount*dl*(ad/(ad+thr));
                int lmn=Math.min(Math.min(Math.min(hmn[m0+x],hmn[m1+x]),Math.min(hmn[a3+x],hmn[m3+x])),hmn[m4+x]);
                int lmx=Math.max(Math.max(Math.max(hmx[m0+x],hmx[m1+x]),Math.max(hmx[a3+x],hmx[m3+x])),hmx[m4+x]);
                float tgt=cur+add;if(tgt>lmx+2f)add=lmx+2f-cur;else if(tgt<lmn-2f)add=lmn-2f-cur;
                int rr=Math.min(255,Math.max(0,(int)(((c>>16)&255)+add))),gg=Math.min(255,Math.max(0,(int)(((c>>8)&255)+add))),bb=Math.min(255,Math.max(0,(int)((c&255)+add)));
                res[j*w+x]=0xFF000000|(rr<<16)|(gg<<8)|bb;}}
            synchronized(outImg){System.arraycopy(res,0,outImg,y0*w,bh*w);}
          }});
        return outImg;
    }
    static void sharpen(int[] img,int w,int h,float amount){ // Laplace 4 láng giềng, MỘT lõi như code cũ
        int k=(int)(amount*256f); int[] prev=new int[w],cur=new int[w],next=new int[w],out=new int[w];
        System.arraycopy(img,0,cur,0,w);System.arraycopy(cur,0,prev,0,w);System.arraycopy(img,w,next,0,w);
        for(int y=0;y<h;y++){for(int x=0;x<w;x++){int xl=x>0?x-1:0,xr=x<w-1?x+1:x;int c=cur[x],u=prev[x],d=next[x],l=cur[xl],r=cur[xr];
            int rr=(c>>16)&255,gg=(c>>8)&255,bb=c&255;
            rr+=((4*rr-(((u>>16)&255)+((d>>16)&255)+((l>>16)&255)+((r>>16)&255)))*k)>>8;
            gg+=((4*gg-(((u>>8)&255)+((d>>8)&255)+((l>>8)&255)+((r>>8)&255)))*k)>>8;
            bb+=((4*bb-((u&255)+(d&255)+(l&255)+(r&255)))*k)>>8;
            out[x]=0xFF000000|(Math.min(255,Math.max(0,rr))<<16)|(Math.min(255,Math.max(0,gg))<<8)|Math.min(255,Math.max(0,bb));}
          System.arraycopy(out,0,img,y*w,w);int[] t=prev;prev=cur;cur=next;next=t;
          if(y+2<h)System.arraycopy(img,(y+2)*w,next,0,w);else System.arraycopy(cur,0,next,0,w);}
    }
    static int[] run(int[] img,int w,int h,int iso,int cores){
        float nk=(float)Math.min(2.8,Math.max(1.0,Math.sqrt(iso/200.0)));
        int[] a=img.clone();
        chroma(a,w,h,cores); if(iso>=400) chroma(a,w,h,cores);
        luma(a,w,h,Math.min(12f,4.5f*nk),cores);
        float[] K7={1f/64,6f/64,15f/64,20f/64,15f/64,6f/64,1f/64}, KF={0.0002f,0.0220f,0.2282f,0.4992f,0.2282f,0.0220f,0.0002f};
        a=refine(a,w,h,0.5f,10f+4f*(nk-1f),K7,cores);
        a=refine(a,w,h,0.8f/nk,10f,KF,cores);
        sharpen(a,w,h,0.5f*0.9f/nk);
        return a;
    }
    public static void main(String[] args) throws Exception{
        int w=Integer.parseInt(args[1]),h=Integer.parseInt(args[2]),iso=Integer.parseInt(args[3]);
        byte[] raw=java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0]));
        int tx=Integer.parseInt(args[4]),ty=Integer.parseInt(args[5]);int W=w*tx,H=h*ty;int[] img=new int[W*H];
        for(int y=0;y<H;y++)for(int x=0;x<W;x++){int k=((y%h)*w+(x%w))*3;img[y*W+x]=0xFF000000|((raw[k]&255)<<16)|((raw[k+1]&255)<<8)|(raw[k+2]&255);}
        int cores=Math.max(1,Runtime.getRuntime().availableProcessors());
        run(img,W,H,iso,cores);
        long t=System.nanoTime(); run(img,W,H,iso,cores);
        System.out.printf("OLD pipeline %dx%d (%.1f MP) cores=%d: %.0f ms%n",W,H,W*(double)H/1e6,cores,(System.nanoTime()-t)/1e6);
    }
}
