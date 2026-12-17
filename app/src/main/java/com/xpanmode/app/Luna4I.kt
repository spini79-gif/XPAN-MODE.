package com.xpanmode.app

import android.graphics.Bitmap
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * LUNA.4I — Bộ xử lí nhiếp ảnh điện toán cho chế độ ảnh thường (beta 9):
 *
 * 1) Hoàn thiện sau ghép đa khung 1× (`finishMerged1x`) cho RAW 1× HDR+ và Burst:
 *    - Khử sạch nhiễu hạt vùng phẳng (cả vùng tối lẫn trung tính/tường trắng) bằng Starlet 2 tầng theo ngưỡng MAD thực,
 *      nhưng bảo toàn 100% chi tiết thật nhờ cổng năng lượng cục bộ 5×5 (`tex1/tex2`) -> không bệt tranh sơn dầu.
 *    - Bỏ qua bước lọc màu full-res trùng lặp (vì `mergeCompacts1x` đã khử nhiễu màu sạch ở lưới 1/2) -> nhanh hơn ~0,8s.
 *    - Làm nét sắc cạnh 1px (`blur3` unsharp) có cổng liên kết 8 lân cận chống đốm + chặn quầng 3×3 (±1,5).
 *
 * 2) Hoàn thiện Camera2 Extensions (`finishExt`) khi ISO >= 250:
 *    - Khử nhiễu độ sáng + màu thông minh ở vùng phẳng/tối mà giữ nguyên nét cạnh thật từ ISP hãng.
 *
 * 3) Dự phòng 1 khung (`processBright`) & làm sáng đêm (`brightenDark`).
 */
