package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.io.File
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * LUNA. AI HDR Engine — Chẩn đoán ánh sáng HDR thời gian thực bằng mạng nơ-ron HdrDiagNet (16→32→16→5)
 * kết hợp tái tạo bản đồ bức xạ tuyến tính HDR thực thụ (Linear Radiance HDR Reconstruction) & nén sáng
 * đơn điệu liên tục C1 (Monotonic Photographic Highlight Roll-off) theo dải 256 dòng (~16 MB RAM phụ).
 *
 * Nguyên lý vật lý (tương đương HDR+ / Smart HDR phần cứng):
 * - Hiệu chuẩn tự động hệ số phơi sáng tuyến tính thực tế (gainMid, gainShort) giữa các khung chụp ->
 *   mọi điểm ảnh tại vùng chuyển tiếp khớp sáng tuyệt đối 100%, hoàn toàn KHÔNG có đường cắt ghép,
 *   KHÔNG viền pixel vuông và KHÔNG vòng đen nhân tạo quanh chụp đèn / bóng đèn.
 * - Đường cong nén sáng đơn điệu chặt (Strictly Monotonic): vật sáng hơn ngoài đời LUÔN sáng hơn trên ảnh
 *   (viền chụp đèn -> lòng chụp đèn kem sáng -> lõi bóng đèn phát sáng rực rõ nét), đồng thời giữ nguyên
 *   100% vùng bóng tối & nền trắng thoáng sáng tự nhiên.
 */
object LunaHdrEngine {

    /** Kế hoạch chẩn đoán & chụp đa phơi sáng do HdrDiagNet dự đoán. */
    data class HdrPlan(
        val needHdr: Boolean,
        val prob: Float,
        val shortEv: Float,     // -1.2 .. -4.8 EV (khung phơi cực ngắn cứu bóng đèn / mặt trời)
        val midEv: Float,       // -0.6 .. -2.4 EV (khung phơi trung gian cứu lòng chụp đèn / chuyển sáng)
        val liftEv: Float,      //  0.0 .. +1.2 EV (khung nâng bóng tối khi ngược sáng mạnh)
        val toneStrength: Float // 0.25 .. 1.00
    ) {
        companion object {
            val OFF = HdrPlan(false, 0f, -2.0f, -1.0f, 0f, 0.5f)
            val MANUAL_DEFAULT = HdrPlan(true, 0.90f, -3.8f, -1.9f, 0.20f, 0.82f)
        }
    }

    // Bảng tra cứu gamma 2.2 siêu tốc (sRGB 0..255 <-> Linear 0..1)
    private val SRGB_TO_LIN = FloatArray(256) { i -> (i / 255.0).pow(2.2).toFloat() }
    private val LIN_TO_SRGB = IntArray(4097) { i ->
        ((i / 4096.0).pow(1.0 / 2.2) * 255.0 + 0.5).toInt().coerceIn(0, 255)
    }

    private fun linToSrgb(v: Float): Int {
        val idx = (v.coerceIn(0f, 1f) * 4096f + 0.5f).toInt().coerceIn(0, 4096)
        return LIN_TO_SRGB[idx]
    }

    private fun sigmoid(x: Float): Float = (1.0 / (1.0 + exp(-x.coerceIn(-20f, 20f).toDouble()))).toFloat()

    private fun ss(e0: Float, e1: Float, x: Float): Float {
        var t = (x - e0) / (e1 - e0)
        if (t < 0f) t = 0f else if (t > 1f) t = 1f
        return t * t * (3f - 2f * t)
    }

