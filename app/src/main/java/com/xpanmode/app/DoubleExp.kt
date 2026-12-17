package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import java.io.File
import java.util.stream.IntStream
import kotlin.math.min
import kotlin.math.pow

/** Chỗ giữ ảnh thứ nhất của một cặp phơi sáng kép: tệp JPEG đã xử lí (còn nguyên hướng cảm biến) + góc xoay lúc chụp. */
class DeSlot {
    @Volatile var file: File? = null
    @Volatile var rotation = 0
}

/**
 * Phơi sáng kép: trộn ảnh thứ hai (đã xử lí xong) với ảnh thứ nhất.
 * Trộn theo ÁNH SÁNG TUYẾN TÍNH như phim thật: hai lần phơi cộng ánh sáng lại (mỗi lần nửa liều, nhân hệ số bù GAIN để ảnh không tối đi),
 * nên vùng sáng của ảnh này hiện xuyên qua vùng tối của ảnh kia, còn chỗ cả hai cùng sáng thì cháy nhẹ như phim.
 */
object DoubleExp {
    private const val GAIN = 1.3f

    private val toLin = FloatArray(256) { i ->
        val c = i / 255f
        if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
    private val toSrgb = ByteArray(4096) { i ->
        val l = i / 4095f
        val c = if (l <= 0.0031308f) l * 12.92f else 1.055f * l.pow(1f / 2.4f) - 0.055f
        (c * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
    }

    /** Trả về ảnh đã trộn (cùng kích thước [a]); [a] bị giải phóng nếu phải tạo ảnh mới. */
    fun blend(a: Bitmap, first: File, firstRot: Int, rot: Int): Bitmap {
        val w = a.width
        val h = a.height
        var b: Bitmap = BitmapFactory.decodeFile(first.absolutePath, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: throw IllegalStateException(tr("Không đọc được ảnh thứ nhất"))
        try {
            val delta = (((rot - firstRot) % 360) + 360) % 360
            if (delta != 0 || b.width != w || b.height != h) {
                val fitted = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val sw = if (delta == 90 || delta == 270) b.height else b.width
                val sh = if (delta == 90 || delta == 270) b.width else b.height
                val s = maxOf(w.toFloat() / sw, h.toFloat() / sh)   // phủ kín khung rồi cắt giữa, không méo
                val m = Matrix()
                m.postTranslate(-b.width / 2f, -b.height / 2f)
                m.postRotate(delta.toFloat())
                m.postScale(s, s)
                m.postTranslate(w / 2f, h / 2f)
                Canvas(fitted).drawBitmap(b, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
                b.recycle()
                b = fitted
            }
            val out = if (a.isMutable) a else a.copy(Bitmap.Config.ARGB_8888, true).also { a.recycle() }
            val band = 256
            val pa = IntArray(w * band)
            val pb = IntArray(w * band)
            var y0 = 0
            while (y0 < h) {
                val rows = min(band, h - y0)
                out.getPixels(pa, 0, w, 0, y0, w, rows)
                b.getPixels(pb, 0, w, 0, y0, w, rows)
                IntStream.range(0, rows).parallel().forEach { r ->
                    var i = r * w
                    val end = i + w
                    while (i < end) {
                        val x = pa[i]
                        val y = pb[i]
                        val rr = (toLin[(x shr 16) and 255] + toLin[(y shr 16) and 255]) * (0.5f * GAIN)
                        val gg = (toLin[(x shr 8) and 255] + toLin[(y shr 8) and 255]) * (0.5f * GAIN)
                        val bb = (toLin[x and 255] + toLin[y and 255]) * (0.5f * GAIN)
                        val ri = toSrgb[(min(rr, 1f) * 4095f + 0.5f).toInt()].toInt() and 255
                        val gi = toSrgb[(min(gg, 1f) * 4095f + 0.5f).toInt()].toInt() and 255
                        val bi = toSrgb[(min(bb, 1f) * 4095f + 0.5f).toInt()].toInt() and 255
                        pa[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
                        i++
                    }
                }
                out.setPixels(pa, 0, w, 0, y0, w, rows)
                y0 += rows
            }
            return out
        } finally {
            if (!b.isRecycled) b.recycle()
        }
    }
}
