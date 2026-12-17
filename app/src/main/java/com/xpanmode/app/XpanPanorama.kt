package com.xpanmode.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Động cơ ghép Panorama XPAN (65:24) full cảm biến + tinh chỉnh chi tiết LUNA. 4I:
 * 1) Giải mã khung 4:3 toàn cảm biến độ phân giải gốc & chiếu trụ (Cylindrical Projection) kết hợp
 *    khử nghiêng tay (roll) trong 1 lượt lấy mẫu Catmull-Rom bicubic duy nhất (giữ sắc nét tuyệt đối,
 *    triệt tiêu méo phối cảnh góc rộng khi lia máy).
 * 2) Căn chỉnh 2D 3 tầng (240 -> 560 -> 1280px) theo ZNCC tăng cường cạnh (Sobel) + nội suy parabol dưới pixel.
 * 3) Cân bằng phơi sáng & cân bằng trắng mượt theo vùng chồng lấp.
 * 4) Tìm đường nối tối ưu DP độ phân giải cao kết hợp sai lệch màu & gradient cạnh (tránh cắt ngang vật thể).
 * 5) Hòa trộn 2 dải tần (2-Band Multi-Frequency Blending): dải thấp hòa trộn rộng cho ánh sáng liền mạch,
 *    dải cao chuyển gọn ±6px dọc đường nối để triệt tiêu bóng ma (ghosting) và giữ nguyên độ nét vi chi tiết.
 * 6) Cắt khung nội tiếp chuẩn XPAN 65:24 + khử nhiễu màu nhẹ & phục hồi nét vi chi tiết LUNA. 4I.
 */
object XpanPanorama {

    data class PanoFrame(
        val file: File,
        val yawDeg: Float,
        val pitchDeg: Float,
        val rollDeg: Float
    )

    private const val MAX_FRAME_W = 4096
    private const val TARGET_MIN_WIDTH = 5200
    private const val MAX_SR_SCALE = 1.15f

    fun stitch(
        ctx: Context,
        frames: List<PanoFrame>,
        meta: CameraController.ShotMeta,
        filter: XpanFilter,
        prefs: Prefs,
        hFovDeg: Float,
        progress: ((Int) -> Unit)? = null
    ): Saved {
        require(frames.isNotEmpty()) { tr("Không có khung ảnh để ghép Panorama") }
        progress?.invoke(4)

        // Sắp xếp khung từ trái sang phải theo góc lia yawDeg
        val ordered = frames.sortedBy { it.yawDeg }
        val baseYaw = ordered.first().yawDeg
        val basePitch = ordered.first().pitchDeg
        val safeFov = hFovDeg.coerceIn(30f, 86f)

        // 1. Giải mã từng khung toàn cảm biến & chiếu trụ + khử roll trong 1 lượt Catmull-Rom duy nhất
        val bitmaps = ArrayList<Bitmap>(ordered.size)
        val yaws = FloatArray(ordered.size)
        val pitches = FloatArray(ordered.size)
        var focalPx = 2800.0
        try {
            var refCylW = 0
            var refCylH = 0
            for (idx in ordered.indices) {
                val f = ordered[idx]
                val raw = decodeUprightFullSensor(f.file, meta.rotation)
                    ?: throw IllegalStateException(tr("Không đọc được khung Panorama"))
                val roll = f.rollDeg.coerceIn(-12f, 12f)
                val (cyl, fPx) = projectCylindricalBicubic(raw, safeFov, roll, refCylW, refCylH)
                if (cyl !== raw) raw.recycle()
                if (idx == 0) {
                    refCylW = cyl.width
                    refCylH = cyl.height
                    focalPx = fPx
                }
                bitmaps.add(cyl)
                yaws[idx] = f.yawDeg - baseYaw
                pitches[idx] = f.pitchDeg - basePitch
                progress?.invoke(6 + ((idx + 1) * 20 / ordered.size))
            }

            val fw = bitmaps[0].width
            val fh = bitmaps[0].height

            // 2. Căn chỉnh 2D 3 tầng (240 -> 560 -> 1280px) với ZNCC tăng cường cạnh + parabol dưới pixel
            val offsetsX = FloatArray(bitmaps.size)
            val offsetsY = FloatArray(bitmaps.size)
            val validKeep = BooleanArray(bitmaps.size) { true }
            val pxPerDeg = (focalPx * PI / 180.0).toFloat()

            var prevKept = 0
            for (i in 1 until bitmaps.size) {
                val predDx = ((yaws[i] - yaws[prevKept]) * pxPerDeg).coerceIn(fw * 0.06f, fw * 0.72f)
                val predDy = (-(pitches[i] - pitches[prevKept]) * pxPerDeg).coerceIn(-fh * 0.16f, fh * 0.16f)
                val align = alignPairMultiScale(bitmaps[prevKept], bitmaps[i], predDx, predDy)
                if (align.score < 0.24f || abs(align.dy) > fh * 0.20f || align.dx < fw * 0.04f) {
                    // Bỏ qua khung bị rung/trượt quá mạnh để không làm hỏng toàn chuỗi ghép
                    validKeep[i] = false
                } else {
                    offsetsX[i] = offsetsX[prevKept] + align.dx
                    offsetsY[i] = offsetsY[prevKept] + align.dy
                    prevKept = i
                }
                progress?.invoke(26 + (i * 20 / max(1, bitmaps.size - 1)))
            }

            val keptBmps = ArrayList<Bitmap>()
            val keptOx = ArrayList<Float>()
            val keptOy = ArrayList<Float>()
            for (i in bitmaps.indices) {
                if (validKeep[i]) {
                    keptBmps.add(bitmaps[i])
                    keptOx.add(offsetsX[i])
                    keptOy.add(offsetsY[i])
                } else {
                    bitmaps[i].recycle()
                }
            }
            bitmaps.clear()

            if (keptBmps.isEmpty()) throw IllegalStateException(tr("Không đủ khung hợp lệ để ghép Panorama"))

            // 3. Cân bằng phơi sáng & cân bằng trắng theo vùng chồng lấp
            val gains = Array(keptBmps.size) { floatArrayOf(1f, 1f, 1f) }
            for (i in 1 until keptBmps.size) {
                val dx = (keptOx[i] - keptOx[i - 1]).roundToInt()
                val dy = (keptOy[i] - keptOy[i - 1]).roundToInt()
                val g = estimateOverlapGain(keptBmps[i - 1], keptBmps[i], dx, dy)
                gains[i][0] = (gains[i - 1][0] * g[0]).coerceIn(0.86f, 1.16f)
                gains[i][1] = (gains[i - 1][1] * g[1]).coerceIn(0.86f, 1.16f)
                gains[i][2] = (gains[i - 1][2] * g[2]).coerceIn(0.86f, 1.16f)
            }
            progress?.invoke(50)

            // 4. Dựng canvas & ghép bằng DP Seam nhận diện cạnh + hòa trộn 2 dải tần (chống bóng ma & giữ nét)
            val stitched = composeTwoBandSeam(keptBmps, keptOx, keptOy, gains) { p ->
                progress?.invoke(50 + p * 22 / 100)
            }
            for (b in keptBmps) if (!b.isRecycled) b.recycle()
            keptBmps.clear()

            // 5. Cắt chuẩn tỷ lệ XPAN 65:24 (không viền đen)
            var outBmp = cropExactXpan6524(stitched)
            if (outBmp !== stitched) stitched.recycle()
            progress?.invoke(75)

            // 6. Tinh chỉnh chi tiết LUNA. 4I + bộ lọc màu AI (ưu tiên giữ nguyên độ phân giải gốc sắc nét)
            outBmp = enhanceLuna4iCrisp(outBmp, meta.iso.coerceAtLeast(50), filter) { p ->
                progress?.invoke(75 + p * 17 / 100)
            }
            progress?.invoke(92)

            // 7. Lưu ảnh + ghép khung watermark qua đường ống chuẩn của PhotoProcessor
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val base = "XPAN_${stamp}_PANO"
            val uprightMeta = CameraController.ShotMeta(
                meta.exposureNs, meta.iso, meta.aperture, meta.focalMm, meta.eq35, 1f, 0
            )
            return PhotoProcessor.savePreparedBitmap(
                ctx = ctx,
                bmpIn = outBmp,
                meta = uprightMeta,
                prefs = prefs,
                baseName = base,
                engineTag = "PANO",
                lunaLogoText = "LUNA. PANO",
                progress = { p -> progress?.invoke(92 + p * 8 / 100) }
            )
        } finally {
            for (b in bitmaps) {
                try { if (!b.isRecycled) b.recycle() } catch (_: Throwable) {}
            }
        }
    }

