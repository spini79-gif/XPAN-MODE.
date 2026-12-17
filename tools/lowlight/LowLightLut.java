import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

/** Bản Java tương đương thuật toán sẽ port sang Kotlin: khử nhiễu + làm nét + tăng chi tiết một khung (starlet à-trous). */
public class LowLightLut {
    static final float B_LO1 = 1.0f, B_HI1 = 3.2f;
    // ---- tham số đã tinh chỉnh bằng prototype ----
    static final float F1 = 0.25f, K1 = 1.0f, BOOST1 = 1.1f;
    static final float F2 = 0.40f, K2 = 1.0f, BOOST2 = 0.9f;
    static final float R_LO = 1.3f, R_HI = 2.8f;
    static final float TOL = 4f;
    static final float[] RATIO = {1.0f, 0.30f, 0.16f, 0.09f};

    static float ss(float e0, float e1, float x) {
        float t = (x - e0) / (e1 - e0);
        t = t < 0f ? 0f : (t > 1f ? 1f : t);
        return t * t * (3f - 2f * t);
    }
    static float core(float u, float lo, float hi, float floor) { return floor + (1f - floor) * ss(lo, hi, u); }

        // ---- bảng tra thay cho smoothstep (u, r tính theo đơn vị độ lệch chuẩn nhiễu) ----
    static final int UQ = 64, UMAX = 4;                       // sup: u in [0,4) bước 1/64, >= 4 -> 1
    static final float[] SUP1 = new float[UQ * UMAX + 1], SUP2 = new float[UQ * UMAX + 1];
    static final float[] TEX = new float[UQ * UMAX + 1];      // r in [0,4)
    static final float[] BUMPR = new float[UQ * UMAX + 1];
    static final int BQ = 16, BMAX = 90;                      // bump(u): u in [0,90] bước 1/16
    static final float[] BUMP = new float[BQ * BMAX + 1];
    static final float[] INVFY = new float[256];
    static final float[] CKEEP = new float[UQ * 3 + 1];       // giữ chi tiết màu mịn: core(u, 1, 3, 0), u in [0,3]
    static {
        for (int k = 0; k <= UQ * UMAX; k++) {
            float v = k / (float) UQ;
            SUP1[k] = core(v, B_LO1, B_HI1, F1); SUP2[k] = core(v, B_LO1, B_HI1, F2);
            TEX[k] = ss(R_LO, R_HI, v); BUMPR[k] = ss(2f, 4f, v);
        }
        for (int k = 0; k <= BQ * BMAX; k++) { float v = k / (float) BQ; BUMP[k] = ss(2f, 4.5f, v) * (1f - ss(30f, 90f, v)); }
        for (int k = 0; k <= UQ * 3; k++) CKEEP[k] = core(k / (float) UQ, 1f, 3f, 0f);
        for (int c = 0; c < 256; c++) INVFY[c] = 1f / (1.15f - 0.45f * c / 255f);
    }

    interface Src { void rows(int y0, int n, int[] dst); }

    // ---------------- à trous 5 điểm [1 4 6 4 1]/16, giãn s ----------------
    static void atrousH(float[] src, float[] dst, int w, int nr, int s) {
        int s2 = 2 * s;
        for (int r = 0; r < nr; r++) {
            int base = r * w;
            for (int x = 0; x < w; x++) {
                int i = base + x;
                if (x >= s2 && x < w - s2) {
                    dst[i] = (src[i - s2] + src[i + s2] + 4f * (src[i - s] + src[i + s]) + 6f * src[i]) * (1f / 16f);
                } else {
                    int xa = Math.max(0, x - s2), xb = Math.max(0, x - s), xc = Math.min(w - 1, x + s), xd = Math.min(w - 1, x + s2);
                    dst[i] = (src[base + xa] + src[base + xd] + 4f * (src[base + xb] + src[base + xc]) + 6f * src[i]) * (1f / 16f);
                }
            }
        }
    }
    static void atrousV(float[] src, float[] dst, int w, int nr, int s) {
        for (int r = 0; r < nr; r++) {
            int a = Math.max(0, r - 2 * s) * w, b = Math.max(0, r - s) * w, d = Math.min(nr - 1, r + s) * w, e = Math.min(nr - 1, r + 2 * s) * w, c = r * w;
            for (int x = 0; x < w; x++)
                dst[c + x] = (src[a + x] + src[e + x] + 4f * (src[b + x] + src[d + x]) + 6f * src[c + x]) * (1f / 16f);
        }
    }

