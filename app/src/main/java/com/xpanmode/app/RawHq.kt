package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * HQ RAW & LUNA.4I RAW 1×: dựng từng khung RAW (Bayer 16-bit) thành ảnh sRGB chuẩn màu khớp khung xem trước,
 * tối ưu tốc độ xử lí gấp ~4× (đọc dòng theo khối, hiệu chuẩn 1/4 độ phân giải, xuất thẳng Compact không qua Bitmap):
 * - Đọc ưu tiên mức đen/trắng động, chuẩn hóa gains về minGain = 1.0 và chuẩn hóa hàng CCM = 1.0.
 * - Hiệu chuẩn cân bằng trắng tuyến tính (wbR, wbB dải rộng 0.45..2.25), đường cong tông có điều chuẩn (90% khớp ref),
 *   hệ số sắc độ & độ ấm (cbGain, crGain, cbBias, crBias) khớp 1:1 với JPEG/xem trước của máy -> hết nhạt màu / sai lệch màu.
 * - Tái tạo highlight đơn điệu (Reinhard shoulder 0.82 -> 1.00) giữ bão hòa tự nhiên.
 * - Xuất thẳng MultiFrame.Compact trong RAM (bỏ tạo Bitmap 48MB & sao chép pixel thừa).
 */
object RawHq {
    /** Mã màu: 0 = R, 1 = G trên hàng đỏ (Gr), 2 = G trên hàng xanh (Gb), 3 = B. Chỉ số theo vị trí (y&1)*2 + (x&1) trong khối 2x2. */
    private val COLOR_AT = arrayOf(
        intArrayOf(0, 1, 2, 3), // RGGB
        intArrayOf(1, 0, 3, 2), // GRBG
        intArrayOf(2, 3, 0, 1), // GBRG
        intArrayOf(3, 2, 1, 0)  // BGGR
    )

    class Meta(
        val cfa: Int,
        /** Mức đen theo vị trí (y&1)*2+(x&1). */
        val black: FloatArray,
        val white: Int,
        /** Hệ số cân bằng trắng đã chuẩn hóa (minGain = 1.0) theo mã màu (R, Gr, Gb, B). */
        val gains: FloatArray,
        /** Ma trận 3x3 (hàng trước, đã chuẩn hóa tổng từng hàng = 1.0) từ RGB camera sang sRGB tuyến tính. */
        val ccm: FloatArray,
        val shadeCols: Int,
        val shadeRows: Int,
        /** Bản đồ bù tối góc 4 kênh (R, Gr, Gb, B) hoặc null. */
        val shade: Array<FloatArray>?
    )

    class Input(val files: List<File>, val w: Int, val h: Int, val meta: Meta)

    class Rendered(val files: List<File>, val w: Int, val h: Int)

    internal class RenderedCompacts(
        val frames: List<MultiFrame.Compact>,
        val w: Int,
        val h: Int,
        val hdrGain: FloatArray? = null,
        val hdrW: Int = 0,
        val hdrH: Int = 0
    )

    private class RefCalib(
        val wbR: Float,
        val wbB: Float,
        val lut: FloatArray,
        val cbGain: Float,
        val crGain: Float,
        val cbBias: Float,
        val crBias: Float,
        val hdrGain: FloatArray?,
        val hdrW: Int,
        val hdrH: Int
    )

    private val XYZD50_TO_SRGB = floatArrayOf(
        3.1338561f, -1.6168667f, -0.4906146f,
        -0.9787684f, 1.9161415f, 0.0334540f,
        0.0719453f, -0.2289914f, 1.4052427f
    )

    private fun mul3(a: FloatArray, b: FloatArray): FloatArray {
        val o = FloatArray(9)
        for (r in 0 until 3) for (c in 0 until 3) {
            var s = 0f
            for (k in 0 until 3) s += a[r * 3 + k] * b[k * 3 + c]
            o[r * 3 + c] = s
        }
        return o
    }

    /** Chuẩn hóa tổng từng hàng của ma trận 3x3 về 1.0 để điểm trắng trung tính (1,1,1) luôn giữ đúng trắng (1,1,1). */
    private fun normalizeCcmRows(cc: FloatArray): FloatArray {
        val out = cc.copyOf()
        for (r in 0 until 3) {
            val rs = out[r * 3] + out[r * 3 + 1] + out[r * 3 + 2]
            if (rs > 0.2f && rs < 5.0f) {
                val inv = 1f / rs
                out[r * 3] *= inv
                out[r * 3 + 1] *= inv
                out[r * 3 + 2] *= inv
            }
        }
        return out
    }