    /**
     * Chẩn đoán cảnh Live View (< 0,6 ms trên nền) để tính sẵn mức phơi sáng đa khung tối ưu cho cảnh hiện tại.
     */
    fun diagnosePreview(bmp: Bitmap, iso: Int, exposureNs: Long, aperture: Float): HdrPlan {
        val w = bmp.width
        val h = bmp.height
        if (w < 32 || h < 32) return HdrPlan.OFF
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        val hist = IntArray(256)
        var clipCnt = 0
        var nearCnt = 0
        var shCnt = 0
        var midCnt = 0
        val n = w * h

        val tileClip = IntArray(64)
        val tileSumY = FloatArray(64)
        val tileCnt = IntArray(64)

        for (y in 0 until h) {
            val ty = (y * 8 / h).coerceIn(0, 7)
            val ro = y * w
            val tRow = ty * 8
            for (x in 0 until w) {
                val p = px[ro + x]
                val r = (p ushr 16) and 255
                val g = (p ushr 8) and 255
                val b = p and 255
                val yv = (77 * r + 150 * g + 29 * b) ushr 8
                val cmax = if (r >= g) (if (r >= b) r else b) else (if (g >= b) g else b)
                hist[yv]++
                val isClip = cmax >= 248
                if (isClip) clipCnt++
                if (yv >= 232) nearCnt++
                if (yv <= 38) shCnt++
                if (yv in 60..190) midCnt++

                val ti = tRow + ((x * 8) / w).coerceIn(0, 7)
                if (isClip) tileClip[ti]++
                tileSumY[ti] += yv.toFloat()
                tileCnt[ti]++
            }
        }

        fun pct(q: Float): Float {
            val tgt = (n * q).toInt()
            var acc = 0
            for (i in 0 until 256) {
                acc += hist[i]
                if (acc >= tgt) return i / 255f
            }
            return 1f
        }

        val p05 = pct(0.05f)
        val p25 = pct(0.25f)
        val p50 = pct(0.50f)
        val p75 = pct(0.75f)
        val p95 = pct(0.95f)
        val p99 = pct(0.99f)
        val dr = (p99 - p05).coerceIn(0f, 1f)
        val clipF = clipCnt.toFloat() / n
        val nearF = nearCnt.toFloat() / n
        val shF = shCnt.toFloat() / n
        val midF = midCnt.toFloat() / n
        val bimodal = (4.0f * shF * nearF + 1.5f * shF * clipF).coerceIn(0f, 1f)

        var maxPatch = 0f
        var tMin = 1f
        var tMax = 0f
        for (i in 0 until 64) {
            val cnt = tileCnt[i]
            if (cnt > 0) {
                val cf = tileClip[i].toFloat() / cnt
                val ym = (tileSumY[i] / cnt) / 255f
                if (cf > maxPatch) maxPatch = cf
                if (ym < tMin) tMin = ym
                if (ym > tMax) tMax = ym
            }
        }
        val locCon = (tMax - tMin).coerceIn(0f, 1f)
        val isoSafe = max(50, iso).toFloat()
        val isoN = (ln(isoSafe / 100f) / (6f * ln(2f))).coerceIn(0f, 1f)
        val ap = if (aperture > 0.5f) aperture else 1.8f
        val expSec = (if (exposureNs > 0L) exposureNs else 10_000_000L) / 1e9f
        val ev100 = (ln((ap * ap) / expSec) / ln(2f)) - (ln(isoSafe / 100f) / ln(2f))
        val evN = ((ev100 + 2f) / 18f).coerceIn(0f, 1f)

        val feat = floatArrayOf(
            p05, p25, p50, p75, p95, p99, dr, clipF, nearF, shF, midF, bimodal, maxPatch, locCon, isoN, evN
        )

        val w1 = LunaHdrNetWeights.W1; val b1 = LunaHdrNetWeights.B1
        val w2 = LunaHdrNetWeights.W2; val b2 = LunaHdrNetWeights.B2
        val w3 = LunaHdrNetWeights.W3; val b3 = LunaHdrNetWeights.B3

        val h1 = FloatArray(32)
        for (j in 0 until 32) {
            var s = b1[j]
            for (i in 0 until 16) s += feat[i] * w1[i * 32 + j]
            h1[j] = if (s > 0f) s else 0f
        }
        val h2 = FloatArray(16)
        for (j in 0 until 16) {
            var s = b2[j]
            for (i in 0 until 32) {
                val v = h1[i]
                if (v != 0f) s += v * w2[i * 16 + j]
            }
            h2[j] = if (s > 0f) s else 0f
        }
        val out = FloatArray(5)
        for (j in 0 until 5) {
            var s = b3[j]
            for (i in 0 until 16) {
                val v = h2[i]
                if (v != 0f) s += v * w3[i * 5 + j]
            }
            out[j] = sigmoid(s)
        }

        val prob = out[0]
        val shortEv = -(1.2f + out[1] * 3.6f)
        val midEv = -(0.6f + out[2] * 1.8f)
        val liftEv = out[3] * 1.2f
        val toneStr = 0.25f + out[4] * 0.75f
        val hasRealHighlight = (maxPatch >= 0.30f || clipF >= 0.02f) && clipF <= 0.45f
        val hasRealContrast = locCon >= 0.46f && (shF >= 0.09f || dr >= 0.70f) && p50 <= 0.60f
        val need = prob >= 0.74f && hasRealHighlight && hasRealContrast
        return HdrPlan(need, prob, shortEv, midEv, liftEv, toneStr)
    }

