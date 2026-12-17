package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * LUNA. 4: ghép 3–4 khung ngắn thành MỘT ảnh cùng kích thước (không phóng 2× như HQ) để giảm nhiễu mà vẫn giữ chi tiết.
 *
 * 1. Chọn khung nét nhất làm chuẩn.
 * 2. Căn chỉnh từng khung với khung chuẩn theo ô 64×64: tháp 4 mức (1/8 → 1/1), mỗi mức tìm lệch ±2 quanh kết quả mức trước
 *    (mức thô nhất ±4), có phạt nhẹ khi lệch xa để ô phẳng không nhảy lung tung; mức cuối nội suy parabol ra nửa điểm ảnh.
 * 3. Gộp từng điểm ảnh: trung bình có trọng số giữa khung chuẩn và các khung đã căn. Trọng số = exp(-d²/2s²), d là chênh độ sáng
 *    với khung chuẩn, s tự suy ra từ mức nhiễu đo được (trung vị |d|) -> điểm trùng khớp thì được trung bình (nhiễu giảm ~√N),
 *    điểm vật chuyển động / căn lệch có d lớn thì bị loại -> không bóng ma, không nhoè cạnh.
 * Bộ lọc màu (proc) áp lên kết quả sau khi ghép. Lỗi / thiếu RAM -> ném ngoại lệ, người gọi quay về ảnh một khung.
 */
object Burst {
    private const val T = 64          // cạnh ô căn chỉnh (điểm ảnh gốc)
    private const val LEVELS = 4

    private class Plane(val w: Int, val h: Int, val v: ByteArray)

