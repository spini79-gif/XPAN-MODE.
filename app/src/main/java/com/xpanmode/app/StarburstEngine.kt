package com.xpanmode.app

import android.graphics.*
import kotlin.math.*

/**
 * Bộ mô phỏng vật lí chùm tia khẩu (Aperture Diffraction Starburst) cho X2D II,
 * kết hợp mạng nơ-ron PeakLightNet v5.0 (huấn luyện trên 4.150+ kịch bản đa môi trường, chống bắt nhầm màn hình nền đen chữ trắng & mẫu camera thực tế)
 * và bộ dựng PSF nhiễu xạ Fraunhofer 2D liên tục (zero-edge, không lộ viền thuật toán):
 *  - Nguồn sáng PHẢI hình tròn (eigenvalue roundness + radial fill cao), kích thước NHỎ.
 *  - Phân tích môi trường & ánh sáng chuẩn (EV thực từ ISO/tốc độ màn trập + phân bố sáng khung + 4 vòng đồng tâm).
 *  - Cơ chế trễ hai ngưỡng (Dual-Threshold Hysteresis) chống nhấp nháy tuyệt đối khi theo dõi 60 FPS.
 *
 * 4 nấc khẩu (giả lập lá khẩu cơ học khép dần & xoay nhẹ sang phải):
 *  - 0: f/1.48 — mở khẩu lớn (tắt tia, ánh sáng tròn tự nhiên)
 *  - 1: f/1.8  — 6 tia ngắn mềm, góc +6°
 *  - 2: f/2.8  — 8 tia sắc gọn, xoay phải +18°
 *  - 3: f/4    — 10 tia kim dài sắc nét cao, xoay phải +30°
 */
object StarburstEngine {

    data class StopSpec(
        val stop: Int,
        val label: String,
        val rays: Int,
        val rotDeg: Float,
        val lenScale: Float,
        val intensity: Float,
        val thinness: Float
    )

    val STOPS: List<StopSpec> = listOf(
        StopSpec(0, "f/1.48", 0, 0f, 0f, 0f, 1.0f),
        StopSpec(1, "f/1.8", 6, 6f, 0.78f, 0.84f, 1.08f),
        StopSpec(2, "f/2.8", 8, 18f, 1.12f, 0.94f, 0.88f),
        StopSpec(3, "f/4", 10, 30f, 1.48f, 1.00f, 0.76f)
    )

    fun spec(stop: Int): StopSpec = STOPS[stop.coerceIn(0, STOPS.lastIndex)]

    data class LightSource(
        val nx: Float,          // toạ độ X chuẩn hoá [0..1] khớp chính xác khung ngắm
        val ny: Float,          // toạ độ Y chuẩn hoá [0..1] khớp chính xác khung ngắm
        val radiusNorm: Float,  // bán kính tương đối theo cạnh ngắn khung
        val strength: Float,    // cường độ peak nổi bật [0..1]
        val r: Int,             // màu ánh sáng thực (R 0..255)
        val g: Int,             // màu ánh sáng thực (G 0..255)
        val b: Int,             // màu ánh sáng thực (B 0..255)
        val alpha: Float = 1f   // độ mờ mượt khi fade-in / fade-out theo dõi live
    )

    /** Cache PSF nhiễu xạ Fraunhofer 2D (256×256) theo từng nấc khẩu (1..3) — tạo 1 lần duy nhất, vẽ bằng 1 lệnh drawBitmap GPU. */
    private const val PSF_SIZE = 256
    private val psfCache = arrayOfNulls<Bitmap>(4)