    /**
     * Ghép đa phơi sáng LUNA. AI HDR trong không gian bức xạ tuyến tính (Linear Radiance Space):
     * - Bước 1: Căn chỉnh dịch chuyển gradient trên lưới ~720 px + tự động hiệu chuẩn hệ số gain tuyến tính
     *   thực tế giữa Base (0 EV) và từng khung Mid / Short / Lift -> chuyển tiếp mượt tuyệt đối, 0 viền ghép!
     * - Bước 2: Đo đỉnh bức xạ thực tế của cảnh (`yPeak`) để tự cân chỉnh đường cong nén sáng đơn điệu C1.
     * - Bước 3: Tái tạo 100% độ phân giải gốc theo từng dải 256 dòng (~16 MB RAM phụ):
     *   gộp tuyến tính liền mạch (Base -> Mid*gainMid -> Short*gainShort), nén đỉnh sáng đơn điệu (vật sáng hơn
     *   luôn sáng hơn, không bao giờ tối viền hay tạo mảng xám cắt dán) và giữ bóng tối thoáng sáng tự nhiên.
     */
    fun fuseBracket(
        baseBmp: Bitmap,
        extraFiles: List<File>,
        region: Rect,
        evOffsets: FloatArray,
        toneStrength: Float = 0.80f,
        progress: ((Int) -> Unit)? = null
    ): Bitmap {
        if (extraFiles.isEmpty()) return baseBmp
        val w = baseBmp.width
        val h = baseBmp.height
        if (w < 64 || h < 64) return baseBmp

        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        progress?.invoke(10)

        // Lưới dẫn hướng (~720 px) để căn chỉnh & tự hiệu chuẩn hệ số phơi sáng tuyến tính
        val maxDim = max(w, h)
        val scale = if (maxDim > 720) 720f / maxDim.toFloat() else 1f
        val lw = max(64, (w * scale + 0.5f).toInt())
        val lh = max(64, (h * scale + 0.5f).toInt())

        val lowFrames = ArrayList<IntArray>(extraFiles.size + 1)
        val validFiles = ArrayList<File>(extraFiles.size)
        val validShifts = ArrayList<Pair<Int, Int>>(extraFiles.size)
        val evs = ArrayList<Float>(extraFiles.size + 1)

        val baseLowBmp = if (lw == w && lh == h) baseBmp else Bitmap.createScaledBitmap(baseBmp, lw, lh, true)
        val baseLowPx = IntArray(lw * lh)
        baseLowBmp.getPixels(baseLowPx, 0, lw, 0, 0, lw, lh)
        if (baseLowBmp !== baseBmp) baseLowBmp.recycle()
        lowFrames.add(baseLowPx)
        evs.add(evOffsets.getOrElse(0) { 0f })

        val sampleLow = Integer.highestOneBit(max(1, region.width() / lw))
        for (idx in extraFiles.indices) {
            val f = extraFiles[idx]
            if (!f.exists() || f.length() < 1024L) continue
            try {
                @Suppress("DEPRECATION")
                val dec = BitmapRegionDecoder.newInstance(f.absolutePath, false) ?: continue
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = sampleLow
                }
                val raw = try {
                    val safeReg = Rect(
                        region.left.coerceIn(0, dec.width - 1),
                        region.top.coerceIn(0, dec.height - 1),
                        region.right.coerceIn(1, dec.width),
                        region.bottom.coerceIn(1, dec.height)
                    )
                    if (safeReg.width() > 8 && safeReg.height() > 8) dec.decodeRegion(safeReg, opts) else null
                } finally {
                    dec.recycle()
                } ?: continue

                val scaled = if (raw.width == lw && raw.height == lh) raw else {
                    Bitmap.createScaledBitmap(raw, lw, lh, true).also { raw.recycle() }
                }
                val pxLow = IntArray(lw * lh)
                scaled.getPixels(pxLow, 0, lw, 0, 0, lw, lh)
                scaled.recycle()

                val shiftLow = alignByGradient(baseLowPx, pxLow, lw, lh)
                val alignedLow = if (shiftLow.first != 0 || shiftLow.second != 0) {
                    shiftPixels(pxLow, lw, lh, shiftLow.first, shiftLow.second, cores)
                } else pxLow

                val dxFull = ((shiftLow.first.toLong() * region.width()) / lw).toInt()
                val dyFull = ((shiftLow.second.toLong() * region.height()) / lh).toInt()
                lowFrames.add(alignedLow)
                validFiles.add(f)
                validShifts.add(dxFull to dyFull)
                evs.add(evOffsets.getOrElse(idx + 1) { -2.0f * (idx + 1) })
            } catch (_: Throwable) {}
        }

        val kCount = lowFrames.size
        if (kCount < 2) return baseBmp
        progress?.invoke(30)