    // ---------------- ước lượng độ lệch chuẩn nhiễu bằng MAD (histogram) ----------------
    static final int HB = 1024;
    static float madFromHist(int[] hist, long total) {
        if (total == 0) return 0f;
        long half = total / 2, acc = 0;
        for (int i = 0; i < HB; i++) { acc += hist[i]; if (acc > half) return ((i + 0.5f) / 16f) / 0.6745f; }
        return 63f / 0.6745f;
    }
    static void addHist(int[] hist, float v) { int b = (int) (Math.abs(v) * 16f); hist[b >= HB ? HB - 1 : b]++; }

    static float[] chromaDn(float[] c, int lw, int lh, int L, float nk, float cstr) {
        int n = lw * lh;
        float[] cur = c.clone(), nxt = new float[n], tmp = new float[n], acc = new float[n];
        float sw1 = 0.5f;
        for (int j = 0; j < L; j++) {
            atrousH(cur, tmp, lw, lh, 1 << j);
            atrousV(tmp, nxt, lw, lh, 1 << j);
            if (j == 0) {
                int[] hist = new int[HB];
                for (int i = 0; i < n; i++) addHist(hist, cur[i] - nxt[i]);
                sw1 = Math.max(madFromHist(hist, n), 0.5f);
            }
            float t = Math.max(sw1 * RATIO[j] * 3f * cstr * (1f + 0.15f * (nk - 1f)), 1e-3f);
            float invT = 1f / t, floor = j == 0 ? 0f : 0.05f;
            for (int i = 0; i < n; i++) { float b = cur[i] - nxt[i]; acc[i] += b * core(Math.abs(b) * invT, 0.8f, 2.6f, floor); }
            float[] sw = cur; cur = nxt; nxt = sw;
        }
        for (int i = 0; i < n; i++) cur[i] += acc[i];
        return cur;
    }

    // ---------------- vùng làm việc của một dải ----------------
    static final class Work {
        final int w; int[] pix; float[] ys, a1, a2, tmp, e1h, e2h, hmx; float[] sq; int cap;
        Work(int w, int maxRows) {
            this.w = w; cap = maxRows * w;
            pix = new int[cap]; ys = new float[cap]; a1 = new float[cap]; a2 = new float[cap];
            tmp = new float[cap]; e1h = new float[cap]; e2h = new float[cap]; hmx = new float[cap]; sq = new float[w];
        }
        void load(Src src, int ya, int nr) {
            src.rows(ya, nr, pix);
            int n = nr * w;
            for (int i = 0; i < n; i++) {
                int p = pix[i];
                ys[i] = (299 * ((p >> 16) & 255) + 587 * ((p >> 8) & 255) + 114 * (p & 255)) * 0.001f;
            }
        }
        void sumSq(float[] x, float[] y, float[] dst, int nr) {
            for (int r = 0; r < nr; r++) {
                int base = r * w;
                for (int i = 0; i < w; i++) { float d = x[base + i] - y[base + i]; sq[i] = d * d; }
                for (int i = 0; i < w; i++) {
                    float s;
                    if (i >= 2 && i < w - 2) s = sq[i - 2] + sq[i - 1] + sq[i] + sq[i + 1] + sq[i + 2];
                    else { s = 0; for (int d = -2; d <= 2; d++) s += sq[Math.min(w - 1, Math.max(0, i + d))]; }
                    dst[base + i] = s;
                }
            }
        }
        /** tính a1, a2, e1h, e2h, tmp = min ngang 5 điểm, hmx = max ngang 5 điểm */
        void bands(int nr) {
            atrousH(ys, tmp, w, nr, 1); atrousV(tmp, a1, w, nr, 1);
            atrousH(a1, tmp, w, nr, 2); atrousV(tmp, a2, w, nr, 2);
            sumSq(ys, a1, e1h, nr);
            sumSq(a1, a2, e2h, nr);
            for (int r = 0; r < nr; r++) {
                int base = r * w;
                for (int i = 0; i < w; i++) {
                    float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
                    for (int d = -2; d <= 2; d++) {
                        float v = ys[base + Math.min(w - 1, Math.max(0, i + d))];
                        if (v < mn) mn = v; if (v > mx) mx = v;
                    }
                    tmp[base + i] = mn; hmx[base + i] = mx;
                }
            }
        }
    }