object Luna4I {
    private const val HALO = 8
    private const val HB = 512

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        var t = (x - e0) / (e1 - e0)
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        return t * t * (3f - 2f * t)
    }

    /** Nhân Gauss hẹp 3×3 tách hai chiều [1 2 1]/4 (σ ≈ 0,71 px — đúng tỷ lệ sắc cạnh 1 điểm ảnh). */
    private fun blur3H(src: FloatArray, dst: FloatArray, w: Int, nr: Int) {
        for (r in 0 until nr) {
            val base = r * w
            dst[base] = (3f * src[base] + src[base + 1]) * 0.25f
            for (x in 1 until w - 1) {
                val i = base + x
                dst[i] = (src[i - 1] + 2f * src[i] + src[i + 1]) * 0.25f
            }
            if (w > 1) {
                val last = base + w - 1
                dst[last] = (src[last - 1] + 3f * src[last]) * 0.25f
            }
        }
    }

    private fun blur3V(src: FloatArray, dst: FloatArray, w: Int, nr: Int) {
        for (r in 0 until nr) {
            val ru = max(0, r - 1) * w
            val rc = r * w
            val rd = min(nr - 1, r + 1) * w
            for (x in 0 until w) {
                dst[rc + x] = (src[ru + x] + 2f * src[rc + x] + src[rd + x]) * 0.25f
            }
        }
    }

    /** Lọc à trous 5 điểm [1 4 6 4 1]/16 giãn s. */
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

    private fun addHist(hist: IntArray, v: Float) {
        val b = (abs(v) * 16f).toInt()
        hist[if (b >= HB) HB - 1 else b]++
    }

    private fun madFromHist(hist: IntArray, total: Long): Float {
        if (total <= 0L) return 0f
        val half = total / 2L
        var acc = 0L
        for (i in 0 until HB) {
            acc += hist[i]
            if (acc > half) return ((i + 0.5f) / 16f) / 0.6745f
        }
        return 31f / 0.6745f
    }

    /** Xây dựng bản đồ chiếu sáng 1/8 độ phân giải, lọc song phương tách hai chiều (2 lượt) để giữ cạnh đèn/trời không tạo quầng. */
    private fun buildIllumMap(allSrcPx: IntArray, w: Int, h: Int, ds: Int, sr: Float): Triple<FloatArray, Int, Int> {
        val lw = max(4, w / ds)
        val lh = max(4, h / ds)
        val lo = FloatArray(lw * lh)
        val inv = 1f / (ds * ds)
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
        IntStream.range(0, cores).parallel().forEach { tid ->
            val ly0 = (lh * tid) / cores
            val ly1 = (lh * (tid + 1)) / cores
            for (ly in ly0 until ly1) {
                val py0 = ly * ds
                for (lx in 0 until lw) {
                    val px0 = lx * ds
                    var sum = 0f
                    for (dy in 0 until ds) {
                        val ro = (py0 + dy) * w + px0
                        for (dx in 0 until ds) {
                            val p = allSrcPx[ro + dx]
                            sum += (299 * ((p shr 16) and 255) + 587 * ((p shr 8) and 255) + 114 * (p and 255)) * 0.001f
                        }
                    }
                    lo[ly * lw + lx] = sum * inv
                }
            }
        }
        val R = 3
        val sp = FloatArray(2 * R + 1) { exp((-(it - R) * (it - R)) / (2.0 * 2.2 * 2.2)).toFloat() }
        val inv2Sr2 = 1f / (2f * sr * sr)
        var cur = lo
        val tmp = FloatArray(lw * lh)
        var nxt = FloatArray(lw * lh)
        for (pass in 0 until 2) {
            for (y in 0 until lh) {
                val ro = y * lw
                for (x in 0 until lw) {
                    val vc = cur[ro + x]
                    var s = 0f; var ws = 0f
                    for (d in -R..R) {
                        val xx = (x + d).coerceIn(0, lw - 1)
                        val vv = cur[ro + xx]
                        val df = vv - vc
                        val wt = sp[d + R] * exp((-df * df * inv2Sr2).toDouble()).toFloat()
                        s += vv * wt; ws += wt
                    }
                    tmp[ro + x] = if (ws > 1e-5f) s / ws else vc
                }
            }
            for (y in 0 until lh) {
                val ro = y * lw
                for (x in 0 until lw) {
                    val vc = tmp[ro + x]
                    var s = 0f; var ws = 0f
                    for (d in -R..R) {
                        val yy = (y + d).coerceIn(0, lh - 1)
                        val vv = tmp[yy * lw + x]
                        val df = vv - vc
                        val wt = sp[d + R] * exp((-df * df * inv2Sr2).toDouble()).toFloat()
                        s += vv * wt; ws += wt
                    }
                    nxt[ro + x] = if (ws > 1e-5f) s / ws else vc
                }
            }
            val sw = cur; cur = nxt; nxt = sw
        }
        return Triple(cur, lw, lh)
    }

    private fun bilatSample(a: FloatArray, lo0: Int, lo1: Int, xa: Int, xb: Int, wx: Float, wy: Float): Float {
        val top = a[lo0 + xa] + (a[lo0 + xb] - a[lo0 + xa]) * wx
        val bot = a[lo1 + xa] + (a[lo1 + xb] - a[lo1 + xa]) * wx
        return top + (bot - top) * wy
    }

    /** Đo phân vị độ sáng [p5, p25, p50, p95] từ bản đồ thu nhỏ 1/ds. */
    private fun lumaPercentiles(lo: FloatArray): FloatArray {
        val hist = IntArray(256)
        for (v in lo) hist[v.toInt().coerceIn(0, 255)]++
        val tot = max(1, lo.size)
        fun pct(p: Float): Float {
            val tgt = (tot * p).toInt()
            var acc = 0
            for (i in 0 until 256) {
                acc += hist[i]
                if (acc >= tgt) return i.toFloat()
            }
            return 255f
        }
        return floatArrayOf(pct(0.05f), pct(0.25f), pct(0.50f), pct(0.95f))
    }

    // Bảng trọng số lọc màu vùng tối / phẳng (5×5 song phương tách hai chiều, bán kính 2)
    private val CH_SP = floatArrayOf(0.223f, 0.726f, 1.0f, 0.726f, 0.223f)
    private val CH_RW = FloatArray(256) { exp(-(it * it) / (2.0 * 16.0 * 16.0)).toFloat() }

    /**
     * Thuật toán cho ảnh 1 khung Đủ Sáng / Sáng vừa.
     */
    fun processBright(src: Bitmap, indoor: Boolean, iso: Int = 100, filterSharp: Float = 0f, aiMode: Int = LunaAi.MODE_NONE, aiAmt: Float = 1f): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 48 || h < 48) return null
        val isoT = ((iso - 80f) / 800f).coerceIn(0f, 1.0f)
        val strBase = (if (indoor) 0.66f else 0.52f) + 0.28f * isoT
        val f1Hi = (if (indoor) 0.72f else 0.80f) - 0.18f * isoT
        val f2Hi = (if (indoor) 0.82f else 0.88f) - 0.16f * isoT
        val sharpBase = (if (indoor) 0.65f else 0.70f) * (1f - 0.15f * isoT) + filterSharp * 0.45f
        return try {
            runStarletCore(
                src, w, h, iso,
                strBase = strBase,
                f1Hi = f1Hi, f1Dark = 0.28f,
                f2Hi = f2Hi, f2Dark = 0.40f,
                sharpBase = sharpBase,
                skipChroma = false,
                chromaMid = if (indoor || iso >= 150) (0.35f + 0.35f * isoT).coerceAtMost(0.75f) else 0f,
                aiMode = aiMode,
                aiAmt = aiAmt
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Hoàn thiện ảnh 1× SAU khi ghép đa khung (RAW 1× HDR+ hoặc Burst tắt ANR):
     * - Hạ sàn nhiễu vùng phẳng (cả tường sáng/bàn trắng lẫn vùng tối) để triệt tiêu hạt nhiễu rõ rệt,
     *   nhưng giữ nguyên 100% chi tiết thật tại nơi có năng lượng họa tiết/cạnh (`tex1/tex2`).
     * - Bỏ qua bước lọc màu full-res vì `mergeCompacts1x` đã khử nhiễu màu song phương ở lưới 1/2 (nhanh hơn ~0,8s).
     */
    fun finishMerged1x(src: Bitmap, iso: Int, isRaw: Boolean, filterSharp: Float = 0f, aiMode: Int = LunaAi.MODE_NONE, aiAmt: Float = 1f): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 48 || h < 48) return null
        val isoT = ((iso - 100f) / 1100f).coerceIn(0f, 1.0f)
        val strBase = (if (isRaw) 0.68f else 0.62f) + 0.38f * isoT
        val f1Hi = (0.76f - 0.22f * isoT).coerceIn(0.46f, 0.78f)
        val f2Hi = (0.86f - 0.18f * isoT).coerceIn(0.60f, 0.88f)
        val sharpBase = (if (isRaw) 0.78f else 0.68f) * (1f - 0.15f * isoT) + filterSharp * 0.45f
        return try {
            runStarletCore(
                src, w, h, iso,
                strBase = strBase,
                f1Hi = f1Hi, f1Dark = 0.28f,
                f2Hi = f2Hi, f2Dark = 0.40f,
                sharpBase = sharpBase,
                skipChroma = true,
                chromaMid = 0f,
                aiMode = aiMode,
                aiAmt = aiAmt
            )
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Hoàn thiện ảnh Camera2 Extensions (Phương án 1) khi thiếu sáng / trong nhà (ISO >= 250):
     * Khử nhiễu vùng phẳng/tối sạch sẽ mà không làm mềm chi tiết thật hay đẩy viền gắt chồng lên ISP máy.
     */
    fun finishExt(src: Bitmap, iso: Int, filterSharp: Float = 0f, aiMode: Int = LunaAi.MODE_NONE, aiAmt: Float = 1f): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 48 || h < 48) return null
        val isoT = ((iso - 200f) / 1000f).coerceIn(0f, 1.0f)
        val strBase = 0.56f + 0.32f * isoT
        val f1Hi = (0.74f - 0.20f * isoT).coerceIn(0.46f, 0.76f)
        val f2Hi = (0.84f - 0.16f * isoT).coerceIn(0.60f, 0.86f)
        val sharpBase = (0.42f * (1f - 0.18f * isoT)) + filterSharp * 0.45f
        return try {
            runStarletCore(
                src, w, h, iso,
                strBase = strBase,
                f1Hi = f1Hi, f1Dark = 0.28f,
                f2Hi = f2Hi, f2Dark = 0.40f,
                sharpBase = sharpBase,
                skipChroma = false,
                chromaMid = (0.38f + 0.35f * isoT).coerceAtMost(0.78f),
                aiMode = aiMode,
                aiAmt = aiAmt
            )
        } catch (_: Throwable) {
            null
        }
    }

    private fun runStarletCore(
        src: Bitmap,
        w: Int,
        h: Int,
        iso: Int,
        strBase: Float,
        f1Hi: Float,
        f1Dark: Float,
        f2Hi: Float,
        f2Dark: Float,
        sharpBase: Float,
        skipChroma: Boolean,
        chromaMid: Float,
        aiMode: Int = LunaAi.MODE_NONE,
        aiAmt: Float = 1f
    ): Bitmap {
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
        val sH = max(64, min(128, 480_000 / w))
        val nStrips = (h + sH - 1) / sH
        val allSrcPx = IntArray(w * h)
        src.getPixels(allSrcPx, 0, w, 0, 0, w, h)

        // 1) Đo nhanh độ lệch chuẩn nhiễu thực (MAD) + thông số màu cảnh trên 6 dải mẫu (0 ms khóa)
        val h1 = IntArray(HB)
        val h2 = IntArray(HB)
        var n1 = 0L
        var n2 = 0L
        run {
            val kSamples = min(6, nStrips)
            val rowsS = 32
            val ysS = FloatArray(w * rowsS)
            val tS = FloatArray(w * rowsS)
            val a1S = FloatArray(w * rowsS)
            val a2S = FloatArray(w * rowsS)
            for (k in 0 until kSamples) {
                val si = ((nStrips.toLong() * (2 * k + 1)) / (2 * kSamples)).toInt()
                val y0 = (si * sH).coerceIn(0, max(0, h - rowsS))
                val nr = min(rowsS, h - y0)
                val srcOff = y0 * w
                val nPix = nr * w
                for (i in 0 until nPix) {
                    val p = allSrcPx[srcOff + i]
                    val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                    ysS[i] = (299 * r + 587 * g + 114 * b) * 0.001f
                }
                atrousH(ysS, tS, w, nr, 1); atrousV(tS, a1S, w, nr, 1)
                atrousH(a1S, tS, w, nr, 2); atrousV(tS, a2S, w, nr, 2)
                for (r in 6 until nr - 6 step 2) {
                    val ro = r * w
                    var x = 4
                    while (x < w - 4) {
                        addHist(h1, ysS[ro + x] - a1S[ro + x]); n1++
                        addHist(h2, a1S[ro + x] - a2S[ro + x]); n2++
                        x += 2
                    }
                }
            }
        }
        val isoBump = ((iso - 100f) / 600f).coerceIn(0f, 1.5f)
        val s1g = madFromHist(h1, n1).coerceIn(0.75f, 3.2f + 1.4f * isoBump)
        val s2g = madFromHist(h2, n2).coerceIn(0.45f, 2.2f + 1.0f * isoBump)

        // Bảng tra theo độ sáng 0..255
        val invT1Tab = FloatArray(256)
        val invT2Tab = FloatArray(256)
        val f1Tab = FloatArray(256)
        val f2Tab = FloatArray(256)
        val hpThrTab = FloatArray(256)
        val shAttTab = FloatArray(256)
        val chBlendTab = FloatArray(256)
        val f1Drop = (f1Hi - f1Dark).coerceAtLeast(0f)
        val f2Drop = (f2Hi - f2Dark).coerceAtLeast(0f)
        for (c in 0 until 256) {
            val cf = c.toFloat()
            val dk = 1f - ss(20f, 120f, cf)
            val fy = 0.85f + 0.95f * dk
            invT1Tab[c] = 1f / max(s1g * strBase * fy, 0.50f)
            invT2Tab[c] = 1f / max(s2g * strBase * fy, 0.35f)
            f1Tab[c] = f1Hi - f1Drop * dk
            f2Tab[c] = f2Hi - f2Drop * dk
            // Ngưỡng làm nét cao hơn nền nhiễu đo được -> tuyệt đối không khuếch đại hạt nhiễu còn sót
            hpThrTab[c] = max(s1g * (1.20f + 1.30f * dk), 1.05f)
            shAttTab[c] = 0.14f + 0.86f * ss(32f, 92f, cf)
            chBlendTab[c] = if (skipChroma) 0f else max(dk * 0.92f, chromaMid)
        }

        val amt = aiAmt.coerceIn(0f, 1.5f)
        val doAi = aiMode != LunaAi.MODE_NONE && amt > 0.001f
        val doBlend = abs(amt - 1f) > 0.01f
        val lut3d: FloatArray? = if (doAi) {
            val stats = LunaAi.analyzeScene(allSrcPx, w, h, iso)
            LunaAi.buildAdaptiveLut3D(aiMode, stats)
        } else null
        val lutStrideR = 17 * 17 * 3
        val lutStrideG = 17 * 3
        val useVig = doAi && aiMode == LunaAi.MODE_CINEMA
        val vigStr = amt.coerceAtMost(1.1f)
        val vigX = if (useVig) LunaAi.buildVignetteAxis(w) else null
        val vigY = if (useVig) LunaAi.buildVignetteAxis(h) else null

        val allOutPx = IntArray(w * h)
        val nextStrip = AtomicInteger(0)
        val maxRows = sH + 2 * HALO

        IntStream.range(0, cores).parallel().forEach { _ ->
            val cap = maxRows * w
            val ys = FloatArray(cap)
            val yi = IntArray(cap)
            val tmp = FloatArray(cap)
            val a1 = FloatArray(cap)
            val a2 = FloatArray(cap)
            val e1h = FloatArray(cap)
            val e2h = FloatArray(cap)
            val yDn = FloatArray(cap)
            val hp = FloatArray(cap)
            val ahp = FloatArray(cap)
            val cb = FloatArray(cap)
            val cr = FloatArray(cap)
            val tCb = if (skipChroma) FloatArray(0) else FloatArray(cap)
            val tCr = if (skipChroma) FloatArray(0) else FloatArray(cap)
            val sq = FloatArray(w)
            while (true) {
                val si = nextStrip.getAndIncrement()
                if (si >= nStrips) break
                val y0 = si * sH
                val y1 = min(h, y0 + sH)
                val ya = max(0, y0 - HALO)
                val yb = min(h, y1 + HALO)
                val nr = yb - ya
                val nPix = nr * w
                val srcBase = ya * w

                for (i in 0 until nPix) {
                    val p = allSrcPx[srcBase + i]
                    val r0 = (p shr 16) and 255
                    val g0 = (p shr 8) and 255
                    val b0 = p and 255
                    val yv = (299 * r0 + 587 * g0 + 114 * b0) * 0.001f
                    ys[i] = yv
                    yi[i] = yv.toInt().coerceIn(0, 255)
                    cb[i] = b0 - yv
                    cr[i] = r0 - yv
                }

                // --- Bước 1A: Starlet 2 tầng (s=1, s=2) & năng lượng cục bộ 5×5 ---
                atrousH(ys, tmp, w, nr, 1); atrousV(tmp, a1, w, nr, 1)
                atrousH(a1, tmp, w, nr, 2); atrousV(tmp, a2, w, nr, 2)

                for (r in 0 until nr) {
                    val base = r * w
                    for (x in 0 until w) {
                        val d1 = ys[base + x] - a1[base + x]
                        sq[x] = d1 * d1
                    }
                    for (x in 0 until w) {
                        e1h[base + x] = if (x >= 2 && x < w - 2) {
                            sq[x - 2] + sq[x - 1] + sq[x] + sq[x + 1] + sq[x + 2]
                        } else {
                            var s = 0f
                            for (d in -2..2) s += sq[(x + d).coerceIn(0, w - 1)]
                            s
                        }
                    }
                    for (x in 0 until w) {
                        val d2 = a1[base + x] - a2[base + x]
                        sq[x] = d2 * d2
                    }
                    for (x in 0 until w) {
                        e2h[base + x] = if (x >= 2 && x < w - 2) {
                            sq[x - 2] + sq[x - 1] + sq[x] + sq[x + 1] + sq[x + 2]
                        } else {
                            var s = 0f
                            for (d in -2..2) s += sq[(x + d).coerceIn(0, w - 1)]
                            s
                        }
                    }
                }

                // Tái tạo độ sáng: vùng phẳng nén hạt sạch sẽ, vùng có họa tiết/cạnh thật giữ 100%
                for (r in 0 until nr) {
                    val ra = max(0, r - 2) * w
                    val rb = max(0, r - 1) * w
                    val rc = r * w
                    val rd = min(nr - 1, r + 1) * w
                    val re = min(nr - 1, r + 2) * w
                    for (x in 0 until w) {
                        val i = rc + x
                        val c2 = a2[i]
                        val ci = c2.toInt().coerceIn(0, 255)
                        val iT1 = invT1Tab[ci]
                        val iT2 = invT2Tab[ci]
                        val w1 = ys[i] - a1[i]
                        val w2 = a1[i] - c2
                        val e1 = (e1h[ra + x] + e1h[rb + x] + e1h[i] + e1h[rd + x] + e1h[re + x]) * (1f / 25f)
                        val e2 = (e2h[ra + x] + e2h[rb + x] + e2h[i] + e2h[rd + x] + e2h[re + x]) * (1f / 25f)
                        val u1 = abs(w1) * iT1
                        val r1 = sqrt(e1) * iT1
                        val u2 = abs(w2) * iT2
                        val r2 = sqrt(e2) * iT2
                        val f1 = f1Tab[ci]
                        val f2 = f2Tab[ci]
                        val sup1 = f1 + (1f - f1) * ss(1.05f, 2.55f, u1)
                        val sup2 = f2 + (1f - f2) * ss(1.05f, 2.55f, u2)
                        val tex1 = ss(1.08f, 2.25f, r1)
                        val tex2 = ss(1.10f, 2.30f, r2)
                        val g1 = max(sup1, tex1)
                        val g2 = max(sup2, tex2)
                        yDn[i] = (c2 + w1 * g1 + w2 * g2).coerceIn(0f, 255f)
                    }
                }

                // --- Bước 1B: Khử nhiễu màu ngang 5 điểm (chỉ chạy khi chưa khử màu ở mergeCompacts1x) ---
                if (!skipChroma) {
                    for (r in 0 until nr) {
                        val ro = r * w
                        for (x in 0 until w) {
                            val gc = yi[ro + x]
                            if (chBlendTab[gc] <= 0.01f) {
                                tCb[ro + x] = cb[ro + x]
                                tCr[ro + x] = cr[ro + x]
                                continue
                            }
                            var sb = 0f; var sr = 0f; var sw = 0f
                            for (d in -2..2) {
                                val xx = (x + d).coerceIn(0, w - 1)
                                val wg = CH_SP[d + 2] * CH_RW[abs(yi[ro + xx] - gc)]
                                sb += cb[ro + xx] * wg
                                sr += cr[ro + xx] * wg
                                sw += wg
                            }
                            tCb[ro + x] = sb / sw
                            tCr[ro + x] = sr / sw
                        }
                    }
                }

                // --- Bước 2: Làm nét sắc cạnh 1px (blur3 unsharp) + cổng liên kết 8 lân cận chống đốm + chặn quầng 3×3 ---
                blur3H(yDn, tmp, w, nr)
                blur3V(tmp, a1, w, nr)
                for (i in 0 until nPix) {
                    val d = yDn[i] - a1[i]
                    hp[i] = d
                    ahp[i] = abs(d)
                }

                for (y in y0 until y1) {
                    val r0 = y - ya
                    val ru = max(0, r0 - 1) * w
                    val rc = r0 * w
                    val rd = min(nr - 1, r0 + 1) * w
                    val outRow = y * w
                    val vy2 = if (vigY != null) vigY[y] else 0f
                    for (x in 0 until w) {
                        val i = rc + x
                        val yBase = yDn[i]
                        val hpv = hp[i]
                        val ah = ahp[i]
                        val c2i = a2[i].toInt().coerceIn(0, 255)
                        val thr = hpThrTab[c2i]
                        var yn = yBase
                        val xm = if (x > 0) x - 1 else 0
                        val xp = if (x + 1 < w) x + 1 else w - 1
                        var isSpike = false
                        // Dọn sạch đốm sáng trắng / điểm chết đơn lẻ (1px) trong vùng tối mà không làm mềm cạnh thật
                        if (yBase < 110f) {
                            val n0 = yDn[ru + xm]; val n1 = yDn[ru + x]; val n2 = yDn[ru + xp]
                            val n3 = yDn[rc + xm];                        val n5 = yDn[rc + xp]
                            val n6 = yDn[rd + xm]; val n7 = yDn[rd + x]; val n8 = yDn[rd + xp]
                            val mx8 = max(max(max(n0, n1), max(n2, n3)), max(max(n5, n6), max(n7, n8)))
                            val mn8 = min(min(min(n0, n1), min(n2, n3)), min(min(n5, n6), min(n7, n8)))
                            val spThr = 7f + 0.06f * yBase
                            if (yBase > mx8 + spThr) {
                                yn = mx8 + 1f
                                isSpike = true
                            } else if (yBase < mn8 - spThr - 2f) {
                                yn = mn8 - 1f
                                isSpike = true
                            }
                        }
                        if (!isSpike && ah > thr * 0.85f && sharpBase > 0.01f) {
                            val nbr = (
                                ahp[ru + xm] + ahp[ru + x] + ahp[ru + xp] +
                                ahp[rc + xm]               + ahp[rc + xp] +
                                ahp[rd + xm] + ahp[rd + x] + ahp[rd + xp]
                            ) * 0.125f
                            val denom = max(ah * 0.55f, 0.5f)
                            val coh = ss(0.42f, 1.18f, nbr / denom)
                            val gate = ss(thr * 0.9f, thr * 2.4f, ah) * coh
                            val taper = 1f - ss(12f, 30f, ah)
                            val gain = sharpBase * gate * taper * shAttTab[c2i]
                            if (gain > 0.001f) {
                                yn = yBase + hpv * gain
                                val v0 = yDn[ru + xm]; val v1 = yDn[ru + x]; val v2 = yDn[ru + xp]
                                val v3 = yDn[rc + xm]; val v4 = yBase;       val v5 = yDn[rc + xp]
                                val v6 = yDn[rd + xm]; val v7 = yDn[rd + x]; val v8 = yDn[rd + xp]
                                var mn = min(min(v0, v1), min(v2, v3))
                                mn = min(mn, min(min(v4, v5), min(min(v6, v7), v8)))
                                var mx = max(max(v0, v1), max(v2, v3))
                                mx = max(mx, max(max(v4, v5), max(max(v6, v7), v8)))
                                if (yn < mn - 1.5f) yn = mn - 1.5f else if (yn > mx + 1.5f) yn = mx + 1.5f
                            }
                        }
                        yn = yn.coerceIn(0f, 255f)

                        var cbn = cb[i]
                        var crn = cr[i]
                        if (!skipChroma) {
                            val gc = yi[i]
                            val chW = chBlendTab[gc]
                            if (chW > 0.01f) {
                                var sb = 0f; var sr = 0f; var sw = 0f
                                for (d in -2..2) {
                                    val rr = (r0 + d).coerceIn(0, nr - 1)
                                    val idx = rr * w + x
                                    val wg = CH_SP[d + 2] * CH_RW[abs(yi[idx] - gc)]
                                    sb += tCb[idx] * wg
                                    sr += tCr[idx] * wg
                                    sw += wg
                                }
                                cbn += (sb / sw - cbn) * chW
                                crn += (sr / sw - crn) * chW
                            }
                        }

                        var rr = yn + crn
                        var bb = yn + cbn
                        rr = if (rr < 0f) 0f else if (rr > 255f) 255f else rr
                        bb = if (bb < 0f) 0f else if (bb > 255f) 255f else bb
                        var gg = (yn * 1000f - 299f * rr - 114f * bb) * (1f / 587f)
                        gg = if (gg < 0f) 0f else if (gg > 255f) 255f else gg
                        if (lut3d != null) {
                            val rPre = rr; val gPre = gg; val bPre = bb
                            val fr = rr * (16f / 255f); val fg = gg * (16f / 255f); val fb = bb * (16f / 255f)
                            val r0 = fr.toInt().coerceIn(0, 15); val g0 = fg.toInt().coerceIn(0, 15); val b0 = fb.toInt().coerceIn(0, 15)
                            val dr = fr - r0; val dg = fg - g0; val db = fb - b0
                            val base0 = r0 * lutStrideR + g0 * lutStrideG + b0 * 3
                            val i000 = base0; val i001 = base0 + 3
                            val i010 = base0 + lutStrideG; val i011 = i010 + 3
                            val i100 = base0 + lutStrideR; val i101 = i100 + 3
                            val i110 = i100 + lutStrideG; val i111 = i110 + 3
                            val c00r = lut3d[i000] + (lut3d[i001] - lut3d[i000]) * db
                            val c01r = lut3d[i010] + (lut3d[i011] - lut3d[i010]) * db
                            val c10r = lut3d[i100] + (lut3d[i101] - lut3d[i100]) * db
                            val c11r = lut3d[i110] + (lut3d[i111] - lut3d[i110]) * db
                            rr = (c00r + (c01r - c00r) * dg) + ((c10r + (c11r - c10r) * dg) - (c00r + (c01r - c00r) * dg)) * dr
                            val c00g = lut3d[i000 + 1] + (lut3d[i001 + 1] - lut3d[i000 + 1]) * db
                            val c01g = lut3d[i010 + 1] + (lut3d[i011 + 1] - lut3d[i010 + 1]) * db
                            val c10g = lut3d[i100 + 1] + (lut3d[i101 + 1] - lut3d[i100 + 1]) * db
                            val c11g = lut3d[i110 + 1] + (lut3d[i111 + 1] - lut3d[i110 + 1]) * db
                            gg = (c00g + (c01g - c00g) * dg) + ((c10g + (c11g - c10g) * dg) - (c00g + (c01g - c00g) * dg)) * dr
                            val c00b = lut3d[i000 + 2] + (lut3d[i001 + 2] - lut3d[i000 + 2]) * db
                            val c01b = lut3d[i010 + 2] + (lut3d[i011 + 2] - lut3d[i010 + 2]) * db
                            val c10b = lut3d[i100 + 2] + (lut3d[i101 + 2] - lut3d[i100 + 2]) * db
                            val c11b = lut3d[i110 + 2] + (lut3d[i111 + 2] - lut3d[i110 + 2]) * db
                            bb = (c00b + (c01b - c00b) * dg) + ((c10b + (c11b - c10b) * dg) - (c00b + (c01b - c00b) * dg)) * dr
                            if (vigX != null) {
                                val vig = LunaAi.vignetteGain(vigX[x] + vy2, vigStr)
                                rr *= vig; gg *= vig; bb *= vig
                            }
                            if (doBlend) {
                                rr = rPre + (rr - rPre) * amt
                                gg = gPre + (gg - gPre) * amt
                                bb = bPre + (bb - bPre) * amt
                            }
                        }
                        allOutPx[outRow + x] = (0xFF shl 24) or ((rr + 0.5f).toInt().coerceIn(0, 255) shl 16) or ((gg + 0.5f).toInt().coerceIn(0, 255) shl 8) or (bb + 0.5f).toInt().coerceIn(0, 255)
                    }
                }
            }
        }
        val out = if (src.isMutable) src else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(allOutPx, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Thuật toán LÀM SÁNG + GIỮ CHI TIẾT cho môi trường Tối (TIER_DARK):
     * Chạy SAU bước khử nhiễu sạch để khi nâng sáng vùng tối không khuếch đại hạt nhiễu.
     */
    fun brightenDark(src: Bitmap): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 48 || h < 48) return null
        return try {
            runBrightenDark(src, w, h)
        } catch (_: Throwable) {
            null
        }
    }

    private fun runBrightenDark(src: Bitmap, w: Int, h: Int): Bitmap? {
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
        val allPx = IntArray(w * h)
        src.getPixels(allPx, 0, w, 0, 0, w, h)
        val ds = 8
        val (illum, lw, lh) = buildIllumMap(allPx, w, h, ds, sr = 28f)
        val pcts = lumaPercentiles(illum)
        val p50 = pcts[2]
        // Ảnh đã đủ sáng tự nhiên (p50 >= 48) -> bỏ qua hoàn toàn để giữ nền đen sâu & tiết kiệm ~1s
        if (p50 >= 48f) return null
        val need = ((58f - p50) / 42f).coerceIn(0.15f, 0.85f)

        val xi0 = IntArray(w); val xi1 = IntArray(w); val xw = FloatArray(w)
        for (x in 0 until w) {
            val fx = (x + 0.5f) / ds - 0.5f
            val i0 = Math.floor(fx.toDouble()).toInt()
            xw[x] = fx - i0
            xi0[x] = i0.coerceIn(0, lw - 1)
            xi1[x] = (i0 + 1).coerceIn(0, lw - 1)
        }
        val yi0 = IntArray(h); val yi1 = IntArray(h); val yw = FloatArray(h)
        for (y in 0 until h) {
            val fy = (y + 0.5f) / ds - 0.5f
            val i0 = Math.floor(fy.toDouble()).toInt()
            yw[y] = fy - i0
            yi0[y] = i0.coerceIn(0, lh - 1)
            yi1[y] = (i0 + 1).coerceIn(0, lh - 1)
        }

        IntStream.range(0, cores).parallel().forEach { tid ->
            val y0 = (h * tid) / cores
            val y1 = (h * (tid + 1)) / cores
            for (y in y0 until y1) {
                val lo0 = yi0[y] * lw
                val lo1 = yi1[y] * lw
                val wy = yw[y]
                val ro = y * w
                for (x in 0 until w) {
                    val p = allPx[ro + x]
                        val r0 = (p shr 16) and 255
                        val g0 = (p shr 8) and 255
                        val b0 = p and 255
                        val yv = 0.299f * r0 + 0.587f * g0 + 0.114f * b0
                        if (yv < 0.5f) continue

                        val ill = bilatSample(illum, lo0, lo1, xi0[x], xi1[x], xw[x], wy)
                        // Giữ đen sâu tự nhiên (blackAnchor 14..40) thay vì nâng thành xám đục
                        val blackAnchor = ss(14f, 40f, yv)
                        val localW = 1f - ss(24f, 170f, ill)
                        val globalW = 1f - ss(48f, 200f, yv)
                        val boost = need * (0.55f * localW + 0.22f * globalW) * blackAnchor
                        val yLifted = yv * (1f + boost)

                        val yOut = if (yLifted > 205f) {
                            val over = yLifted - 205f
                            (205f + 50f * (over / (over + 50f))).coerceAtMost(255f)
                        } else {
                            yLifted.coerceIn(0f, 255f)
                        }

                        val k = (yOut / yv).coerceAtMost(2.2f)
                        // Giữ nguyên độ bão hòa màu chân thực thay vì giảm bão hòa vùng tối
                        val sat = 1.00f - 0.16f * ss(205f, 250f, yOut)
                        val ks = k * sat
                        val rr = (yOut + (r0 - yv) * ks + 0.5f).toInt().coerceIn(0, 255)
                        val gg = (yOut + (g0 - yv) * ks + 0.5f).toInt().coerceIn(0, 255)
                        val bb = (yOut + (b0 - yv) * ks + 0.5f).toInt().coerceIn(0, 255)
                    allPx[ro + x] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(allPx, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Hậu kỳ siêu tốc cho chế độ Chụp nhanh (`fastMode`, ~35–45 ms trên 12,5 MP Snapdragon 8 Gen 3):
     * - Khử nhiễu màu song phương 1/4 độ phân giải (xóa sạch đốm màu vùng tối/phẳng, không lem cạnh).
     * - 1 lượt song song 8 nhân không khóa: dọn nhẹ nhiễu hạt vùng phẳng & tăng vi chi tiết 3×3 nhẹ có chặn quầng (±2).
     * - Ghi trực tiếp vào bitmap nếu mutable để không tốn RAM cấp phát thêm.
     */
    fun finishFast(src: Bitmap, iso: Int, filterSharp: Float = 0f): Bitmap? {
        val w = src.width
        val h = src.height
        if (w < 32 || h < 32) return null
        return try {
            val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
            val px = IntArray(w * h)
            src.getPixels(px, 0, w, 0, 0, w, h)

            val isoNorm = (ln(max(50f, iso.toFloat()) / 100f) / (ln(2f) * 6f)).coerceIn(0f, 1f)

            // 1. Khử nhiễu màu song phương 1/4 độ phân giải (~8 ms)
            val cw = max(8, w / 4)
            val ch = max(8, h / 4)
            val cY = FloatArray(cw * ch)
            val cCb = FloatArray(cw * ch)
            val cCr = FloatArray(cw * ch)
            val tCb = FloatArray(cw * ch)
            val tCr = FloatArray(cw * ch)
            val oCb = FloatArray(cw * ch)
            val oCr = FloatArray(cw * ch)

            for (y in 0 until ch) {
                val sRow = min(h - 1, y * 4) * w
                val ro = y * cw
                for (x in 0 until cw) {
                    val p = px[sRow + min(w - 1, x * 4)]
                    val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                    val yv = (299 * r + 587 * g + 114 * b) * 0.001f
                    cY[ro + x] = yv; cCb[ro + x] = b - yv; cCr[ro + x] = r - yv
                }
            }
            val cSig = 18f + 18f * isoNorm
            val cRw = FloatArray(256) { exp(-(it * it) / (2.0 * cSig * cSig)).toFloat() }
            val sp5 = floatArrayOf(0.45f, 0.85f, 1.0f, 0.85f, 0.45f)
            IntStream.range(0, cores).parallel().forEach { tid ->
                val y0 = (ch * tid) / cores
                val y1 = (ch * (tid + 1)) / cores
                for (y in y0 until y1) {
                    val ro = y * cw
                    for (x in 0 until cw) {
                        val gc = cY[ro + x]
                        var sb = 0f; var sr = 0f; var sw = 0f
                        for (d in -2..2) {
                            val xx = (x + d).coerceIn(0, cw - 1)
                            val ww = sp5[d + 2] * cRw[abs(cY[ro + xx] - gc).toInt().coerceIn(0, 255)]
                            sb += cCb[ro + xx] * ww; sr += cCr[ro + xx] * ww; sw += ww
                        }
                        val inv = 1f / sw
                        tCb[ro + x] = sb * inv; tCr[ro + x] = sr * inv
                    }
                }
            }
            IntStream.range(0, cores).parallel().forEach { tid ->
                val y0 = (ch * tid) / cores
                val y1 = (ch * (tid + 1)) / cores
                for (y in y0 until y1) {
                    val ro = y * cw
                    for (x in 0 until cw) {
                        val gc = cY[ro + x]
                        var sb = 0f; var sr = 0f; var sw = 0f
                        for (d in -2..2) {
                            val yy = (y + d).coerceIn(0, ch - 1)
                            val idx = yy * cw + x
                            val ww = sp5[d + 2] * cRw[abs(cY[idx] - gc).toInt().coerceIn(0, 255)]
                            sb += tCb[idx] * ww; sr += tCr[idx] * ww; sw += ww
                        }
                        val inv = 1f / sw
                        oCb[ro + x] = sb * inv; oCr[ro + x] = sr * inv
                    }
                }
            }

            // 2. Tách mảng luma nhẹ (1 byte/pixel dạng FloatArray hoặc đọc nhanh trực tiếp)
            val yPlane = FloatArray(w * h)
            IntStream.range(0, cores).parallel().forEach { tid ->
                val yStart = (h * tid) / cores
                val yEnd = (h * (tid + 1)) / cores
                for (y in yStart until yEnd) {
                    val ro = y * w
                    for (x in 0 until w) {
                        val p = px[ro + x]
                        yPlane[ro + x] = (299 * ((p shr 16) and 255) + 587 * ((p shr 8) and 255) + 114 * (p and 255)) * 0.001f
                    }
                }
            }

            // 3. 1 lượt song song 8 nhân không khóa: dọn nhẹ hạt tối + kéo vi chi tiết 3×3 chống quầng + trộn màu sạch
            val dnBase = 0.28f + 0.22f * isoNorm
            val sharpGain = (0.34f - 0.10f * isoNorm) + filterSharp * 0.35f
            val cMix = 0.78f + 0.14f * isoNorm
            val baseThr = 2.6f + 4.4f * isoNorm

            IntStream.range(0, cores).parallel().forEach { tid ->
                val yStart = (h * tid) / cores
                val yEnd = (h * (tid + 1)) / cores
                for (y in yStart until yEnd) {
                    val ru = max(0, y - 1) * w
                    val rc = y * w
                    val rd = min(h - 1, y + 1) * w
                    val cyRow = (y shr 2).coerceIn(0, ch - 1) * cw
                    for (x in 0 until w) {
                        val i = rc + x
                        val xm = if (x > 0) x - 1 else 0
                        val xp = if (x + 1 < w) x + 1 else w - 1

                        val yc = yPlane[i]
                        val v0 = yPlane[ru + xm]; val v1 = yPlane[ru + x]; val v2 = yPlane[ru + xp]
                        val v3 = yPlane[rc + xm];                          val v5 = yPlane[rc + xp]
                        val v6 = yPlane[rd + xm]; val v7 = yPlane[rd + x]; val v8 = yPlane[rd + xp]

                        val yAvg = (yc * 4f + (v1 + v3 + v5 + v7) * 2f + (v0 + v2 + v6 + v8)) * (1f / 16f)
                        val hp = yc - yAvg
                        val ah = abs(hp)
                        val dk = 1f - ss(24f, 110f, yc)
                        val thr = baseThr * (1f + 0.65f * dk)

                        var yn = yc
                        if (ah < thr) {
                            // Vùng phẳng / nhiễu hạt nhẹ -> làm dịu nhẹ không bệt
                            val wDn = dnBase * (1f - ah / thr) * (0.75f + 0.40f * dk)
                            yn = yc - hp * wDn
                        } else if (sharpGain > 0.01f) {
                            // Cạnh / chi tiết thật -> kéo nhẹ sắc nét có chặn quầng 3×3 (±2.0)
                            val grad = (abs(v1 - yc) + abs(v3 - yc) + abs(v5 - yc) + abs(v7 - yc)) * 0.25f
                            val edgeGate = ss(thr * 0.85f, thr * 2.1f, grad) * (1f - ss(22f, 44f, ah))
                            val shAtt = 0.25f + 0.75f * ss(28f, 88f, yc)
                            val g = sharpGain * edgeGate * shAtt
                            if (g > 0.005f) {
                                yn = yc + hp * g
                                var mn = min(min(v0, v1), min(v2, v3))
                                mn = min(mn, min(min(yc, v5), min(min(v6, v7), v8)))
                                var mx = max(max(v0, v1), max(v2, v3))
                                mx = max(mx, max(max(yc, v5), max(max(v6, v7), v8)))
                                if (yn < mn - 2.0f) yn = mn - 2.0f else if (yn > mx + 2.0f) yn = mx + 2.0f
                            }
                        }
                        yn = yn.coerceIn(0f, 255f)

                        val p = px[i]
                        val r0 = (p shr 16) and 255; val b0 = p and 255
                        val cIdx = cyRow + (x shr 2).coerceIn(0, cw - 1)
                        val cb = (b0 - yc) * (1f - cMix) + oCb[cIdx] * cMix
                        val cr = (r0 - yc) * (1f - cMix) + oCr[cIdx] * cMix

                        var rr = yn + cr
                        var bb = yn + cb
                        rr = if (rr < 0f) 0f else if (rr > 255f) 255f else rr
                        bb = if (bb < 0f) 0f else if (bb > 255f) 255f else bb
                        var gg = (yn * 1000f - 299f * rr - 114f * bb) * (1f / 587f)
                        gg = if (gg < 0f) 0f else if (gg > 255f) 255f else gg
                        px[i] = (0xFF shl 24) or ((rr + 0.5f).toInt() shl 16) or ((gg + 0.5f).toInt() shl 8) or (bb + 0.5f).toInt()
                    }
                }
            }

            if (src.isMutable && src.config == Bitmap.Config.ARGB_8888) {
                src.setPixels(px, 0, w, 0, 0, w, h)
                src
            } else {
                val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                out.setPixels(px, 0, w, 0, 0, w, h)
                out
            }
        } catch (_: Throwable) {
            null
        }
    }
}