    private fun decodeUprightFullSensor(file: File, fallbackRot: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val bw = bounds.outWidth
        val bh = bounds.outHeight
        if (bw <= 0 || bh <= 0) return null
        val longSide = max(bw, bh)
        var sample = 1
        while (longSide / (sample * 2) >= MAX_FRAME_W) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = false
        }
        val raw = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val exifRot = try {
            when (ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }
        } catch (_: Throwable) {
            fallbackRot
        }
        val deg = if (exifRot != 0) exifRot else fallbackRot
        if (deg % 360 == 0) return raw
        val m = Matrix().apply { postRotate(deg.toFloat()) }
        val rot = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, false)
        if (rot !== raw) raw.recycle()
        return rot
    }

    /**
     * Chiếu trụ (Cylindrical Projection) + khử nghiêng tay (roll) trong 1 lượt lấy mẫu Catmull-Rom duy nhất.
     * - Triệt tiêu méo phối cảnh góc rộng khi lia tay -> các khung chồng lấp khớp từ đỉnh tới đáy.
     * - Nội suy Catmull-Rom bicubic (4x4) bảo toàn độ sắc nét micro-contrast, không bị mờ như bilinear.
     */
    private fun projectCylindricalBicubic(
        src: Bitmap,
        hFovDeg: Float,
        rollDeg: Float,
        forceW: Int,
        forceH: Int
    ): Pair<Bitmap, Double> {
        val sw = src.width
        val sh = src.height
        val srcPx = IntArray(sw * sh)
        src.getPixels(srcPx, 0, sw, 0, 0, sw, sh)

        val halfFovRad = (hFovDeg.toDouble() * PI / 180.0) * 0.5
        val f = (sw * 0.5) / tan(halfFovRad)
        val thetaMax = atan((sw * 0.5 - 2.0) / f)

        // Kích thước nội tiếp an toàn (không có viền cong đen trên/dưới hay góc đen do roll)
        val absRollRad = abs(rollDeg.toDouble() * PI / 180.0)
        val rollMargin = (1.0 - sin(absRollRad) * (sw.toDouble() / sh + sh.toDouble() / sw) * 0.36).coerceIn(0.86, 1.0)
        val autoW = (((2.0 * f * thetaMax * rollMargin).toInt()) / 2) * 2
        val autoH = (((sh * cos(thetaMax) * rollMargin).toInt()) / 2) * 2
        val dw = if (forceW > 0) forceW else autoW.coerceIn(sw / 2, sw)
        val dh = if (forceH > 0) forceH else autoH.coerceIn(sh / 2, sh)

        val dstPx = IntArray(dw * dh)
        val scx = (sw - 1) * 0.5
        val scy = (sh - 1) * 0.5
        val dcx = (dw - 1) * 0.5
        val dcy = (dh - 1) * 0.5

        // Khử roll: xoay ảnh ngược chiều rollDeg -> ánh xạ ngược dùng +rollRad
        val rollRad = rollDeg.toDouble() * PI / 180.0
        val cosR = cos(rollRad)
        val sinR = sin(rollRad)

        // Tính trước bảng tan(theta) và 1/cos(theta) theo từng cột x (rất nhanh)
        val tanTable = DoubleArray(dw)
        val invCosTable = DoubleArray(dw)
        for (x in 0 until dw) {
            val theta = (x - dcx) / f
            tanTable[x] = f * tan(theta)
            invCosTable[x] = 1.0 / cos(theta)
        }

        val maxX = sw - 1
        val maxY = sh - 1
        java.util.stream.IntStream.range(0, dh).parallel().forEach { y ->
            val dy = y - dcy
            val rowOff = y * dw
            for (x in 0 until dw) {
                val rx = tanTable[x]
                val ry = dy * invCosTable[x]
                val sx = (scx + rx * cosR - ry * sinR).coerceIn(0.0, maxX.toDouble())
                val sy = (scy + rx * sinR + ry * cosR).coerceIn(0.0, maxY.toDouble())
                dstPx[rowOff + x] = sampleCatmullRom(srcPx, sw, sh, sx, sy)
            }
        }

        val dst = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888)
        dst.setPixels(dstPx, 0, dw, 0, 0, dw, dh)
        return dst to f
    }

    /** Lấy mẫu nội suy Catmull-Rom 4x4 sắc nét (a = -0.5). */
    private fun sampleCatmullRom(px: IntArray, w: Int, h: Int, sx: Double, sy: Double): Int {
        val ix = floor(sx).toInt()
        val iy = floor(sy).toInt()
        val fx = (sx - ix).toFloat()
        val fy = (sy - iy).toFloat()

        // Trọng số Catmull-Rom theo X
        val fx2 = fx * fx
        val fx3 = fx2 * fx
        val wx0 = -0.5f * fx + fx2 - 0.5f * fx3
        val wx1 = 1f - 2.5f * fx2 + 1.5f * fx3
        val wx2 = 0.5f * fx + 2f * fx2 - 1.5f * fx3
        val wx3 = -0.5f * fx2 + 0.5f * fx3

        // Trọng số Catmull-Rom theo Y
        val fy2 = fy * fy
        val fy3 = fy2 * fy
        val wy0 = -0.5f * fy + fy2 - 0.5f * fy3
        val wy1 = 1f - 2.5f * fy2 + 1.5f * fy3
        val wy2 = 0.5f * fy + 2f * fy2 - 1.5f * fy3
        val wy3 = -0.5f * fy2 + 0.5f * fy3

        val maxX = w - 1
        val maxY = h - 1
        val x0 = (ix - 1).coerceIn(0, maxX)
        val x1 = ix.coerceIn(0, maxX)
        val x2 = (ix + 1).coerceIn(0, maxX)
        val x3 = (ix + 2).coerceIn(0, maxX)

        var rSum = 0f
        var gSum = 0f
        var bSum = 0f
        for (j in 0..3) {
            val wy = when (j) { 0 -> wy0; 1 -> wy1; 2 -> wy2; else -> wy3 }
            val yy = (iy - 1 + j).coerceIn(0, maxY) * w
            val c0 = px[yy + x0]
            val c1 = px[yy + x1]
            val c2 = px[yy + x2]
            val c3 = px[yy + x3]

            val rRow = ((c0 ushr 16) and 0xFF) * wx0 + ((c1 ushr 16) and 0xFF) * wx1 +
                ((c2 ushr 16) and 0xFF) * wx2 + ((c3 ushr 16) and 0xFF) * wx3
            val gRow = ((c0 ushr 8) and 0xFF) * wx0 + ((c1 ushr 8) and 0xFF) * wx1 +
                ((c2 ushr 8) and 0xFF) * wx2 + ((c3 ushr 8) and 0xFF) * wx3
            val bRow = (c0 and 0xFF) * wx0 + (c1 and 0xFF) * wx1 +
                (c2 and 0xFF) * wx2 + (c3 and 0xFF) * wx3

            rSum += rRow * wy
            gSum += gRow * wy
            bSum += bRow * wy
        }
        val rr = rSum.roundToInt().coerceIn(0, 255)
        val rg = gSum.roundToInt().coerceIn(0, 255)
        val rb = bSum.roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (rr shl 16) or (rg shl 8) or rb
    }

    private data class AlignResult(val dx: Float, val dy: Float, val score: Float)

    private fun toFeatureSmall(b: Bitmap, targetW: Int, edgeEnhance: Boolean): Pair<FloatArray, Pair<Int, Int>> {
        val sw = targetW.coerceAtMost(b.width)
        val sh = max(16, (b.height.toLong() * sw / b.width).toInt())
        val small = Bitmap.createScaledBitmap(b, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== b) small.recycle()
        val luma = FloatArray(sw * sh)
        for (i in px.indices) {
            val c = px[i]
            luma[i] = 0.299f * ((c ushr 16) and 0xFF) + 0.587f * ((c ushr 8) and 0xFF) + 0.114f * (c and 0xFF)
        }
        if (!edgeEnhance) return luma to (sw to sh)
        // Tăng trọng số cấu trúc cạnh Sobel để căn chỉnh khóa cực chuẩn vào vật thể có chi tiết thay vì tường trắng
        val feat = FloatArray(sw * sh)
        for (y in 1 until sh - 1) {
            val rU = (y - 1) * sw
            val rC = y * sw
            val rD = (y + 1) * sw
            for (x in 1 until sw - 1) {
                val gx = -luma[rU + x - 1] + luma[rU + x + 1] - 2f * luma[rC + x - 1] + 2f * luma[rC + x + 1] - luma[rD + x - 1] + luma[rD + x + 1]
                val gy = -luma[rU + x - 1] - 2f * luma[rU + x] - luma[rU + x + 1] + luma[rD + x - 1] + 2f * luma[rD + x] + luma[rD + x + 1]
                val mag = (abs(gx) + abs(gy)) * 0.25f
                feat[rC + x] = luma[rC + x] * 0.55f + mag * 0.45f
            }
        }
        return feat to (sw to sh)
    }

    /** Căn chỉnh 2D 3 tầng (240 -> 560 -> 1280px) ZNCC tăng cường cạnh + nội suy đỉnh parabol dưới pixel. */
    private fun alignPairMultiScale(a: Bitmap, b: Bitmap, predDx: Float, predDy: Float): AlignResult {
        // Tầng 1: quét rộng ở 240px
        val cW = 240
        val scale1 = cW.toFloat() / a.width.toFloat()
        val (la1, dim1) = toFeatureSmall(a, cW, edgeEnhance = false)
        val (lb1, _) = toFeatureSmall(b, cW, edgeEnhance = false)
        val w1 = dim1.first; val h1 = dim1.second

        val cx0 = (predDx * scale1).roundToInt()
        val cy0 = (predDy * scale1).roundToInt()
        val radX = max(20, (w1 * 0.28f).roundToInt())
        val radY = max(12, (h1 * 0.16f).roundToInt())

        var bestX1 = cx0; var bestY1 = cy0; var best1 = -1f
        val minDx = max(8, cx0 - radX)
        val maxDx = min((w1 * 0.80f).toInt(), cx0 + radX)
        val minDy = max(-(h1 * 0.22f).toInt(), cy0 - radY)
        val maxDy = min((h1 * 0.22f).toInt(), cy0 + radY)

        var dx = minDx
        while (dx <= maxDx) {
            var dy = minDy
            while (dy <= maxDy) {
                val sc = zncc(la1, lb1, w1, h1, dx, dy, step = 2)
                if (sc > best1) { best1 = sc; bestX1 = dx; bestY1 = dy }
                dy += 2
            }
            dx += 2
        }

        // Tầng 2: tinh chỉnh 560px có tăng cường cạnh
        val mW = 560
        val scale2 = mW.toFloat() / a.width.toFloat()
        val (la2, dim2) = toFeatureSmall(a, mW, edgeEnhance = true)
        val (lb2, _) = toFeatureSmall(b, mW, edgeEnhance = true)
        val w2 = dim2.first; val h2 = dim2.second
        val x2Start = (bestX1 * (scale2 / scale1)).roundToInt()
        val y2Start = (bestY1 * (scale2 / scale1)).roundToInt()

        var bestX2 = x2Start; var bestY2 = y2Start; var best2 = -1f
        for (ox in -6..6) {
            for (oy in -6..6) {
                val sc = zncc(la2, lb2, w2, h2, x2Start + ox, y2Start + oy, step = 2)
                if (sc > best2) { best2 = sc; bestX2 = x2Start + ox; bestY2 = y2Start + oy }
            }
        }

        // Tầng 3: siêu tinh chỉnh ở 1280px (~1/3 độ phân giải gốc -> sai số < 0.3px)
        val fW = 1280
        val scale3 = fW.toFloat() / a.width.toFloat()
        val (la3, dim3) = toFeatureSmall(a, fW, edgeEnhance = true)
        val (lb3, _) = toFeatureSmall(b, fW, edgeEnhance = true)
        val w3 = dim3.first; val h3 = dim3.second
        val x3Start = (bestX2 * (scale3 / scale2)).roundToInt()
        val y3Start = (bestY2 * (scale3 / scale2)).roundToInt()

        var bestX3 = x3Start; var bestY3 = y3Start; var best3 = -1f
        for (ox in -4..4) {
            for (oy in -4..4) {
                val sc = zncc(la3, lb3, w3, h3, x3Start + ox, y3Start + oy, step = 3)
                if (sc > best3) { best3 = sc; bestX3 = x3Start + ox; bestY3 = y3Start + oy }
            }
        }

        // Nội suy đỉnh parabol dưới pixel theo cả 2 trục X, Y tại tầng 1280px
        val sL = zncc(la3, lb3, w3, h3, bestX3 - 1, bestY3, step = 2)
        val sC = zncc(la3, lb3, w3, h3, bestX3, bestY3, step = 2)
        val sR = zncc(la3, lb3, w3, h3, bestX3 + 1, bestY3, step = 2)
        val sU = zncc(la3, lb3, w3, h3, bestX3, bestY3 - 1, step = 2)
        val sD = zncc(la3, lb3, w3, h3, bestX3, bestY3 + 1, step = 2)

        val denomX = (sL - 2f * sC + sR)
        val subX = if (abs(denomX) > 1e-5f) ((sL - sR) / (2f * denomX)).coerceIn(-0.5f, 0.5f) else 0f
        val denomY = (sU - 2f * sC + sD)
        val subY = if (abs(denomY) > 1e-5f) ((sU - sD) / (2f * denomY)).coerceIn(-0.5f, 0.5f) else 0f

        return AlignResult(
            dx = (bestX3 + subX) / scale3,
            dy = (bestY3 + subY) / scale3,
            score = max(best2, max(best3, sC))
        )
    }

    private fun zncc(a: FloatArray, b: FloatArray, w: Int, h: Int, dx: Int, dy: Int, step: Int): Float {
        val xStart = max(1, dx + 1)
        val xEnd = min(w - 1, w + dx - 1)
        val yStart = max(1, dy + 1)
        val yEnd = min(h - 1, h + dy - 1)
        if (xEnd - xStart < w / 7 || yEnd - yStart < h / 2) return -1f
        var sumA = 0.0
        var sumB = 0.0
        var count = 0
        var y = yStart
        while (y < yEnd) {
            val rowA = y * w
            val rowB = (y - dy) * w - dx
            var x = xStart
            while (x < xEnd) {
                sumA += a[rowA + x]
                sumB += b[rowB + x]
                count++
                x += step
            }
            y += step
        }
        if (count < 40) return -1f
        val meanA = (sumA / count).toFloat()
        val meanB = (sumB / count).toFloat()
        var num = 0.0
        var denA = 0.0
        var denB = 0.0
        y = yStart
        while (y < yEnd) {
            val rowA = y * w
            val rowB = (y - dy) * w - dx
            var x = xStart
            while (x < xEnd) {
                val da = a[rowA + x] - meanA
                val db = b[rowB + x] - meanB
                num += da * db
                denA += da * da
                denB += db * db
                x += step
            }
            y += step
        }
        val denom = sqrt(denA * denB)
        return if (denom > 1e-4) (num / denom).toFloat() else -1f
    }

    private fun estimateOverlapGain(a: Bitmap, b: Bitmap, dx: Int, dy: Int): FloatArray {
        val w = a.width
        val h = a.height
        val xStart = max(0, dx)
        val xEnd = min(w, w + dx)
        val yStart = max(0, dy)
        val yEnd = min(h, h + dy)
        if (xEnd - xStart < 32 || yEnd - yStart < 32) return floatArrayOf(1f, 1f, 1f)
        val stepX = max(4, (xEnd - xStart) / 48)
        val stepY = max(4, (yEnd - yStart) / 36)
        var rA = 0.0; var gA = 0.0; var bA = 0.0
        var rB = 0.0; var gB = 0.0; var bB = 0.0
        var y = yStart
        while (y < yEnd) {
            var x = xStart
            while (x < xEnd) {
                val ca = a.getPixel(x, y)
                val cb = b.getPixel(x - dx, y - dy)
                rA += (ca ushr 16) and 0xFF; gA += (ca ushr 8) and 0xFF; bA += ca and 0xFF
                rB += (cb ushr 16) and 0xFF; gB += (cb ushr 8) and 0xFF; bB += cb and 0xFF
                x += stepX
            }
            y += stepY
        }
        return floatArrayOf(
            if (rB > 100.0) (rA / rB).toFloat().coerceIn(0.88f, 1.14f) else 1f,
            if (gB > 100.0) (gA / gB).toFloat().coerceIn(0.88f, 1.14f) else 1f,
            if (bB > 100.0) (bA / bB).toFloat().coerceIn(0.88f, 1.14f) else 1f
        )
    }

    /**
     * Ghép chuỗi khung bằng đường nối DP nhận diện cạnh + hòa trộn 2 dải tần (2-Band Blending):
     * - Dải tần thấp (ánh sáng / tối góc): chuyển mượt trong dải rộng ±56px -> hoàn toàn không lộ vệt sáng.
     * - Dải tần cao (chi tiết cạnh / kết cấu): chuyển gọn trong ±6px dọc đường nối DP -> triệt tiêu bóng ma
     *   và giữ nguyên 100% độ sắc nét ở vùng chồng lấp.
     */
    private fun composeTwoBandSeam(
        bmps: List<Bitmap>,
        oxList: List<Float>,
        oyList: List<Float>,
        gains: Array<FloatArray>,
        progress: (Int) -> Unit
    ): Bitmap {
        val fw = bmps[0].width
        val fh = bmps[0].height
        val n = bmps.size
        if (n == 1) return bmps[0].copy(Bitmap.Config.ARGB_8888, true)

        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (i in 0 until n) {
            minY = min(minY, oyList[i])
            maxY = max(maxY, oyList[i])
        }
        val validTop = maxY.roundToInt()
        val validBottom = (minY + fh).roundToInt()
        val outH = (validBottom - validTop).coerceIn(fh / 2, fh)
        val outW = (oxList.last() + fw).roundToInt().coerceAtLeast(fw)

        // Tìm đường nối DP tối ưu (màu + gradient cạnh) giữa từng cặp khung kề nhau
        val seams = Array(n - 1) { IntArray(outH) }
        val ovLefts = IntArray(n - 1)
        val ovRights = IntArray(n - 1)
        for (k in 1 until n) {
            val oxPrev = oxList[k - 1].roundToInt()
            val oxCurr = oxList[k].roundToInt()
            val ovL = max(oxPrev, oxCurr)
            val ovR = min(oxPrev + fw, oxCurr + fw)
            ovLefts[k - 1] = ovL
            ovRights[k - 1] = ovR
            seams[k - 1] = findOptimalSeamGradient(
                bmps[k - 1], bmps[k],
                oxPrev, oyList[k - 1].roundToInt(),
                oxCurr, oyList[k].roundToInt(),
                validTop, outH, ovL, ovR
            )
            progress(k * 28 / (n - 1))
        }

        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val rowBuf = IntArray(outW)
        val frameRows = Array(n) { IntArray(fw) }
        val oxInt = IntArray(n) { oxList[it].roundToInt() }
        val oyInt = IntArray(n) { oyList[it].roundToInt() }

        // Bộ đệm tạm cho lọc thông thấp 1D (O(1) cửa sổ trượt)
        val maxBand = 320
        val c1R = FloatArray(maxBand); val c1G = FloatArray(maxBand); val c1B = FloatArray(maxBand)
        val c2R = FloatArray(maxBand); val c2G = FloatArray(maxBand); val c2B = FloatArray(maxBand)
        val lo1R = FloatArray(maxBand); val lo1G = FloatArray(maxBand); val lo1B = FloatArray(maxBand)
        val lo2R = FloatArray(maxBand); val lo2G = FloatArray(maxBand); val lo2B = FloatArray(maxBand)

        for (y in 0 until outH) {
            val gy = validTop + y
            for (k in 0 until n) {
                val sy = (gy - oyInt[k]).coerceIn(0, fh - 1)
                bmps[k].getPixels(frameRows[k], 0, fw, 0, sy, fw, 1)
            }
            // Vẽ khung 0
            val r0 = frameRows[0]
            val start0 = oxInt[0]
            val len0 = min(fw, outW - start0)
            if (len0 > 0) System.arraycopy(r0, 0, rowBuf, start0, len0)

            // Hòa trộn 2 dải tần từng khung tiếp theo
            for (k in 1 until n) {
                val ox = oxInt[k]
                val seamX = seams[k - 1][y]
                val ovW = max(16, ovRights[k - 1] - ovLefts[k - 1])
                val halfLow = (ovW * 0.14f).roundToInt().coerceIn(36, 72)
                val halfHigh = (ovW * 0.015f).roundToInt().coerceIn(5, 8)
                val pad = 24

                val bLeft = max(ox, seamX - halfLow)
                val bRight = min(min(outW, ox + fw), seamX + halfLow)
                val rk = frameRows[k]
                val gr = gains[k][0]; val gg = gains[k][1]; val gb = gains[k][2]

                if (bRight > bLeft) {
                    val regL = max(ox, bLeft - pad)
                    val regR = min(min(outW, ox + fw), bRight + pad)
                    val len = min(maxBand, regR - regL)
                    if (len > 0) {
                        for (i in 0 until len) {
                            val gx = regL + i
                            val p1 = rowBuf[gx]
                            val p2 = rk[gx - ox]
                            c1R[i] = ((p1 ushr 16) and 0xFF).toFloat()
                            c1G[i] = ((p1 ushr 8) and 0xFF).toFloat()
                            c1B[i] = (p1 and 0xFF).toFloat()
                            c2R[i] = (((p2 ushr 16) and 0xFF) * gr).coerceIn(0f, 255f)
                            c2G[i] = (((p2 ushr 8) and 0xFF) * gg).coerceIn(0f, 255f)
                            c2B[i] = ((p2 and 0xFF) * gb).coerceIn(0f, 255f)
                        }
                        val blurR = min(20, max(4, len / 6))
                        boxBlur1D(c1R, lo1R, len, blurR)
                        boxBlur1D(c1G, lo1G, len, blurR)
                        boxBlur1D(c1B, lo1B, len, blurR)
                        boxBlur1D(c2R, lo2R, len, blurR)
                        boxBlur1D(c2G, lo2G, len, blurR)
                        boxBlur1D(c2B, lo2B, len, blurR)

                        val lowSpan = max(1, bRight - bLeft).toFloat()
                        val hiLeft = seamX - halfHigh
                        val hiSpan = max(1, halfHigh * 2).toFloat()

                        for (gx in bLeft until min(regL + len, bRight)) {
                            val i = gx - regL
                            val tLow = ((gx - bLeft) / lowSpan).coerceIn(0f, 1f)
                            val wLow2 = 0.5f - 0.5f * cos(tLow * PI).toFloat()
                            val wLow1 = 1f - wLow2

                            val tHi = ((gx - hiLeft) / hiSpan).coerceIn(0f, 1f)
                            val wHi2 = 0.5f - 0.5f * cos(tHi * PI).toFloat()
                            val wHi1 = 1f - wHi2

                            val rLow = lo1R[i] * wLow1 + lo2R[i] * wLow2
                            val gLow = lo1G[i] * wLow1 + lo2G[i] * wLow2
                            val bLow = lo1B[i] * wLow1 + lo2B[i] * wLow2

                            val rHi = (c1R[i] - lo1R[i]) * wHi1 + (c2R[i] - lo2R[i]) * wHi2
                            val gHi = (c1G[i] - lo1G[i]) * wHi1 + (c2G[i] - lo2G[i]) * wHi2
                            val bHi = (c1B[i] - lo1B[i]) * wHi1 + (c2B[i] - lo2B[i]) * wHi2

                            val rr = (rLow + rHi).roundToInt().coerceIn(0, 255)
                            val rg = (gLow + gHi).roundToInt().coerceIn(0, 255)
                            val rb = (bLow + bHi).roundToInt().coerceIn(0, 255)
                            rowBuf[gx] = (0xFF shl 24) or (rr shl 16) or (rg shl 8) or rb
                        }
                    }
                }

                // Phần thuần khung k bên phải vùng hòa trộn
                for (x in max(ox, bRight) until min(outW, ox + fw)) {
                    val sx = x - ox
                    val c2 = rk[sx]
                    val rr = (((c2 ushr 16) and 0xFF) * gr).roundToInt().coerceIn(0, 255)
                    val rg = (((c2 ushr 8) and 0xFF) * gg).roundToInt().coerceIn(0, 255)
                    val rb = ((c2 and 0xFF) * gb).roundToInt().coerceIn(0, 255)
                    rowBuf[x] = (0xFF shl 24) or (rr shl 16) or (rg shl 8) or rb
                }
            }
            out.setPixels(rowBuf, 0, outW, 0, y, outW, 1)
            if (y % 64 == 0) progress(28 + (y * 72 / max(1, outH)))
        }
        return out
    }

    /** Lọc trung bình trượt 1D O(N) để tách dải tần thấp cho 2-Band Blending. */
    private fun boxBlur1D(src: FloatArray, dst: FloatArray, len: Int, radius: Int) {
        var acc = 0f
        val win = radius * 2 + 1
        for (k in -radius..radius) {
            acc += src[k.coerceIn(0, len - 1)]
        }
        dst[0] = acc / win
        for (i in 1 until len) {
            val outIdx = (i - radius - 1).coerceIn(0, len - 1)
            val inIdx = (i + radius).coerceIn(0, len - 1)
            acc += src[inIdx] - src[outIdx]
            dst[i] = acc / win
        }
    }

    /** Tìm đường nối dọc tối ưu (Dynamic Programming) kết hợp sai lệch màu + gradient cạnh. */
    private fun findOptimalSeamGradient(
        a: Bitmap, b: Bitmap,
        oxA: Int, oyA: Int,
        oxB: Int, oyB: Int,
        validTop: Int, outH: Int,
        ovL: Int, ovR: Int
    ): IntArray {
        val mid = (ovL + ovR) / 2
        val ovW = ovR - ovL
        if (ovW < 32) return IntArray(outH) { mid }

        val cols = 96
        val rows = 144
        val cost = Array(rows) { FloatArray(cols) }
        val back = Array(rows) { IntArray(cols) }
        val margin = (ovW * 0.12f).toInt()
        val span = max(12, ovW - 2 * margin)

        // Tính bảng độ sáng cục bộ để đo sai lệch gradient cạnh
        val lumaA = Array(rows) { FloatArray(cols) }
        val lumaB = Array(rows) { FloatArray(cols) }
        val colorDiff = Array(rows) { FloatArray(cols) }

        for (r in 0 until rows) {
            val gy = validTop + (r * (outH - 1) / max(1, rows - 1))
            val ya = (gy - oyA).coerceIn(0, a.height - 1)
            val yb = (gy - oyB).coerceIn(0, b.height - 1)
            for (c in 0 until cols) {
                val gx = ovL + margin + (c * span / max(1, cols - 1))
                val xa = (gx - oxA).coerceIn(0, a.width - 1)
                val xb = (gx - oxB).coerceIn(0, b.width - 1)
                val ca = a.getPixel(xa, ya)
                val cb = b.getPixel(xb, yb)
                val ra = (ca ushr 16) and 0xFF; val ga = (ca ushr 8) and 0xFF; val ba = ca and 0xFF
                val rb = (cb ushr 16) and 0xFF; val gb = (cb ushr 8) and 0xFF; val bb = cb and 0xFF
                lumaA[r][c] = 0.299f * ra + 0.587f * ga + 0.114f * ba
                lumaB[r][c] = 0.299f * rb + 0.587f * gb + 0.114f * bb
                colorDiff[r][c] = abs(ra - rb) * 0.30f + abs(ga - gb) * 0.55f + abs(ba - bb) * 0.15f
            }
        }

        for (r in 0 until rows) {
            val rU = max(0, r - 1)
            val rD = min(rows - 1, r + 1)
            for (c in 0 until cols) {
                val cL = max(0, c - 1)
                val cR = min(cols - 1, c + 1)
                val gradAx = lumaA[r][cR] - lumaA[r][cL]
                val gradAy = lumaA[rD][c] - lumaA[rU][c]
                val gradBx = lumaB[r][cR] - lumaB[r][cL]
                val gradBy = lumaB[rD][c] - lumaB[rU][c]
                val gradDiff = (abs(gradAx - gradBx) + abs(gradAy - gradBy)) * 0.65f
                val centerBias = abs(c - cols / 2f) * 0.45f
                val energy = colorDiff[r][c] + gradDiff + centerBias

                if (r == 0) {
                    cost[0][c] = energy
                } else {
                    var bestP = c
                    var bestV = cost[r - 1][c]
                    if (c > 0) {
                        val vL = cost[r - 1][c - 1] + 1.2f
                        if (vL < bestV) { bestV = vL; bestP = c - 1 }
                    }
                    if (c + 1 < cols) {
                        val vR = cost[r - 1][c + 1] + 1.2f
                        if (vR < bestV) { bestV = vR; bestP = c + 1 }
                    }
                    cost[r][c] = energy + bestV
                    back[r][c] = bestP
                }
            }
        }

        var bestEnd = cols / 2
        var bestVal = Float.POSITIVE_INFINITY
        for (c in 0 until cols) {
            if (cost[rows - 1][c] < bestVal) { bestVal = cost[rows - 1][c]; bestEnd = c }
        }
        val coarseX = FloatArray(rows)
        var cur = bestEnd
        for (r in rows - 1 downTo 0) {
            coarseX[r] = (ovL + margin + (cur * span / max(1, cols - 1))).toFloat()
            cur = back[r][cur]
        }

        // Làm mượt nhẹ đường nối để tránh răng cưa cục bộ
        val smoothX = FloatArray(rows)
        for (r in 0 until rows) {
            var s = 0f; var cnt = 0
            for (k in -2..2) {
                val rr = (r + k).coerceIn(0, rows - 1)
                s += coarseX[rr]; cnt++
            }
            smoothX[r] = s / cnt
        }

        val seam = IntArray(outH)
        for (y in 0 until outH) {
            val rf = y.toFloat() * (rows - 1) / max(1, outH - 1)
            val r0 = rf.toInt().coerceIn(0, rows - 2)
            val frac = rf - r0
            seam[y] = (smoothX[r0] * (1f - frac) + smoothX[r0 + 1] * frac).roundToInt()
        }
        return seam
    }

    /** Cắt khung lớn nhất chuẩn tỷ lệ XPAN 65:24 (2.70833). */
    private fun cropExactXpan6524(src: Bitmap): Bitmap {
        val targetRatio = 65f / 24f
        val w = src.width
        val h = src.height
        val curRatio = w.toFloat() / h.toFloat()
        var cw = w
        var ch = h
        if (curRatio > targetRatio) {
            cw = (h * targetRatio).roundToInt().coerceAtMost(w)
        } else {
            ch = (w / targetRatio).roundToInt().coerceAtMost(h)
        }
        cw = (cw / 2) * 2
        ch = (ch / 2) * 2
        val x0 = max(0, (w - cw) / 2)
        val y0 = max(0, (h - ch) / 2)
        if (x0 == 0 && y0 == 0 && cw == w && ch == h) return src
        return Bitmap.createBitmap(src, x0, y0, cw, ch)
    }

    /** Tinh chỉnh chi tiết sắc nét LUNA. 4I + bộ lọc màu AI (tránh kéo phóng mờ ảnh gốc). */
    private fun enhanceLuna4iCrisp(
        src: Bitmap,
        iso: Int,
        filter: XpanFilter,
        progress: (Int) -> Unit
    ): Bitmap {
        var bmp = src
        MultiFrame.coreCap = 8

        // 1) Áp dụng bộ lọc màu hiện tại song song 8 nhân (nếu không phải bộ lọc gốc)
        if (!filter.isIdentity && !filter.isPureAi) {
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val proc = filter.processor()
            val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
            val chunk = (px.size + cores - 1) / cores
            java.util.stream.IntStream.range(0, cores).parallel().forEach { k ->
                val from = k * chunk
                val to = min(px.size, from + chunk)
                if (from < to) proc(px, from, to)
            }
            bmp.setPixels(px, 0, w, 0, 0, w, h)
        }
        progress(25)

        // 2) Khử nhiễu màu nhẹ (chỉ kênh sắc độ, không làm mềm kênh độ sáng) + phục hồi vi chi tiết 1px chống quầng
        try {
            if (iso >= 250) MultiFrame.denoiseChroma(bmp, if (iso >= 800) 0.78f else 0.60f)
            val sharpAmt = (1.18f + filter.sharp * 0.48f).coerceIn(0.95f, 1.68f)
            val refined = MultiFrame.refine(bmp, sharpAmt, 7.5f, MultiFrame.K_FINE)
            if (refined !== bmp) { bmp.recycle(); bmp = refined }
        } catch (_: Throwable) {}
        progress(58)

        if (filter.aiMode != LunaAi.MODE_NONE) {
            try {
                val aiOut = LunaAi.applyColorMode(bmp, iso, filter.aiMode, filter.aiAmt)
                if (aiOut != null && aiOut !== bmp) { bmp.recycle(); bmp = aiOut }
            } catch (_: Throwable) {}
        }
        progress(78)

        // 3) Chỉ nâng nhẹ Lanczos-3 nếu chiều rộng gốc < 5200px; nếu đã đủ lớn thì giữ 100% pixel gốc siêu nét
        if (bmp.width < TARGET_MIN_WIDTH) {
            val srScale = min(MAX_SR_SCALE, TARGET_MIN_WIDTH.toFloat() / bmp.width.toFloat())
            if (srScale > 1.04f) {
                try {
                    val tw = ((bmp.width * srScale).roundToInt() / 2) * 2
                    val th = ((bmp.height * srScale).roundToInt() / 2) * 2
                    val up = MultiFrame.upscale(bmp, tw, th)
                    if (up !== bmp) { bmp.recycle(); bmp = up }
                } catch (_: Throwable) {}
            }
        }
        progress(92)

        bmp = FilmFx.apply(bmp, filter)
        progress(100)
        return bmp
    }
}