    /** Trả về mảng ARGB đã xử lí (cùng kích thước), hoặc null nếu ảnh quá nhỏ. */
    static int[] clean(int[] image, int w, int h, int iso, float sharp, float detail, float strength, float cstr, int cores, double[] timing) {
        if (w < 32 || h < 32) return null;
        long t0 = System.nanoTime();
        final float nk = (float) Math.min(2.8, Math.max(1.0, Math.sqrt(iso / 200.0)));
        final int f = w >= 2400 ? 4 : 2;
        final int lw = w / f, lh = h / f;
        final Src src = (y0, n, dst) -> System.arraycopy(image, y0 * w, dst, 0, n * w);
        final int HALO = 8;
        int rowsTarget = Math.max(HALO * 2 + 24, 480_000 / w);
        final int S = Math.min(128, Math.max(24, rowsTarget - HALO * 2));

        // ---- A1: hạ mẫu Cb, Cr xuống 1/f ----
        final float[] cbl = new float[lw * lh], crl = new float[lw * lh];
        final float inv = 1f / (f * f);
        IntStream.range(0, cores).parallel().forEach(core -> {
            int[] buf = new int[f * w];
            for (int ly = core; ly < lh; ly += cores) {
                src.rows(ly * f, f, buf);
                for (int lx = 0; lx < lw; lx++) {
                    float sb = 0, sr = 0;
                    for (int dy = 0; dy < f; dy++) for (int dx = 0; dx < f; dx++) {
                        int p = buf[dy * w + lx * f + dx];
                        int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                        float y = (299 * r + 587 * g + 114 * b) * 0.001f;
                        sb += b - y; sr += r - y;
                    }
                    cbl[ly * lw + lx] = sb * inv; crl[ly * lw + lx] = sr * inv;
                }
            }
        });
        long t1 = System.nanoTime();

        // ---- bảng nội suy song tuyến lowres -> full ----
        final int[] xi0 = new int[w], xi1 = new int[w]; final float[] xw = new float[w];
        for (int x = 0; x < w; x++) {
            float fx = (x + 0.5f) / f - 0.5f; int i0 = (int) Math.floor(fx); xw[x] = fx - i0;
            xi0[x] = Math.min(lw - 1, Math.max(0, i0)); xi1[x] = Math.min(lw - 1, Math.max(0, i0 + 1));
        }
        final int[] yi0 = new int[h], yi1 = new int[h]; final float[] yw = new float[h];
        for (int y = 0; y < h; y++) {
            float fy = (y + 0.5f) / f - 0.5f; int i0 = (int) Math.floor(fy); yw[y] = fy - i0;
            yi0[y] = Math.min(lh - 1, Math.max(0, i0)); yi1[y] = Math.min(lh - 1, Math.max(0, i0 + 1));
        }

        // ---- hiệu chuẩn nhiễu trên vài dải mẫu ----
        int[] h1 = new int[HB], h2 = new int[HB], hcb = new int[HB], hcr = new int[HB];
        long n1 = 0, n2 = 0, ncb = 0;
        int nStrips = (h + S - 1) / S, K = Math.min(8, nStrips);
        Work cw = new Work(w, S + 2 * HALO);
        for (int k = 0; k < K; k++) {
            int si = (int) (((long) nStrips * (2 * k + 1)) / (2 * K));
            int y0 = si * S, y1 = Math.min(h, y0 + S), ya = Math.max(0, y0 - HALO), yb = Math.min(h, y1 + HALO), nr = yb - ya;
            cw.load(src, ya, nr); cw.bands(nr);
            for (int y = y0; y < y1; y += 2) {
                int ri = (y - ya) * w;
                for (int x = 0; x < w; x += 2) {
                    int i = ri + x;
                    addHist(h1, cw.ys[i] - cw.a1[i]); n1++;
                    addHist(h2, cw.a1[i] - cw.a2[i]); n2++;
                    int p = cw.pix[i]; int r = (p >> 16) & 255, b = p & 255; float yy = cw.ys[i];
                    int lo0 = yi0[y] * lw, lo1 = yi1[y] * lw; float wy = yw[y], wx = xw[x];
                    float ocb = bil(cbl, lo0, lo1, xi0[x], xi1[x], wx, wy), ocr = bil(crl, lo0, lo1, xi0[x], xi1[x], wx, wy);
                    addHist(hcb, (b - yy) - ocb); addHist(hcr, (r - yy) - ocr); ncb++;
                }
            }
        }
        float s1 = Math.max(madFromHist(h1, n1), 0.8f), s2 = Math.max(madFromHist(h2, n2), 0.4f);
        s1 = Math.min(s1, 3f + 2.5f * nk); s2 = Math.min(s2, 2f + 1.8f * nk);
        float nsb = Math.max(madFromHist(hcb, ncb), 0.8f), nsr = Math.max(madFromHist(hcr, ncb), 0.8f);
        final float S1 = s1 * strength, S2 = s2 * strength, IS1 = 1f / Math.max(S1, 1e-3f), IS2 = 1f / Math.max(S2, 1e-3f), TCB = nsb * 2.2f * cstr, TCR = nsr * 2.2f * cstr, ITCB = UQ / TCB, ITCR = UQ / TCR;
        long t2 = System.nanoTime();

        // ---- khử nhiễu màu ở độ phân giải thấp ----
        final int L = iso < 800 ? 2 : (iso < 1600 ? 3 : 4);
        final float[][] dn = new float[2][];
        IntStream.range(0, 2).parallel().forEach(c -> dn[c] = chromaDn(c == 0 ? cbl : crl, lw, lh, L, nk, cstr));
        final float[] dcb = dn[0], dcr = dn[1];
        for (int i = 0; i < dcb.length; i++) { dcb[i] -= cbl[i]; dcr[i] -= crl[i]; }
        long t3 = System.nanoTime();

        // ---- B: xử lí chính ----
        final int[] out = new int[w * h];
        final AtomicInteger next = new AtomicInteger(0);
        final float fS = sharp, fD = detail;
        IntStream.range(0, cores).parallel().forEach(core -> {
            Work wk = new Work(w, S + 2 * HALO);
            int[] res = new int[S * w];
            while (true) {
                int si = next.getAndIncrement(); if (si >= nStrips) break;
                int y0 = si * S, y1 = Math.min(h, y0 + S), ya = Math.max(0, y0 - HALO), yb = Math.min(h, y1 + HALO), nr = yb - ya;
                wk.load(src, ya, nr); wk.bands(nr);
                for (int y = y0; y < y1; y++) {
                    int r0 = y - ya;
                    int ra = Math.max(0, r0 - 2) * w, rb = Math.max(0, r0 - 1) * w, rc = r0 * w, rd = Math.min(nr - 1, r0 + 1) * w, re = Math.min(nr - 1, r0 + 2) * w;
                    int lo0 = yi0[y] * lw, lo1 = yi1[y] * lw; float wy = yw[y];
                    for (int x = 0; x < w; x++) {
                        int i = rc + x;
                        float yv = wk.ys[i], c2 = wk.a2[i];
                        float w1 = yv - wk.a1[i], w2 = wk.a1[i] - c2;
                        float E1 = (wk.e1h[ra + x] + wk.e1h[rb + x] + wk.e1h[i] + wk.e1h[rd + x] + wk.e1h[re + x]) * (1f / 25f);
                        float E2 = (wk.e2h[ra + x] + wk.e2h[rb + x] + wk.e2h[i] + wk.e2h[rd + x] + wk.e2h[re + x]) * (1f / 25f);
                        int ci = (int) (c2 < 0f ? 0f : (c2 > 255f ? 255f : c2));
                        float ifx = INVFY[ci];
                        float iT1 = IS1 * ifx, iT2 = IS2 * ifx;
                        float u1 = Math.abs(w1) * iT1, r1 = (float) Math.sqrt(E1) * iT1;
                        float u2 = Math.abs(w2) * iT2, r2 = (float) Math.sqrt(E2) * iT2;
                        int iu1 = (int) (u1 * UQ), ir1 = (int) (r1 * UQ), iu2 = (int) (u2 * UQ), ir2 = (int) (r2 * UQ);
                        float sup1 = iu1 >= UQ * UMAX ? 1f : SUP1[iu1], sup2 = iu2 >= UQ * UMAX ? 1f : SUP2[iu2];
                        float tex1 = ir1 >= UQ * UMAX ? 1f : TEX[ir1], tex2 = ir2 >= UQ * UMAX ? 1f : TEX[ir2];
                        float g1 = Math.max(sup1, K1 * tex1), g2 = Math.max(sup2, K2 * tex2);
                        int ib1 = (int) (u1 * BQ), ib2 = (int) (u2 * BQ);
                        float bump1 = (ib1 >= BQ * BMAX ? 0f : BUMP[ib1]) * (ir1 >= UQ * UMAX ? 1f : BUMPR[ir1]);
                        float bump2 = (ib2 >= BQ * BMAX ? 0f : BUMP[ib2]) * (ir2 >= UQ * UMAX ? 1f : BUMPR[ir2]);
                        float yn = c2 + w1 * g1 * (1f + BOOST1 * fS * bump1) + w2 * g2 * (1f + BOOST2 * fD * bump2);
                        float mn = Math.min(Math.min(Math.min(wk.tmp[ra + x], wk.tmp[rb + x]), Math.min(wk.tmp[i], wk.tmp[rd + x])), wk.tmp[re + x]);
                        float mx = Math.max(Math.max(Math.max(wk.hmx[ra + x], wk.hmx[rb + x]), Math.max(wk.hmx[i], wk.hmx[rd + x])), wk.hmx[re + x]);
                        if (yn < mn - TOL) yn = mn - TOL; else if (yn > mx + TOL) yn = mx + TOL;
                        // màu
                        int p = wk.pix[i]; int pr = (p >> 16) & 255, pb = p & 255;
                        float cb = pb - yv, cr = pr - yv;
                        int xa = xi0[x], xb = xi1[x]; float wx = xw[x];
                        float ocb = bil(cbl, lo0, lo1, xa, xb, wx, wy), ocr = bil(crl, lo0, lo1, xa, xb, wx, wy);
                        float dcbv = bil(dcb, lo0, lo1, xa, xb, wx, wy), dcrv = bil(dcr, lo0, lo1, xa, xb, wx, wy);
                        float rb_ = cb - ocb, rr_ = cr - ocr;
                        int jb = (int) (Math.abs(rb_) * ITCB), jr = (int) (Math.abs(rr_) * ITCR);
                        float kb = jb >= UQ * 3 ? 1f : CKEEP[jb], kr = jr >= UQ * 3 ? 1f : CKEEP[jr];
                        float cbn = (cb + dcbv - rb_ * (1f - kb)) * 1.02f, crn = (cr + dcrv - rr_ * (1f - kr)) * 1.02f;
                        float R = yn + crn, B = yn + cbn;
                        R = R < 0f ? 0f : (R > 255f ? 255f : R); B = B < 0f ? 0f : (B > 255f ? 255f : B);
                        float G = (yn * 1000f - 299f * R - 114f * B) * (1f / 587f);
                        G = G < 0f ? 0f : (G > 255f ? 255f : G);
                        res[(y - y0) * w + x] = 0xFF000000 | ((int) (R + 0.5f) << 16) | ((int) (G + 0.5f) << 8) | (int) (B + 0.5f);
                    }
                }
                synchronized (out) { System.arraycopy(res, 0, out, y0 * w, (y1 - y0) * w); }
            }
        });
        long t4 = System.nanoTime();
        if (timing != null) { timing[0] = (t1 - t0) / 1e6; timing[1] = (t2 - t1) / 1e6; timing[2] = (t3 - t2) / 1e6; timing[3] = (t4 - t3) / 1e6; timing[4] = s1; timing[5] = s2; timing[6] = nsb; timing[7] = nsr; }
        return out;
    }

