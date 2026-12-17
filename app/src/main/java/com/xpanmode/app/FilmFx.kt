package com.xpanmode.app

import android.graphics.Bitmap
import java.util.stream.IntStream
import kotlin.math.max
import kotlin.math.min

/**
 * Hiệu ứng phim chạy trên ảnh ĐÃ hoàn thiện (sau khử nhiễu / làm nét, trước logo và nén JPEG), vì cần nhìn quanh điểm ảnh:
 *  - Halation: quầng đỏ-cam quanh vùng sáng (lớp nhũ đỏ của phim hắt ngược ánh sáng). Lấy vùng sáng ở độ phân giải thấp, làm nhoè
 *    hai bán kính (quầng gần + quầng xa), nhuộm màu rồi CỘNG kiểu "screen" vào ảnh gốc.
 *  - Hạt phim: nhiễu độ sáng có tương quan không gian (kích thước hạt tỉ lệ theo bề ngang ảnh), mạnh ở vùng giữa, nhẹ ở vùng cháy / đen.
 */
object FilmFx {
    private class Glow(val w: Int, val h: Int, val r: FloatArray, val g: FloatArray, val b: FloatArray)

    fun needed(f: XpanFilter): Boolean = f.halo > 0.01f || f.grain > 0.01f

    /** Trả về bitmap đã áp hiệu ứng (cùng đối tượng nếu sửa tại chỗ được; lỗi / hết bộ nhớ thì trả ảnh nguyên bản). */
    fun apply(src: Bitmap, f: XpanFilter): Bitmap {
        if (!needed(f)) return src
        return try {
            val bmp = if (src.isMutable && src.config == Bitmap.Config.ARGB_8888) src
            else src.copy(Bitmap.Config.ARGB_8888, true).also { src.recycle() }
            val w = bmp.width
            val h = bmp.height
            val glow = if (f.halo > 0.01f) buildGlow(bmp, f) else null
            val grainAmp = f.grain * 13f
            val gs = max(1.4f, w / 2600f)          // kích thước hạt (điểm ảnh)
            val band = 128
            val bands = (h + band - 1) / band
            // đọc / tính song song theo dải, ghi bitmap tuần tự (Bitmap.setPixels không an toàn khi nhiều luồng cùng ghi)
            val lock = Any()
            // bảng nội suy ngang cho quầng
            val gx0 = IntArray(w); val gx1 = IntArray(w); val gxf = FloatArray(w)
            if (glow != null) {
                val sx = glow.w.toFloat() / w
                for (x in 0 until w) {
                    val fx = ((x + 0.5f) * sx - 0.5f).coerceIn(0f, glow.w - 1f)
                    val i0 = fx.toInt()
                    gx0[x] = i0; gx1[x] = min(i0 + 1, glow.w - 1); gxf[x] = fx - i0
                }
            }
            IntStream.range(0, bands).parallel().forEach { bi ->
                val y0 = bi * band
                val rows = min(band, h - y0)
                val buf = IntArray(w * rows)
                synchronized(lock) { bmp.getPixels(buf, 0, w, 0, y0, w, rows) }
                for (ry in 0 until rows) {
                    val y = y0 + ry
                    var gy0 = 0; var gy1 = 0; var gyf = 0f
                    if (glow != null) {
                        val fy = ((y + 0.5f) * glow.h / h - 0.5f).coerceIn(0f, glow.h - 1f)
                        gy0 = fy.toInt(); gy1 = min(gy0 + 1, glow.h - 1); gyf = fy - gy0
                    }
                    val gcy = y / gs
                    val iy = gcy.toInt()
                    val fy2 = gcy - iy
                    val sy = fy2 * fy2 * (3f - 2f * fy2)
                    for (x in 0 until w) {
                        val i = ry * w + x
                        val p = buf[i]
                        var r = (p shr 16) and 255
                        var g = (p shr 8) and 255
                        var b = p and 255
                        if (glow != null) {
                            val a0 = gy0 * glow.w + gx0[x]; val a1 = gy0 * glow.w + gx1[x]
                            val b0 = gy1 * glow.w + gx0[x]; val b1 = gy1 * glow.w + gx1[x]
                            val fx = gxf[x]
                            val gr = bil(glow.r, a0, a1, b0, b1, fx, gyf)
                            val gg = bil(glow.g, a0, a1, b0, b1, fx, gyf)
                            val gb = bil(glow.b, a0, a1, b0, b1, fx, gyf)
                            // screen: 1 - (1-a)(1-g)
                            r += (gr * (255 - r) / 255f).toInt()
                            g += (gg * (255 - g) / 255f).toInt()
                            b += (gb * (255 - b) / 255f).toInt()
                        }
                        if (grainAmp > 0f) {
                            val gcx = x / gs
                            val ix = gcx.toInt()
                            val fx2 = gcx - ix
                            val sx2 = fx2 * fx2 * (3f - 2f * fx2)
                            val n0 = hash(ix, iy) + (hash(ix + 1, iy) - hash(ix, iy)) * sx2
                            val n1 = hash(ix, iy + 1) + (hash(ix + 1, iy + 1) - hash(ix, iy + 1)) * sx2
                            val nz = n0 + (n1 - n0) * sy
                            val l = (r * 54 + g * 183 + b * 19) shr 8
                            val t = l / 255f
                            val wgt = 0.35f + 0.65f * (1f - Math.abs(2f * t - 1f))
                            val d = (nz * grainAmp * wgt).toInt()
                            r += d; g += d; b += d
                        }
                        r = if (r < 0) 0 else if (r > 255) 255 else r
                        g = if (g < 0) 0 else if (g > 255) 255 else g
                        b = if (b < 0) 0 else if (b > 255) 255 else b
                        buf[i] = (p and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
                    }
                }
                synchronized(lock) { bmp.setPixels(buf, 0, w, 0, y0, w, rows) }
            }
            bmp
        } catch (t: Throwable) {
            src
        }
    }

    private fun bil(a: FloatArray, a0: Int, a1: Int, b0: Int, b1: Int, fx: Float, fy: Float): Float {
        val t = a[a0] + (a[a1] - a[a0]) * fx
        val u = a[b0] + (a[b1] - a[b0]) * fx
        return t + (u - t) * fy
    }

    /** Nhiễu giá trị trong [-1, 1] theo ô lưới (hạt cố định theo toạ độ, không nhấp nháy giữa các dải). */
    private fun hash(x: Int, y: Int): Float {
        var h = x * 374761393 + y * 668265263 + 0x2545F491
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return ((h and 0xFFFF) / 32767.5f) - 1f
    }

    private fun smooth(a: Float, b: Float, x: Float): Float {
        val t = ((x - a) / (b - a)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun buildGlow(bmp: Bitmap, f: XpanFilter): Glow {
        val div = max(1, max(bmp.width, bmp.height) / 720)
        val sw = max(8, bmp.width / div)
        val sh = max(8, bmp.height / div)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val px = IntArray(sw * sh)
        small.getPixels(px, 0, sw, 0, 0, sw, sh)
        if (small !== bmp) small.recycle()
        val n = sw * sh
        val amp = FloatArray(n)
        for (i in 0 until n) {
            val p = px[i]
            val r = (p shr 16) and 255
            val g = (p shr 8) and 255
            val b = p and 255
            val l = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
            val cMax = max(r, max(g, b)) / 255f
            // Chỉ nguồn đèn / điểm phản quang rực (> 0,86) mới toả quầng halation; tuyệt đối không phủ sương lên giấy trắng hay khẩu trang
            amp[i] = smooth(0.86f, 0.99f, l) * smooth(0.88f, 0.995f, cMax) * (0.35f + 0.65f * l)
        }
        val near = amp.copyOf()
        val far = amp.copyOf()
        val r1 = max(2, (sw * 0.010f).toInt())
        val r2 = r1 * 3
        repeat(3) { box(near, sw, sh, r1) }
        repeat(3) { box(far, sw, sh, r2) }
        val k = f.halo * 255f
        val gr = FloatArray(n); val gg = FloatArray(n); val gb = FloatArray(n)
        for (i in 0 until n) {
            val v = (near[i] * 0.62f + far[i] * 0.55f) * k
            gr[i] = (v * f.haloR).coerceAtMost(255f)
            gg[i] = (v * f.haloG).coerceAtMost(255f)
            gb[i] = (v * f.haloB).coerceAtMost(255f)
        }
        return Glow(sw, sh, gr, gg, gb)
    }

    /** Làm nhoè hộp (trung bình trượt) hai chiều, bờ kẹp. */
    private fun box(a: FloatArray, w: Int, h: Int, r: Int) {
        val tmp = FloatArray(a.size)
        val inv = 1f / (2 * r + 1)
        for (y in 0 until h) {
            val row = y * w
            var s = 0f
            for (k in -r..r) s += a[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[row + x] = s * inv
                s += a[row + (x + r + 1).coerceIn(0, w - 1)] - a[row + (x - r).coerceIn(0, w - 1)]
            }
        }
        for (x in 0 until w) {
            var s = 0f
            for (k in -r..r) s += tmp[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                a[y * w + x] = s * inv
                s += tmp[(y + r + 1).coerceIn(0, h - 1) * w + x] - tmp[(y - r).coerceIn(0, h - 1) * w + x]
            }
        }
    }
}