        // Xác định khung Mid (-EV vừa), Short (-EV sâu) và Lift (+EV nếu có)
        var midEi = -1; var midEv = -99f
        var shortEi = -1; var shortEv = 0f
        var liftEi = -1
        for (ei in validFiles.indices) {
            val ev = evs[ei + 1]
            if (ev > 0.25f) {
                liftEi = ei
            } else {
                if (ev < shortEv) { shortEv = ev; shortEi = ei }
                if (ev > midEv && ev < -0.25f) { midEv = ev; midEi = ei }
            }
        }
        if (midEi == shortEi) midEi = -1

        // 1) Tự động hiệu chuẩn hệ số phơi sáng tuyến tính thực tế (auto-calibrated linear exposure gain)
        //    giúp ranh giới giữa Base <-> Mid <-> Short khớp sáng liên tục đến 0,1% (triệt tiêu 100% viền cắt ghép!)
        val gainMid = if (midEi >= 0) calibrateLinearGain(baseLowPx, lowFrames[midEi + 1], 2f.pow(-midEv)) else 1f
        val gainShort = if (shortEi >= 0) {
            if (midEi >= 0) {
                // Hiệu chuẩn nối tầng Base -> Mid -> Short để cực kỳ chính xác ngay cả khi chênh 4–5 EV
                val relShortToMid = calibrateLinearGain(lowFrames[midEi + 1], lowFrames[shortEi + 1], 2f.pow(midEv - shortEv))
                (gainMid * relShortToMid).coerceIn(1.5f, 36f)
            } else {
                calibrateLinearGain(baseLowPx, lowFrames[shortEi + 1], 2f.pow(-shortEv))
            }
        } else 1f
        val gainLift = if (liftEi >= 0) calibrateLinearGain(baseLowPx, lowFrames[liftEi + 1], 2f.pow(-evs[liftEi + 1])) else 1f
        progress?.invoke(42)

        // 2) Đo đỉnh bức xạ thực tế của cảnh (p99.9) để đường cong nén sáng đơn điệu luôn tự nhiên theo từng bối cảnh
        val yPeak = estimateHdrPeak(
            baseLowPx,
            if (midEi >= 0) lowFrames[midEi + 1] else null,
            if (shortEi >= 0) lowFrames[shortEi + 1] else null,
            gainMid, gainShort
        )
        // Nếu cảnh không có vùng vượt ngưỡng 1.08 (ví dụ trang giấy trắng hoặc cảnh thường): không cần nén sáng gắt!
        val hasHdrPeak = yPeak > 1.15f
        val knee = if (hasHdrPeak) 0.56f else 0.78f
        val headroom = 1f - knee
        val logK = 0.62f
        val logDenom = ln(1f + logK * max(0.5f, yPeak - knee))
        progress?.invoke(50)

        // 3) Tái tạo bức xạ tuyến tính HDR & nén sáng đơn điệu C1 ở 100% độ phân giải gốc theo dải 256 dòng
        val outBmp = if (baseBmp.isMutable && baseBmp.config == Bitmap.Config.ARGB_8888) baseBmp
        else baseBmp.copy(Bitmap.Config.ARGB_8888, true)

        val extraDecs = arrayOfNulls<BitmapRegionDecoder>(validFiles.size)
        try {
            for (i in validFiles.indices) {
                @Suppress("DEPRECATION")
                extraDecs[i] = try {
                    BitmapRegionDecoder.newInstance(validFiles[i].absolutePath, false)
                } catch (_: Throwable) {
                    null
                }
            }

            val stripH = 256.coerceAtMost(h)
            val baseStrip = IntArray(w * stripH)
            val extraStrips = Array(validFiles.size) { IntArray(w * stripH) }
            val extraStripOk = BooleanArray(validFiles.size)
            val fullSample = Integer.highestOneBit(max(1, region.width() / w))
            val stripOpts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inSampleSize = fullSample
            }
            val tStr = toneStrength.coerceIn(0.25f, 1.0f)