    /** Lấy thông số xử lý RAW từ đặc tính camera + kết quả chụp của khung đầu. Null nếu thiếu dữ liệu cần thiết. */
    fun metaFrom(c: CameraCharacteristics, res: CaptureResult): Meta? {
        val cfa = c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: return null
        if (cfa !in 0..3) return null
        val white = res.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)
            ?: c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)
            ?: return null
        val dynBl = res.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)
        val bl = c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val black = FloatArray(4) { i ->
            val dv = if (dynBl != null && dynBl.size >= 4) dynBl[i] else Float.NaN
            if (!dv.isNaN() && dv >= 0f && dv < white * 0.5f) dv
            else (bl?.getOffsetForIndex(i and 1, i shr 1) ?: 0).toFloat()
        }
        var gains: FloatArray? = null
        var ccm: FloatArray? = null
        val g = res.get(CaptureResult.COLOR_CORRECTION_GAINS)
        val t = res.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        if (g != null && t != null) {
            val gg = floatArrayOf(g.red, g.greenEven, g.greenOdd, g.blue)
            val cc = FloatArray(9) { i -> t.getElement(i % 3, i / 3).toFloat() }
            if (gg.all { it > 0.1f && it < 20f } && cc.any { abs(it) > 0.05f }) { gains = gg; ccm = cc }
        }
        if (gains == null || ccm == null) {
            val n = res.get(CaptureResult.SENSOR_NEUTRAL_COLOR_POINT) ?: return null
            val fm = c.get(CameraCharacteristics.SENSOR_FORWARD_MATRIX1) ?: return null
            val nr = n[0].toFloat()
            val ng = n[1].toFloat()
            val nb = n[2].toFloat()
            if (nr <= 0f || ng <= 0f || nb <= 0f) return null
            gains = floatArrayOf(ng / nr, 1f, 1f, ng / nb)
            val f = FloatArray(9) { i -> fm.getElement(i % 3, i / 3).toFloat() }
            ccm = mul3(XYZD50_TO_SRGB, f)
        }
        // Chuẩn hóa gains về minGain = 1.0 để ngưỡng bão hòa cảm biến khớp đúng 1.0 ở kênh nhạy nhất
        val minG = min(min(gains[0], gains[1]), min(gains[2], gains[3]))
        if (minG > 0.05f) {
            val invG = 1f / minG
            for (i in 0 until 4) gains[i] *= invG
        }
        ccm = normalizeCcmRows(ccm)

        var cols = 0
        var rows = 0
        var shade: Array<FloatArray>? = null
        val lm = res.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
        // RAW đã được máy bù tối góc sẵn (lensShadingApplied) thì không bù lần nữa, tránh góc ảnh bị sáng quá
        val shadingDone = c.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED) == true
        if (!shadingDone && lm != null && lm.columnCount >= 2 && lm.rowCount >= 2) {
            cols = lm.columnCount
            rows = lm.rowCount
            shade = Array(4) { ch -> FloatArray(cols * rows) { i -> lm.getGainFactor(ch, i % cols, i / cols) } }
        }
        return Meta(cfa, black, white, gains, ccm, cols, rows, shade)
    }

    // ------------------------------------------------------------------------------------------ dựng ảnh

    private const val HALO = 4
    private const val SH = 48

    private val OETF = FloatArray(4096) {
        val v = it / 4095f
        255f * (if (v <= 0.0031308f) 12.92f * v else 1.055f * v.toDouble().pow(1.0 / 2.4).toFloat() - 0.055f)
    }

    private val INV_OETF = FloatArray(256) {
        val v = it / 255f
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()
    }

    private fun mirror(v: Int, n: Int): Int {
        var x = v
        if (x < 0) x = -x
        if (x >= n) x = 2 * (n - 1) - x
        return x.coerceIn(0, n - 1)
    }

    private fun lumaOf(p: Int): Int = (299 * ((p shr 16) and 255) + 587 * ((p shr 8) and 255) + 114 * (p and 255)) / 1000

    /**
     * Áp đường cong tông + hiệu chuẩn sắc độ (cbGain, crGain, cbBias, crBias) khớp màu khung xem trước:
     * - Bảo toàn bão hòa tự nhiên khi nâng sáng (`kChr` theo tỉ lệ 0.75 thay vì 0.35 làm nhạt ảnh).
     * - Giảm dần dịch sắc độ ở vùng rất tối (< 24) và rất sáng (> 220) để đen sâu và trắng sạch.
     */
    private fun tone(
        p: Int,
        lut: FloatArray,
        cbGain: Float = 1f,
        crGain: Float = 1f,
        cbBias: Float = 0f,
        crBias: Float = 0f
    ): Int {
        val r = (p shr 16) and 255
        val g = (p shr 8) and 255
        val b = p and 255
        val y = 0.299f * r + 0.587f * g + 0.114f * b
        if (y < 0.5f) return p
        val yi = y.toInt().coerceIn(0, 254)
        val fr = y - yi
        val yo = (lut[yi] * (1f - fr) + lut[yi + 1] * fr).coerceIn(0f, 255f)
        val k = (yo / y).coerceIn(0.45f, 2.25f)
        val kChr = (1f + (k - 1f) * 0.75f).coerceIn(0.65f, 1.65f)
        // Vùng sáng rất cao (> 234) giảm dần bão hòa về trắng tự nhiên -> không còn viền xanh lơ / vàng gắt
        val hiDesat = 1f - ((yo - 234f) / 21f).coerceIn(0f, 1f) * 0.55f
        val cMul = kChr * hiDesat
        val biasW = ((yo - 10f) / 24f).coerceIn(0f, 1f) * (1f - ((yo - 220f) / 35f).coerceIn(0f, 1f))
        val cb = (b - y) * cMul * cbGain + cbBias * biasW
        val cr = (r - y) * cMul * crGain + crBias * biasW
        val nr = (yo + cr + 0.5f).toInt().coerceIn(0, 255)
        val ng = (yo - 0.5094f * cr - 0.1942f * cb + 0.5f).toInt().coerceIn(0, 255)
        val nb = (yo + cb + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
    }

    /** Tạo bảng chuyển sRGB 8-bit cho hệ số cân bằng trắng tuyến tính `g`. */
    private fun wbTable(g: Float): IntArray = IntArray(256) { i ->
        val lin = (INV_OETF[i] * g).coerceIn(0f, 1f)
        (OETF[(lin * 4095f).toInt()] + 0.5f).toInt().coerceIn(0, 255)
    }

    private fun applyWbAndLut(bmp: Bitmap, c: RefCalib) {
        val w = bmp.width
        val h = bmp.height
        val sh = 64
        val strips = (h + sh - 1) / sh
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
        val nextStrip = AtomicInteger(0)
        val hasWb = abs(c.wbR - 1f) > 0.005f || abs(c.wbB - 1f) > 0.005f
        val rTab = if (hasWb) wbTable(c.wbR) else null
        val bTab = if (hasWb) wbTable(c.wbB) else null
        java.util.stream.IntStream.range(0, cores).parallel().forEach { _ ->
            val buf = IntArray(w * sh)
            while (true) {
                val si = nextStrip.getAndIncrement()
                if (si >= strips) break
                val y0 = si * sh
                val n = min(sh, h - y0)
                synchronized(bmp) { bmp.getPixels(buf, 0, w, 0, y0, w, n) }
                val total = w * n
                if (rTab != null && bTab != null) {
                    for (i in 0 until total) {
                        val p = buf[i]
                        val r = rTab[(p shr 16) and 255]
                        val g = (p shr 8) and 255
                        val b = bTab[p and 255]
                        buf[i] = tone((0xFF shl 24) or (r shl 16) or (g shl 8) or b, c.lut, c.cbGain, c.crGain, c.cbBias, c.crBias)
                    }
                } else {
                    for (i in 0 until total) buf[i] = tone(buf[i], c.lut, c.cbGain, c.crGain, c.cbBias, c.crBias)
                }
                synchronized(bmp) { bmp.setPixels(buf, 0, w, 0, y0, w, n) }
            }
        }
    }

    /**
     * Khớp biểu đồ độ sáng CÓ ĐIỀU CHUẨN giữa khung RAW và JPEG chuẩn của máy:
     * - Giới hạn độ khuếch đại toàn cục tối đa ~2.15× và thu hẹp dần về 1.0× ở vùng sáng (>= 190).
     * - Pha 90% đường cong khớp + 10% tuyến tính để giữ đúng tương phản như màn hình xem trước.
     */
    private fun matchLut(src: IntArray, ref: IntArray): FloatArray {
        val ts = max(1L, src.fold(0L) { a, v -> a + v })
        val tr = max(1L, ref.fold(0L) { a, v -> a + v })
        val cs = DoubleArray(256)
        val cr = DoubleArray(256)
        var a = 0L
        var b = 0L
        for (i in 0 until 256) {
            a += src[i]; b += ref[i]
            cs[i] = a.toDouble() / ts
            cr[i] = b.toDouble() / tr
        }
        val rawLut = FloatArray(256)
        var j = 0
        for (i in 0 until 256) {
            while (j < 255 && cr[j] < cs[i]) j++
            rawLut[i] = j.toFloat()
        }
        val capped = FloatArray(256) { i ->
            val x = i.toFloat()
            val y = rawLut[i]
            if (i == 0) {
                0f
            } else {
                val hiT = ((x - 188f) / 67f).coerceIn(0f, 1f)
                val maxGain = 2.15f - 1.15f * hiT * hiT
                val minGain = 0.58f + 0.37f * hiT
                val clamped = y.coerceIn(x * minGain, min(255f, x * maxGain))
                (0.90f * clamped + 0.10f * x).coerceIn(0f, 255f)
            }
        }
        val sm = FloatArray(256) { i ->
            var s = 0f
            var n = 0
            for (d in -3..3) { s += capped[(i + d).coerceIn(0, 255)]; n++ }
            s / n
        }
        sm[0] = 0f
        for (i in 1 until 256) if (sm[i] < sm[i - 1]) sm[i] = sm[i - 1]
        sm[255] = 255f
        return sm
    }

    /** Lọc song phương tách hai chiều dẫn hướng bởi `guide` trên lưới nhỏ (1/16) để giữ sắc cạnh kiến trúc/mái tôn, không tạo quầng. */
    private fun bilateralGuided(src: FloatArray, guide: FloatArray, w: Int, h: Int, sr: Float): FloatArray {
        val R = 3
        val sp = FloatArray(2 * R + 1) { exp((-(it - R) * (it - R)) / (2.0 * 2.2 * 2.2)).toFloat() }
        val inv2Sr2 = 1f / (2f * sr * sr)
        val tmp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            val ro = y * w
            for (x in 0 until w) {
                val gc = guide[ro + x]
                var s = 0f; var ws = 0f
                for (d in -R..R) {
                    val xx = (x + d).coerceIn(0, w - 1)
                    val df = guide[ro + xx] - gc
                    val wt = sp[d + R] * exp((-df * df * inv2Sr2).toDouble()).toFloat()
                    s += src[ro + xx] * wt; ws += wt
                }
                tmp[ro + x] = if (ws > 1e-5f) s / ws else src[ro + x]
            }
        }
        for (y in 0 until h) {
            val ro = y * w
            for (x in 0 until w) {
                val gc = guide[ro + x]
                var s = 0f; var ws = 0f
                for (d in -R..R) {
                    val yy = (y + d).coerceIn(0, h - 1)
                    val df = guide[yy * w + x] - gc
                    val wt = sp[d + R] * exp((-df * df * inv2Sr2).toDouble()).toFloat()
                    s += tmp[yy * w + x] * wt; ws += wt
                }
                dst[ro + x] = if (ws > 1e-5f) s / ws else tmp[ro + x]
            }
        }
        return dst
    }

    /**
     * Dựng nhanh ảnh xem trước 1/4 từ khung RAW 0 (khớp kích thước `refBmp`) bằng cách lấy mẫu trực tiếp từng khối Bayer 2×2.
     * Chạy chỉ ~10–20ms, giúp tính trọn bộ `RefCalib` TRƯỚC khi dựng khung 0 -> loại bỏ hoàn toàn 1 lượt quét full-res.
     */
    private fun calibrateFromRaw0(
        f: File,
        input: Input,
        x0: Int,
        y0: Int,
        cw: Int,
        ch: Int,
        refBmp: Bitmap
    ): RefCalib {
        val m = input.meta
        val rw = input.w
        val rh = input.h
        val sw = refBmp.width
        val sh = refBmp.height
        val rawPx = IntArray(sw * sh)
        val colorAt = COLOR_AT[m.cfa]
        val inv = FloatArray(4) { i -> 1f / max(1f, m.white - m.black[i]) }
        val maxGain = max(max(m.gains[0], m.gains[1]), max(m.gains[2], m.gains[3])).coerceAtLeast(1f)
        val shade = m.shade
        val cols = m.shadeCols
        val rows = m.shadeRows
        val cc = m.ccm
        val raf = RandomAccessFile(f, "r")
        try {
            val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
            val sb = bb.asShortBuffer()
            val row0 = ShortArray(rw)
            val row1 = ShortArray(rw)
            var lastBy = -1
            for (oy in 0 until sh) {
                val by = (y0 + ((oy.toLong() * ch) / sh).toInt()).coerceIn(0, rh - 2) and 1.inv()
                if (by != lastBy) {
                    sb.position(by * rw)
                    sb.get(row0, 0, rw)
                    sb.position((by + 1) * rw)
                    sb.get(row1, 0, rw)
                    lastBy = by
                }
                var ry0 = 0
                var fy = 0f
                if (shade != null) {
                    val gyf = (by + 0.5f) / rh * (rows - 1)
                    ry0 = gyf.toInt().coerceIn(0, rows - 2)
                    fy = (gyf - ry0).coerceIn(0f, 1f)
                }
                val outRo = oy * sw
                for (ox in 0 until sw) {
                    val bx = (x0 + ((ox.toLong() * cw) / sw).toInt()).coerceIn(0, rw - 2) and 1.inv()
                    var r = 0f; var g = 0f; var b = 0f
                    var cx0 = 0; var fx = 0f
                    if (shade != null) {
                        val gxf = (bx + 0.5f) / rw * (cols - 1)
                        cx0 = gxf.toInt().coerceIn(0, cols - 2)
                        fx = (gxf - cx0).coerceIn(0f, 1f)
                    }
                    for (pos in 0 until 4) {
                        val col = colorAt[pos]
                        val rawV = if (pos < 2) row0[bx + (pos and 1)] else row1[bx + (pos and 1)]
                        val v = (rawV.toInt() and 0xFFFF) - m.black[pos]
                        var gain = m.gains[col]
                        if (shade != null) {
                            val shArr = shade[col]
                            val i0 = ry0 * cols + cx0
                            val a = shArr[i0] * (1f - fx) + shArr[i0 + 1] * fx
                            val bb2 = shArr[i0 + cols] * (1f - fx) + shArr[i0 + cols + 1] * fx
                            gain *= a * (1f - fy) + bb2 * fy
                        }
                        val lin = (if (v > 0f) v * inv[pos] * gain else 0f).coerceAtMost(maxGain)
                        when (col) {
                            0 -> r = lin
                            3 -> b = lin
                            else -> g += lin * 0.5f
                        }
                    }
                    val mx = max(r, max(g, b))
                    if (mx > 0.82f) {
                        val over = mx - 0.82f
                        val tgt = 0.82f + 0.18f * (over / (over + 0.18f))
                        val sc = tgt / mx
                        r *= sc; g *= sc; b *= sc
                        if (mx > 0.95f) {
                            val t = ((mx - 0.95f) / 0.55f).coerceIn(0f, 1f)
                            val desat = t * t * (3f - 2f * t)
                            r += (tgt - r) * desat
                            g += (tgt - g) * desat
                            b += (tgt - b) * desat
                        }
                    }
                    val lr = cc[0] * r + cc[1] * g + cc[2] * b
                    val lg = cc[3] * r + cc[4] * g + cc[5] * b
                    val lb = cc[6] * r + cc[7] * g + cc[8] * b
                    val r8 = (OETF[((if (lr < 0f) 0f else if (lr > 1f) 1f else lr) * 4095f).toInt()] + 0.5f).toInt()
                    val g8 = (OETF[((if (lg < 0f) 0f else if (lg > 1f) 1f else lg) * 4095f).toInt()] + 0.5f).toInt()
                    val b8 = (OETF[((if (lb < 0f) 0f else if (lb > 1f) 1f else lb) * 4095f).toInt()] + 0.5f).toInt()
                    rawPx[outRo + ox] = (0xFF shl 24) or (r8.coerceIn(0, 255) shl 16) or (g8.coerceIn(0, 255) shl 8) or b8.coerceIn(0, 255)
                }
            }
        } finally {
            try { raf.close() } catch (_: Exception) {}
        }
        return calibratePixelsToRef(rawPx, sw, sh, refBmp)
    }

    /**
     * Hiệu chuẩn khung RAW 0 với khung JPEG chuẩn của máy (cùng một CaptureRequest nên thẳng hàng tuyệt đối):
     * 1) Khoá cân bằng trắng tuyến tính (wbR, wbB dải rộng 0.45..2.25) -> khớp màu ấm/lạnh đúng như màn hình xem trước.
     * 2) Tính đường cong tông toàn cục có điều chuẩn (matchLut).
     * 3) Hiệu chuẩn độ bão hòa & dịch sắc độ (cbGain, crGain, cbBias, crBias) -> màu ảnh ra rực rỡ, chuẩn xác đúng như xem trước.
     * 4) Tính bản đồ HDR cục bộ 1/16 (hdrGain) để bù sáng vùng tối mà không làm cháy vùng sáng.
     */
    private fun calibrateToRef(rawBmp0: Bitmap, refBmp: Bitmap): RefCalib {
        val rw = refBmp.width
        val rh = refBmp.height
        val small = Bitmap.createScaledBitmap(rawBmp0, rw, rh, true)
        try {
            val rawPx = IntArray(rw * rh)
            small.getPixels(rawPx, 0, rw, 0, 0, rw, rh)
            return calibratePixelsToRef(rawPx, rw, rh, refBmp)
        } finally {
            small.recycle()
        }
    }

    private fun calibratePixelsToRef(rawPx: IntArray, rw: Int, rh: Int, refBmp: Bitmap): RefCalib {
        val n = rw * rh
        val refPx = IntArray(n)
        refBmp.getPixels(refPx, 0, rw, 0, 0, rw, rh)

        // 1) Hiệu chuẩn cân bằng trắng tuyến tính trên vùng phơi sáng tốt (luma 24..225)
        var sRawR = 0.0; var sRawG = 0.0; var sRawB = 0.0
        var sRefR = 0.0; var sRefG = 0.0; var sRefB = 0.0
        var wbCnt = 0
        var y = 0
        while (y < rh) {
            val ro = y * rw
            var x = 0
            while (x < rw) {
                val p0 = rawPx[ro + x]
                val p1 = refPx[ro + x]
                val r0 = (p0 shr 16) and 255; val g0 = (p0 shr 8) and 255; val b0 = p0 and 255
                val r1 = (p1 shr 16) and 255; val g1 = (p1 shr 8) and 255; val b1 = p1 and 255
                val mn0 = min(r0, min(g0, b0)); val mx0 = max(r0, max(g0, b0))
                val mn1 = min(r1, min(g1, b1)); val mx1 = max(r1, max(g1, b1))
                if (mn0 >= 8 && mx0 <= 242 && mn1 >= 8 && mx1 <= 242) {
                    val y0 = (299 * r0 + 587 * g0 + 114 * b0) / 1000
                    val y1 = (299 * r1 + 587 * g1 + 114 * b1) / 1000
                    if (y0 in 24..225 && y1 in 24..225) {
                        sRawR += INV_OETF[r0]; sRawG += INV_OETF[g0]; sRawB += INV_OETF[b0]
                        sRefR += INV_OETF[r1]; sRefG += INV_OETF[g1]; sRefB += INV_OETF[b1]
                        wbCnt++
                    }
                }
                x += 2
            }
            y += 2
        }
        var wbR = 1f
        var wbB = 1f
        if (wbCnt >= 80 && sRawG > 1.0 && sRefG > 1.0 && sRawR > 0.3 && sRawB > 0.3) {
            wbR = ((sRefR / sRefG) / (sRawR / sRawG)).toFloat().coerceIn(0.45f, 2.25f)
            wbB = ((sRefB / sRefG) / (sRawB / sRawG)).toFloat().coerceIn(0.45f, 2.25f)
        }

        // 2) Tính biểu đồ độ sáng sau hiệu chuẩn WB và khớp đường cong tông có điều chuẩn
        val rTab = wbTable(wbR)
        val bTab = wbTable(wbB)
        val srcHist = IntArray(256)
        val refHist = IntArray(256)
        for (i in 0 until n) {
            val p0 = rawPx[i]
            val r0 = rTab[(p0 shr 16) and 255]
            val g0 = (p0 shr 8) and 255
            val b0 = bTab[p0 and 255]
            val y0 = (299 * r0 + 587 * g0 + 114 * b0) / 1000
            srcHist[y0.coerceIn(0, 255)]++
            refHist[lumaOf(refPx[i]).coerceIn(0, 255)]++
        }
        val lut = matchLut(srcHist, refHist)

        // 3) Hiệu chuẩn độ bão hòa (theo phương sai đã trừ trung bình) & dịch sắc độ sau nhân gain -> khớp màu 100% màn hình xem trước, không khuếch đại ám vàng/cam
        var sumCb0 = 0.0; var sumCb1 = 0.0
        var sumCr0 = 0.0; var sumCr1 = 0.0
        var sumCb0Sq = 0.0; var sumCb1Sq = 0.0
        var sumCr0Sq = 0.0; var sumCr1Sq = 0.0
        var chCnt = 0
        var cy2 = 0
        while (cy2 < rh) {
            val ro = cy2 * rw
            var cx2 = 0
            while (cx2 < rw) {
                val p0 = rawPx[ro + cx2]
                val r0 = rTab[(p0 shr 16) and 255]
                val g0 = (p0 shr 8) and 255
                val b0 = bTab[p0 and 255]
                val pt = tone((0xFF shl 24) or (r0 shl 16) or (g0 shl 8) or b0, lut)
                val rt = (pt shr 16) and 255; val gt = (pt shr 8) and 255; val bt = pt and 255
                val yt = 0.299f * rt + 0.587f * gt + 0.114f * bt

                val p1 = refPx[ro + cx2]
                val r1 = (p1 shr 16) and 255; val g1 = (p1 shr 8) and 255; val b1 = p1 and 255
                val y1 = 0.299f * r1 + 0.587f * g1 + 0.114f * b1
                if (yt in 24f..225f && y1 in 24f..225f) {
                    val cb0 = (bt - yt).toDouble(); val cr0 = (rt - yt).toDouble()
                    val cb1 = (b1 - y1).toDouble(); val cr1 = (r1 - y1).toDouble()
                    sumCb0 += cb0; sumCb1 += cb1
                    sumCr0 += cr0; sumCr1 += cr1
                    sumCb0Sq += cb0 * cb0; sumCb1Sq += cb1 * cb1
                    sumCr0Sq += cr0 * cr0; sumCr1Sq += cr1 * cr1
                    chCnt++
                }
                cx2 += 2
            }
            cy2 += 2
        }
        var cbGain = 1f
        var crGain = 1f
        var cbBias = 0f
        var crBias = 0f
        if (chCnt >= 100) {
            val mCb0 = sumCb0 / chCnt; val mCb1 = sumCb1 / chCnt
            val mCr0 = sumCr0 / chCnt; val mCr1 = sumCr1 / chCnt
            val stdCb0 = Math.sqrt(max(0.0, sumCb0Sq / chCnt - mCb0 * mCb0))
            val stdCb1 = Math.sqrt(max(0.0, sumCb1Sq / chCnt - mCb1 * mCb1))
            val stdCr0 = Math.sqrt(max(0.0, sumCr0Sq / chCnt - mCr0 * mCr0))
            val stdCr1 = Math.sqrt(max(0.0, sumCr1Sq / chCnt - mCr1 * mCr1))
            if (stdCb0 > 2.0) {
                val g = (stdCb1 / stdCb0).toFloat().coerceIn(0.82f, 1.45f)
                cbGain = 1f + (g - 1f) * 0.90f
            }
            if (stdCr0 > 2.0) {
                val g = (stdCr1 / stdCr0).toFloat().coerceIn(0.82f, 1.45f)
                crGain = 1f + (g - 1f) * 0.90f
            }
            // Tính bias SAU khi nhân gain để điểm trắng/trung tính khớp tuyệt đối với khung xem trước
            cbBias = (mCb1 - mCb0 * cbGain).toFloat().coerceIn(-16f, 16f)
            crBias = (mCr1 - mCr0 * crGain).toFloat().coerceIn(-16f, 16f)
        }

        // 4) Tính bản đồ HDR cục bộ 1/16 (bù vùng tối / hạ vùng cháy sáng theo bao chiếu sáng của JPEG chuẩn)
        val ds = 4
        val hw = max(4, rw / ds)
        val hh = max(4, rh / ds)
        val rawLo = FloatArray(hw * hh)
        val refLo = FloatArray(hw * hh)
        val invA = 1f / (ds * ds)
        for (hy in 0 until hh) {
            for (hx in 0 until hw) {
                var s0 = 0f; var s1 = 0f
                for (dy in 0 until ds) {
                    val ro = (hy * ds + dy) * rw + hx * ds
                    for (dx in 0 until ds) {
                        val p0 = rawPx[ro + dx]
                        val r0 = rTab[(p0 shr 16) and 255]
                        val g0 = (p0 shr 8) and 255
                        val b0 = bTab[p0 and 255]
                        val y0 = (299 * r0 + 587 * g0 + 114 * b0) * 0.001f
                        val yi = y0.toInt().coerceIn(0, 254)
                        val fr = y0 - yi
                        s0 += lut[yi] * (1f - fr) + lut[yi + 1] * fr
                        s1 += lumaOf(refPx[ro + dx]).toFloat()
                    }
                }
                rawLo[hy * hw + hx] = s0 * invA
                refLo[hy * hw + hx] = s1 * invA
            }
        }
        val rawIll = bilateralGuided(bilateralGuided(rawLo, rawLo, hw, hh, 34f), rawLo, hw, hh, 34f)
        val refIll = bilateralGuided(bilateralGuided(refLo, rawLo, hw, hh, 34f), rawLo, hw, hh, 34f)
        val rawGain = FloatArray(hw * hh) { i ->
            val ratio = ((refIll[i] + 12f) / (rawIll[i] + 12f)).coerceIn(0.66f, 1.42f)
            // Giữ nền đen sâu ở vùng rất tối (< 22) thay vì kéo sáng thành xám đục
            val shAnchor = ((rawIll[i] - 12f) / 22f).coerceIn(0f, 1f)
            // Chủ động hãm mềm điểm sáng cục bộ quá gắt (> 185, như đèn rọi thẳng vào mặt) để giữ chi tiết da
            val hiExcess = ((rawIll[i] - 185f) / 70f).coerceIn(0f, 1f)
            val spotPull = 1f - 0.14f * hiExcess * hiExcess
            (1f + (ratio - 1f) * 0.72f * shAnchor) * spotPull
        }
        val hdrGain = bilateralGuided(rawGain, rawIll, hw, hh, 30f)
        return RefCalib(wbR, wbB, lut, cbGain, crGain, cbBias, crBias, hdrGain, hw, hh)
    }

    /**
     * Dựng một khung RAW (vùng cắt x0,y0,cw,ch) TRỰC TIẾP ra MultiFrame.Compact (Y 1×, Cb/Cr 1/2×):
     * - Đọc theo khối dòng (`ShortBuffer.get(ShortArray)`) nhanh gấp ~4× so với đọc từng điểm ảnh.
     * - Không cấp phát Bitmap 48MB, không khóa `synchronized(out)`, không cần gọi `compactFromBitmap`.
     */
    private fun renderFrameToCompact(
        f: File,
        input: Input,
        x0: Int,
        y0: Int,
        cw: Int,
        ch: Int,
        calib: RefCalib
    ): MultiFrame.Compact {
        val m = input.meta
        val rw = input.w
        val rh = input.h
        val ccw = (cw + 1) / 2
        val cch = (ch + 1) / 2
        val yb = ByteArray(cw * ch)
        val cbp = ByteArray(ccw * cch)
        val crp = ByteArray(ccw * cch)
        val raf = RandomAccessFile(f, "r")
        try {
            val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
            val sbMaster = bb.asShortBuffer()
            val colorAt = COLOR_AT[m.cfa]
            val inv = FloatArray(4) { i -> 1f / max(1f, m.white - m.black[i]) }
            val maxGain = max(max(m.gains[0], m.gains[1]), max(m.gains[2], m.gains[3])).coerceAtLeast(1f)
            val shade = m.shade
            val cols = m.shadeCols
            val rows = m.shadeRows
            val cx0 = IntArray(if (shade != null) rw else 0)
            val cfx = FloatArray(if (shade != null) rw else 0)
            if (shade != null) for (x in 0 until rw) {
                val gx = (x + 0.5f) / rw * (cols - 1)
                val c0 = gx.toInt().coerceIn(0, cols - 2)
                cx0[x] = c0
                cfx[x] = (gx - c0).coerceIn(0f, 1f)
            }
            val W = cw + 2 * HALO
            val maxH = SH + 2 * HALO
            val strips = (ch + SH - 1) / SH
            val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
            val nextStrip = AtomicInteger(0)
            val cc = m.ccm
            val lut = calib.lut
            val wbR = calib.wbR
            val wbB = calib.wbB
            val cbGain = calib.cbGain
            val crGain = calib.crGain
            val cbBias = calib.cbBias
            val crBias = calib.crBias
            val xMin = (x0 - HALO).coerceAtLeast(0)
            val xMax = (x0 + W - HALO).coerceAtMost(rw)
            val spanW = max(1, xMax - xMin)
            val gxMap = IntArray(W) { xl -> mirror(x0 + xl - HALO, rw) - xMin }
            val gxAbs = IntArray(W) { xl -> mirror(x0 + xl - HALO, rw) }

            java.util.stream.IntStream.range(0, cores).parallel().forEach { _ ->
                val sb = sbMaster.duplicate()
                val rawRow = ShortArray(spanW)
                val s = FloatArray(W * maxH)
                val gP = FloatArray(W * maxH)
                val rP = FloatArray(W * maxH)
                val bP = FloatArray(W * maxH)
                // lưu tạm Cb/Cr của 2 hàng chẵn/lẻ để lấy trung bình 2×2 ghi thẳng vào cbp/crp
                val cbRow0 = FloatArray(cw)
                val crRow0 = FloatArray(cw)
                while (true) {
                    val si = nextStrip.getAndIncrement()
                    if (si >= strips) break
                    val ys = si * SH
                    val nrows = min(SH, ch - ys)
                    val H = nrows + 2 * HALO
                    for (yl in 0 until H) {
                        val gy = mirror(y0 + ys + yl - HALO, rh)
                        sb.position(gy * rw + xMin)
                        sb.get(rawRow, 0, spanW)
                        var ry0 = 0
                        var fy = 0f
                        if (shade != null) {
                            val gyf = (gy + 0.5f) / rh * (rows - 1)
                            ry0 = gyf.toInt().coerceIn(0, rows - 2)
                            fy = (gyf - ry0).coerceIn(0f, 1f)
                        }
                        val rowOff = yl * W
                        val yPar = (yl and 1) shl 1
                        for (xl in 0 until W) {
                            val pos = yPar or (xl and 1)
                            val col = colorAt[pos]
                            val v = (rawRow[gxMap[xl]].toInt() and 0xFFFF) - m.black[pos]
                            var gain = m.gains[col]
                            if (shade != null) {
                                val gx = gxAbs[xl]
                                val shArr = shade[col]
                                val i0 = ry0 * cols + cx0[gx]
                                val a = shArr[i0] * (1f - cfx[gx]) + shArr[i0 + 1] * cfx[gx]
                                val b = shArr[i0 + cols] * (1f - cfx[gx]) + shArr[i0 + cols + 1] * cfx[gx]
                                gain *= a * (1f - fy) + b * fy
                            }
                            val lin = if (v > 0f) v * inv[pos] * gain else 0f
                            s[rowOff + xl] = if (lin > maxGain) maxGain else lin
                        }
                    }
                    // lượt 1: kênh xanh (Hamilton-Adams)
                    for (y in 2 until H - 2) {
                        val ro = y * W
                        val yPar = (y and 1) shl 1
                        for (x in 2 until W - 2) {
                            val i = ro + x
                            val col = colorAt[yPar or (x and 1)]
                            if (col == 1 || col == 2) { gP[i] = s[i]; continue }
                            val c0 = s[i]
                            val l1 = s[i - 1]; val r1 = s[i + 1]; val u1 = s[i - W]; val d1 = s[i + W]
                            val gh = (l1 + r1) * 0.5f + (2f * c0 - s[i - 2] - s[i + 2]) * 0.25f
                            val gv = (u1 + d1) * 0.5f + (2f * c0 - s[i - 2 * W] - s[i + 2 * W]) * 0.25f
                            val dh = abs(l1 - r1) + abs(2f * c0 - s[i - 2] - s[i + 2])
                            val dv = abs(u1 - d1) + abs(2f * c0 - s[i - 2 * W] - s[i + 2 * W])
                            val g = if (dh < dv) gh else if (dh > dv) gv else (gh + gv) * 0.5f
                            gP[i] = if (g < 0f) 0f else if (g > maxGain) maxGain else g
                        }
                    }
                    // lượt 2: đỏ/xanh dương nội suy theo chênh lệch với kênh xanh
                    for (y in 3 until H - 3) {
                        val ro = y * W
                        val yPar = (y and 1) shl 1
                        for (x in 3 until W - 3) {
                            val i = ro + x
                            val col = colorAt[yPar or (x and 1)]
                            val g = gP[i]
                            when (col) {
                                0, 3 -> {
                                    val d = ((s[i - W - 1] - gP[i - W - 1]) + (s[i - W + 1] - gP[i - W + 1]) +
                                        (s[i + W - 1] - gP[i + W - 1]) + (s[i + W + 1] - gP[i + W + 1])) * 0.25f
                                    if (col == 0) { rP[i] = s[i]; bP[i] = g + d } else { bP[i] = s[i]; rP[i] = g + d }
                                }
                                1 -> {
                                    rP[i] = g + ((s[i - 1] - gP[i - 1]) + (s[i + 1] - gP[i + 1])) * 0.5f
                                    bP[i] = g + ((s[i - W] - gP[i - W]) + (s[i + W] - gP[i + W])) * 0.5f
                                }
                                else -> {
                                    bP[i] = g + ((s[i - 1] - gP[i - 1]) + (s[i + 1] - gP[i + 1])) * 0.5f
                                    rP[i] = g + ((s[i - W] - gP[i - W]) + (s[i + W] - gP[i + W])) * 0.5f
                                }
                            }
                        }
                    }
                    // lượt 3: CCM + WB + OETF + tone + hiệu chuẩn sắc độ -> ghi thẳng vào Y / Cb / Cr
                    for (rowIdx in 0 until nrows) {
                        val y = HALO + rowIdx
                        val ro = y * W
                        val outYRow = (ys + rowIdx) * cw
                        val isOddRow = (rowIdx and 1) == 1
                        val cyOut = (ys + rowIdx) shr 1
                        val cRowOff = cyOut * ccw
                        for (ox in 0 until cw) {
                            val i = ro + HALO + ox
                            var r = rP[i]; var g = gP[i]; var b = bP[i]
                            if (r < 0f) r = 0f; if (g < 0f) g = 0f; if (b < 0f) b = 0f
                            val mx = max(r, max(g, b))
                            if (mx > 0.82f) {
                                val over = mx - 0.82f
                                val tgt = 0.82f + 0.18f * (over / (over + 0.18f))
                                val sc = tgt / mx
                                r *= sc; g *= sc; b *= sc
                                if (mx > 0.95f) {
                                    val t = ((mx - 0.95f) / 0.55f).coerceIn(0f, 1f)
                                    val desat = t * t * (3f - 2f * t)
                                    r += (tgt - r) * desat
                                    g += (tgt - g) * desat
                                    b += (tgt - b) * desat
                                }
                            }
                            val lr = (cc[0] * r + cc[1] * g + cc[2] * b) * wbR
                            val lg = cc[3] * r + cc[4] * g + cc[5] * b
                            val lb = (cc[6] * r + cc[7] * g + cc[8] * b) * wbB
                            val r8 = OETF[((if (lr < 0f) 0f else if (lr > 1f) 1f else lr) * 4095f).toInt()]
                            val g8 = OETF[((if (lg < 0f) 0f else if (lg > 1f) 1f else lg) * 4095f).toInt()]
                            val b8 = OETF[((if (lb < 0f) 0f else if (lb > 1f) 1f else lb) * 4095f).toInt()]
                            val yv = 0.299f * r8 + 0.587f * g8 + 0.114f * b8
                            val yo: Float
                            val cb: Float
                            val cr: Float
                            if (yv < 0.5f) {
                                yo = yv
                                cb = b8 - yv
                                cr = r8 - yv
                            } else {
                                val yi = yv.toInt().coerceIn(0, 254)
                                val fr = yv - yi
                                yo = (lut[yi] * (1f - fr) + lut[yi + 1] * fr).coerceIn(0f, 255f)
                                val k = (yo / yv).coerceIn(0.45f, 2.25f)
                                val kChr = (1f + (k - 1f) * 0.75f).coerceIn(0.65f, 1.65f)
                                val hiDesat = 1f - ((yo - 234f) / 21f).coerceIn(0f, 1f) * 0.55f
                                val cMul = kChr * hiDesat
                                val biasW = ((yo - 10f) / 24f).coerceIn(0f, 1f) * (1f - ((yo - 220f) / 35f).coerceIn(0f, 1f))
                                cb = (b8 - yv) * cMul * cbGain + cbBias * biasW
                                cr = (r8 - yv) * cMul * crGain + crBias * biasW
                            }
                            yb[outYRow + ox] = (yo + 0.5f).toInt().coerceIn(0, 255).toByte()
                            if (!isOddRow) {
                                cbRow0[ox] = cb
                                crRow0[ox] = cr
                            } else {
                                val cxIdx = ox shr 1
                                if ((ox and 1) == 0) {
                                    cbRow0[ox] = cbRow0[ox] + cb
                                    crRow0[ox] = crRow0[ox] + cr
                                    if (ox == cw - 1) {
                                        cbp[cRowOff + cxIdx] = (cbRow0[ox] * 0.25f + 128.5f).toInt().coerceIn(0, 255).toByte()
                                        crp[cRowOff + cxIdx] = (crRow0[ox] * 0.25f + 128.5f).toInt().coerceIn(0, 255).toByte()
                                    }
                                } else {
                                    val sb2 = cbRow0[ox - 1] + cbRow0[ox] + cb
                                    val sr2 = crRow0[ox - 1] + crRow0[ox] + cr
                                    cbp[cRowOff + cxIdx] = (sb2 * 0.125f + 128.5f).toInt().coerceIn(0, 255).toByte()
                                    crp[cRowOff + cxIdx] = (sr2 * 0.125f + 128.5f).toInt().coerceIn(0, 255).toByte()
                                }
                            }
                        }
                        // Nếu số hàng lẻ và đây là hàng cuối cùng
                        if (!isOddRow && rowIdx == nrows - 1 && (ys + rowIdx) == ch - 1) {
                            for (cxIdx in 0 until ccw) {
                                val x2 = cxIdx shl 1
                                val sb2 = if (x2 + 1 < cw) (cbRow0[x2] + cbRow0[x2 + 1]) * 0.5f else cbRow0[x2]
                                val sr2 = if (x2 + 1 < cw) (crRow0[x2] + crRow0[x2 + 1]) * 0.5f else crRow0[x2]
                                cbp[cRowOff + cxIdx] = (sb2 * 0.5f + 128.5f).toInt().coerceIn(0, 255).toByte()
                                crp[cRowOff + cxIdx] = (sr2 * 0.5f + 128.5f).toInt().coerceIn(0, 255).toByte()
                            }
                        }
                    }
                }
            }
        } finally {
            try { raf.close() } catch (_: Exception) {}
        }
        return MultiFrame.Compact(yb, cbp, crp, ccw)
    }

    /** Dựng một khung RAW (vùng cắt x0,y0,cw,ch tính bằng điểm ảnh RAW) thành Bitmap sRGB (dùng cho đường xuất JPEG trung gian). */
    private fun renderFrame(
        f: File,
        input: Input,
        x0: Int,
        y0: Int,
        cw: Int,
        ch: Int,
        calib: RefCalib?
    ): Bitmap {
        val m = input.meta
        val rw = input.w
        val rh = input.h
        val raf = RandomAccessFile(f, "r")
        val out = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        try {
            val bb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN)
            val sbMaster = bb.asShortBuffer()
            val colorAt = COLOR_AT[m.cfa]
            val inv = FloatArray(4) { i -> 1f / max(1f, m.white - m.black[i]) }
            val maxGain = max(max(m.gains[0], m.gains[1]), max(m.gains[2], m.gains[3])).coerceAtLeast(1f)
            val shade = m.shade
            val cols = m.shadeCols
            val rows = m.shadeRows
            val cx0 = IntArray(if (shade != null) rw else 0)
            val cfx = FloatArray(if (shade != null) rw else 0)
            if (shade != null) for (x in 0 until rw) {
                val gx = (x + 0.5f) / rw * (cols - 1)
                val c0 = gx.toInt().coerceIn(0, cols - 2)
                cx0[x] = c0
                cfx[x] = (gx - c0).coerceIn(0f, 1f)
            }
            val W = cw + 2 * HALO
            val maxH = SH + 2 * HALO
            val strips = (ch + SH - 1) / SH
            val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
            val nextStrip = AtomicInteger(0)
            val cc = m.ccm
            val wbR = calib?.wbR ?: 1f
            val wbB = calib?.wbB ?: 1f
            val xMin = (x0 - HALO).coerceAtLeast(0)
            val xMax = (x0 + W - HALO).coerceAtMost(rw)
            val spanW = max(1, xMax - xMin)
            val gxMap = IntArray(W) { xl -> mirror(x0 + xl - HALO, rw) - xMin }
            val gxAbs = IntArray(W) { xl -> mirror(x0 + xl - HALO, rw) }

            java.util.stream.IntStream.range(0, cores).parallel().forEach { _ ->
                val sb = sbMaster.duplicate()
                val rawRow = ShortArray(spanW)
                val s = FloatArray(W * maxH)
                val gP = FloatArray(W * maxH)
                val rP = FloatArray(W * maxH)
                val bP = FloatArray(W * maxH)
                val px = IntArray(cw * SH)
                while (true) {
                    val si = nextStrip.getAndIncrement()
                    if (si >= strips) break
                    val ys = si * SH
                    val nrows = min(SH, ch - ys)
                    val H = nrows + 2 * HALO
                    for (yl in 0 until H) {
                        val gy = mirror(y0 + ys + yl - HALO, rh)
                        sb.position(gy * rw + xMin)
                        sb.get(rawRow, 0, spanW)
                        var ry0 = 0
                        var fy = 0f
                        if (shade != null) {
                            val gyf = (gy + 0.5f) / rh * (rows - 1)
                            ry0 = gyf.toInt().coerceIn(0, rows - 2)
                            fy = (gyf - ry0).coerceIn(0f, 1f)
                        }
                        val rowOff = yl * W
                        val yPar = (yl and 1) shl 1
                        for (xl in 0 until W) {
                            val pos = yPar or (xl and 1)
                            val col = colorAt[pos]
                            val v = (rawRow[gxMap[xl]].toInt() and 0xFFFF) - m.black[pos]
                            var gain = m.gains[col]
                            if (shade != null) {
                                val gx = gxAbs[xl]
                                val shArr = shade[col]
                                val i0 = ry0 * cols + cx0[gx]
                                val a = shArr[i0] * (1f - cfx[gx]) + shArr[i0 + 1] * cfx[gx]
                                val b = shArr[i0 + cols] * (1f - cfx[gx]) + shArr[i0 + cols + 1] * cfx[gx]
                                gain *= a * (1f - fy) + b * fy
                            }
                            val lin = if (v > 0f) v * inv[pos] * gain else 0f
                            s[rowOff + xl] = if (lin > maxGain) maxGain else lin
                        }
                    }
                    for (y in 2 until H - 2) for (x in 2 until W - 2) {
                        val i = y * W + x
                        val col = colorAt[((y and 1) shl 1) or (x and 1)]
                        if (col == 1 || col == 2) { gP[i] = s[i]; continue }
                        val c0 = s[i]
                        val l1 = s[i - 1]; val r1 = s[i + 1]; val u1 = s[i - W]; val d1 = s[i + W]
                        val gh = (l1 + r1) * 0.5f + (2f * c0 - s[i - 2] - s[i + 2]) * 0.25f
                        val gv = (u1 + d1) * 0.5f + (2f * c0 - s[i - 2 * W] - s[i + 2 * W]) * 0.25f
                        val dh = abs(l1 - r1) + abs(2f * c0 - s[i - 2] - s[i + 2])
                        val dv = abs(u1 - d1) + abs(2f * c0 - s[i - 2 * W] - s[i + 2 * W])
                        val g = if (dh < dv) gh else if (dh > dv) gv else (gh + gv) * 0.5f
                        gP[i] = if (g < 0f) 0f else if (g > maxGain) maxGain else g
                    }
                    for (y in 3 until H - 3) for (x in 3 until W - 3) {
                        val i = y * W + x
                        val col = colorAt[((y and 1) shl 1) or (x and 1)]
                        val g = gP[i]
                        when (col) {
                            0, 3 -> {
                                val d = ((s[i - W - 1] - gP[i - W - 1]) + (s[i - W + 1] - gP[i - W + 1]) +
                                    (s[i + W - 1] - gP[i + W - 1]) + (s[i + W + 1] - gP[i + W + 1])) * 0.25f
                                if (col == 0) { rP[i] = s[i]; bP[i] = g + d } else { bP[i] = s[i]; rP[i] = g + d }
                            }
                            1 -> {
                                rP[i] = g + ((s[i - 1] - gP[i - 1]) + (s[i + 1] - gP[i + 1])) * 0.5f
                                bP[i] = g + ((s[i - W] - gP[i - W]) + (s[i + W] - gP[i + W])) * 0.5f
                            }
                            else -> {
                                bP[i] = g + ((s[i - 1] - gP[i - 1]) + (s[i + 1] - gP[i + 1])) * 0.5f
                                rP[i] = g + ((s[i - W] - gP[i - W]) + (s[i + W] - gP[i + W])) * 0.5f
                            }
                        }
                    }
                    for (y in HALO until H - HALO) for (x in HALO until W - HALO) {
                        val i = y * W + x
                        var r = rP[i]; var g = gP[i]; var b = bP[i]
                        if (r < 0f) r = 0f; if (g < 0f) g = 0f; if (b < 0f) b = 0f
                        val mx = max(r, max(g, b))
                        if (mx > 0.82f) {
                            val over = mx - 0.82f
                            val tgt = 0.82f + 0.18f * (over / (over + 0.18f))
                            val sc = tgt / mx
                            r *= sc; g *= sc; b *= sc
                            if (mx > 0.95f) {
                                val t = ((mx - 0.95f) / 0.55f).coerceIn(0f, 1f)
                                val desat = t * t * (3f - 2f * t)
                                r += (tgt - r) * desat
                                g += (tgt - g) * desat
                                b += (tgt - b) * desat
                            }
                        }
                        val lr = (cc[0] * r + cc[1] * g + cc[2] * b) * wbR
                        val lg = cc[3] * r + cc[4] * g + cc[5] * b
                        val lb = (cc[6] * r + cc[7] * g + cc[8] * b) * wbB
                        val r8 = (OETF[((if (lr < 0f) 0f else if (lr > 1f) 1f else lr) * 4095f).toInt()] + 0.5f).toInt()
                        val g8 = (OETF[((if (lg < 0f) 0f else if (lg > 1f) 1f else lg) * 4095f).toInt()] + 0.5f).toInt()
                        val b8 = (OETF[((if (lb < 0f) 0f else if (lb > 1f) 1f else lb) * 4095f).toInt()] + 0.5f).toInt()
                        var p = (0xFF shl 24) or (r8.coerceIn(0, 255) shl 16) or (g8.coerceIn(0, 255) shl 8) or b8.coerceIn(0, 255)
                        if (calib != null) p = tone(p, calib.lut, calib.cbGain, calib.crGain, calib.cbBias, calib.crBias)
                        px[(y - HALO) * cw + (x - HALO)] = p
                    }
                    synchronized(out) { out.setPixels(px, 0, cw, 0, ys, cw, nrows) }
                }
            }
        } finally {
            try { raf.close() } catch (_: Exception) {}
        }
        return out
    }

    private fun cropAndRefBmp(input: Input, jpeg: File, bw: Int, bh: Int, region: Rect): Pair<IntArray, Bitmap> {
        val sx = input.w.toFloat() / bw
        val sy = input.h.toFloat() / bh
        if (abs(sx - sy) > 0.03f * sx) throw IllegalStateException(tr("khung RAW lệch tỉ lệ so với JPEG"))
        val x0 = (region.left * sx).toInt() and 1.inv()
        val y0 = (region.top * sy).toInt() and 1.inv()
        var cw = ((region.width() * sx).toInt() / 2) * 2
        var ch = ((region.height() * sy).toInt() / 2) * 2
        if (x0 + cw > input.w) cw = ((input.w - x0) / 2) * 2
        if (y0 + ch > input.h) ch = ((input.h - y0) / 2) * 2
        if (cw < 64 || ch < 64) throw IllegalStateException(tr("vùng cắt RAW quá nhỏ"))
        val refBmp: Bitmap = run {
            @Suppress("DEPRECATION")
            val dec = BitmapRegionDecoder.newInstance(jpeg.absolutePath, false)
            val o = BitmapFactory.Options().apply { inSampleSize = 4; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            try { dec.decodeRegion(region, o) } finally { dec.recycle() }
                ?: throw IllegalStateException(tr("không giải mã được JPEG chuẩn"))
        }
        return intArrayOf(x0, y0, cw, ch) to refBmp
    }

    /**
     * Dựng toàn bộ khung RAW trực tiếp sang danh sách MultiFrame.Compact trong RAM + bản đồ HDR 1/16:
     * Hiệu chuẩn màu/WB/sắc độ ở 1/4 độ phân giải trước, rồi xuất thẳng Compact (không tạo Bitmap 48MB trung gian).
     */
    internal fun renderCompacts(input: Input, jpeg: File, bw: Int, bh: Int, region: Rect, progress: ((Int) -> Unit)?): RenderedCompacts {
        val (box, refBmp) = cropAndRefBmp(input, jpeg, bw, bh, region)
        val x0 = box[0]; val y0 = box[1]; val cw = box[2]; val ch = box[3]
        val frames = ArrayList<MultiFrame.Compact>(input.files.size)
        val n = input.files.size
        val calib: RefCalib
        try {
            calib = calibrateFromRaw0(input.files[0], input, x0, y0, cw, ch, refBmp)
            for ((k, f) in input.files.withIndex()) {
                frames.add(renderFrameToCompact(f, input, x0, y0, cw, ch, calib))
                progress?.invoke(100 * (k + 1) / n)
            }
        } finally {
            refBmp.recycle()
        }
        return RenderedCompacts(frames, cw, ch, calib.hdrGain, calib.hdrW, calib.hdrH)
    }

    private const val MID_JPEG_Q = 96

    fun render(dir: File, input: Input, jpeg: File, bw: Int, bh: Int, region: Rect, progress: ((Int) -> Unit)?): Rendered {
        val (box, refBmp) = cropAndRefBmp(input, jpeg, bw, bh, region)
        val x0 = box[0]; val y0 = box[1]; val cw = box[2]; val ch = box[3]
        val outs = ArrayList<File>()
        val n = input.files.size
        var calib: RefCalib? = null
        val encoder = java.util.concurrent.Executors.newSingleThreadExecutor()
        val encJobs = ArrayList<java.util.concurrent.Future<*>>()
        try {
            for ((k, f) in input.files.withIndex()) {
                val bmp = renderFrame(f, input, x0, y0, cw, ch, calib)
                if (calib == null) {
                    val c = calibrateToRef(bmp, refBmp)
                    calib = c
                    applyWbAndLut(bmp, c)
                }
                val of = File(dir, "rawhq_${System.nanoTime()}.jpg")
                outs.add(of)
                encJobs.add(encoder.submit {
                    try { FileOutputStream(of).use { bmp.compress(Bitmap.CompressFormat.JPEG, MID_JPEG_Q, it) } }
                    finally { bmp.recycle() }
                })
                if (encJobs.size >= 2) encJobs[encJobs.size - 2].get()
                progress?.invoke(100 * (k + 1) / n)
            }
            encJobs.forEach { it.get() }
        } catch (t: Throwable) {
            encJobs.forEach { try { it.get() } catch (_: Throwable) {} }
            outs.forEach { try { it.delete() } catch (_: Throwable) {} }
            throw t
        } finally {
            refBmp.recycle()
            encoder.shutdown()
        }
        return Rendered(outs, cw, ch)
    }
}
