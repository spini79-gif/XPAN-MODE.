package com.xpanmode.app

import android.graphics.Bitmap
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Khử nhiễu + làm nét tự nhiên + tăng chi tiết cho ảnh thường 1 khung (đặc biệt ảnh thiếu sáng, ISO cao), MỘT lượt xử lí.
 *
 * Ý tưởng: tách độ sáng thành các dải tần bằng biến đổi "starlet" (à trous, nhân [1 4 6 4 1]/16 giãn 1, 2 điểm; mỗi mức chỉ ~10 phép
 * nhân-cộng cho mỗi điểm ảnh bất kể bán kính) rồi biến đổi từng dải bằng MỘT hàm duy nhất:
 *   - hệ số nhỏ so với mức nhiễu đã đo (MAD) -> nén mạnh (khử hạt);
 *   - nơi có cấu trúc thật (năng lượng cục bộ >> nhiễu) -> giữ nguyên, không làm mịn họa tiết, và tăng nhẹ (làm nét / tăng chi tiết),
 *     còn vùng phẳng thì KHÔNG tăng nên không khuếch đại hạt;
 *   - cạnh quá mạnh được giảm dần mức tăng + bị chặn trong dải min/max cục bộ -> không quầng.
 * Màu: hạ mẫu Cb/Cr xuống 1/f, khử nhiễu bằng chính phép biến đổi đó nhưng ở bán kính lớn (xử lí được cả các mảng màu loang),
 * phóng lại bằng nội suy song tuyến và chỉ giữ lại phần chi tiết màu mịn đủ lớn so với nhiễu (đèn LED, nét màu mảnh).
 * Hạt độ sáng còn lại luôn trung tính (cộng cùng một độ lệch vào R, G, B nên không có hạt màu).
 */
object LowLight {
    /** 4 mức môi trường tự động theo EV100 (độ sáng vật lí từ khẩu độ, tốc độ, ISO). */
    const val TIER_DAYLIGHT = 0   // Ngoài trời / đủ sáng mạnh (EV100 >= 8.5, ISO <= 160)
    const val TIER_INDOOR   = 1   // Trong nhà sáng vừa / bóng râm (EV100 5.5..8.5)
    const val TIER_DIM      = 2   // Thiếu sáng nhẹ / phòng tối (EV100 2.5..5.5)
    const val TIER_DARK     = 3   // Rất tối / đêm sâu (EV100 < 2.5 hoặc ISO > 1500)

    /** Chế độ xử lí của LowLight.clean: 0 = khung thô (appIsp), 1 = ảnh qua ISP/MFNR thiếu sáng, 2 = đủ sáng giữ trọn chi tiết lá/vân. */
    const val MODE_RAW      = 0
    const val MODE_ISP      = 1
    const val MODE_DAYLIGHT = 2

    /** Tính độ sáng vật lí EV100 từ tốc độ phơi (ns), ISO và khẩu độ f/. */
    fun ev100(exposureNs: Long, iso: Int, aperture: Float): Float {
        val tSec = (exposureNs.coerceAtLeast(100_000L) / 1e9)
        val n = (if (aperture > 0.5f) aperture else 2.0f).toDouble()
        val isoSafe = iso.coerceAtLeast(25).toDouble()
        val ev = Math.log((n * n) / tSec) / Math.log(2.0)
        val isoShift = Math.log(isoSafe / 100.0) / Math.log(2.0)
        return (ev - isoShift).toFloat()
    }

    /** Phân loại nhanh môi trường ánh sáng (0..3) dùng đồng bộ cho cả lúc chụp (Camera2 ISP) lẫn hậu kỳ. */
    fun sceneTier(exposureNs: Long, iso: Int, aperture: Float): Int {
        val ev = ev100(exposureNs, iso, aperture)
        return when {
            ev >= 8.5f && iso <= 160 -> TIER_DAYLIGHT
            ev >= 5.5f && iso <= 380 -> TIER_INDOOR
            ev >= 2.5f && iso <= 1500 -> TIER_DIM
            else -> TIER_DARK
        }
    }