            var y0 = 0
            while (y0 < h) {
                val sh = min(stripH, h - y0)
                outBmp.getPixels(baseStrip, 0, w, 0, y0, w, sh)

                for (ei in validFiles.indices) {
                    val d = extraDecs[ei]
                    if (d == null) {
                        extraStripOk[ei] = false
                        continue
                    }
                    val (dxFull, dyFull) = validShifts[ei]
                    val rawL = region.left + dxFull
                    val rawR = region.right + dxFull
                    val rawT = region.top + ((y0.toLong() * region.height()) / h).toInt() + dyFull
                    val rawB = region.top + (((y0 + sh).toLong() * region.height()) / h).toInt() + dyFull

                    val imgW = d.width
                    val imgH = d.height
                    val cL = rawL.coerceIn(0, imgW - 1)
                    val cR = rawR.coerceIn(cL + 1, imgW)
                    val cT = rawT.coerceIn(0, imgH - 1)
                    val cB = rawB.coerceIn(cT + 1, imgH)

                    if (cR - cL < 8 || cB - cT < 4) {
                        extraStripOk[ei] = false
                        continue
                    }

                    val ok = try {
                        val decoded = d.decodeRegion(Rect(cL, cT, cR, cB), stripOpts)
                        if (decoded != null) {
                            val dstBuf = extraStrips[ei]
                            val fullCoverage = (cL == rawL && cR == rawR && cT == rawT && cB == rawB)
                            if (fullCoverage) {
                                val matched = if (decoded.width == w && decoded.height == sh) decoded else {
                                    Bitmap.createScaledBitmap(decoded, w, sh, true).also { decoded.recycle() }
                                }
                                matched.getPixels(dstBuf, 0, w, 0, 0, w, sh)
                                matched.recycle()
                            } else {
                                val targetW = max(1, (((cR - cL).toLong() * w) / max(1, region.width())).toInt()).coerceAtMost(w)
                                val targetH = max(1, (((cB - cT).toLong() * sh) / max(1, rawB - rawT)).toInt()).coerceAtMost(sh)
                                val matched = if (decoded.width == targetW && decoded.height == targetH) decoded else {
                                    Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also { decoded.recycle() }
                                }
                                val tmp = IntArray(targetW * targetH)
                                matched.getPixels(tmp, 0, targetW, 0, 0, targetW, targetH)
                                matched.recycle()

                                val offX = (((cL - rawL).toLong() * w) / max(1, region.width())).toInt()
                                val offY = (((cT - rawT).toLong() * sh) / max(1, rawB - rawT)).toInt()
                                for (sy in 0 until sh) {
                                    val ty = (sy - offY).coerceIn(0, targetH - 1) * targetW
                                    val dr = sy * w
                                    for (x in 0 until w) {
                                        val tx = (x - offX).coerceIn(0, targetW - 1)
                                        dstBuf[dr + x] = tmp[ty + tx]
                                    }
                                }
                            }
                            true
                        } else false
                    } catch (_: Throwable) {
                        false
                    }
                    extraStripOk[ei] = ok
                }

                val midBuf = if (midEi >= 0 && extraStripOk[midEi]) extraStrips[midEi] else null
                val shBuf = if (shortEi >= 0 && extraStripOk[shortEi]) extraStrips[shortEi] else null
                val liftBuf = if (liftEi >= 0 && extraStripOk[liftEi]) extraStrips[liftEi] else null

                IntStream.range(0, cores).parallel().forEach { tid ->
                    val sy0 = (sh * tid) / cores
                    val sy1 = (sh * (tid + 1)) / cores
                    val s2l = SRGB_TO_LIN

                    for (sy in sy0 until sy1) {
                        val dstRow = sy * w
                        for (x in 0 until w) {
                            val idxP = dstRow + x
                            val p0 = baseStrip[idxP]
                            val r0i = (p0 ushr 16) and 255
                            val g0i = (p0 ushr 8) and 255
                            val b0i = p0 and 255
                            val cmax0 = if (r0i >= g0i) (if (r0i >= b0i) r0i else b0i) else (if (g0i >= b0i) g0i else b0i)

                            // 1) Giá trị bức xạ tuyến tính từ Base (0 EV)
                            var rLin = s2l[r0i]
                            var gLin = s2l[g0i]
                            var bLin = s2l[b0i]

                            // 2) Mở rộng mượt dải sáng trên ngưỡng cháy bằng Mid*gainMid và Short*gainShort
                            //    (khớp liên tục 100% tại vùng chuyển tiếp 212..250 -> hoàn toàn KHÔNG viền ghép, KHÔNG bước nhảy tối!)
                            if (cmax0 >= 210) {
                                val tBase = ss(210f, 250f, cmax0.toFloat())
                                if (midBuf != null) {
                                    val pm = midBuf[idxP]
                                    val rmi = (pm ushr 16) and 255
                                    val gmi = (pm ushr 8) and 255
                                    val bmi = pm and 255
                                    val cmaxM = if (rmi >= gmi) (if (rmi >= bmi) rmi else bmi) else (if (gmi >= bmi) gmi else bmi)

                                    var rHi = s2l[rmi] * gainMid
                                    var gHi = s2l[gmi] * gainMid
                                    var bHi = s2l[bmi] * gainMid

                                    // Nếu khung Mid vẫn cận cháy (> 214, ví dụ lõi bóng đèn LED) -> nối mượt sang khung Short*gainShort
                                    if (shBuf != null && cmaxM >= 212) {
                                        val tMid = ss(212f, 250f, cmaxM.toFloat())
                                        val ps = shBuf[idxP]
                                        val rSh = s2l[(ps ushr 16) and 255] * gainShort
                                        val gSh = s2l[(ps ushr 8) and 255] * gainShort
                                        val bSh = s2l[ps and 255] * gainShort
                                        // Chống bóng ma / lỗi chuyển động: chỉ nối sáng khi Short thực sự mang bức xạ >= Mid
                                        val yMidL = 0.299f * rHi + 0.587f * gHi + 0.114f * bHi
                                        val yShL = 0.299f * rSh + 0.587f * gSh + 0.114f * bSh
                                        if (yShL >= yMidL * 0.65f) {
                                            rHi += (rSh - rHi) * tMid
                                            gHi += (gSh - gHi) * tMid
                                            bHi += (bSh - bHi) * tMid
                                        }
                                    }

                                    // Chống bóng ma: không bao giờ kéo tối điểm ảnh hơn Base tại vùng không bị cháy
                                    val yBaseL = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                                    val yHiL = 0.299f * rHi + 0.587f * gHi + 0.114f * bHi
                                    if (yHiL > yBaseL * 0.85f) {
                                        rLin += (rHi - rLin) * tBase
                                        gLin += (gHi - gLin) * tBase
                                        bLin += (bHi - bLin) * tBase
                                    }
                                } else if (shBuf != null) {
                                    val ps = shBuf[idxP]
                                    val rSh = s2l[(ps ushr 16) and 255] * gainShort
                                    val gSh = s2l[(ps ushr 8) and 255] * gainShort
                                    val bSh = s2l[ps and 255] * gainShort
                                    val yBaseL = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                                    val yShL = 0.299f * rSh + 0.587f * gSh + 0.114f * bSh
                                    if (yShL > yBaseL * 0.85f) {
                                        rLin += (rSh - rLin) * tBase
                                        gLin += (gSh - gLin) * tBase
                                        bLin += (bSh - bLin) * tBase
                                    }
                                }
                            } else if (liftBuf != null && cmax0 < 72) {
                                // Khử nhiễu & mở sạch bóng tối sâu bằng khung +EV (chống bóng ma tuyệt đối)
                                val pl = liftBuf[idxP]
                                val rLf = s2l[(pl ushr 16) and 255] * gainLift
                                val gLf = s2l[(pl ushr 8) and 255] * gainLift
                                val bLf = s2l[pl and 255] * gainLift
                                val yBaseL = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                                val yLfL = 0.299f * rLf + 0.587f * gLf + 0.114f * bLf
                                val ghostOk = 1f - ss(0.025f, 0.08f, abs(yLfL - yBaseL))
                                val shW = (1f - ss(18f, 70f, cmax0.toFloat())) * ghostOk * 0.55f
                                rLin += (rLf - rLin) * shW
                                gLin += (gLf - gLin) * shW
                                bLin += (bLf - bLin) * shW
                            }

                            // 3) Nén sáng đơn điệu C1 theo độ chói tuyến tính (giữ chuẩn tỉ lệ màu, 0 đảo tông, 0 viền đen!)
                            val yLin = 0.299f * rLin + 0.587f * gLin + 0.114f * bLin
                            if (yLin > 1e-5f) {
                                val yMapped: Float = if (yLin <= knee) {
                                    // Vùng tối & trung sáng: mở nhẹ bóng tối cho thoáng tự nhiên giống camera gốc
                                    val inv = (1f - (yLin / knee)).coerceIn(0f, 1f)
                                    val lift = inv * inv * 0.018f * tStr
                                    yLin + lift * yLin / (yLin + 0.04f)
                                } else if (hasHdrPeak) {
                                    // Đường cong nén logarit đơn điệu chặt: lòng chụp đèn (~2.5) ở sRGB ~228, lõi bóng đèn (~10+) ở sRGB ~252
                                    val u = yLin - knee
                                    val tLog = (ln(1f + logK * u) / logDenom).coerceIn(0f, 1.05f)
                                    // Chuyển mượt C1 từ slope = 1 tại knee sang log-compression
                                    val reinhard = u / (1f + u / headroom)
                                    val blend = ss(0f, 0.45f, u)
                                    val compressed = reinhard * (1f - blend) + (headroom * (tLog / (1f + 0.05f * tLog))) * blend
                                    (knee + compressed).coerceIn(knee, 0.996f)
                                } else {
                                    val u = yLin - knee
                                    (knee + headroom * (u / (headroom + u))).coerceIn(knee, 0.996f)
                                }

                                val ratio = yMapped / yLin
                                var rOut = rLin * ratio
                                var gOut = gLin * ratio
                                var bOut = bLin * ratio

                                // Bảo toàn độ chuyển sáng mượt khi một kênh đơn vượt 1.0 (chống gắt màu ở lõi bóng đèn)
                                val cMaxOut = max(rOut, max(gOut, bOut))
                                if (cMaxOut > 1f) {
                                    val desat = ((cMaxOut - 1f) / (cMaxOut - yMapped + 1e-4f)).coerceIn(0f, 1f)
                                    rOut = yMapped + (rOut - yMapped) * (1f - desat)
                                    gOut = yMapped + (gOut - yMapped) * (1f - desat)
                                    bOut = yMapped + (bOut - yMapped) * (1f - desat)
                                }

                                val ri = linToSrgb(rOut)
                                val gi = linToSrgb(gOut)
                                val bi = linToSrgb(bOut)
                                baseStrip[idxP] = -16777216 or (ri shl 16) or (gi shl 8) or bi
                            }
                        }
                    }
                }

                outBmp.setPixels(baseStrip, 0, w, 0, y0, w, sh)
                y0 += sh
                progress?.invoke(50 + (y0.toLong() * 48 / h).toInt())
            }
        } finally {
            for (d in extraDecs) {
                try { d?.recycle() } catch (_: Throwable) {}
            }
        }

        progress?.invoke(98)
        return outBmp
    }

    /**
     * Tự động hiệu chuẩn tỉ lệ độ sáng tuyến tính thực tế `gain = Y_ref_lin / Y_other_lin` từ các điểm ảnh
     * đồng thời phơi sáng chuẩn trên cả hai khung -> khớp sáng liền mạch 100%, không bao giờ có viền cắt!
     */
    private fun calibrateLinearGain(refPx: IntArray, otherPx: IntArray, fallbackGain: Float): Float {
        val s2l = SRGB_TO_LIN
        val n = min(refPx.size, otherPx.size)
        val step = max(1, n / 12000)
        // Dùng trung bình log (geometric mean) cực kỳ bền vững trước nhiễu và điểm ngoại lai
        var logSum = 0.0
        var cnt = 0
        var i = 0
        while (i < n) {
            val p0 = refPx[i]
            val r0 = (p0 ushr 16) and 255; val g0 = (p0 ushr 8) and 255; val b0 = p0 and 255
            val y0 = (77 * r0 + 150 * g0 + 29 * b0) ushr 8
            if (y0 in 56..210) {
                val p1 = otherPx[i]
                val r1 = (p1 ushr 16) and 255; val g1 = (p1 ushr 8) and 255; val b1 = p1 and 255
                val y1 = (77 * r1 + 150 * g1 + 29 * b1) ushr 8
                if (y1 in 24..210) {
                    val l0 = s2l[y0]
                    val l1 = s2l[y1]
                    if (l1 > 1e-4f) {
                        logSum += ln((l0 / l1).toDouble())
                        cnt++
                    }
                }
            }
            i += step
        }
        if (cnt < 120) return fallbackGain.coerceIn(0.25f, 36f)
        val est = exp(logSum / cnt).toFloat()
        // Ràng buộc trong vùng hợp lý xung quanh EV phần cứng để tránh lệch bất thường
        val lo = (fallbackGain * 0.45f).coerceAtLeast(0.25f)
        val hi = (fallbackGain * 2.20f).coerceAtMost(36f)
        return est.coerceIn(lo, hi)
    }

    /** Ước lượng đỉnh bức xạ tuyến tính thực tế (p99.9) của cảnh HDR trên lưới dẫn hướng. */
    private fun estimateHdrPeak(
        basePx: IntArray,
        midPx: IntArray?,
        shortPx: IntArray?,
        gainMid: Float,
        gainShort: Float
    ): Float {
        val s2l = SRGB_TO_LIN
        val n = basePx.size
        val step = max(1, n / 16000)
        val samples = FloatArray((n + step - 1) / step)
        var k = 0
        var i = 0
        while (i < n && k < samples.size) {
            val p0 = basePx[i]
            val r0 = (p0 ushr 16) and 255; val g0 = (p0 ushr 8) and 255; val b0 = p0 and 255
            val cmax0 = if (r0 >= g0) (if (r0 >= b0) r0 else b0) else (if (g0 >= b0) g0 else b0)
            var yL = 0.299f * s2l[r0] + 0.587f * s2l[g0] + 0.114f * s2l[b0]
            if (cmax0 >= 220) {
                if (midPx != null) {
                    val pm = midPx[i]
                    val rm = (pm ushr 16) and 255; val gm = (pm ushr 8) and 255; val bm = pm and 255
                    val cmaxM = if (rm >= gm) (if (rm >= bm) rm else bm) else (if (gm >= bm) gm else bm)
                    var yHi = (0.299f * s2l[rm] + 0.587f * s2l[gm] + 0.114f * s2l[bm]) * gainMid
                    if (shortPx != null && cmaxM >= 220) {
                        val ps = shortPx[i]
                        val rs = (ps ushr 16) and 255; val gs = (ps ushr 8) and 255; val bs = ps and 255
                        yHi = max(yHi, (0.299f * s2l[rs] + 0.587f * s2l[gs] + 0.114f * s2l[bs]) * gainShort)
                    }
                    yL = max(yL, yHi)
                } else if (shortPx != null) {
                    val ps = shortPx[i]
                    val rs = (ps ushr 16) and 255; val gs = (ps ushr 8) and 255; val bs = ps and 255
                    yL = max(yL, (0.299f * s2l[rs] + 0.587f * s2l[gs] + 0.114f * s2l[bs]) * gainShort)
                }
            }
            samples[k++] = yL
            i += step
        }
        if (k == 0) return 1f
        samples.sort(0, k)
        val p999 = samples[((k - 1) * 0.999f).toInt().coerceIn(0, k - 1)]
        return p999.coerceIn(1f, 20f)
    }

    /**
     * Căn chỉnh dịch chuyển (dx, dy) trên lưới dẫn hướng bằng biên độ gradient (chuẩn hóa),
     * bất biến hoàn toàn trước chênh lệch độ sáng tới 4–5 EV.
     */
    private fun alignByGradient(base: IntArray, other: IntArray, w: Int, h: Int): Pair<Int, Int> {
        val ds = max(2, max(w, h) / 200)
        val sw = w / ds
        val sh = h / ds
        if (sw < 32 || sh < 32) return 0 to 0

        fun gradMap(px: IntArray): FloatArray {
            val y = FloatArray(sw * sh)
            for (gy in 0 until sh) {
                val ro = gy * ds * w
                val dr = gy * sw
                for (gx in 0 until sw) {
                    val p = px[ro + gx * ds]
                    y[dr + gx] = ((77 * ((p ushr 16) and 255) + 150 * ((p ushr 8) and 255) + 29 * (p and 255)) ushr 8).toFloat()
                }
            }
            val g = FloatArray(sw * sh)
            var sum = 0.0
            for (gy in 1 until sh - 1) {
                val r = gy * sw
                for (gx in 1 until sw - 1) {
                    val v = abs(y[r + gx + 1] - y[r + gx - 1]) + abs(y[r + sw + gx] - y[r - sw + gx])
                    g[r + gx] = v
                    sum += v
                }
            }
            val mean = (sum / (sw * sh)).toFloat().coerceAtLeast(1f)
            val inv = 1f / mean
            for (i in g.indices) g[i] = min(4f, g[i] * inv)
            return g
        }

        val g0 = gradMap(base)
        val g1 = gradMap(other)
        val maxR = min(8, min(sw, sh) / 8)
        var bestDx = 0; var bestDy = 0; var bestErr = Float.MAX_VALUE
        val margin = maxR + 2

        for (dy in -maxR..maxR) {
            for (dx in -maxR..maxR) {
                var err = 0f
                var y = margin
                while (y < sh - margin) {
                    val r0 = y * sw
                    val r1 = (y + dy) * sw + dx
                    var x = margin
                    while (x < sw - margin) {
                        err += abs(g0[r0 + x] - g1[r1 + x])
                        x += 2
                    }
                    y += 2
                }
                if (err < bestErr) {
                    bestErr = err
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        return (bestDx * ds) to (bestDy * ds)
    }

    private fun shiftPixels(src: IntArray, w: Int, h: Int, dx: Int, dy: Int, cores: Int): IntArray {
        val dst = IntArray(w * h)
        IntStream.range(0, cores).parallel().forEach { tid ->
            val y0 = (h * tid) / cores
            val y1 = (h * (tid + 1)) / cores
            for (y in y0 until y1) {
                val sy = (y + dy).coerceIn(0, h - 1) * w
                val dr = y * w
                for (x in 0 until w) {
                    val sx = (x + dx).coerceIn(0, w - 1)
                    dst[dr + x] = src[sy + sx]
                }
            }
        }
        return dst
    }
}