    @Synchronized
    private fun getPsfBitmap(stop: Int): Bitmap? {
        if (stop !in 1..3) return null
        val cached = psfCache[stop]
        if (cached != null && !cached.isRecycled) return cached
        val sp = spec(stop)
        val axes = sp.rays / 2
        if (axes <= 0) return null

        val size = PSF_SIZE
        val half = (size - 1) * 0.5f
        val invHalf = 1f / half
        val px = IntArray(size * size)

        val cosArr = FloatArray(axes)
        val sinArr = FloatArray(axes)
        val lenArr = FloatArray(axes)
        val aArr = FloatArray(axes)
        val stepRad = PI / axes
        for (k in 0 until axes) {
            val ang = k * stepRad
            cosArr[k] = cos(ang).toFloat()
            sinArr[k] = sin(ang).toFloat()
            lenArr[k] = when {
                axes >= 4 && (k and 1) == 1 -> 0.86f
                axes >= 5 && (k % 3) == 2 -> 0.93f
                else -> 1.0f
            }
            aArr[k] = if (axes >= 4 && (k and 1) == 1) 0.88f else 1.0f
        }

        val chromatic = if (stop >= 2) 0.048f else 0.018f
        val thin = sp.thinness

        for (y in 0 until size) {
            val dy = (y - half) * invHalf
            val row = y * size
            for (x in 0 until size) {
                val dx = (x - half) * invHalf
                val r2 = dx * dx + dy * dy
                if (r2 >= 1f) {
                    px[row + x] = 0
                    continue
                }
                val r = sqrt(r2)
                val edgeFade = (1f - r) * (1f - r)

                // Lõi Airy + quầng sáng khí quyển liên tục (tan mượt về 0 ở r = 1, tuyệt đối không lộ viền)
                val airyCore = 0.88f * exp(-r2 * 105f)
                val innerHalo = 0.36f * exp(-r * 6.8f) * (1f - r)
                val veilGlow = 0.13f * exp(-r * 3.0f) * edgeFade
                var accR = airyCore + innerHalo + veilGlow
                var accG = airyCore + innerHalo + veilGlow
                var accB = airyCore + innerHalo + veilGlow

                // Các chùm tia nhiễu xạ Fraunhofer liên tục 2D: mảnh sắc ở lõi, nở quạt êm ra ngoài & tan hoàn toàn vào nền
                for (k in 0 until axes) {
                    val ca = cosArr[k]
                    val sa = sinArr[k]
                    val uRaw = abs(dx * ca + dy * sa) / lenArr[k]
                    if (uRaw >= 1f) continue
                    val v = abs(-dx * sa + dy * ca)

                    // Bề rộng Gaussian ngang nở quạt nhẹ tự nhiên theo khoảng cách u (không có đường viền bậc thang)
                    val sigCore = (0.0052f + 0.0145f * uRaw) * thin
                    val sigWing = (0.0165f + 0.0480f * uRaw) * thin
                    val vCore = v / sigCore
                    val vWing = v / sigWing
                    val gCore = if (vCore < 4.5f) exp(-0.5f * vCore * vCore) else 0f
                    val gWing = if (vWing < 4.5f) exp(-0.5f * vWing * vWing) else 0f
                    val trans = 0.78f * gCore + 0.24f * gWing
                    if (trans < 0.0005f) continue

                    val wA = aArr[k]
                    val uG = uRaw
                    val fadeG = exp(-3.55f * uG) * (1f - uG) * (1f - uG)
                    val valG = fadeG * trans * wA

                    // Tán sắc bước sóng quang học siêu nhẹ (đỏ nhiễu xạ xa hơn lam một chút như ống kính thật)
                    val uR = (uRaw * (1f - chromatic)).coerceAtMost(1f)
                    val uB = (uRaw * (1f + chromatic)).coerceAtMost(1f)
                    val fadeR = exp(-3.55f * uR) * (1f - uR) * (1f - uR)
                    val fadeB = exp(-3.55f * uB) * (1f - uB) * (1f - uB)

                    accR += (valG * 0.78f + fadeR * trans * wA * 0.22f)
                    accG += valG
                    accB += (valG * 0.78f + fadeB * trans * wA * 0.22f)
                }

                // Nén dải sáng mềm (filmic soft-knee) cho độ chuyển sáng tự nhiên, mượt không gắt
                val cr = (1f - exp(-accR * 1.42f)).coerceIn(0f, 1f)
                val cg = (1f - exp(-accG * 1.42f)).coerceIn(0f, 1f)
                val cb = (1f - exp(-accB * 1.42f)).coerceIn(0f, 1f)
                val maxC = max(cr, max(cg, cb))
                val aInt = (maxC * 255f).roundToInt().coerceIn(0, 255)
                if (aInt <= 0) {
                    px[row + x] = 0
                } else {
                    // Lưu dạng non-premultiplied để Android GPU tự nhân alpha chuẩn xác trên cả View trong suốt lẫn ảnh SCREEN
                    val invA = 255f / aInt
                    val rInt = (cr * 255f * invA).roundToInt().coerceIn(0, 255)
                    val gInt = (cg * 255f * invA).roundToInt().coerceIn(0, 255)
                    val bInt = (cb * 255f * invA).roundToInt().coerceIn(0, 255)
                    px[row + x] = (aInt shl 24) or (rInt shl 16) or (gInt shl 8) or bInt
                }
            }
        }

        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, size, 0, 0, size, size)
        psfCache[stop] = bmp
        return bmp
    }

    /** Suy luận mạng nơ-ron PeakLightNet v5.0 (24 → 36 ReLU → 18 ReLU → 1 Sigmoid), ~2.2 µs/ứng viên. */
    private fun scorePeakLight(f: FloatArray): Float {
        val w1 = StarburstNetWeights.W1
        val b1 = StarburstNetWeights.B1
        val h1 = FloatArray(36)
        for (j in 0 until 36) {
            var s = b1[j]
            for (i in 0 until 24) s += f[i] * w1[i * 36 + j]
            h1[j] = if (s > 0f) s else 0f
        }
        val w2 = StarburstNetWeights.W2
        val b2 = StarburstNetWeights.B2
        val h2 = FloatArray(18)
        for (j in 0 until 18) {
            var s = b2[j]
            for (i in 0 until 36) s += h1[i] * w2[i * 18 + j]
            h2[j] = if (s > 0f) s else 0f
        }
        val w3 = StarburstNetWeights.W3
        var out = StarburstNetWeights.B3
        for (i in 0 until 18) out += h2[i] * w3[i]
        return (1.0 / (1.0 + exp(-out.coerceIn(-20f, 20f).toDouble()))).toFloat()
    }

    /** Phân tích độ tối môi trường tổng hợp từ phân bố ánh sáng khung hình + EV đo sáng thực (ISO, tốc độ màn trập). */
    private fun computeEnvDarkness(
        median: Int, p90: Int, brightFrac: Float, iso: Int, exposureNs: Long
    ): Float {
        val dMed = ((118f - median) / 100f).coerceIn(0f, 1f)
        val dP90 = ((185f - p90) / 135f).coerceIn(0f, 1f)
        val dBf = ((0.30f - brightFrac) / 0.28f).coerceIn(0f, 1f)
        val frameDark = 0.30f * dMed + 0.40f * dP90 + 0.30f * dBf
        if (iso > 0 && exposureNs > 0L) {
            val ev = ln((1e9 / max(exposureNs, 100_000L).toDouble()) * (100.0 / max(iso, 25).toDouble())) / ln(2.0)
            val evDark = ((7.6 - ev) / 5.0).toFloat().coerceIn(0f, 1f)
            val blended = (0.55f * frameDark + 0.45f * evDark).coerceIn(0f, 1f)
            // Khi khung hình thực sự tối (ví dụ EV âm hoặc đèn LED rọi làm AE hạ ISO 50, tốc 1/250s), giữ vững độ tối khung
            return if (frameDark >= 0.65f) max(blended, frameDark * 0.86f).coerceIn(0f, 1f) else blended
        }
        return frameDark.coerceIn(0f, 1f)
    }

    private fun isNearPrevTrack(nx: Float, ny: Float, prevTracks: FloatArray?): Boolean {
        if (prevTracks == null || prevTracks.size < 2) return false
        val maxD2 = 0.078f * 0.078f
        var i = 0
        while (i + 1 < prevTracks.size) {
            val dx = nx - prevTracks[i]
            val dy = ny - prevTracks[i + 1]
            if (dx * dx + dy * dy <= maxD2) return true
            i += 2
        }
        return false
    }

    /**
     * Phát hiện CHỈ các nguồn sáng hình TRÒN, kích thước NHỎ phát sáng mạnh trên nền môi trường thiếu sáng/tối.
     * Hỗ trợ [prevTracks] (trễ hai ngưỡng hysteresis) để giữ khóa nguồn sáng siêu ổn định, chống nhấp nháy ở 60 FPS.
     */
    fun detectSources(
        src: Bitmap,
        maxSources: Int = 16,
        iso: Int = -1,
        exposureNs: Long = -1L,
        prevTracks: FloatArray? = null
    ): List<LightSource> {
        val sw = src.width
        val sh = src.height
        if (sw < 16 || sh < 16) return emptyList()
        val targetW = 160
        val mw: Int
        val mh: Int
        val small: Bitmap
        val created: Boolean
        if (sw > targetW) {
            mw = targetW
            mh = max(16, (sh.toFloat() * targetW / sw).roundToInt())
            small = Bitmap.createScaledBitmap(src, mw, mh, true)
            created = true
        } else {
            mw = sw; mh = sh; small = src; created = false
        }
        val pixels = IntArray(mw * mh)
        small.getPixels(pixels, 0, mw, 0, 0, mw, mh)
        if (created) small.recycle()

        val n = mw * mh
        val lumaArr = IntArray(n)
        val maxChArr = IntArray(n)
        val hist = IntArray(256)
        var histTotal = 0
        var brightCnt = 0
        for (y in 0 until mh) {
            val row = y * mw
            val sampleRow = (y and 1) == 0
            for (x in 0 until mw) {
                val c = pixels[row + x]
                val r = (c shr 16) and 255
                val g = (c shr 8) and 255
                val b = c and 255
                val luma = (77 * r + 150 * g + 29 * b) shr 8
                val mx = max(r, max(g, b))
                lumaArr[row + x] = luma
                maxChArr[row + x] = mx
                if (sampleRow && (x and 1) == 0) {
                    hist[luma.coerceIn(0, 255)]++
                    histTotal++
                    if (luma > 130) brightCnt++
                }
            }
        }
        var acc = 0
        var median = 64
        var p90 = 180
        val half = histTotal / 2
        val pct90 = (histTotal * 9) / 10
        var gotMed = false
        for (i in 0..255) {
            acc += hist[i]
            if (!gotMed && acc >= half) { median = i; gotMed = true }
            if (acc >= pct90) { p90 = i; break }
        }
        val brightFrac = if (histTotal > 0) brightCnt.toFloat() / histTotal else 0.5f
        val envDark = computeEnvDarkness(median, p90, brightFrac, iso, exposureNs)
        val trueNight = (p90 < 122 && brightFrac < 0.10f) || envDark >= 0.62f
        val brightRoom = envDark < 0.26f && !trueNight

        val peak = IntArray(n)
        if (trueNight) {
            for (i in 0 until n) {
                val l = lumaArr[i]
                val m = maxChArr[i]
                peak[i] = max(l, (m * 72 + l * 28) / 100)
            }
        } else {
            System.arraycopy(lumaArr, 0, peak, 0, n)
        }

        val thresh = if (trueNight) 206 else 228
        val shortSide = min(mw, mh).toFloat()
        val maxBlobArea = (n * 0.0060f).toInt().coerceAtLeast(12)
        val maxBlobDim = (shortSide * 0.085f).toInt().coerceAtLeast(7)

        val visited = BooleanArray(n)
        val queueCap = max(maxBlobArea + 32, 420)
        val queue = IntArray(queueCap)
        val blobXs = IntArray(maxBlobArea + 8)
        val blobYs = IntArray(maxBlobArea + 8)
        val blobWs = FloatArray(maxBlobArea + 8)
        val ringBuf = FloatArray(16)
        val feat = FloatArray(24)
        val out = ArrayList<LightSource>(16)

        fun sampleRingStats(cx: Float, cy: Float, radius: Float, count: Int, res: FloatArray) {
            var cnt = 0
            var sum = 0f
            var brSum = 0f
            val step = 2.0 * PI / count
            for (k in 0 until count) {
                val ang = k * step
                val rx = (cx + cos(ang).toFloat() * radius).roundToInt()
                val ry = (cy + sin(ang).toFloat() * radius).roundToInt()
                if (rx in 0 until mw && ry in 0 until mh) {
                    val idx = ry * mw + rx
                    val v = lumaArr[idx].toFloat()
                    val col = pixels[idx]
                    val pr = (col shr 16) and 255
                    val pb = col and 255
                    ringBuf[cnt++] = v
                    sum += v
                    brSum += (pb - pr)
                }
            }
            if (cnt == 0) {
                res[0] = 255f; res[1] = 255f; res[2] = 90f; res[3] = 255f; res[4] = 255f; res[5] = 0f
                return
            }
            val avg = sum / cnt
            var varSum = 0f
            for (k in 0 until cnt) {
                val d = ringBuf[k] - avg
                varSum += d * d
            }
            for (a in 1 until cnt) {
                val key = ringBuf[a]
                var b = a - 1
                while (b >= 0 && ringBuf[b] > key) {
                    ringBuf[b + 1] = ringBuf[b]
                    b--
                }
                ringBuf[b + 1] = key
            }
            val p25 = ringBuf[cnt / 4]
            val p75 = ringBuf[min(cnt - 1, (cnt * 3) / 4)]
            res[0] = avg
            res[1] = p75
            res[2] = sqrt((varSum / cnt).coerceAtLeast(0f))
            res[3] = p25
            res[4] = ringBuf[cnt - 1]
            res[5] = brSum / cnt
        }

        /** Đo mật độ cạnh tương phản sắc lân cận trong vành đai r2..r3 (nhận diện chữ trắng/UI trên nền đen). */
        fun computeLocalTextClutter(cx: Float, cy: Float, coreRad: Float): Float {
            val rIn = max(coreRad * 1.55f, 2.2f)
            val rIn2 = rIn * rIn
            val rOut = min(max(coreRad * 5.2f, 10f), 15f).roundToInt()
            val rOut2 = rOut * rOut
            val cxi = cx.roundToInt()
            val cyi = cy.roundToInt()
            var tot = 0
            var clut = 0
            var dy = -rOut
            while (dy <= rOut) {
                val yy = cyi + dy
                if (yy in 1 until (mh - 1)) {
                    val row = yy * mw
                    val rowUp = row - mw
                    val rowDn = row + mw
                    var dx = -rOut
                    while (dx <= rOut) {
                        val d2 = dx * dx + dy * dy
                        if (d2 >= rIn2 && d2 <= rOut2) {
                            val xx = cxi + dx
                            if (xx in 1 until (mw - 1)) {
                                val gx = abs(lumaArr[row + xx + 1] - lumaArr[row + xx - 1])
                                val gy = abs(lumaArr[rowDn + xx] - lumaArr[rowUp + xx])
                                tot++
                                if (gx + gy >= 68) clut++
                            }
                        }
                        dx += 2
                    }
                }
                dy += 2
            }
            return if (tot > 0) clut.toFloat() / tot.toFloat() else 0f
        }

        val rs1 = FloatArray(6)
        val rs2 = FloatArray(6)
        val rs3 = FloatArray(6)
        val rs4 = FloatArray(6)

        /** Đánh giá một ứng viên lõi sáng đã trích xuất (từ tầng 1 hoặc tầng 2 tách lõi nóng). */
        fun evaluateCandidate(
            area: Int,
            bw: Int,
            bh: Int,
            cx: Float,
            cy: Float,
            sumW: Double,
            coreMean: Float,
            maxPk: Int,
            clipFrac: Float,
            ptsX: IntArray,
            ptsY: IntArray,
            ptsW: FloatArray
        ) {
            if (area > maxBlobArea || bw > maxBlobDim || bh > maxBlobDim) return
            if (!trueNight && area < 3) return
            if (trueNight && area == 1 && (median >= 38 || p90 >= 70)) return

            val candNx = (cx + 0.5f) / mw
            val candNy = (cy + 0.5f) / mh
            val lockedBefore = isNearPrevTrack(candNx, candNy, prevTracks)

            // Đo độ TRÒN bất biến góc xoay qua mô-men quán tính bậc 2 (eigenvalue ratio) + độ phủ hình tròn ngoại tiếp
            var mu20 = 0.0; var mu02 = 0.0; var mu11 = 0.0
            var maxD2 = 0f
            for (k in 0 until area) {
                val dx = ptsX[k] - cx
                val dy = ptsY[k] - cy
                val w0 = ptsW[k].toDouble()
                mu20 += dx * dx * w0
                mu02 += dy * dy * w0
                mu11 += dx * dy * w0
                val d2 = dx * dx + dy * dy
                if (d2 > maxD2) maxD2 = d2
            }
            val m20 = mu20 / sumW + 0.08333
            val m02 = mu02 / sumW + 0.08333
            val m11 = mu11 / sumW
            val trM = m20 + m02
            val detM = (m20 * m02 - m11 * m11).coerceAtLeast(0.0)
            val disc = sqrt((trM * trM * 0.25 - detM).coerceAtLeast(0.0))
            val l1 = trM * 0.5 + disc
            val l2 = (trM * 0.5 - disc).coerceAtLeast(1e-4)
            val eigRatio = sqrt(l2 / l1.coerceAtLeast(1e-4)).toFloat().coerceIn(0f, 1f)
            val maxD = sqrt(maxD2) + 0.5f
            val radFill = (area.toFloat() / (PI.toFloat() * maxD * maxD)).coerceIn(0f, 1f)

            val minEig = if (lockedBefore) (if (trueNight) 0.52f else 0.58f) else (if (trueNight) 0.58f else 0.68f)
            val minFill = if (lockedBefore) (if (trueNight) 0.36f else 0.42f) else (if (trueNight) 0.42f else 0.48f)
            if (area >= 3 && (eigRatio < minEig || radFill < minFill)) return

            if (!lockedBefore) {
                if (!trueNight && maxPk < 238 && clipFrac < 0.30f) return
                if (trueNight && maxPk < 224 && clipFrac < 0.22f) return
            } else {
                if (!trueNight && maxPk < 230 && clipFrac < 0.18f) return
                if (trueNight && maxPk < 214 && clipFrac < 0.12f) return
            }

            val rad = sqrt(area.toFloat() / PI.toFloat()).coerceAtLeast(0.85f)
            val radNorm = (rad / shortSide).coerceIn(0.004f, 0.045f)

            sampleRingStats(cx, cy, max(rad * 1.7f, 2.3f), 12, rs1)
            sampleRingStats(cx, cy, max(rad * 3.2f, 5.0f), 16, rs2)
            sampleRingStats(cx, cy, max(rad * 5.2f, 8.8f), 16, rs3)
            sampleRingStats(cx, cy, max(rad * 8.0f, 14.0f), 16, rs4)
            val r1Avg = rs1[0]; val r1Std = rs1[2]; val r1P25 = rs1[3]; val r1Max = rs1[4]
            val r2Avg = rs2[0]; val r2P75 = rs2[1]; val r2Std = rs2[2]; val r2BlueRed = rs2[5]
            val r3Avg = rs3[0]; val r3P75 = rs3[1]
            val r4Avg = rs4[0]

            val bloomPad = if (lockedBefore) 14f else 0f
            val isDirectBloomEmitter = (
                eigRatio >= (if (lockedBefore) 0.62f else 0.72f) &&
                radFill >= (if (lockedBefore) 0.44f else 0.52f) &&
                coreMean >= (238f - bloomPad * 0.5f) &&
                r1Std <= (36f + bloomPad) && r2Std <= (46f + bloomPad) &&
                coreMean > r1Avg + (20f - bloomPad * 0.4f) &&
                r1Avg > r2Avg + (10f - bloomPad * 0.4f) &&
                r2Avg > r3Avg + (10f - bloomPad * 0.4f) &&
                coreMean - r3Avg >= (96f - bloomPad) &&
                r3Avg <= (145f + bloomPad) && r4Avg <= (138f + bloomPad)
            )
            if (!isDirectBloomEmitter) {
                val pad = if (lockedBefore) 18f else 0f
                val maxR2: Float; val maxR2P75: Float; val maxR3: Float; val maxR4: Float; val minDiff: Float
                when {
                    trueNight -> {
                        // Cho phép r2P75 cao hơn (186) khi đèn nằm sát mép vật phản chiếu sáng (một bên tối, một bên sáng)
                        maxR2 = 136f + pad; maxR2P75 = 186f + pad; maxR3 = 124f + pad; maxR4 = 122f + pad; minDiff = 82f - pad
                    }
                    !brightRoom -> {
                        maxR2 = 140f + pad; maxR2P75 = 180f + pad; maxR3 = 108f + pad; maxR4 = 98f + pad; minDiff = 94f - pad
                    }
                    else -> {
                        maxR2 = 76f + pad; maxR2P75 = 102f + pad; maxR3 = 70f + pad; maxR4 = 80f + pad; minDiff = 152f - pad
                    }
                }
                if (r2Avg > maxR2 || r2P75 > maxR2P75 || r3Avg > maxR3 || r4Avg > maxR4) return
                if (coreMean - r2Avg < minDiff) return
                if (r1Avg < r3Avg - (6f + pad * 0.5f)) return
            }

            val mono = when {
                coreMean > r1Avg + 10f && r1Avg >= r2Avg - 4f && r2Avg >= r3Avg - 12f -> 1.0f
                coreMean > r1Avg + 5f && r1Avg >= r2Avg - 10f -> 0.72f
                coreMean > r2Avg + 35f -> 0.42f
                else -> 0.0f
            }
            val haloSmooth = ((r1Avg - r2Avg) / max(coreMean - r2Avg, 1f)).coerceIn(0f, 1f)

            feat[0] = maxPk / 255f
            feat[1] = coreMean / 255f
            feat[2] = clipFrac.coerceIn(0f, 1f)
            feat[3] = ((coreMean - r1Avg) / 255f).coerceIn(0f, 1f)
            feat[4] = ((coreMean - r2Avg) / 255f).coerceIn(0f, 1f)
            feat[5] = ((coreMean - r3Avg) / 255f).coerceIn(0f, 1f)
            feat[6] = ((coreMean - r4Avg) / 255f).coerceIn(0f, 1f)
            feat[7] = mono
            feat[8] = (1f - r1Std / 85f).coerceIn(0f, 1f)
            feat[9] = (1f - r2Std / 85f).coerceIn(0f, 1f)
            feat[10] = eigRatio
            feat[11] = radFill
            feat[12] = (1f - radNorm / 0.032f).coerceIn(0f, 1f)
            feat[13] = ((185f - r2P75) / 185f).coerceIn(0f, 1f)
            feat[14] = ((150f - r3P75) / 150f).coerceIn(0f, 1f)
            feat[15] = ((150f - r4Avg) / 150f).coerceIn(0f, 1f)
            val r1HaloLift = ((r1P25 - r3Avg) / 140f).coerceIn(0f, 1f)
            val r1AzimSym = (1f - (r1Max - r1P25) / 180f).coerceIn(0f, 1f)
            val r2HaloDecay = ((r2Avg - r4Avg) / 90f).coerceIn(0f, 1f)
            val textClutter = computeLocalTextClutter(cx, cy, rad).coerceIn(0f, 1f)
            val screenBlueCast = (r2BlueRed / 36f).coerceIn(0f, 1f)
            val coreSolidSat = (clipFrac.coerceIn(0f, 1f) * 0.65f + ((coreMean - 200f) / 55f).coerceIn(0f, 1f) * 0.35f).coerceIn(0f, 1f)

            feat[16] = envDark
            feat[17] = haloSmooth
            feat[18] = r1HaloLift
            feat[19] = r1AzimSym
            feat[20] = r2HaloDecay
            feat[21] = textClutter
            feat[22] = screenBlueCast
            feat[23] = coreSolidSat

            val prob = scorePeakLight(feat)
            val probGate = if (lockedBefore) 0.46f else 0.70f
            if (prob < probGate) return

            // Lấy màu thực từ viền quầng sát lõi
            val rHalo = max(rad * 1.4f, 2.0f)
            var crSum = 0f; var cgSum = 0f; var cbSum = 0f; var cCnt = 0f
            for (k in 0 until 10) {
                val ang = k * (2.0 * PI / 10.0)
                val rx = (cx + cos(ang).toFloat() * rHalo).roundToInt()
                val ry = (cy + sin(ang).toFloat() * rHalo).roundToInt()
                if (rx in 0 until mw && ry in 0 until mh) {
                    val col = pixels[ry * mw + rx]
                    val pr = ((col shr 16) and 255).toFloat()
                    val pg = ((col shr 8) and 255).toFloat()
                    val pb = (col and 255).toFloat()
                    val w0 = (max(pr, max(pg, pb)) / 255f).coerceAtLeast(0.15f)
                    crSum += pr * w0; cgSum += pg * w0; cbSum += pb * w0; cCnt += w0
                }
            }
            val coreCol = pixels[cy.roundToInt().coerceIn(0, mh - 1) * mw + cx.roundToInt().coerceIn(0, mw - 1)]
            var tr = if (cCnt > 0f) crSum / cCnt else ((coreCol shr 16) and 255).toFloat()
            var tg = if (cCnt > 0f) cgSum / cCnt else ((coreCol shr 8) and 255).toFloat()
            var tb = if (cCnt > 0f) cbSum / cCnt else (coreCol and 255).toFloat()

            val maxC = max(tr, max(tg, tb)).coerceAtLeast(1f)
            val gain = 255f / maxC
            tr = (tr * gain).coerceIn(0f, 255f)
            tg = (tg * gain).coerceIn(0f, 255f)
            tb = (tb * gain).coerceIn(0f, 255f)
            val mixW = 0.28f
            val fr = (tr * (1f - mixW) + 255f * mixW).roundToInt().coerceIn(0, 255)
            val fg = (tg * (1f - mixW) + 255f * mixW).roundToInt().coerceIn(0, 255)
            val fb = (tb * (1f - mixW) + 255f * mixW).roundToInt().coerceIn(0, 255)

            val contrastScore = ((coreMean - r3Avg - 90f) / 140f).coerceIn(0f, 1f)
            val strength = (prob * 0.55f + contrastScore * 0.45f).coerceIn(0.45f, 1.0f)
            out.add(LightSource(candNx, candNy, radNorm, strength, fr, fg, fb, 1f))
        }

        /**
         * Tầng 2 — Tách lõi nóng (Adaptive Hot-Core Extraction):
         * Khi nguồn sáng mạnh có quầng ấm hoặc nằm sát vật phản chiếu (lưng kim loại điện thoại, viền gương, đèn xe)
         * làm vùng flood-fill tầng 1 bị loang lớn/méo, tách lại lõi nóng thuần luma (>= 242 rồi 248) trong khung bao.
         */
        fun extractAndEvalHotCore(bx0: Int, by0: Int, bx1: Int, by1: Int, hotTh: Int, allowTighten: Boolean) {
            val subW = bx1 - bx0 + 1
            val subH = by1 - by0 + 1
            if (subW <= 0 || subH <= 0 || subW * subH > 4096) return
            val subVis = BooleanArray(subW * subH)
            val subQ = IntArray(min(subW * subH + 4, maxBlobArea + 64))
            val sXs = IntArray(maxBlobArea + 8)
            val sYs = IntArray(maxBlobArea + 8)
            val sWs = FloatArray(maxBlobArea + 8)

            for (yy in by0..by1) {
                for (xx in bx0..bx1) {
                    val li = (yy - by0) * subW + (xx - bx0)
                    if (subVis[li] || lumaArr[yy * mw + xx] < hotTh) continue
                    var sh2 = 0; var st2 = 0
                    subQ[st2++] = yy * mw + xx
                    subVis[li] = true
                    var sArea = 0; var sOv = false
                    var sMinX = xx; var sMaxX = xx; var sMinY = yy; var sMaxY = yy
                    var sSumX = 0.0; var sSumY = 0.0; var sSumW = 0.0
                    var sSumPk = 0.0; var sMaxPk = 0; var sClip = 0

                    while (sh2 < st2) {
                        val cur = subQ[sh2++]
                        val px = cur % mw
                        val py = cur / mw
                        val lv = lumaArr[cur]
                        if (lv > sMaxPk) sMaxPk = lv
                        sSumPk += lv
                        if (lv >= 242) sClip++
                        val wgt = (lv - hotTh + 1).toFloat().coerceAtLeast(1f)
                        if (sArea < sXs.size) {
                            sXs[sArea] = px; sYs[sArea] = py; sWs[sArea] = wgt
                        } else {
                            sOv = true
                        }
                        sSumX += px * wgt; sSumY += py * wgt; sSumW += wgt
                        if (px < sMinX) sMinX = px; if (px > sMaxX) sMaxX = px
                        if (py < sMinY) sMinY = py; if (py > sMaxY) sMaxY = py
                        sArea++

                        val n0 = if (px > bx0) cur - 1 else -1
                        val n1 = if (px < bx1) cur + 1 else -1
                        val n2 = if (py > by0) cur - mw else -1
                        val n3 = if (py < by1) cur + mw else -1
                        for (nb in intArrayOf(n0, n1, n2, n3)) {
                            if (nb >= 0) {
                                val nx2 = nb % mw; val ny2 = nb / mw
                                val nli = (ny2 - by0) * subW + (nx2 - bx0)
                                if (!subVis[nli] && lumaArr[nb] >= hotTh) {
                                    subVis[nli] = true
                                    if (st2 < subQ.size) subQ[st2++] = nb else sOv = true
                                }
                            }
                        }
                    }
                    if (sArea < 2) continue
                    val sbw = sMaxX - sMinX + 1
                    val sbh = sMaxY - sMinY + 1
                    if ((sOv || sArea > maxBlobArea || sbw > maxBlobDim || sbh > maxBlobDim) && allowTighten && sMaxPk >= 248) {
                        extractAndEvalHotCore(sMinX, sMinY, sMaxX, sMaxY, 248, false)
                    } else if (!sOv) {
                        val scx = (sSumX / sSumW).toFloat()
                        val scy = (sSumY / sSumW).toFloat()
                        evaluateCandidate(
                            sArea, sbw, sbh, scx, scy, sSumW,
                            (sSumPk / sArea).toFloat(), sMaxPk, sClip.toFloat() / sArea.toFloat(),
                            sXs, sYs, sWs
                        )
                    }
                }
            }
        }

        for (i in 0 until n) {
            if (visited[i] || peak[i] < thresh) continue
            var head = 0
            var tail = 0
            queue[tail++] = i
            visited[i] = true
            var area = 0
            var minX = mw; var maxX = 0
            var minY = mh; var maxY = 0
            var sumX = 0.0; var sumY = 0.0; var sumW = 0.0
            var sumPk = 0.0
            var maxPk = 0
            var maxLumaInBlob = 0
            var clipCnt = 0
            var overflow = false

            while (head < tail) {
                val cur = queue[head++]
                val px = cur % mw
                val py = cur / mw
                val pk = peak[cur]
                val lv = lumaArr[cur]
                if (pk > maxPk) maxPk = pk
                if (lv > maxLumaInBlob) maxLumaInBlob = lv
                sumPk += pk
                if (pk >= 242) clipCnt++
                val wgt = (pk - thresh + 1).toFloat()
                if (area < blobXs.size) {
                    blobXs[area] = px
                    blobYs[area] = py
                    blobWs[area] = wgt
                } else {
                    overflow = true
                }
                sumX += px * wgt
                sumY += py * wgt
                sumW += wgt
                if (px < minX) minX = px
                if (px > maxX) maxX = px
                if (py < minY) minY = py
                if (py > maxY) maxY = py
                area++

                val nb0 = if (px > 0) cur - 1 else -1
                val nb1 = if (px + 1 < mw) cur + 1 else -1
                val nb2 = if (py > 0) cur - mw else -1
                val nb3 = if (py + 1 < mh) cur + mw else -1
                for (nb in intArrayOf(nb0, nb1, nb2, nb3)) {
                    if (nb >= 0 && !visited[nb] && peak[nb] >= thresh) {
                        visited[nb] = true
                        if (tail < queue.size) queue[tail++] = nb else overflow = true
                    }
                }
            }
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val bloatedOrDistorted = overflow || area > maxBlobArea || bw > maxBlobDim || bh > maxBlobDim
            if (bloatedOrDistorted) {
                if (maxLumaInBlob >= 242) {
                    extractAndEvalHotCore(minX, minY, maxX, maxY, 242, true)
                }
                continue
            }

            val cx = (sumX / sumW).toFloat()
            val cy = (sumY / sumW).toFloat()
            val prevOutSize = out.size
            evaluateCandidate(
                area, bw, bh, cx, cy, sumW,
                (sumPk / area).toFloat(), maxPk, clipCnt.toFloat() / area.toFloat(),
                blobXs, blobYs, blobWs
            )
            // Nếu tầng 1 bị loại do quầng ấm làm méo hình tròn nhưng có lõi luma >= 242, thử tách lại lõi nóng tầng 2
            if (out.size == prevOutSize && area >= 10 && maxLumaInBlob >= 242) {
                extractAndEvalHotCore(minX, minY, maxX, maxY, 242, true)
            }
        }

        if (out.size <= 1) return out
        out.sortByDescending { it.strength * (0.65f + it.radiusNorm * 14f) }
        val filtered = ArrayList<LightSource>(min(out.size, maxSources))
        for (s in out) {
            var near = false
            for (k in filtered) {
                val dx = s.nx - k.nx
                val dy = s.ny - k.ny
                val minD = max(0.028f, (s.radiusNorm + k.radiusNorm) * 1.15f)
                if (dx * dx + dy * dy < minD * minD) { near = true; break }
            }
            if (!near) {
                filtered.add(s)
                if (filtered.size >= maxSources) break
            }
        }
        return filtered
    }

    /**
     * Vẽ chùm tia khẩu nhiễu xạ Fraunhofer 2D liên tục bằng sprite PSF GPU-native (hòa hoàn toàn vào nền,
     * không có bất kỳ đường viền stroke/bậc thang nào, tốc độ dựng > 60 FPS).
     */
    fun drawStarbursts(
        c: Canvas,
        w: Float,
        h: Float,
        sources: List<LightSource>,
        fromStop: Int,
        toStop: Int,
        morphT: Float,
        rotDegOverride: Float? = null,
        clipTop: Float = 0f,
        clipBottom: Float = h
    ) {
        if (sources.isEmpty()) return
        val fSpec = spec(fromStop)
        val tSpec = spec(toStop)
        if (fSpec.rays == 0 && tSpec.rays == 0) return

        val mt = morphT.coerceIn(0f, 1f)
        val rotDeg = rotDegOverride ?: (fSpec.rotDeg + (tSpec.rotDeg - fSpec.rotDeg) * mt)

        val save = c.save()
        if (clipTop > 0.5f || clipBottom < h - 0.5f) {
            c.clipRect(0f, clipTop, w, clipBottom)
        }
        val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }
        val mat = Matrix()
        val shortSide = min(w, h)

        if (mt >= 0.995f || fSpec.stop == tSpec.stop) {
            if (tSpec.rays > 0) {
                drawPsfLayer(c, bmpPaint, mat, w, h, shortSide, sources, tSpec, rotDeg, 1f)
            }
        } else {
            if (fSpec.rays > 0) {
                drawPsfLayer(c, bmpPaint, mat, w, h, shortSide, sources, fSpec, rotDeg, 1f - mt)
            }
            if (tSpec.rays > 0) {
                drawPsfLayer(c, bmpPaint, mat, w, h, shortSide, sources, tSpec, rotDeg, mt)
            }
        }
        c.restoreToCount(save)
    }

    private fun drawPsfLayer(
        c: Canvas,
        bmpPaint: Paint,
        mat: Matrix,
        w: Float,
        h: Float,
        shortSide: Float,
        sources: List<LightSource>,
        sp: StopSpec,
        rotDeg: Float,
        alphaScale: Float
    ) {
        if (alphaScale <= 0.01f || sp.rays <= 0) return
        val psf = getPsfBitmap(sp.stop) ?: return
        val halfPsf = psf.width * 0.5f

        for (src in sources) {
            val sAlpha = src.alpha
            if (sAlpha <= 0.01f) continue
            val cx = src.nx * w
            val cy = src.ny * h
            val sizeBoost = (0.50f + sqrt(src.radiusNorm / 0.014f).coerceIn(0.38f, 1.55f) * 0.50f)
            val rayLen = shortSide * (0.105f + 0.175f * src.strength) * sp.lenScale * sizeBoost
            if (rayLen < 6f) continue

            val effA = (src.strength * sp.intensity * alphaScale * sAlpha).coerceIn(0f, 1f)
            val aInt = (effA * 255f).roundToInt().coerceIn(0, 255)
            if (aInt <= 1) continue

            val tintRgb = (src.r shl 16) or (src.g shl 8) or src.b
            bmpPaint.colorFilter = LightingColorFilter(tintRgb, 0)
            bmpPaint.alpha = aInt

            val scale = rayLen / halfPsf
            mat.reset()
            mat.postTranslate(-halfPsf, -halfPsf)
            mat.postScale(scale, scale)
            mat.postRotate(rotDeg)
            mat.postTranslate(cx, cy)
            c.drawBitmap(psf, mat, bmpPaint)
        }
        bmpPaint.colorFilter = null
        bmpPaint.alpha = 255
    }

    /**
     * Áp dụng trực tiếp chùm tia khẩu lên ảnh chụp độ phân giải đầy đủ (tại chỗ, không cấp phát thêm Bitmap toàn khổ).
     */
    fun applyToBitmap(bmp: Bitmap, stop: Int, iso: Int = -1, exposureNs: Long = -1L): Bitmap {
        if (stop <= 0) return bmp
        val target = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
        val sources = detectSources(target, maxSources = 20, iso = iso, exposureNs = exposureNs)
        if (sources.isEmpty()) return target
        val c = Canvas(target)
        drawStarbursts(c, target.width.toFloat(), target.height.toFloat(), sources, stop, stop, 1f)
        return target
    }
}