    /**
     * Phân loại có độ trễ chống nhấp nháy (hysteresis ±0.45 EV / ±15% ISO) cho hiển thị HUD trực tiếp trên khung ngắm.
     * Khi đứng ngay ranh giới hai mức sáng, nhãn giữ ổn định thay vì nhảy qua lại liên tục.
     */
    fun sceneTierStable(curTier: Int, exposureNs: Long, iso: Int, aperture: Float): Int {
        if (curTier !in TIER_DAYLIGHT..TIER_DARK) return sceneTier(exposureNs, iso, aperture)
        val ev = ev100(exposureNs, iso, aperture)
        return when (curTier) {
            TIER_DAYLIGHT -> when {
                ev >= 8.05f && iso <= 185 -> TIER_DAYLIGHT
                ev >= 5.5f && iso <= 380 -> TIER_INDOOR
                ev >= 2.5f && iso <= 1500 -> TIER_DIM
                else -> TIER_DARK
            }
            TIER_INDOOR -> when {
                ev >= 8.95f && iso <= 140 -> TIER_DAYLIGHT
                ev >= 5.05f && iso <= 435 -> TIER_INDOOR
                ev >= 2.5f && iso <= 1500 -> TIER_DIM
                else -> TIER_DARK
            }
            TIER_DIM -> when {
                ev >= 8.5f && iso <= 160 -> TIER_DAYLIGHT
                ev >= 5.95f && iso <= 330 -> TIER_INDOOR
                ev >= 2.05f && iso <= 1720 -> TIER_DIM
                else -> TIER_DARK
            }
            else -> when {
                ev >= 8.5f && iso <= 160 -> TIER_DAYLIGHT
                ev >= 5.5f && iso <= 380 -> TIER_INDOOR
                ev >= 2.95f && iso <= 1300 -> TIER_DIM
                else -> TIER_DARK
            }
        }
    }

    // tham số đã tinh chỉnh bằng thử nghiệm trên ảnh nhiễu mô phỏng (xem README)
    private const val F1 = 0.15f      // hệ số sàn khi khử hạt, dải mịn
    private const val K1 = 1.0f       // mức giữ họa tiết, dải mịn
    private const val BOOST1 = 1.1f   // mức làm nét, dải mịn
    private const val F2 = 0.28f
    private const val K2 = 1.0f
    private const val BOOST2 = 0.9f   // mức tăng chi tiết, dải trung
    private const val R_LO = 1.3f
    private const val R_HI = 2.8f
    private const val TOL = 4f        // dung sai chặn quầng quanh min/max 5x5
    private const val HALO = 8        // 2 mức à trous (6 hàng) + năng lượng cục bộ 5x5 (2 hàng)
    private const val HB = 1024       // số ngăn histogram |hệ số| (bước 1/16)
    private val RATIO = floatArrayOf(1.0f, 0.30f, 0.16f, 0.09f)

    // bảng tra thay cho smoothstep (u, r tính theo đơn vị độ lệch chuẩn nhiễu)
    private const val UQ = 64
    private const val UMAX = 4
    private const val BQ = 16
    private const val BMAX = 90
    private val SUP1 = FloatArray(UQ * UMAX + 1)
    private val SUP2 = FloatArray(UQ * UMAX + 1)
    private val TEX = FloatArray(UQ * UMAX + 1)
    private val BUMPR = FloatArray(UQ * UMAX + 1)
    private val BUMP = FloatArray(BQ * BMAX + 1)
    private val CKEEP = FloatArray(UQ * 3 + 1)
    private val INVFY = FloatArray(256)

    // Bảng riêng cho chế độ ispMode (ảnh đã qua HW MFNR / ISP chất lượng cao của máy):
    // giữ sàn chi tiết cao ở vùng sáng/trung tính để không bệt vân gỗ/sợi vải/chữ nhỏ, chỉ dọn hạt mạnh ở vùng tối sâu,
    // đồng thời phục hồi vi chi tiết tự nhiên (micro-detail) có chặn quầng chặt.
    private val ISP_SUP = FloatArray(UQ * UMAX + 1)
    private val ISP_TEX = FloatArray(UQ * UMAX + 1)
    private val ISP_BUMPR = FloatArray(UQ * UMAX + 1)
    private val ISP_BUMP = FloatArray(BQ * BMAX + 1)
    private val ISP_F1 = FloatArray(256)
    private val ISP_F2 = FloatArray(256)
    private val ISP_INVFY = FloatArray(256)
    private val ISP_SHB = FloatArray(256)

    // Bảng riêng cho chế độ MODE_DAYLIGHT (ảnh đủ sáng ISO <= 160, chụp NR_MINIMAL + EDGE_OFF):
    // giữ 100% vi chi tiết trên lá cây / tường gai / hoa (không bào bệt), chỉ làm dịu nhẹ vùng trời siêu phẳng,
    // và tăng vi tương phản tự nhiên ở dải chi tiết vừa (u=1.0..16), không khuếch đại viền gắt (tắt dần tới u=52).
    private val DAY_SUP1 = FloatArray(UQ * UMAX + 1)
    private val DAY_SUP2 = FloatArray(UQ * UMAX + 1)
    private val DAY_TEX = FloatArray(UQ * UMAX + 1)
    private val DAY_BUMPR = FloatArray(UQ * UMAX + 1)
    private val DAY_BUMP = FloatArray(BQ * BMAX + 1)