    static float bil(float[] a, int lo0, int lo1, int xa, int xb, float wx, float wy) {
        float top = a[lo0 + xa] + (a[lo0 + xb] - a[lo0 + xa]) * wx;
        float bot = a[lo1 + xa] + (a[lo1 + xb] - a[lo1 + xa]) * wx;
        return top + (bot - top) * wy;
    }

    public static void main(String[] args) throws Exception {
        // dùng: java LowLight in.raw w h iso out.raw sharp detail [tileX tileY]
        String in = args[0]; int w = Integer.parseInt(args[1]), h = Integer.parseInt(args[2]); int iso = Integer.parseInt(args[3]);
        float sharp = Float.parseFloat(args[5]), detail = Float.parseFloat(args[6]);
        byte[] raw = java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(in));
        int tx = args.length > 7 ? Integer.parseInt(args[7]) : 1, ty = args.length > 8 ? Integer.parseInt(args[8]) : 1;
        int W = w * tx, H = h * ty; int[] img = new int[W * H];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            int k = ((y % h) * w + (x % w)) * 3;
            img[y * W + x] = 0xFF000000 | ((raw[k] & 255) << 16) | ((raw[k + 1] & 255) << 8) | (raw[k + 2] & 255);
        }
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        double[] tm = new double[8];
        clean(img, W, H, iso, sharp, detail, 1f, 1f, cores, tm); // làm nóng JIT
        long t = System.nanoTime();
        int[] out = clean(img, W, H, iso, sharp, detail, 1f, 1f, cores, tm);
        double ms = (System.nanoTime() - t) / 1e6;
        System.out.printf("size %dx%d (%.1f MP) cores=%d  total %.0f ms | A1 %.0f calib %.0f chromaDn %.0f main %.0f | s1=%.2f s2=%.2f nsb=%.2f nsr=%.2f%n",
            W, H, W * (double) H / 1e6, cores, ms, tm[0], tm[1], tm[2], tm[3], tm[4], tm[5], tm[6], tm[7]);
        byte[] o = new byte[W * H * 3];
        for (int i = 0; i < W * H; i++) { o[3 * i] = (byte) (out[i] >> 16); o[3 * i + 1] = (byte) (out[i] >> 8); o[3 * i + 2] = (byte) out[i]; }
        java.nio.file.Files.write(java.nio.file.Paths.get(args[4]), o);
    }
}