    fun merge(paths: List<String>, region: Rect, proc: (IntArray, Int, Int) -> Unit): Bitmap {
        require(paths.size >= 2)
        val w = region.width()
        val h = region.height()
        if (w < T * 2 || h < T * 2) throw IllegalArgumentException("ảnh quá nhỏ")
        val n = paths.size
        // giải mã + dựng tháp độ sáng song song theo khung (giải mã JPEG là bước tốn thời gian nhất)
        val pxA = arrayOfNulls<IntArray>(n)
        val pyA = arrayOfNulls<Array<Plane>>(n)
        val errs = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        IntStream.range(0, n).parallel().forEach { k ->
            try {
                val rgb = decode(paths[k], region, w, h)
                pxA[k] = rgb
                pyA[k] = pyramid(rgb, w, h)
            } catch (t: Throwable) { errs.add(t) }
        }
        errs.peek()?.let { throw it }
        val px = ArrayList<IntArray>(n)
        val pyr = ArrayList<Array<Plane>>(n)
        for (k in 0 until n) { px.add(pxA[k]!!); pyr.add(pyA[k]!!) }
        // khung chuẩn = khung nét nhất (tổng gradient ở 1/4 độ phân giải: nhiễu đã bị trung bình nên ít đánh lừa)
        var ref = 0
        var best = -1L
        for (k in 0 until n) {
            val s = sharpness(pyr[k][2])
            if (s > best) { best = s; ref = k }
        }
        if (ref != 0) {
            val a = px[0]; px[0] = px[ref]; px[ref] = a
            val b = pyr[0]; pyr[0] = pyr[ref]; pyr[ref] = b
        }
        val gw = max(1, w / T)
        val gh = max(1, h / T)
        val vx = Array(n) { FloatArray(gw * gh) }
        val vy = Array(n) { FloatArray(gw * gh) }
        for (k in 1 until n) align(pyr[0], pyr[k], gw, gh, vx[k], vy[k])
        // mức nhiễu hiệu dụng của từng khung: trung vị |chênh độ sáng| sau căn chỉnh (lấy mẫu thưa)
        val wt = Array(n) { FloatArray(256) }
        var sdSum = 0f
        for (k in 1 until n) {
            val hist = IntArray(256)
            var cnt = 0
            val ref0 = px[0]
            var y = 4
            while (y < h - 4) {
                var x = 4
                while (x < w - 4) {
                    val ti = min(y / T, gh - 1) * gw + min(x / T, gw - 1)
                    val sx = x + vx[k][ti]
                    val sy = y + vy[k][ti]
                    if (sx >= 0f && sy >= 0f && sx < w - 1.01f && sy < h - 1.01f) {
                        val yk = lumaAt(px[k], w, sx, sy)
                        val p = ref0[y * w + x]
                        val yr = (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) * (1f / 256f)
                        val d = min(255, abs(yk - yr).toInt())
                        hist[d]++
                        cnt++
                    }
                    x += 8
                }
                y += 8
            }
            var acc = 0
            var med = 0
            while (med < 255 && acc + hist[med] <= cnt / 2) { acc += hist[med]; med++ }
            val sd = max(1.4826f * (med + 0.5f), 1f)
            sdSum += sd
            // chấp nhận rộng hơn (2,2σ): nhiều khung được trung bình hơn -> bớt đốm; vật chuyển động vẫn bị loại vì d lớn
            val s = (2.2f * sd).coerceIn(3f, 28f)
            for (d in 0 until 256) wt[k][d] = exp(-(d.toFloat() * d) / (2f * s * s))
        }
        // gộp theo dải hàng, song song
        val out = px[0]   // ghi đè tại chỗ lên khung chuẩn: mỗi điểm chỉ đọc đúng chính nó
        val band = 32
        val nb = (h + band - 1) / band
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        IntStream.range(0, nb).parallel().forEach { bi ->
            val y0 = bi * band
            val y1 = min(h, y0 + band)
            for (y in y0 until y1) {
                val ty = min(y / T, gh - 1) * gw
                for (x in 0 until w) {
                    val i = y * w + x
                    val p = out[i]
                    val rr = (p shr 16) and 255
                    val gg = (p shr 8) and 255
                    val bb = p and 255
                    val yr = (77 * rr + 150 * gg + 29 * bb) * (1f / 256f)
                    var sr = rr.toFloat()
                    var sg = gg.toFloat()
                    var sb = bb.toFloat()
                    var ws = 1f
                    val ti = ty + min(x / T, gw - 1)
                    for (k in 1 until n) {
                        val fx = x + vx[k][ti]
                        val fy = y + vy[k][ti]
                        if (fx < 0f || fy < 0f || fx >= w - 1.01f || fy >= h - 1.01f) continue
                        val xi = fx.toInt()
                        val yi = fy.toInt()
                        val ax = fx - xi
                        val ay = fy - yi
                        val src = px[k]
                        val o = yi * w + xi
                        val p00 = src[o]
                        val p10 = src[o + 1]
                        val p01 = src[o + w]
                        val p11 = src[o + w + 1]
                        val w00 = (1f - ax) * (1f - ay)
                        val w10 = ax * (1f - ay)
                        val w01 = (1f - ax) * ay
                        val w11 = ax * ay
                        val r = ((p00 shr 16) and 255) * w00 + ((p10 shr 16) and 255) * w10 + ((p01 shr 16) and 255) * w01 + ((p11 shr 16) and 255) * w11
                        val g = ((p00 shr 8) and 255) * w00 + ((p10 shr 8) and 255) * w10 + ((p01 shr 8) and 255) * w01 + ((p11 shr 8) and 255) * w11
                        val b = (p00 and 255) * w00 + (p10 and 255) * w10 + (p01 and 255) * w01 + (p11 and 255) * w11
                        val yk = (77f * r + 150f * g + 29f * b) * (1f / 256f)
                        val d = min(255, abs(yk - yr).toInt())
                        val wgt = wt[k][d]
                        sr += r * wgt
                        sg += g * wgt
                        sb += b * wgt
                        ws += wgt
                    }
                    val inv = 1f / ws
                    val orr = (sr * inv + 0.5f).toInt()
                    val ogg = (sg * inv + 0.5f).toInt()
                    val obb = (sb * inv + 0.5f).toInt()
                    out[i] = (0xFF shl 24) or ((if (orr > 255) 255 else orr) shl 16) or ((if (ogg > 255) 255 else ogg) shl 8) or (if (obb > 255) 255 else obb)
                }
            }
        }
        // khử đốm lẻ: điểm sáng/tối đơn lẻ vượt ngoài dải của 8 điểm lân cận thì kéo về sát dải (cạnh thật có lân cận trải rộng nên không bị ảnh hưởng)
        despeckle(out, w, h, (0.6f * sdSum / (n - 1)).coerceIn(1.5f, 6f))
        // bộ lọc màu sau khi ghép (song song theo khối)
        val total = w * h
        val chunk = (total + cores - 1) / cores
        IntStream.range(0, cores).parallel().forEach { c ->
            val from = c * chunk
            val to = min(total, from + chunk)
            if (from < to) proc(out, from, to)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun despeckle(a: IntArray, w: Int, h: Int, margin: Float) {
        val ly = ByteArray(w * h)
        for (i in 0 until w * h) {
            val p = a[i]
            ly[i] = ((77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8).toByte()
        }
        val band = 64
        val nb = (h + band - 1) / band
        IntStream.range(0, nb).parallel().forEach { bi ->
            for (y in max(1, bi * band) until min(h - 1, bi * band + band)) {
                val o = y * w
                for (x in 1 until w - 1) {
                    val i = o + x
                    val c = ly[i].toInt() and 255
                    var lo = 255
                    var hi = 0
                    for (dy in -1..1) {
                        val r = i + dy * w
                        for (dx in -1..1) {
                            if (dx == 0 && dy == 0) continue
                            val v = ly[r + dx].toInt() and 255
                            if (v < lo) lo = v
                            if (v > hi) hi = v
                        }
                    }
                    val d = when {
                        c > hi + margin -> (hi + margin * 0.3f) - c
                        c < lo - margin -> (lo - margin * 0.3f) - c
                        else -> 0f
                    }
                    if (d != 0f) {
                        val k = (d * 0.85f).toInt()
                        val p = a[i]
                        val r = (((p shr 16) and 255) + k).coerceIn(0, 255)
                        val g = (((p shr 8) and 255) + k).coerceIn(0, 255)
                        val b = ((p and 255) + k).coerceIn(0, 255)
                        a[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
        }
    }

    private fun decode(path: String, region: Rect, w: Int, h: Int): IntArray {
        @Suppress("DEPRECATION")
        val dec = BitmapRegionDecoder.newInstance(path, false) ?: throw IllegalStateException("không đọc được khung")
        try {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val bm = dec.decodeRegion(region, opts) ?: throw IllegalStateException("decodeRegion null")
            try {
                if (bm.width != w || bm.height != h) throw IllegalStateException("khung lệch kích thước")
                val a = IntArray(w * h)
                bm.getPixels(a, 0, w, 0, 0, w, h)
                return a
            } finally {
                bm.recycle()
            }
        } finally {
            dec.recycle()
        }
    }

    private fun pyramid(rgb: IntArray, w: Int, h: Int): Array<Plane> {
        val y0 = ByteArray(w * h)
        for (i in 0 until w * h) {
            val p = rgb[i]
            y0[i] = ((77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8).toByte()
        }
        val list = ArrayList<Plane>(LEVELS)
        list.add(Plane(w, h, y0))
        for (l in 1 until LEVELS) {
            val s = list[l - 1]
            val nw = s.w / 2
            val nh = s.h / 2
            val d = ByteArray(nw * nh)
            for (y in 0 until nh) {
                val r0 = (2 * y) * s.w
                val r1 = r0 + s.w
                for (x in 0 until nw) {
                    val a = (s.v[r0 + 2 * x].toInt() and 255) + (s.v[r0 + 2 * x + 1].toInt() and 255) +
                        (s.v[r1 + 2 * x].toInt() and 255) + (s.v[r1 + 2 * x + 1].toInt() and 255)
                    d[y * nw + x] = ((a + 2) shr 2).toByte()
                }
            }
            list.add(Plane(nw, nh, d))
        }
        return list.toTypedArray()
    }

    private fun sharpness(p: Plane): Long {
        var s = 0L
        for (y in 0 until p.h - 1) {
            val o = y * p.w
            for (x in 0 until p.w - 1) {
                val c = p.v[o + x].toInt() and 255
                s += abs(c - (p.v[o + x + 1].toInt() and 255)) + abs(c - (p.v[o + x + p.w].toInt() and 255))
            }
        }
        return s
    }

    private fun lumaAt(src: IntArray, w: Int, fx: Float, fy: Float): Float {
        val xi = fx.toInt()
        val yi = fy.toInt()
        val ax = fx - xi
        val ay = fy - yi
        val o = yi * w + xi
        fun l(p: Int) = (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) * (1f / 256f)
        val a = l(src[o]) + (l(src[o + 1]) - l(src[o])) * ax
        val b = l(src[o + w]) + (l(src[o + w + 1]) - l(src[o + w])) * ax
        return a + (b - a) * ay
    }

    /** Căn chỉnh khung `fr` vào khung chuẩn `rf`: ghi vector lệch (điểm ảnh gốc, kể cả phần lẻ) cho từng ô. */
    private fun align(rf: Array<Plane>, fr: Array<Plane>, gw: Int, gh: Int, outX: FloatArray, outY: FloatArray) {
        val nt = gw * gh
        // vector theo đơn vị của mức đang xét, truyền từ mức thô xuống mức mịn
        var cx = IntArray(nt)
        var cy = IntArray(nt)
        for (lev in LEVELS - 1 downTo 0) {
            val ts = T shr lev
            val rad = if (lev == LEVELS - 1) 4 else 2
            val R = rf[lev]
            val F = fr[lev]
            val step = if (ts >= 32) 2 else 1
            val nx = IntArray(nt)
            val ny = IntArray(nt)
            val pcx = cx
            val pcy = cy
            val last = lev == 0
            IntStream.range(0, nt).parallel().forEach { t ->
                val ty = t / gw
                val tx = t % gw
                val x0 = tx * ts
                val y0 = ty * ts
                val bx = if (lev == LEVELS - 1) 0 else pcx[t] * 2
                val by = if (lev == LEVELS - 1) 0 else pcy[t] * 2
                var bestCost = Long.MAX_VALUE
                var bo = 0
                var bp = 0
                val side = 2 * rad + 1
                val raw = LongArray(side * side)
                var npix = 0
                for (oy in -rad..rad) {
                    for (ox in -rad..rad) {
                        val fx0 = x0 + bx + ox
                        val fy0 = y0 + by + oy
                        val idx = (oy + rad) * side + (ox + rad)
                        if (fx0 < 0 || fy0 < 0 || fx0 + ts > F.w || fy0 + ts > F.h || x0 + ts > R.w || y0 + ts > R.h) {
                            raw[idx] = -1L
                            continue
                        }
                        var s = 0L
                        var c = 0
                        var yy = 0
                        while (yy < ts) {
                            val ro = (y0 + yy) * R.w + x0
                            val fo = (fy0 + yy) * F.w + fx0
                            var xx = 0
                            while (xx < ts) {
                                s += abs((R.v[ro + xx].toInt() and 255) - (F.v[fo + xx].toInt() and 255))
                                c++
                                xx += step
                            }
                            yy += step
                        }
                        raw[idx] = s
                        npix = c
                        // phạt nhẹ khi lệch xa so với dự đoán của mức thô: ô phẳng/ồn không bị nhảy lung tung
                        val cost = s + ((abs(ox) + abs(oy)) * c * 3L) / 20L
                        if (cost < bestCost) { bestCost = cost; bo = ox; bp = oy }
                    }
                }
                if (bestCost == Long.MAX_VALUE) {
                    nx[t] = bx; ny[t] = by
                } else {
                    nx[t] = bx + bo
                    ny[t] = by + bp
                    if (last) {
                        var fxp = (bx + bo).toFloat()
                        var fyp = (by + bp).toFloat()
                        val cI = (bp + rad) * side + (bo + rad)
                        if (bo - 1 >= -rad && bo + 1 <= rad) {
                            val a = raw[cI - 1]; val b = raw[cI]; val c2 = raw[cI + 1]
                            if (a >= 0 && c2 >= 0) fxp += parab(a, b, c2)
                        }
                        if (bp - 1 >= -rad && bp + 1 <= rad) {
                            val a = raw[cI - side]; val b = raw[cI]; val c2 = raw[cI + side]
                            if (a >= 0 && c2 >= 0) fyp += parab(a, b, c2)
                        }
                        outX[t] = fxp
                        outY[t] = fyp
                    }
                }
                if (last && bestCost == Long.MAX_VALUE) { outX[t] = 0f; outY[t] = 0f }
            }
            cx = nx
            cy = ny
        }
    }

    /** Đỉnh parabol qua ba giá trị SAD liền kề, giới hạn ±0,5 điểm ảnh. */
    private fun parab(a: Long, b: Long, c: Long): Float {
        val d = (a - 2 * b + c).toFloat()
        if (d <= 1e-3f) return 0f
        return (0.5f * (a - c).toFloat() / d).coerceIn(-0.5f, 0.5f)
    }
}