    init {
        for (k in 0..UQ * UMAX) {
            val v = k / UQ.toFloat()
            SUP1[k] = core(v, 1.0f, 3.2f, F1)
            SUP2[k] = core(v, 1.0f, 3.2f, F2)
            TEX[k] = ss(R_LO, R_HI, v)
            BUMPR[k] = ss(2f, 4f, v)
            ISP_SUP[k] = ss(0.9f, 2.5f, v)
            ISP_TEX[k] = ss(0.95f, 2.1f, v)
            ISP_BUMPR[k] = ss(1.2f, 2.5f, v)
            DAY_SUP1[k] = core(v, 0.8f, 2.0f, 0.55f)
            DAY_SUP2[k] = core(v, 0.8f, 2.0f, 0.72f)
            DAY_TEX[k] = ss(0.9f, 1.8f, v)
            DAY_BUMPR[k] = ss(1.1f, 2.2f, v)
        }
        for (k in 0..BQ * BMAX) {
            val v = k / BQ.toFloat()
            BUMP[k] = ss(2f, 4.5f, v) * (1f - ss(30f, 90f, v))
            ISP_BUMP[k] = ss(1.3f, 3.0f, v) * (1f - ss(26f, 80f, v))
            DAY_BUMP[k] = ss(1.0f, 2.4f, v) * (1f - ss(16f, 52f, v))
        }
        for (k in 0..UQ * 3) CKEEP[k] = core(k / UQ.toFloat(), 1f, 3f, 0f)
        // nhiễu trong vùng tối nặng hơn vùng sáng: ngưỡng nhân fy(độ sáng vùng)
        for (c in 0 until 256) {
            INVFY[c] = 1f / (1.35f - 0.30f * c / 255f)
            val dark = 1f - ss(22f, 92f, c.toFloat())
            // Vùng sáng/trung tính giữ 76%/86% sàn chi tiết (không bệt); vùng tối sâu dọn hạt về 30%/46%
            ISP_F1[c] = 0.76f - 0.46f * dark
            ISP_F2[c] = 0.86f - 0.40f * dark
            ISP_INVFY[c] = 1f / (0.80f + 0.60f * dark)
            ISP_SHB[c] = 0.20f + 0.80f * ss(22f, 72f, c.toFloat())
        }
    }

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        var t = (x - e0) / (e1 - e0)
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        return t * t * (3f - 2f * t)
    }

    private fun core(u: Float, lo: Float, hi: Float, floor: Float): Float = floor + (1f - floor) * ss(lo, hi, u)

    // ---------------- à trous 5 điểm [1 4 6 4 1]/16, giãn s ----------------
    private fun atrousH(src: FloatArray, dst: FloatArray, w: Int, nr: Int, s: Int) {
        val s2 = 2 * s
        for (r in 0 until nr) {
            val base = r * w
            for (x in 0 until w) {
                val i = base + x
                if (x >= s2 && x < w - s2) {
                    dst[i] = (src[i - s2] + src[i + s2] + 4f * (src[i - s] + src[i + s]) + 6f * src[i]) * (1f / 16f)
                } else {
                    val xa = max(0, x - s2)
                    val xb = max(0, x - s)
                    val xc = min(w - 1, x + s)
                    val xd = min(w - 1, x + s2)
                    dst[i] = (src[base + xa] + src[base + xd] + 4f * (src[base + xb] + src[base + xc]) + 6f * src[i]) * (1f / 16f)
                }
            }
        }
    }

    private fun atrousV(src: FloatArray, dst: FloatArray, w: Int, nr: Int, s: Int) {
        for (r in 0 until nr) {
            val a = max(0, r - 2 * s) * w
            val b = max(0, r - s) * w
            val d = min(nr - 1, r + s) * w
            val e = min(nr - 1, r + 2 * s) * w
            val c = r * w
            for (x in 0 until w) {
                dst[c + x] = (src[a + x] + src[e + x] + 4f * (src[b + x] + src[d + x]) + 6f * src[c + x]) * (1f / 16f)
            }
        }
    }

    // ---------------- ước lượng độ lệch chuẩn nhiễu bằng MAD (histogram, bền với cạnh/họa tiết) ----------------
    private fun addHist(hist: IntArray, v: Float) {
        val b = (abs(v) * 16f).toInt()
        hist[if (b >= HB) HB - 1 else b]++
    }

    private fun madFromHist(hist: IntArray, total: Long): Float {
        if (total <= 0L) return 0f
        val half = total / 2
        var acc = 0L
        for (i in 0 until HB) {
            acc += hist[i]
            if (acc > half) return ((i + 0.5f) / 16f) / 0.6745f
        }
        return 63f / 0.6745f
    }

    /**
     * Khử nhiễu một mặt phẳng màu ở độ phân giải thấp: starlet `levels` mức + coring, giữ phần thấp nhất.
     * Cộng dồn từng dải đã coring vào `acc` ngay khi tính xong (không lưu các dải) nên chỉ cần 4 mảng.
     */
    private fun chromaDn(c: FloatArray, lw: Int, lh: Int, levels: Int, nk: Float, cstr: Float): FloatArray {
        val n = lw * lh
        var cur = c.copyOf()
        var nxt = FloatArray(n)
        val tmp = FloatArray(n)
        val acc = FloatArray(n)
        var sw1 = 0.5f
        for (j in 0 until levels) {
            atrousH(cur, tmp, lw, lh, 1 shl j)
            atrousV(tmp, nxt, lw, lh, 1 shl j)
            if (j == 0) {
                val hist = IntArray(HB)
                for (i in 0 until n) addHist(hist, cur[i] - nxt[i])
                sw1 = max(madFromHist(hist, n.toLong()), 0.5f)
            }
            val t = max(sw1 * RATIO[j] * 3f * cstr * (1f + 0.15f * (nk - 1f)), 1e-3f)
            val invT = 1f / t
            val floor = if (j == 0) 0f else 0.05f
            for (i in 0 until n) {
                val b = cur[i] - nxt[i]
                acc[i] += b * core(abs(b) * invT, 0.8f, 2.6f, floor)
            }
            val swap = cur
            cur = nxt
            nxt = swap
        }
        for (i in 0 until n) cur[i] += acc[i]
        return cur
    }

    // ---------------- vùng làm việc của một dải ----------------
    private class Work(val w: Int, maxRows: Int) {
        val cap = maxRows * w
        val pix = IntArray(cap)
        val ys = FloatArray(cap)
        val a1 = FloatArray(cap)
        val a2 = FloatArray(cap)
        val tmp = FloatArray(cap)   // sau bands(): min ngang 5 điểm của độ sáng
        val hmx = FloatArray(cap)   // max ngang 5 điểm
        val e1h = FloatArray(cap)   // tổng ngang 5 điểm của (dải mịn)^2
        val e2h = FloatArray(cap)
        val sq = FloatArray(w)

        fun load(src: Bitmap, ya: Int, nr: Int) {
            src.getPixels(pix, 0, w, 0, ya, w, nr)
            val n = nr * w
            for (i in 0 until n) {
                val p = pix[i]
                ys[i] = (299 * ((p shr 16) and 255) + 587 * ((p shr 8) and 255) + 114 * (p and 255)) * 0.001f
            }
        }

        private fun sumSq(x: FloatArray, y: FloatArray, dst: FloatArray, nr: Int) {
            for (r in 0 until nr) {
                val base = r * w
                for (i in 0 until w) {
                    val d = x[base + i] - y[base + i]
                    sq[i] = d * d
                }
                for (i in 0 until w) {
                    var s: Float
                    if (i >= 2 && i < w - 2) {
                        s = sq[i - 2] + sq[i - 1] + sq[i] + sq[i + 1] + sq[i + 2]
                    } else {
                        s = 0f
                        for (d in -2..2) s += sq[min(w - 1, max(0, i + d))]
                    }
                    dst[base + i] = s
                }
            }
        }

        /** Tính a1, a2 (làm mượt mức 1, 2), e1h, e2h (năng lượng ngang), tmp/hmx (min/max ngang 5 điểm của độ sáng). */
        fun bands(nr: Int) {
            LowLight.atrousH(ys, tmp, w, nr, 1); LowLight.atrousV(tmp, a1, w, nr, 1)
            LowLight.atrousH(a1, tmp, w, nr, 2); LowLight.atrousV(tmp, a2, w, nr, 2)
            sumSq(ys, a1, e1h, nr)
            sumSq(a1, a2, e2h, nr)
            for (r in 0 until nr) {
                val base = r * w
                for (i in 0 until w) {
                    var mn: Float
                    var mx: Float
                    if (i >= 2 && i < w - 2) {
                        val v0 = ys[base + i - 2]; val v1 = ys[base + i - 1]; val v2 = ys[base + i]; val v3 = ys[base + i + 1]; val v4 = ys[base + i + 2]
                        mn = min(min(min(v0, v1), min(v2, v3)), v4)
                        mx = max(max(max(v0, v1), max(v2, v3)), v4)
                    } else {
                        mn = Float.MAX_VALUE
                        mx = -Float.MAX_VALUE
                        for (d in -2..2) {
                            val v = ys[base + min(w - 1, max(0, i + d))]
                            if (v < mn) mn = v
                            if (v > mx) mx = v
                        }
                    }
                    tmp[base + i] = mn
                    hmx[base + i] = mx
                }
            }
        }
    }

    private fun bil(a: FloatArray, lo0: Int, lo1: Int, xa: Int, xb: Int, wx: Float, wy: Float): Float {
        val top = a[lo0 + xa] + (a[lo0 + xb] - a[lo0 + xa]) * wx
        val bot = a[lo1 + xa] + (a[lo1 + xb] - a[lo1 + xa]) * wx
        return top + (bot - top) * wy
    }

    /**
     * Xử lí `src` và trả về bitmap MỚI (cùng kích thước), hoặc null nếu ảnh quá nhỏ / hết bộ nhớ / lỗi (nơi gọi tự dùng đường cũ).
     * iso: ISO lúc chụp (quyết định số mức khử nhiễu màu). sharp / detail: nhân lực làm nét / tăng chi tiết (1 = mặc định).
     * strength: nhân ngưỡng khử nhiễu độ sáng (1 = mặc định; <1 nhẹ tay hơn). cstr: nhân ngưỡng khử nhiễu màu.
     */
    fun clean(
        src: Bitmap,
        iso: Int,
        sharp: Float,
        detail: Float,
        strength: Float = 1f,
        cstr: Float = 1f,
        ispMode: Boolean = false,
        mode: Int = if (ispMode) MODE_ISP else MODE_RAW
    ): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 32 || h < 32) return null
        return try {
            process(src, w, h, iso, sharp, detail, strength, cstr, mode)
        } catch (t: Throwable) {
            null
        }
    }

    private fun process(src: Bitmap, w: Int, h: Int, iso: Int, sharp: Float, detail: Float, strength: Float, cstr: Float, mode: Int): Bitmap {
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
        val nk = Math.sqrt(iso.coerceAtLeast(50) / 200.0).toFloat().coerceIn(1f, 2.8f)
        val f = if (w >= 2400) 4 else 2
        val lw = w / f
        val lh = h / f
        val rowsTarget = max(HALO * 2 + 24, 480_000 / w)
        val sH = (rowsTarget - HALO * 2).coerceIn(24, 128)    // số hàng "lõi" mỗi dải
        val nStrips = (h + sH - 1) / sH

        // ---- A1: hạ mẫu Cb = B - Y, Cr = R - Y xuống 1/f ----
        val cbl = FloatArray(lw * lh)
        val crl = FloatArray(lw * lh)
        val inv = 1f / (f * f)
        val blk = 8
        val nBlk = (lh + blk - 1) / blk
        val nextBlk = AtomicInteger(0)
        IntStream.range(0, cores).parallel().forEach { _ ->
            val buf = IntArray(w * f * blk)
            while (true) {
                val bi = nextBlk.getAndIncrement()
                if (bi >= nBlk) break
                val ly0 = bi * blk
                val ly1 = min(lh, ly0 + blk)
                src.getPixels(buf, 0, w, 0, ly0 * f, w, (ly1 - ly0) * f)
                for (ly in ly0 until ly1) {
                    val rb = (ly - ly0) * f * w
                    for (lx in 0 until lw) {
                        var sb = 0f
                        var sr = 0f
                        for (dy in 0 until f) {
                            val ro = rb + dy * w + lx * f
                            for (dx in 0 until f) {
                                val p = buf[ro + dx]
                                val r = (p shr 16) and 255
                                val g = (p shr 8) and 255
                                val b = p and 255
                                val y = (299 * r + 587 * g + 114 * b) * 0.001f
                                sb += b - y
                                sr += r - y
                            }
                        }
                        cbl[ly * lw + lx] = sb * inv
                        crl[ly * lw + lx] = sr * inv
                    }
                }
            }
        }

        // ---- bảng nội suy song tuyến lowres -> full ----
        val xi0 = IntArray(w)
        val xi1 = IntArray(w)
        val xw = FloatArray(w)
        for (x in 0 until w) {
            val fx = (x + 0.5f) / f - 0.5f
            val i0 = Math.floor(fx.toDouble()).toInt()
            xw[x] = fx - i0
            xi0[x] = min(lw - 1, max(0, i0))
            xi1[x] = min(lw - 1, max(0, i0 + 1))
        }
        val yi0 = IntArray(h)
        val yi1 = IntArray(h)
        val yw = FloatArray(h)
        for (y in 0 until h) {
            val fy = (y + 0.5f) / f - 0.5f
            val i0 = Math.floor(fy.toDouble()).toInt()
            yw[y] = fy - i0
            yi0[y] = min(lh - 1, max(0, i0))
            yi1[y] = min(lh - 1, max(0, i0 + 1))
        }

        // ---- hiệu chuẩn nhiễu trên vài dải mẫu (song song) ----
        val h1 = IntArray(HB)
        val h2 = IntArray(HB)
        val hcb = IntArray(HB)
        val hcr = IntArray(HB)
        val cnt = LongArray(3)
        val kSamples = min(6, nStrips)
        val nextK = AtomicInteger(0)
        IntStream.range(0, min(cores, kSamples)).parallel().forEach { _ ->
            val wk = Work(w, sH + 2 * HALO)
            val l1 = IntArray(HB)
            val l2 = IntArray(HB)
            val lcb = IntArray(HB)
            val lcr = IntArray(HB)
            var n1 = 0L
            var n2 = 0L
            var nc = 0L
            while (true) {
                val k = nextK.getAndIncrement()
                if (k >= kSamples) break
                val si = ((nStrips.toLong() * (2 * k + 1)) / (2 * kSamples)).toInt()
                val y0 = si * sH
                val y1 = min(h, y0 + sH)
                val ya = max(0, y0 - HALO)
                val yb = min(h, y1 + HALO)
                val nr = yb - ya
                wk.load(src, ya, nr)
                wk.bands(nr)
                var y = y0
                while (y < y1) {
                    val ri = (y - ya) * w
                    val lo0 = yi0[y] * lw
                    val lo1 = yi1[y] * lw
                    val wy = yw[y]
                    var x = 0
                    while (x < w) {
                        val i = ri + x
                        addHist(l1, wk.ys[i] - wk.a1[i]); n1++
                        addHist(l2, wk.a1[i] - wk.a2[i]); n2++
                        val p = wk.pix[i]
                        val yy = wk.ys[i]
                        val ocb = bil(cbl, lo0, lo1, xi0[x], xi1[x], xw[x], wy)
                        val ocr = bil(crl, lo0, lo1, xi0[x], xi1[x], xw[x], wy)
                        addHist(lcb, ((p and 255) - yy) - ocb)
                        addHist(lcr, (((p shr 16) and 255) - yy) - ocr)
                        nc++
                        x += 2
                    }
                    y += 2
                }
            }
            synchronized(h1) {
                for (i in 0 until HB) { h1[i] += l1[i]; h2[i] += l2[i]; hcb[i] += lcb[i]; hcr[i] += lcr[i] }
                cnt[0] += n1; cnt[1] += n2; cnt[2] += nc
            }
        }
        var s1 = max(madFromHist(h1, cnt[0]), if (mode == MODE_RAW) 0.8f else 0.35f)
        var s2 = max(madFromHist(h2, cnt[1]), if (mode == MODE_RAW) 0.4f else 0.20f)
        if (mode == MODE_DAYLIGHT) {
            // Đủ sáng: chặn trần s1/s2 để ảnh giàu chi tiết lá cây không bị ước lượng MAD nhầm thành nhiễu cao
            s1 = min(s1, 1.05f)
            s2 = min(s2, 0.70f)
        }
        s1 = min(s1, 3f + 2.5f * nk)
        s2 = min(s2, 2f + 1.8f * nk)
        val nsb = max(madFromHist(hcb, cnt[2]), 0.8f)
        val nsr = max(madFromHist(hcr, cnt[2]), 0.8f)
        val iS1 = 1f / max(s1 * strength, 1e-3f)
        val iS2 = 1f / max(s2 * strength, 1e-3f)
        val iTcb = UQ / (nsb * 2.2f * cstr)
        val iTcr = UQ / (nsr * 2.2f * cstr)

        // ---- khử nhiễu màu ở độ phân giải thấp (Cb và Cr song song) ----
        val levels = if (iso < 800) 2 else if (iso < 1600) 3 else 4
        val dn = arrayOfNulls<FloatArray>(2)
        IntStream.range(0, 2).parallel().forEach { c ->
            dn[c] = chromaDn(if (c == 0) cbl else crl, lw, lh, levels, nk, cstr)
        }
        val dcb = dn[0]!!
        val dcr = dn[1]!!
        for (i in dcb.indices) {
            dcb[i] -= cbl[i]
            dcr[i] -= crl[i]
        }

        // ---- B: xử lí chính theo dải (bitmap kết quả chỉ cấp phát ở đây để đỉnh bộ nhớ thấp) ----
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val nextStrip = AtomicInteger(0)
        val boost1 = when (mode) {
            MODE_DAYLIGHT -> 0.72f * sharp
            MODE_ISP -> 0.55f * sharp
            else -> BOOST1 * sharp
        }
        val boost2 = when (mode) {
            MODE_DAYLIGHT -> 0.45f * detail
            MODE_ISP -> 0.45f * detail
            else -> BOOST2 * detail
        }
        val tol = when (mode) {
            MODE_DAYLIGHT -> 2.5f
            MODE_ISP -> 3.0f
            else -> TOL
        }
        IntStream.range(0, cores).parallel().forEach { _ ->
            val wk = Work(w, sH + 2 * HALO)
            val res = IntArray(sH * w)
            while (true) {
                val si = nextStrip.getAndIncrement()
                if (si >= nStrips) break
                val y0 = si * sH
                val y1 = min(h, y0 + sH)
                val ya = max(0, y0 - HALO)
                val yb = min(h, y1 + HALO)
                val nr = yb - ya
                wk.load(src, ya, nr)
                wk.bands(nr)
                val ysA = wk.ys
                val a1A = wk.a1
                val a2A = wk.a2
                val e1A = wk.e1h
                val e2A = wk.e2h
                val mnA = wk.tmp
                val mxA = wk.hmx
                val pixA = wk.pix
                for (y in y0 until y1) {
                    val r0 = y - ya
                    val ra = max(0, r0 - 2) * w
                    val rb = max(0, r0 - 1) * w
                    val rc = r0 * w
                    val rd = min(nr - 1, r0 + 1) * w
                    val re = min(nr - 1, r0 + 2) * w
                    val lo0 = yi0[y] * lw
                    val lo1 = yi1[y] * lw
                    val wy = yw[y]
                    for (x in 0 until w) {
                        val i = rc + x
                        val yv = ysA[i]
                        val c2 = a2A[i]
                        val w1 = yv - a1A[i]
                        val w2 = a1A[i] - c2
                        val e1 = (e1A[ra + x] + e1A[rb + x] + e1A[i] + e1A[rd + x] + e1A[re + x]) * (1f / 25f)
                        val e2 = (e2A[ra + x] + e2A[rb + x] + e2A[i] + e2A[rd + x] + e2A[re + x]) * (1f / 25f)
                        val ci = (if (c2 < 0f) 0f else if (c2 > 255f) 255f else c2).toInt()
                        val ifx = when (mode) {
                            MODE_DAYLIGHT -> 1.0f
                            MODE_ISP -> ISP_INVFY[ci]
                            else -> INVFY[ci]
                        }
                        val iT1 = iS1 * ifx
                        val iT2 = iS2 * ifx
                        val u1 = abs(w1) * iT1
                        val r1 = sqrt(e1) * iT1
                        val u2 = abs(w2) * iT2
                        val r2 = sqrt(e2) * iT2
                        val iu1 = (u1 * UQ).toInt()
                        val ir1 = (r1 * UQ).toInt()
                        val iu2 = (u2 * UQ).toInt()
                        val ir2 = (r2 * UQ).toInt()
                        val g1: Float
                        val g2: Float
                        val bump1: Float
                        val bump2: Float
                        val ib1 = (u1 * BQ).toInt()
                        val ib2 = (u2 * BQ).toInt()
                        if (mode == MODE_DAYLIGHT) {
                            val sup1 = if (iu1 >= UQ * UMAX) 1f else DAY_SUP1[iu1]
                            val sup2 = if (iu2 >= UQ * UMAX) 1f else DAY_SUP2[iu2]
                            val tex1 = if (ir1 >= UQ * UMAX) 1f else DAY_TEX[ir1]
                            val tex2 = if (ir2 >= UQ * UMAX) 1f else DAY_TEX[ir2]
                            g1 = max(sup1, tex1)
                            g2 = max(sup2, tex2)
                            bump1 = (if (ib1 >= BQ * BMAX) 0f else DAY_BUMP[ib1]) * (if (ir1 >= UQ * UMAX) 1f else DAY_BUMPR[ir1])
                            bump2 = (if (ib2 >= BQ * BMAX) 0f else DAY_BUMP[ib2]) * (if (ir2 >= UQ * UMAX) 1f else DAY_BUMPR[ir2])
                        } else if (mode == MODE_ISP) {
                            val b1 = if (iu1 >= UQ * UMAX) 1f else ISP_SUP[iu1]
                            val b2 = if (iu2 >= UQ * UMAX) 1f else ISP_SUP[iu2]
                            val f1c = ISP_F1[ci]
                            val f2c = ISP_F2[ci]
                            val sup1 = f1c + (1f - f1c) * b1
                            val sup2 = f2c + (1f - f2c) * b2
                            val tex1 = if (ir1 >= UQ * UMAX) 1f else ISP_TEX[ir1]
                            val tex2 = if (ir2 >= UQ * UMAX) 1f else ISP_TEX[ir2]
                            g1 = max(sup1, tex1)
                            g2 = max(sup2, tex2)
                            val shB = ISP_SHB[ci]
                            bump1 = (if (ib1 >= BQ * BMAX) 0f else ISP_BUMP[ib1]) * (if (ir1 >= UQ * UMAX) 1f else ISP_BUMPR[ir1]) * shB
                            bump2 = (if (ib2 >= BQ * BMAX) 0f else ISP_BUMP[ib2]) * (if (ir2 >= UQ * UMAX) 1f else ISP_BUMPR[ir2]) * shB
                        } else {
                            val sup1 = if (iu1 >= UQ * UMAX) 1f else SUP1[iu1]
                            val sup2 = if (iu2 >= UQ * UMAX) 1f else SUP2[iu2]
                            val tex1 = if (ir1 >= UQ * UMAX) 1f else TEX[ir1]
                            val tex2 = if (ir2 >= UQ * UMAX) 1f else TEX[ir2]
                            g1 = max(sup1, K1 * tex1)
                            g2 = max(sup2, K2 * tex2)
                            bump1 = (if (ib1 >= BQ * BMAX) 0f else BUMP[ib1]) * (if (ir1 >= UQ * UMAX) 1f else BUMPR[ir1])
                            bump2 = (if (ib2 >= BQ * BMAX) 0f else BUMP[ib2]) * (if (ir2 >= UQ * UMAX) 1f else BUMPR[ir2])
                        }
                        var yn = c2 + w1 * g1 * (1f + boost1 * bump1) + w2 * g2 * (1f + boost2 * bump2)
                        // chặn quầng: không vượt min/max 5x5 của ảnh gốc (+ dung sai)
                        val mn = min(min(min(mnA[ra + x], mnA[rb + x]), min(mnA[i], mnA[rd + x])), mnA[re + x])
                        val mx = max(max(max(mxA[ra + x], mxA[rb + x]), max(mxA[i], mxA[rd + x])), mxA[re + x])
                        if (yn < mn - tol) yn = mn - tol else if (yn > mx + tol) yn = mx + tol
                        // màu: phần đã khử nhiễu ở độ phân giải thấp + chi tiết màu mịn đủ lớn so với nhiễu
                        val p = pixA[i]
                        val cb = (p and 255) - yv
                        val cr = ((p shr 16) and 255) - yv
                        val xa = xi0[x]
                        val xb = xi1[x]
                        val wx = xw[x]
                        val ocb = bil(cbl, lo0, lo1, xa, xb, wx, wy)
                        val ocr = bil(crl, lo0, lo1, xa, xb, wx, wy)
                        val dcbv = bil(dcb, lo0, lo1, xa, xb, wx, wy)
                        val dcrv = bil(dcr, lo0, lo1, xa, xb, wx, wy)
                        val rbv = cb - ocb
                        val rrv = cr - ocr
                        val jb = (abs(rbv) * iTcb).toInt()
                        val jr = (abs(rrv) * iTcr).toInt()
                        val kb = if (jb >= UQ * 3) 1f else CKEEP[jb]
                        val kr = if (jr >= UQ * 3) 1f else CKEEP[jr]
                        val cbn = (cb + dcbv - rbv * (1f - kb)) * 1.02f
                        val crn = (cr + dcrv - rrv * (1f - kr)) * 1.02f
                        var rr = yn + crn
                        var bb = yn + cbn
                        rr = if (rr < 0f) 0f else if (rr > 255f) 255f else rr
                        bb = if (bb < 0f) 0f else if (bb > 255f) 255f else bb
                        var gg = (yn * 1000f - 299f * rr - 114f * bb) * (1f / 587f)
                        gg = if (gg < 0f) 0f else if (gg > 255f) 255f else gg
                        res[(y - y0) * w + x] = (0xFF shl 24) or ((rr + 0.5f).toInt() shl 16) or ((gg + 0.5f).toInt() shl 8) or (bb + 0.5f).toInt()
                    }
                }
                synchronized(out) { out.setPixels(res, 0, w, 0, y0, w, y1 - y0) }
            }
        }
        return out
    }
}
