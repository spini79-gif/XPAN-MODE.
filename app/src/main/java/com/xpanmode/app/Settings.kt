package com.xpanmode.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Biểu tượng của từng dòng cài đặt. */
enum class SIcon { RAW, ORIGINAL, VOLUME, SHUTTER, BEEP, SILENT, DEVICE, LENS, PLAIN, FRAMED, AI_CHIP, SPARKLE, SLIDERS, UP_RES, NIGHT, BADGE, DIAL, PALETTE, GLOBE, TRANSITION, REPLAY }

/** Ô biểu tượng bo góc, nét cam trên nền cam mờ. */
class SettingIconView(ctx: Context, private val kind: SIcon) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private val path = Path()

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        p.style = Paint.Style.FILL
        p.color = 0x26F47B20
        c.drawRoundRect(0f, 0f, w, h, 12f * dn, 12f * dn, p)
        val cx = w / 2f
        val cy = h / 2f
        val u = min(w, h) / 24f           // 1 đơn vị = 1/24 ô
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.7f * dn
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = ORANGE
        when (kind) {
            SIcon.RAW -> {
                c.drawRoundRect(cx - 8 * u, cy - 5.5f * u, cx + 8 * u, cy + 5.5f * u, 2.5f * u, 2.5f * u, p)
                p.style = Paint.Style.FILL
                p.typeface = Typeface.DEFAULT_BOLD
                p.textAlign = Paint.Align.CENTER
                p.textSize = 6.4f * u
                c.drawText("RAW", cx, cy + 2.3f * u, p)
                p.typeface = Typeface.DEFAULT
            }
            SIcon.ORIGINAL -> {
                c.drawRoundRect(cx - 8.5f * u, cy - 6.5f * u, cx + 8.5f * u, cy + 6.5f * u, 2f * u, 2f * u, p)
                p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(2.2f * u, 2f * u), 0f)
                c.drawRect(cx - 4.5f * u, cy - 3f * u, cx + 4.5f * u, cy + 3f * u, p)
                p.pathEffect = null
            }
            SIcon.VOLUME -> {
                // điện thoại nằm ngang + hai phím âm lượng ở cạnh trên
                c.drawRoundRect(cx - 8 * u, cy - 4.5f * u, cx + 8 * u, cy + 6 * u, 2.5f * u, 2.5f * u, p)
                c.drawLine(cx - 3.5f * u, cy - 7.5f * u, cx - 3.5f * u, cy - 4.5f * u, p)
                c.drawLine(cx + 0.5f * u, cy - 7.5f * u, cx + 0.5f * u, cy - 4.5f * u, p)
                c.drawCircle(cx + 4.8f * u, cy + 0.8f * u, 1.3f * u, p)
            }
            SIcon.SHUTTER -> {
                // thân máy ảnh + ống kính
                c.drawRoundRect(cx - 8.5f * u, cy - 4.5f * u, cx + 8.5f * u, cy + 6.5f * u, 2.5f * u, 2.5f * u, p)
                c.drawLine(cx - 3f * u, cy - 4.5f * u, cx - 1.8f * u, cy - 7f * u, p)
                c.drawLine(cx - 1.8f * u, cy - 7f * u, cx + 1.8f * u, cy - 7f * u, p)
                c.drawLine(cx + 1.8f * u, cy - 7f * u, cx + 3f * u, cy - 4.5f * u, p)
                c.drawCircle(cx, cy + 1f * u, 3.4f * u, p)
            }
            SIcon.BEEP -> {
                // ô lấy nét + sóng âm
                val a = 4.5f * u
                val l = 2.6f * u
                val x0 = cx - 7f * u; val x1 = cx + 3f * u
                val y0 = cy - 5f * u; val y1 = cy + 5f * u
                c.drawLine(x0, y0 + l, x0, y0, p); c.drawLine(x0, y0, x0 + l, y0, p)
                c.drawLine(x1 - l, y0, x1, y0, p); c.drawLine(x1, y0, x1, y0 + l, p)
                c.drawLine(x0, y1 - l, x0, y1, p); c.drawLine(x0, y1, x0 + l, y1, p)
                c.drawLine(x1 - l, y1, x1, y1, p); c.drawLine(x1, y1, x1, y1 - l, p)
                p.style = Paint.Style.FILL
                c.drawCircle((x0 + x1) / 2f, cy, 1.1f * u, p)
                p.style = Paint.Style.STROKE
                val r = RectF(cx + 4f * u - a * 0.6f, cy - a, cx + 4f * u + a * 0.6f + 2 * u, cy + a)
                c.drawArc(r, -50f, 100f, false, p)
            }
            SIcon.SILENT -> {
                // chuông có gạch chéo
                path.reset()
                path.moveTo(cx - 6f * u, cy + 4f * u)
                path.lineTo(cx + 6f * u, cy + 4f * u)
                path.lineTo(cx + 4.4f * u, cy + 2.2f * u)
                path.lineTo(cx + 4.4f * u, cy - 1.5f * u)
                path.cubicTo(cx + 4.4f * u, cy - 6.5f * u, cx - 4.4f * u, cy - 6.5f * u, cx - 4.4f * u, cy - 1.5f * u)
                path.lineTo(cx - 4.4f * u, cy + 2.2f * u)
                path.close()
                c.drawPath(path, p)
                c.drawArc(RectF(cx - 1.8f * u, cy + 3f * u, cx + 1.8f * u, cy + 7f * u), 20f, 140f, false, p)
                c.drawLine(cx - 7f * u, cy - 7f * u, cx + 7f * u, cy + 7f * u, p)
            }
            SIcon.DEVICE -> {
                c.drawRoundRect(cx - 5f * u, cy - 8f * u, cx + 5f * u, cy + 8f * u, 2.5f * u, 2.5f * u, p)
                c.drawLine(cx - 1.5f * u, cy + 6f * u, cx + 1.5f * u, cy + 6f * u, p)
                p.strokeWidth = 1.3f * dn
                c.drawLine(cx - 2.6f * u, cy - 4f * u, cx + 2.6f * u, cy - 4f * u, p)
                c.drawLine(cx - 2.6f * u, cy - 1f * u, cx + 1f * u, cy - 1f * u, p)
            }
            SIcon.LENS -> {
                c.drawCircle(cx, cy, 8f * u, p)
                c.drawCircle(cx, cy, 4.2f * u, p)
                for (i in 0 until 6) {
                    val a = Math.toRadians(i * 60.0)
                    c.drawLine(
                        cx + 4.2f * u * cos(a).toFloat(), cy + 4.2f * u * sin(a).toFloat(),
                        cx + 8f * u * cos(a + 0.5).toFloat(), cy + 8f * u * sin(a + 0.5).toFloat(), p
                    )
                }
            }
            SIcon.AI_CHIP -> {
                // Vi mạch AI với các chân kết nối và tia sáng ở tâm
                c.drawRoundRect(cx - 5.2f * u, cy - 5.2f * u, cx + 5.2f * u, cy + 5.2f * u, 2f * u, 2f * u, p)
                for (d in floatArrayOf(-2.6f, 0f, 2.6f)) {
                    c.drawLine(cx + d * u, cy - 5.2f * u, cx + d * u, cy - 7.8f * u, p)
                    c.drawLine(cx + d * u, cy + 5.2f * u, cx + d * u, cy + 7.8f * u, p)
                    c.drawLine(cx - 5.2f * u, cy + d * u, cx - 7.8f * u, cy + d * u, p)
                    c.drawLine(cx + 5.2f * u, cy + d * u, cx + 7.8f * u, cy + d * u, p)
                }
                path.reset()
                path.moveTo(cx, cy - 3.0f * u)
                path.lineTo(cx + 0.9f * u, cy - 0.9f * u)
                path.lineTo(cx + 3.0f * u, cy)
                path.lineTo(cx + 0.9f * u, cy + 0.9f * u)
                path.lineTo(cx, cy + 3.0f * u)
                path.lineTo(cx - 0.9f * u, cy + 0.9f * u)
                path.lineTo(cx - 3.0f * u, cy)
                path.lineTo(cx - 0.9f * u, cy - 0.9f * u)
                path.close()
                p.style = Paint.Style.FILL
                c.drawPath(path, p)
            }
            SIcon.SPARKLE -> {
                // Ngôi sao 4 cánh lấp lánh + sao nhỏ cho mục Có gì mới
                path.reset()
                path.moveTo(cx - 1.2f * u, cy - 7.2f * u)
                path.quadTo(cx - 1.2f * u, cy - 1.2f * u, cx + 4.8f * u, cy - 1.2f * u)
                path.quadTo(cx - 1.2f * u, cy - 1.2f * u, cx - 1.2f * u, cy + 4.8f * u)
                path.quadTo(cx - 1.2f * u, cy - 1.2f * u, cx - 7.2f * u, cy - 1.2f * u)
                path.quadTo(cx - 1.2f * u, cy - 1.2f * u, cx - 1.2f * u, cy - 7.2f * u)
                path.close()
                c.drawPath(path, p)
                c.drawLine(cx + 5.2f * u, cy + 2.8f * u, cx + 5.2f * u, cy + 7.2f * u, p)
                c.drawLine(cx + 3.0f * u, cy + 5.0f * u, cx + 7.4f * u, cy + 5.0f * u, p)
            }
            SIcon.SLIDERS -> {
                // 3 thanh gạt tinh chỉnh thuật toán
                val ys = floatArrayOf(-5f, 0f, 5f)
                val xs = floatArrayOf(-2.5f, 3.0f, -1.0f)
                for (k in 0..2) {
                    val yy = cy + ys[k] * u
                    val xx = cx + xs[k] * u
                    c.drawLine(cx - 7.5f * u, yy, xx - 2.2f * u, yy, p)
                    c.drawLine(xx + 2.2f * u, yy, cx + 7.5f * u, yy, p)
                    c.drawCircle(xx, yy, 2.0f * u, p)
                }
            }
            SIcon.UP_RES -> {
                // Khung phóng đại độ phân giải cao (mũi tên mở góc)
                c.drawRoundRect(cx - 7.5f * u, cy - 6.5f * u, cx + 7.5f * u, cy + 6.5f * u, 2.2f * u, 2.2f * u, p)
                c.drawLine(cx - 3.5f * u, cy + 3.2f * u, cx + 3.5f * u, cy - 3.2f * u, p)
                c.drawLine(cx + 0.5f * u, cy - 3.2f * u, cx + 3.5f * u, cy - 3.2f * u, p)
                c.drawLine(cx + 3.5f * u, cy - 3.2f * u, cx + 3.5f * u, cy - 0.2f * u, p)
                c.drawLine(cx - 3.5f * u, cy + 3.2f * u, cx - 0.5f * u, cy + 3.2f * u, p)
                c.drawLine(cx - 3.5f * u, cy + 3.2f * u, cx - 3.5f * u, cy + 0.2f * u, p)
            }
            SIcon.NIGHT -> {
                // Trăng lưỡi liềm + sao đêm
                path.reset()
                path.moveTo(cx + 1.5f * u, cy - 7.0f * u)
                path.cubicTo(cx - 6.5f * u, cy - 6.5f * u, cx - 8.5f * u, cy + 3.5f * u, cx - 1.5f * u, cy + 7.0f * u)
                path.cubicTo(cx + 2.8f * u, cy + 8.5f * u, cx + 6.8f * u, cy + 5.5f * u, cx + 7.2f * u, cy + 2.0f * u)
                path.cubicTo(cx + 2.5f * u, cy + 4.0f * u, cx - 2.2f * u, cy + 0.5f * u, cx - 1.2f * u, cy - 4.0f * u)
                path.cubicTo(cx - 0.6f * u, cy - 5.5f * u, cx + 0.4f * u, cy - 6.5f * u, cx + 1.5f * u, cy - 7.0f * u)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx + 5.0f * u, cy - 4.5f * u, 1.3f * u, p)
            }
            SIcon.BADGE -> {
                // Con dấu / nhãn watermark HQ
                c.drawCircle(cx, cy - 1.8f * u, 5.2f * u, p)
                c.drawLine(cx - 2.8f * u, cy + 2.8f * u, cx - 4.2f * u, cy + 7.8f * u, p)
                c.drawLine(cx - 4.2f * u, cy + 7.8f * u, cx, cy + 6.0f * u, p)
                c.drawLine(cx, cy + 6.0f * u, cx + 4.2f * u, cy + 7.8f * u, p)
                c.drawLine(cx + 4.2f * u, cy + 7.8f * u, cx + 2.8f * u, cy + 2.8f * u, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy - 1.8f * u, 1.6f * u, p)
            }
            SIcon.DIAL -> {
                // Bánh xe xoay có khía (X2D II)
                c.drawRoundRect(cx - 7.5f * u, cy - 4.5f * u, cx + 7.5f * u, cy + 4.5f * u, 2.2f * u, 2.2f * u, p)
                for (dx in floatArrayOf(-4.2f, -1.4f, 1.4f, 4.2f)) {
                    c.drawLine(cx + dx * u, cy - 3.6f * u, cx + dx * u, cy + 3.6f * u, p)
                }
                c.drawLine(cx, cy - 7.2f * u, cx, cy - 5.5f * u, p)
            }
            SIcon.PALETTE -> {
                // Giọt màu / bảng phối màu thân máy
                path.reset()
                path.moveTo(cx, cy - 7.5f * u)
                path.cubicTo(cx + 6.2f * u, cy - 1.0f * u, cx + 6.8f * u, cy + 5.8f * u, cx, cy + 7.2f * u)
                path.cubicTo(cx - 6.8f * u, cy + 5.8f * u, cx - 6.2f * u, cy - 1.0f * u, cx, cy - 7.5f * u)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx - 1.8f * u, cy + 2.0f * u, 1.2f * u, p)
            }
            SIcon.GLOBE -> {
                // Quả địa cầu ngôn ngữ
                val gr = 7.4f * u
                c.drawCircle(cx, cy, gr, p)
                c.drawOval(RectF(cx - 3.4f * u, cy - gr, cx + 3.4f * u, cy + gr), p)
                c.drawLine(cx - gr, cy, cx + gr, cy, p)
                c.drawLine(cx - 6.2f * u, cy - 3.8f * u, cx + 6.2f * u, cy - 3.8f * u, p)
                c.drawLine(cx - 6.2f * u, cy + 3.8f * u, cx + 6.2f * u, cy + 3.8f * u, p)
            }
            SIcon.TRANSITION -> {
                // Hai khung hình chuyển cảnh + mũi tên
                c.drawRoundRect(cx - 7.8f * u, cy - 5.8f * u, cx + 1.8f * u, cy + 3.2f * u, 2f * u, 2f * u, p)
                c.drawRoundRect(cx - 1.8f * u, cy - 2.8f * u, cx + 7.8f * u, cy + 6.2f * u, 2f * u, 2f * u, p)
            }
            SIcon.REPLAY -> {
                // Vòng mũi tên phát lại + tam giác play ở tâm
                val rr = 7.0f * u
                c.drawArc(RectF(cx - rr, cy - rr, cx + rr, cy + rr), -50f, 305f, false, p)
                c.drawLine(cx + 4.4f * u, cy - 5.4f * u, cx + 5.8f * u, cy - 2.4f * u, p)
                c.drawLine(cx + 4.4f * u, cy - 5.4f * u, cx + 1.4f * u, cy - 4.4f * u, p)
                path.reset()
                path.moveTo(cx - 1.8f * u, cy - 2.8f * u)
                path.lineTo(cx + 3.2f * u, cy)
                path.lineTo(cx - 1.8f * u, cy + 2.8f * u)
                path.close()
                p.style = Paint.Style.FILL
                c.drawPath(path, p)
            }
            SIcon.PLAIN, SIcon.FRAMED -> {
                c.drawRoundRect(cx - 8f * u, cy - 6.5f * u, cx + 8f * u, cy + 6.5f * u, 2f * u, 2f * u, p)
                path.reset()
                path.moveTo(cx - 8f * u, cy + 4f * u)
                path.lineTo(cx - 3f * u, cy - 1.5f * u)
                path.lineTo(cx + 1f * u, cy + 2.5f * u)
                path.lineTo(cx + 3.5f * u, cy)
                path.lineTo(cx + 8f * u, cy + 4.5f * u)
                c.drawPath(path, p)
            }
        }
    }
}

/** Mũi tên quay lại: vẽ bằng nét để nằm đúng tâm nút (ký tự "‹" của font luôn bị lệch). */
class SettingsBackView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density

    init { isClickable = true }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2.2f * dn
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.color = Theme.ink
        val a = 6f * dn
        val path = Path()
        path.moveTo(cx + a * 0.45f, cy - a)
        path.lineTo(cx - a * 0.55f, cy)
        path.lineTo(cx + a * 0.45f, cy + a)
        c.drawPath(path, p)
    }
}

/** Công tắc dạng viên thuốc: cam khi bật, núm trắng trượt mượt. */
class SettingToggle(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private var pos = 0f
    private var anim: ValueAnimator? = null
    var checked = false
        private set

    fun setChecked(v: Boolean, animate: Boolean = true) {
        checked = v
        anim?.cancel()
        if (!animate) { pos = if (v) 1f else 0f; invalidate(); return }
        anim = ValueAnimator.ofFloat(pos, if (v) 1f else 0f).apply {
            duration = 160
            interpolator = DecelerateInterpolator()
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val off = if (Theme.light) 0x33000000 else 0x44FFFFFF
        val a = pos
        p.style = Paint.Style.FILL
        p.color = blend(off, ORANGE, a)
        c.drawRoundRect(0f, 0f, w, h, h / 2f, h / 2f, p)
        val r = h / 2f - 3f * dn
        val x = h / 2f + (w - h) * a
        p.color = 0x33000000
        c.drawCircle(x, h / 2f + 1f * dn, r, p)
        p.color = Color.WHITE
        c.drawCircle(x, h / 2f, r, p)
    }

    private fun blend(c1: Int, c2: Int, t: Float): Int {
        fun ch(s: Int) = (((c1 shr s) and 255) + ((((c2 shr s) and 255) - ((c1 shr s) and 255)) * t)).toInt().coerceIn(0, 255)
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}

/** Hình minh hoạ nhỏ cho kiểu lưu ảnh: ảnh trơn hoặc ảnh có khung trắng + dòng thông số. */
class SavePreviewView(ctx: Context, private val framed: Boolean) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 8f * dn
        var l = 0f; var t = 0f; var rr = w; var b = h
        p.style = Paint.Style.FILL
        if (framed) {
            p.color = 0xFFF4F4F4.toInt()
            c.drawRoundRect(0f, 0f, w, h, r, r, p)
            l = w * 0.07f; t = h * 0.09f; rr = w - l; b = h * 0.76f
        }
        // "ảnh": bầu trời chuyển sắc + đồi
        val ph = RectF(l, t, rr, b)
        p.shader = LinearGradient(0f, t, 0f, b, 0xFFF6B26B.toInt(), 0xFF3C2A3E.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(ph, if (framed) 3f * dn else r, if (framed) 3f * dn else r, p)
        p.shader = null
        c.save()
        c.clipRect(ph)
        p.color = 0xFF1C1520.toInt()
        val hill = Path()
        hill.moveTo(l, b)
        hill.lineTo(l, b - (b - t) * 0.25f)
        hill.quadTo(l + (rr - l) * 0.35f, b - (b - t) * 0.6f, l + (rr - l) * 0.62f, b - (b - t) * 0.28f)
        hill.quadTo(l + (rr - l) * 0.85f, b - (b - t) * 0.12f, rr, b - (b - t) * 0.32f)
        hill.lineTo(rr, b)
        hill.close()
        c.drawPath(hill, p)
        p.color = 0xFFFFE2B0.toInt()
        c.drawCircle(l + (rr - l) * 0.72f, t + (b - t) * 0.3f, (b - t) * 0.12f, p)
        c.restore()
        if (framed) {
            // watermark thông số
            p.color = 0xFF55555A.toInt()
            c.drawRoundRect(l, h * 0.83f, l + w * 0.34f, h * 0.83f + 3f * dn, 2f * dn, 2f * dn, p)
            p.color = 0xFFA0A0A6.toInt()
            c.drawRoundRect(l, h * 0.83f + 7f * dn, l + w * 0.52f, h * 0.83f + 9.5f * dn, 2f * dn, 2f * dn, p)
            p.color = ORANGE
            c.drawCircle(rr - 4f * dn, h * 0.83f + 2f * dn, 2.6f * dn, p)
        }
    }
}

/** Hình minh hoạ cho hiệu ứng chụp: 0 = loát ảnh (âm bản + ảnh bay về album), 1 = màn chập (màn hình nháy đen một phát). */
class FxPreviewView(ctx: Context, private val style: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private val clip = Path()

    private fun photo(c: Canvas, r: RectF, negative: Boolean) {
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(
            0f, r.top, 0f, r.bottom,
            if (negative) 0xFF0A4D94.toInt() else 0xFFF6B26B.toInt(),
            if (negative) 0xFFC3D5C1.toInt() else 0xFF3C2A3E.toInt(), Shader.TileMode.CLAMP
        )
        c.drawRect(r, p)
        p.shader = null
        c.save()
        c.clipRect(r)
        p.color = if (negative) 0xFFE3EADF.toInt() else 0xFF1C1520.toInt()
        val hill = Path()
        val w = r.width()
        val h = r.height()
        hill.moveTo(r.left, r.bottom)
        hill.lineTo(r.left, r.bottom - h * 0.25f)
        hill.quadTo(r.left + w * 0.35f, r.bottom - h * 0.6f, r.left + w * 0.62f, r.bottom - h * 0.28f)
        hill.quadTo(r.left + w * 0.85f, r.bottom - h * 0.12f, r.right, r.bottom - h * 0.32f)
        hill.lineTo(r.right, r.bottom)
        hill.close()
        c.drawPath(hill, p)
        c.restore()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 8f * dn
        p.style = Paint.Style.FILL
        p.color = if (Theme.light) 0xFFE9E9ED.toInt() else 0xFF0C0C0E.toInt()
        c.drawRoundRect(0f, 0f, w, h, r, r, p)
        clip.reset()
        clip.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
        c.save()
        c.clipPath(clip)
        if (style == 0) {
            // khung đóng băng âm bản + thumbnail nhỏ ở góc: ảnh "bay về" album
            photo(c, RectF(w * 0.06f, h * 0.14f, w * 0.72f, h * 0.86f), true)
            val th = RectF(w * 0.78f, h * 0.58f, w * 0.94f, h * 0.58f + w * 0.16f)
            p.color = 0xFFF47B20.toInt()
            c.drawRoundRect(th.left - 2f * dn, th.top - 2f * dn, th.right + 2f * dn, th.bottom + 2f * dn, 5f * dn, 5f * dn, p)
            photo(c, th, false)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.6f * dn
            p.strokeCap = Paint.Cap.ROUND
            p.color = 0xFFF47B20.toInt()
            val arc = Path()
            arc.moveTo(w * 0.60f, h * 0.30f)
            arc.quadTo(w * 0.80f, h * 0.18f, w * 0.86f, h * 0.50f)
            c.drawPath(arc, p)
            p.style = Paint.Style.FILL
        } else {
            val ph = RectF(w * 0.06f, h * 0.14f, w * 0.94f, h * 0.86f)
            photo(c, ph, false)
            // màn hình nháy đen một phát
            p.color = 0xE6040404.toInt()
            c.drawRect(ph, p)
            // 3 chấm: chụp liên tiếp
            p.color = 0xFFF47B20.toInt()
            for (i in 0 until 3) c.drawCircle(w * 0.44f + i * 9f * dn, h * 0.93f, 2.2f * dn, p)
        }
        c.restore()
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f * dn
        p.color = if (Theme.light) 0x22000000 else 0x24FFFFFF
        c.drawRoundRect(0.5f * dn, 0.5f * dn, w - 0.5f * dn, h - 0.5f * dn, r, r, p)
    }
}

/** Hình minh hoạ nhỏ cho từng kiểu dấu chìm (0 cổ điển, 1 Gallery, 2 Dải thông số, 3 Logo + tên máy, 4 Chỉ logo). */
class WatermarkPreviewView(ctx: Context, private val style: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dn = resources.displayMetrics.density
    private val clip = Path()

    private fun photo(c: Canvas, r: RectF) {
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, 0xFFF6B26B.toInt(), 0xFF3C2A3E.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(r, p)
        p.shader = null
        c.save()
        c.clipRect(r)
        p.color = 0xFF1C1520.toInt()
        val hill = Path()
        val w = r.width()
        val h = r.height()
        hill.moveTo(r.left, r.bottom)
        hill.lineTo(r.left, r.bottom - h * 0.25f)
        hill.quadTo(r.left + w * 0.35f, r.bottom - h * 0.6f, r.left + w * 0.62f, r.bottom - h * 0.28f)
        hill.quadTo(r.left + w * 0.85f, r.bottom - h * 0.12f, r.right, r.bottom - h * 0.32f)
        hill.lineTo(r.right, r.bottom)
        hill.close()
        c.drawPath(hill, p)
        p.color = 0xFFFFE2B0.toInt()
        c.drawCircle(r.left + w * 0.72f, r.top + h * 0.3f, h * 0.12f, p)
        c.restore()
    }

    private fun bar(c: Canvas, l: Float, t: Float, w: Float, h: Float, color: Int) {
        p.style = Paint.Style.FILL
        p.color = color
        c.drawRoundRect(l, t, l + w, t + h, h / 2f, h / 2f, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = 8f * dn
        p.style = Paint.Style.FILL
        p.color = when (style) {
            0, 6 -> 0xFFF4F4F4.toInt()
            12 -> 0xFF7B151B.toInt()
            13 -> 0xFF143828.toInt()
            else -> Color.WHITE
        }
        c.drawRoundRect(0f, 0f, w, h, r, r, p)
        clip.reset()
        clip.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)
        val redDot = 0xFFE82828.toInt()
        when (style) {
            0, 6 -> {
                photo(c, RectF(w * 0.07f, h * 0.2f, w * 0.93f, h * 0.72f))
                bar(c, w * 0.36f, h * 0.07f, w * 0.24f, 3f * dn, 0xFF222226.toInt())
                if (style == 6) { p.style = Paint.Style.FILL; p.color = redDot; c.drawCircle(w * 0.635f, h * 0.07f + 1.5f * dn, 1.8f * dn, p) }
                bar(c, w * 0.34f, h * 0.80f, w * 0.32f, 3f * dn, 0xFF55555A.toInt())
                bar(c, w * 0.26f, h * 0.80f + 8f * dn, w * 0.48f, 2.5f * dn, 0xFFA0A0A6.toInt())
            }
            1 -> {
                photo(c, RectF(w * 0.06f, h * 0.25f, w * 0.94f, h * 0.76f))
                bar(c, w * 0.06f, h * 0.09f, w * 0.15f, 4f * dn, 0xFF111114.toInt())
                bar(c, w * 0.06f, h * 0.86f, w * 0.30f, 3f * dn, 0xFF44444A.toInt())
                bar(c, w * 0.70f, h * 0.86f, w * 0.24f, 3.5f * dn, 0xFF111114.toInt())
            }
            3, 8 -> {
                c.save()
                c.clipPath(clip)
                photo(c, RectF(0f, 0f, w, h))
                c.restore()
                bar(c, w * 0.20f, h * 0.88f, w * 0.30f, 3f * dn, 0xE6FFFFFF.toInt())
                bar(c, w * 0.53f, h * 0.875f, w * 0.0075f, 6f * dn, 0xE6FFFFFF.toInt())
                bar(c, w * 0.57f, h * 0.88f, w * 0.20f, 3.4f * dn, 0xFFFFFFFF.toInt())
                if (style == 8) { p.style = Paint.Style.FILL; p.color = redDot; c.drawCircle(w * 0.805f, h * 0.88f + 1.7f * dn, 1.8f * dn, p) }
            }
            4, 9 -> {
                c.save()
                c.clipPath(clip)
                photo(c, RectF(0f, 0f, w, h))
                c.restore()
                if (style == 4) {
                    bar(c, w * 0.33f, h * 0.80f, w * 0.34f, 3.6f * dn, 0xFFFFFFFF.toInt())
                    bar(c, w * 0.40f, h * 0.80f + 8f * dn, w * 0.20f, 1.8f * dn, 0xE6FFFFFF.toInt())
                } else {
                    bar(c, w * 0.35f, h * 0.79f, w * 0.26f, 3.6f * dn, 0xFFFFFFFF.toInt())
                    p.style = Paint.Style.FILL; p.color = redDot
                    c.drawCircle(w * 0.645f, h * 0.79f + 1.8f * dn, 1.9f * dn, p)
                    bar(c, w * 0.38f, h * 0.79f + 8f * dn, w * 0.24f, 1.8f * dn, 0xE6FFFFFF.toInt())
                }
            }
            5, 10 -> {
                c.save()
                c.clipPath(clip)
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(0f, 0f, 0f, h, 0xFF9A7A50.toInt(), 0xFF3A2A1C.toInt(), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w, h, p)
                p.shader = null
                photo(c, RectF(w * 0.02f, h * 0.18f, w * 0.98f, h * 0.76f))
                c.restore()
                bar(c, w * 0.36f, h * 0.075f, w * 0.24f, 3.4f * dn, 0xFFFFFFFF.toInt())
                if (style == 10) { p.style = Paint.Style.FILL; p.color = redDot; c.drawCircle(w * 0.635f, h * 0.075f + 1.7f * dn, 1.8f * dn, p) }
                bar(c, w * 0.34f, h * 0.815f, w * 0.32f, 3f * dn, 0xFFFFFFFF.toInt())
                bar(c, w * 0.30f, h * 0.815f + 8f * dn, w * 0.40f, 2f * dn, 0xB0FFFFFF.toInt())
            }
            11 -> {
                // Noel Classic White
                c.save(); c.clipPath(clip); photo(c, RectF(0f, 0f, w, h * 0.76f)); c.restore()
                p.style = Paint.Style.FILL; p.color = 0xFFC82828.toInt()
                c.drawCircle(w * 0.06f, h * 0.88f, 2.2f * dn, p)
                c.drawCircle(w * 0.94f, h * 0.88f, 2.2f * dn, p)
                bar(c, w * 0.12f, h * 0.86f, w * 0.28f, 3.6f * dn, 0xFF151518.toInt())
                bar(c, w * 0.56f, h * 0.83f, w * 0.32f, 2.6f * dn, 0xFFA67C37.toInt())
                bar(c, w * 0.62f, h * 0.83f + 5.5f * dn, w * 0.26f, 1.8f * dn, 0xFF888890.toInt())
            }
            12 -> {
                // Noel Festive Crimson
                c.save(); c.clipPath(clip); photo(c, RectF(0f, 0f, w, h * 0.76f)); c.restore()
                p.style = Paint.Style.FILL; p.color = 0xCCFFFFFF.toInt()
                c.drawCircle(w * 0.06f, h * 0.88f, 2.2f * dn, p)
                c.drawCircle(w * 0.94f, h * 0.88f, 2.2f * dn, p)
                bar(c, w * 0.12f, h * 0.86f, w * 0.28f, 3.6f * dn, Color.WHITE)
                bar(c, w * 0.56f, h * 0.83f, w * 0.32f, 2.6f * dn, 0xEEFFFFFF.toInt())
                bar(c, w * 0.62f, h * 0.83f + 5.5f * dn, w * 0.26f, 1.8f * dn, 0xAAFFFFFF.toInt())
            }
            13 -> {
                // Noel Pine & Gold
                c.save(); c.clipPath(clip); photo(c, RectF(0f, 0f, w, h * 0.76f)); c.restore()
                val gold = 0xFFD9B675.toInt()
                p.style = Paint.Style.FILL; p.color = gold
                c.drawRect(0f, h * 0.76f, w, h * 0.76f + 1.5f * dn, p)
                c.drawCircle(w * 0.06f, h * 0.88f, 2.0f * dn, p)
                c.drawCircle(w * 0.94f, h * 0.88f, 2.0f * dn, p)
                bar(c, w * 0.12f, h * 0.86f, w * 0.28f, 3.6f * dn, Color.WHITE)
                bar(c, w * 0.56f, h * 0.83f, w * 0.32f, 2.6f * dn, gold)
                bar(c, w * 0.62f, h * 0.83f + 5.5f * dn, w * 0.26f, 1.8f * dn, 0xB8DDE8E2.toInt())
            }
            14 -> {
                // Noel Snow Overlay
                c.save(); c.clipPath(clip); photo(c, RectF(0f, 0f, w, h))
                p.style = Paint.Style.FILL
                p.shader = LinearGradient(0f, h * 0.65f, 0f, h, 0x00000000, 0x9912151C.toInt(), Shader.TileMode.CLAMP)
                c.drawRect(0f, h * 0.65f, w, h, p)
                p.shader = null
                c.restore()
                p.style = Paint.Style.FILL; p.color = 0xCCFFFFFF.toInt()
                c.drawCircle(w * 0.09f, h * 0.84f, 2.2f * dn, p)
                c.drawCircle(w * 0.91f, h * 0.84f, 2.2f * dn, p)
                bar(c, w * 0.22f, h * 0.81f, w * 0.56f, 3.2f * dn, Color.WHITE)
                bar(c, w * 0.32f, h * 0.81f + 6.5f * dn, w * 0.36f, 1.8f * dn, 0xCCFFFFFF.toInt())
            }
            15 -> {
                // Noel Festive Frame (trắng pha đỏ góc trái dưới & xanh thông góc phải trên, viền 2 bên mỏng, trên-dưới dày)
                c.save(); c.clipPath(clip)
                p.style = Paint.Style.FILL
                p.shader = android.graphics.RadialGradient(
                    0f, h, max(w, h) * 0.75f,
                    intArrayOf(0x66D8222C, 0x22E43A44, 0x00FFFFFF),
                    floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, p)
                p.shader = android.graphics.RadialGradient(
                    w, 0f, max(w, h) * 0.75f,
                    intArrayOf(0x62127A43, 0x201D8E52, 0x00FFFFFF),
                    floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, p)
                p.shader = null
                photo(c, RectF(w * 0.045f, h * 0.19f, w * 0.955f, h * 0.73f))
                c.restore()
                bar(c, w * 0.32f, h * 0.075f, w * 0.36f, 2.8f * dn, 0xFF1A1D22.toInt())
                bar(c, w * 0.34f, h * 0.80f, w * 0.30f, 3.4f * dn, 0xFF14161A.toInt())
                p.style = Paint.Style.FILL; p.color = redDot
                c.drawCircle(w * 0.675f, h * 0.80f + 1.7f * dn, 1.6f * dn, p)
                bar(c, w * 0.28f, h * 0.80f + 6.5f * dn, w * 0.44f, 1.8f * dn, 0xFF6A707C.toInt())
            }
            else -> {
                // 2 (Hasselblad Strip) & 7 (Luna Strip)
                c.save()
                c.clipPath(clip)
                photo(c, RectF(0f, 0f, w, h * 0.78f))
                c.restore()
                bar(c, w * 0.05f, h * 0.855f, w * 0.26f, 4f * dn, 0xFF111114.toInt())
                bar(c, w * 0.66f, h * 0.835f, w * 0.25f, 3f * dn, 0xFF111114.toInt())
                bar(c, w * 0.70f, h * 0.835f + 6.5f * dn, w * 0.25f, 2f * dn, 0xFFA0A0A6.toInt())
                p.style = Paint.Style.FILL
                p.color = if (style == 7) redDot else ORANGE
                c.drawCircle(w * 0.675f, h * 0.835f + 7.5f * dn, 1.8f * dn, p)
            }
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1f * dn
        p.color = 0x1F000000
        c.drawRoundRect(0.5f * dn, 0.5f * dn, w - 0.5f * dn, h - 0.5f * dn, r, r, p)
    }
}

/**
 * Màn hình Cài đặt riêng, cuộn dọc, phủ kín màn hình. Khi mở, MainActivity tạm dừng camera + bỏ giữ sáng màn hình để tiết kiệm pin.
 * Mỗi dòng gồm biểu tượng, tên, mô tả ngắn và công tắc; kiểu lưu ảnh có hình minh hoạ để chọn trực quan.
 */
class SettingsView(ctx: Context, private val prefs: Prefs, private val lensReport: () -> String) : FrameLayout(ctx) {
    var onClosed: (() -> Unit)? = null
    var onReplayIntro: (() -> Unit)? = null
    var onReplayX2dBoot: (() -> Unit)? = null
    val isOpen: Boolean get() = visibility == VISIBLE

    private val dn = resources.displayMetrics.density
    private var nameEdit: EditText? = null
    private var safe = 0

    init {
        isClickable = true
        visibility = GONE
    }

    fun setSafe(l: Int, r: Int) {
        safe = maxOf(l, r)
        setPadding(safe, 0, safe, 0)
    }

    private fun dp(v: Float) = (v * dn).toInt()
    private val bg get() = if (Theme.light) 0xFFF1F1F4.toInt() else 0xFF0B0B0D.toInt()
    private val cardBg get() = if (Theme.light) Color.WHITE else 0xFF18181B.toInt()
    private val hair get() = if (Theme.light) 0x1F000000 else 0x24FFFFFF
    private val sub get() = if (Theme.light) 0xFF6C6C74.toInt() else 0xFF9C9CA4.toInt()

    private fun rounded(color: Int, r: Float, strokeW: Float = 0f, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = r * dn
        if (strokeW > 0f) setStroke((strokeW * dn).toInt().coerceAtLeast(1), stroke)
    }

    fun show() {
        removeAllViews()
        setBackgroundColor(bg)
        build()
        animate().cancel()
        alpha = 0f
        visibility = VISIBLE
        animate().alpha(1f).setDuration(180).start()
    }

    fun hide() {
        if (!isOpen) return
        prefs.deviceName = nameEdit?.text?.toString()?.trim() ?: prefs.deviceName
        animate().cancel()
        animate().alpha(0f).setDuration(140).withEndAction {
            visibility = GONE
            alpha = 1f
            removeAllViews()
            nameEdit = null
            onClosed?.invoke()
        }.start()
    }

    /** Hiển thị popup toàn màn hình có animation mở/đóng sống động (mờ nền + phóng nhẹ + trượt). */
    private fun showAnimatedFullscreenDialog(content: View): Pair<android.app.Dialog, (() -> Unit) -> Unit> {
        var closing = false
        val backdrop = FrameLayout(context).apply {
            setBackgroundColor(0xCC000000.toInt())
            alpha = 0f
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        content.alpha = 0f
        content.scaleX = 0.93f
        content.scaleY = 0.93f
        content.translationY = dp(26f).toFloat()
        backdrop.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        lateinit var dismissAnim: (() -> Unit) -> Unit
        val dlg = object : android.app.Dialog(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen) {
            override fun onBackPressed() {
                dismissAnim {}
            }
        }
        dismissAnim = { after ->
            if (!closing) {
                closing = true
                content.animate()
                    .alpha(0f)
                    .scaleX(0.94f)
                    .scaleY(0.94f)
                    .translationY(dp(20f).toFloat())
                    .setDuration(190L)
                    .setInterpolator(android.view.animation.AccelerateInterpolator(1.5f))
                    .start()
                backdrop.animate()
                    .alpha(0f)
                    .setDuration(200L)
                    .withEndAction {
                        try { dlg.dismiss() } catch (_: Throwable) {}
                        after()
                    }
                    .start()
            }
        }
        dlg.setContentView(backdrop)
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setDimAmount(0f)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        dlg.show()
        backdrop.animate().alpha(1f).setDuration(220L).start()
        content.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(280L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(2.2f))
            .start()
        return dlg to dismissAnim
    }

    private fun openLuna4iInfoDialog() {
        var dismissPopup: ((() -> Unit) -> Unit)? = null
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val hdr = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20f), dp(24f), dp(18f), dp(12f))
        }
        val titleTv = TextView(context).apply {
            text = tr("Thuật toán xử lí hình ảnh: LUNA. 4I")
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Theme.ink)
        }
        hdr.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val closeBtn = TextView(context).apply {
            text = tr("Đóng")
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Theme.ink)
            background = rounded(cardBg, 10f, 1f, hair)
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            setOnClickListener { dismissPopup?.invoke {} }
        }
        hdr.addView(closeBtn)
        root.addView(hdr)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        val wrap = FrameLayout(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(4f), dp(16f), dp(32f))
        }

        val intro = TextView(context).apply {
            text = tr("LUNA. 4I là bộ xử lí ảnh thế hệ mới của Hassle Kam., giúp ảnh chụp sạch hơn, rõ nét tự nhiên và có màu sắc giàu cảm xúc mà vẫn giữ tốc độ chụp nhanh.")
            textSize = 13.5f
            setTextColor(sub)
            setLineSpacing(dp(3f).toFloat(), 1f)
            setPadding(dp(4f), 0, dp(4f), dp(14f))
        }
        body.addView(intro)

        val points = listOf(
            tr("Giảm nhiễu hạt nhưng không làm bệt ảnh") to tr("Làm sạch các hạt nhiễu ở vùng tối và mảng màu trơn, đồng thời giữ lại trọn vẹn chi tiết thật như sợi tóc, vân vải hay chữ viết."),
            tr("Độ nét tự nhiên, không bị gắt giả") to tr("Tăng độ rõ ở những đường nét thật của chủ thể, hạn chế viền trắng khó chịu hay cảm giác bị chỉnh quá tay."),
            tr("AI HDR đa phơi sáng thế hệ mới") to tr("Luôn tích hợp sẵn trên mọi chế độ chụp: tự phân tích ánh sáng và ghép đa phơi sáng theo dải, giữ rõ chi tiết bóng đèn/nguồn sáng gắt và chữ viết trên nền trắng, đồng thời giữ vùng tối thoáng sáng tự nhiên."),
            tr("Cân bằng ánh sáng theo môi trường") to tr("Tự nhận biết cảnh nắng gắt, trong nhà hay thiếu sáng để giảm cháy sáng ở vùng đèn/trời và giữ vùng tối sâu, rõ khối."),
            tr("Bộ màu AI LUNA. 4I linh hoạt") to tr("Tích hợp sẵn 3 phong cách màu AI: Hassle Cinema (điện ảnh sâu lắng, bụi bặm), Vibrant (rực rỡ hài hòa theo bối cảnh) và Real Color (màu chân thực gần với mắt nhìn nhất)."),
            tr("Xử lí nhanh trên mọi chế độ chụp") to tr("Hoạt động mượt mà trên cả ảnh thường, ảnh chất lượng cao (HQ / UP) lẫn chế độ chụp nhanh để bạn bấm là có ảnh đẹp.")
        )
        for ((head, desc) in points) {
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(cardBg, 14f, 1f, hair)
                setPadding(dp(16f), dp(12f), dp(16f), dp(12f))
            }
            val hTv = TextView(context).apply {
                text = head
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ORANGE)
            }
            val dTv = TextView(context).apply {
                text = desc
                textSize = 13f
                setTextColor(Theme.ink)
                setLineSpacing(dp(2.5f).toFloat(), 1f)
                setPadding(0, dp(4f), 0, 0)
            }
            box.addView(hTv)
            box.addView(dTv)
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = dp(10f)
            body.addView(box, lp)
        }

        val maxW = dp(580f)
        val avail = resources.displayMetrics.widthPixels - 2 * safe
        wrap.addView(body, FrameLayout.LayoutParams(min(maxW, avail), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        scroll.addView(wrap, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val (_, dismissFn) = showAnimatedFullscreenDialog(root)
        dismissPopup = dismissFn
    }

    private fun openUpdateQrDialog() {
        var dismissPopup: ((() -> Unit) -> Unit)? = null
        val root = CommunityGroup.buildView(context, tr("Đóng")) {
            dismissPopup?.invoke {}
        }
        val (_, dismissFn) = showAnimatedFullscreenDialog(root)
        dismissPopup = dismissFn
        root.requestApplyInsets()
    }

    // ------------------------------------------------------------------ dựng giao diện

    private fun build() {
        val top = LinearLayout(context)
        top.orientation = LinearLayout.VERTICAL
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // thanh tiêu đề
        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
        val back = SettingsBackView(context)
        back.background = rounded(if (Theme.light) 0x14000000 else 0x22FFFFFF, 20f, 1f, hair)
        back.setOnClickListener { hide() }
        back.pressFeedback(0.9f, false)
        bar.addView(back, LinearLayout.LayoutParams(dp(40f), dp(40f)))
        val titles = LinearLayout(context)
        titles.orientation = LinearLayout.VERTICAL
        titles.setPadding(dp(12f), 0, 0, 0)
        val t1 = TextView(context)
        t1.text = tr("Cài đặt")
        t1.textSize = 19f
        t1.typeface = Typeface.DEFAULT_BOLD
        t1.setTextColor(Theme.ink)
        titles.addView(t1)
        val t2 = TextView(context)
        t2.text = tr("Camera tạm dừng khi mở cài đặt để tiết kiệm pin")
        t2.textSize = 11.5f
        t2.setTextColor(sub)
        titles.addView(t2)
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val updBtn = TextView(context)
        updBtn.text = tr("Tham gia nhóm")
        updBtn.textSize = 13f
        updBtn.typeface = Typeface.DEFAULT_BOLD
        updBtn.setTextColor(ORANGE)
        updBtn.gravity = Gravity.CENTER
        updBtn.background = rounded(cardBg, 20f, 1.2f, 0x99F47B20.toInt())
        updBtn.setPadding(dp(14f), 0, dp(14f), 0)
        updBtn.setOnClickListener { openUpdateQrDialog() }
        updBtn.pressFeedback(0.92f, false)
        val updLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f))
        updLp.rightMargin = dp(8f)
        bar.addView(updBtn, updLp)
        val done = TextView(context)
        done.text = "Xong"
        done.textSize = 14f
        done.typeface = Typeface.DEFAULT_BOLD
        done.setTextColor(Color.WHITE)
        done.gravity = Gravity.CENTER
        done.background = rounded(ORANGE, 20f)
        done.setPadding(dp(18f), 0, dp(18f), 0)
        done.setOnClickListener { hide() }
        done.pressFeedback(0.92f, false)
        bar.addView(done, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)))
        top.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val sv = ScrollView(context)
        sv.isVerticalScrollBarEnabled = false
        sv.overScrollMode = View.OVER_SCROLL_NEVER
        val wrap = FrameLayout(context)
        val col = LinearLayout(context)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(14f), dp(4f), dp(14f), dp(80f))
        val maxW = dp(620f)
        val avail = resources.displayMetrics.widthPixels - 2 * safe
        wrap.addView(col, FrameLayout.LayoutParams(min(maxW, avail), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        sv.addView(wrap, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        top.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // --- Giới thiệu thuật toán xử lí hình ảnh: LUNA. 4I
        val cAlgo = card(col)
        (cAlgo.layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(10f)
        val rAlgo = row(cAlgo, SIcon.AI_CHIP, tr("Thuật toán xử lí hình ảnh: LUNA. 4I"), tr("Chạm để xem LUNA. 4I giúp cải thiện ảnh như thế nào"))
        val algoChev = TextView(context).apply {
            text = "›"
            textSize = 20f
            setTextColor(sub)
        }
        (rAlgo as LinearLayout).addView(algoChev)
        rAlgo.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            openLuna4iInfoDialog()
        }
        // Có gì mới (xem lại bất cứ lúc nào)
        val cNew = card(col)
        val rNew = row(cNew, SIcon.SPARKLE, tr("Có gì mới"), tr("Xem lại các thay đổi của phiên bản {0}", WhatsNew.VERSION))
        val newChev = TextView(context).apply {
            text = "›"
            textSize = 20f
            setTextColor(sub)
        }
        (rNew as LinearLayout).addView(newChev)
        rNew.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            (context as? android.app.Activity)?.let { a -> WhatsNew.show(a) }
        }
        divider(cNew)
        val rCheckUpd = row(cNew, SIcon.GLOBE, tr("Kiểm tra cập nhật"), tr("Kiểm tra bản phát hành mới nhất từ GitHub"))
        val updChev = TextView(context).apply {
            text = "›"
            textSize = 20f
            setTextColor(sub)
        }
        (rCheckUpd as LinearLayout).addView(updChev)
        rCheckUpd.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            (context as? android.app.Activity)?.let { a -> UpdateChecker.checkManual(a) }
        }

        // --- Biểu tượng ứng dụng (dải chọn nhanh nằm dưới Kiểm tra cập nhật và trên Chụp & lưu ảnh)
        val cAppIcon = card(col)
        (cAppIcon.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10f)
        run {
            val activeIconId = AppIconManager.currentIconId(context)
            var pendingIconId = activeIconId
            val rIcon = row(
                cAppIcon,
                SIcon.SPARKLE,
                tr("Biểu tượng ứng dụng"),
                tr("Chọn biểu tượng màn hình chính (ứng dụng sẽ tự thoát để cập nhật)")
            )
            val applyPill = TextView(context).apply {
                text = tr("Áp dụng")
                textSize = 11.5f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                setTextColor(android.graphics.Color.WHITE)
                setPadding(dp(12f), dp(5f), dp(12f), dp(5f))
                background = rounded(ORANGE, 14f, 0f, 0)
                visibility = View.GONE
                setOnClickListener {
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    AppIconManager.applyIcon(context, pendingIconId, exitAppAfter = true)
                }
            }
            (rIcon as LinearLayout).addView(applyPill, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { leftMargin = dp(8f) })

            val iconStrip = AppIconStripView(
                context = context,
                initialIconId = activeIconId,
                iconSizeDp = 54f,
                edgeFadeColor = cardBg,
                accentColor = ORANGE,
                labelTextColor = sub,
                activeLabelColor = Theme.ink,
                edgeFadeWidthDp = 28f
            ) { selId, isSecondTap ->
                pendingIconId = selId
                val diff = (selId != activeIconId)
                applyPill.visibility = if (diff) View.VISIBLE else View.GONE
                if (diff && isSecondTap) {
                    AppIconManager.applyIcon(context, selId, exitAppAfter = true)
                }
            }
            iconStrip.setPadding(0, 0, 0, dp(10f))
            cAppIcon.addView(iconStrip, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }

        // --- Chụp & lưu ảnh
        section(col, tr("CHỤP & LƯU ẢNH"))
        val c1 = card(col)
        toggleRow(c1, SIcon.RAW, tr("Lưu thêm file RAW (DNG)"), tr("Chỉ hoạt động nếu ống kính hỗ trợ RAW. Tốn thêm dung lượng."), prefs.saveRaw) { prefs.saveRaw = it }
        divider(c1)
        run {
            row(c1, SIcon.SLIDERS, tr("Thuật toán ảnh thường (LUNA.4I)"), tr("Chọn Tự động hoặc thử từng phương án để so sánh (gắn hậu tố _EXT / _RAW1X / _BURST)."))
            val algoDesc = TextView(context)
            algoDesc.textSize = 11.5f
            algoDesc.setTextColor(sub)
            algoDesc.setPadding(dp(14f), 0, dp(14f), dp(8f))
            val descMap = arrayOf(
                tr("Tự động: ưu tiên Camera2 Extensions (AUTO/HDR) -> RAW 1× HDR+ -> Burst 4–5 khung tắt ANR."),
                tr("Extensions: gọi thẳng lõi MFNR + HDR chính hãng của máy (nhanh, sạch như app gốc nếu máy mở)."),
                tr("RAW 1× HDR+: chụp 4–5 khung RAW và ghép 1× bằng Catmull-Rom 4×4, triệt tiêu hoàn toàn đốm ANR."),
                tr("Burst 4–5 khung: tắt ANR phần cứng và luôn ghép đa khung ở mọi mức sáng, dùng được mọi ống kính.")
            )
            val algoGrid = LinearLayout(context)
            algoGrid.orientation = LinearLayout.HORIZONTAL
            algoGrid.setPadding(dp(14f), 0, dp(14f), dp(14f))
            val algoViews = ArrayList<Pair<TextView, Int>>()
            fun refreshAlgo() {
                val cur = prefs.normalAlgo
                algoDesc.text = descMap[cur.coerceIn(0, 3)]
                for ((tv, v) in algoViews) {
                    val sel = v == cur
                    tv.background = rounded(cardBg, 10f, if (sel) 2f else 1f, if (sel) ORANGE else hair)
                    tv.setTextColor(if (sel) ORANGE else Theme.ink)
                }
            }
            val opts = listOf(0 to tr("Tự động"), 1 to "Extensions", 2 to "RAW 1×", 3 to "Burst")
            for ((idx, pr) in opts.withIndex()) {
                val tv = TextView(context)
                tv.text = pr.second
                tv.textSize = 12.5f
                tv.typeface = Typeface.DEFAULT_BOLD
                tv.gravity = Gravity.CENTER
                tv.setPadding(dp(4f), dp(10f), dp(4f), dp(10f))
                tv.setOnClickListener {
                    prefs.normalAlgo = pr.first
                    refreshAlgo()
                    it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
                val lpA = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                if (idx > 0) lpA.leftMargin = dp(6f)
                algoGrid.addView(tv, lpA)
                algoViews.add(tv to pr.first)
            }
            refreshAlgo()
            c1.addView(algoDesc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            c1.addView(algoGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        divider(c1)
        toggleRow(c1, SIcon.SPARKLE, tr("AI HDR (LUNA.4I)"), tr("Luôn bật ghép đa phơi sáng AI HDR làm lõi xử lí trên mọi chế độ chụp: cứu chi tiết bóng đèn gắt, giữ chữ rõ nét trên nền trắng và vùng tối thoáng sáng tự nhiên."), prefs.aiHdr) { prefs.aiHdr = it }
        divider(c1)
        toggleRow(c1, SIcon.UP_RES, tr("UP: máy xử lí ảnh"), tr("Chỉ áp dụng ở chế độ UP. Bật: ghép các khung đã qua khử nhiễu/làm nét của máy (làm nét sau ghép nhẹ hơn). Tắt: ghép khung thô, app tự xử lí."), prefs.upDeviceIsp) { prefs.upDeviceIsp = it }
        divider(c1)
        toggleRow(c1, SIcon.NIGHT, tr("Thiếu sáng: máy xử lí (chế độ đêm của máy)"), tr("Bật: chụp thiếu sáng bằng chế độ đêm / AI của chính máy (màu và độ sạch giống app camera gốc) nếu hãng máy cho app ngoài dùng; chỉ ra 1 ảnh, bỏ qua ghép LUNA. Máy không hỗ trợ thì tự dùng LUNA Night."), prefs.nightExt) { prefs.nightExt = it }
        divider(c1)
        toggleRow(c1, SIcon.BADGE, tr("Logo LUNA trên ảnh HQ"), tr("In chữ LUNA ở góc trên-trái ảnh chất lượng cao, nằm trong ảnh với mọi kiểu khung."), prefs.hqLogo) { prefs.hqLogo = it }
        divider(c1)
        toggleRow(c1, SIcon.ORIGINAL, tr("Giữ ảnh gốc full-frame"), tr("Lưu thêm bản không cắt 65:24, không áp bộ lọc."), prefs.keepOriginal) { prefs.keepOriginal = it }

        val label = TextView(context)
        label.text = tr("Ảnh tự lưu sau khi chụp")
        label.textSize = 14f
        label.typeface = Typeface.DEFAULT_BOLD
        label.setTextColor(Theme.ink)
        label.setPadding(dp(4f), dp(16f), 0, dp(2f))
        col.addView(label)
        val hint = TextView(context)
        hint.text = tr("Chọn 1 kiểu — chạm vào hình để đổi")
        hint.textSize = 11.5f
        hint.setTextColor(sub)
        hint.setPadding(dp(4f), 0, 0, dp(8f))
        col.addView(hint)
        saveChoice(col)

        // --- Điều khiển & âm thanh
        section(col, tr("ĐIỀU KHIỂN & ÂM THANH"))
        val c2 = card(col)
        toggleRow(c2, SIcon.VOLUME, tr("Phím âm lượng để chụp"), tr("Nhấn tăng hoặc giảm âm lượng như nút chụp thật."), prefs.volumeShutter) { prefs.volumeShutter = it }
        divider(c2)
        toggleRow(c2, SIcon.SHUTTER, tr("Âm thanh màn trập cổ điển"), tr("Phát tiếng “tách” khi chụp."), prefs.sound) { prefs.sound = it }
        divider(c2)
        toggleRow(c2, SIcon.BEEP, tr("Tiếng “tách” khi lấy nét xong"), tr("Âm thanh khoá nét như máy ảnh cơ."), prefs.focusSound) { prefs.focusSound = it }
        divider(c2)
        toggleRow(c2, SIcon.SILENT, tr("Im lặng theo chế độ máy"), tr("Tắt mọi âm thanh khi điện thoại ở chế độ im lặng hoặc rung."), prefs.respectSilent) { prefs.respectSilent = it }

        // --- Khung ảnh
        section(col, tr("KHUNG ẢNH"))
        val c3 = card(col)
        val devRow = row(c3, SIcon.DEVICE, tr("Tên máy trên khung ảnh"), tr("Hiện ở dòng thông số của ảnh có khung. Để trống sẽ dùng tên mặc định."))
        val et = EditText(context)
        et.inputType = InputType.TYPE_CLASS_TEXT
        et.setSingleLine()
        et.hint = PhotoProcessor.defaultDeviceName()
        et.setText(prefs.deviceName)
        et.textSize = 14f
        et.setTextColor(Theme.ink)
        et.setHintTextColor(sub)
        et.background = rounded(if (Theme.light) 0x0D000000 else 0x1AFFFFFF, 10f, 1f, hair)
        et.setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        nameEdit = et
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.setMargins(dp(14f), 0, dp(14f), dp(14f))
        c3.addView(et, lp)
        devRow.alpha = 1f

        // --- X2D II
        section(col, "X2D II (4:3)")
        val cx2 = card(col)
        toggleRow(cx2, SIcon.DIAL, tr("Bánh xe trên tay cầm: lấy nét tay"), tr("Chỉ có ở giao diện 4:3 (menu nút XPAN ▸ 4:3). Bật: vuốt bánh xe sang phải / trái để lấy nét tay (vuốt sang trái hết cỡ để về tự động lấy nét). Tắt: vuốt bánh xe để chỉnh EV (phải = sáng hơn)."), prefs.dialFocus) { prefs.dialFocus = it }
        divider(cx2)
        toggleRow(cx2, SIcon.PALETTE, tr("Màu thân máy: xanh rêu"), tr("Phiên bản màu xanh rêu của giao diện X2D II (thân, khối màn hình, phím, nút tiêu cự, tay cầm). Tắt: đen xám như mặc định. Áp dụng khi đóng Cài đặt."), prefs.x2dGreen) { prefs.x2dGreen = it }
        divider(cx2)
        val rX2dBoot = row(cx2, SIcon.REPLAY, tr("Khởi động lại X2D"), tr("Đặt lại nút nguồn & màn hình khởi động X2D II để kiểm tra lại."))
        rX2dBoot.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            hide()
            postDelayed({ onReplayX2dBoot?.invoke() }, 220L)
        }
        rX2dBoot.pressFeedback(0.985f, false)

        // --- Ngôn ngữ (2 nút: Tự động / Lựa chọn -> mở bảng toàn màn hình 11 ngôn ngữ)
        section(col, "NGÔN NGỮ / LANGUAGE")
        val cl = card(col)
        row(cl, SIcon.GLOBE, tr("Ngôn ngữ"), tr("Tự động: theo ngôn ngữ của máy (hỗ trợ 11 ngôn ngữ)."))
        val chips = LinearLayout(context)
        chips.orientation = LinearLayout.HORIZONTAL
        chips.setPadding(dp(14f), 0, dp(14f), dp(14f))

        val btnAuto = TextView(context).apply {
            text = tr("Tự động")
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(8f), dp(11f), dp(8f), dp(11f))
        }
        val btnChoose = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8f), dp(11f), dp(8f), dp(11f))
        }

        fun refreshLangButtons() {
            val isAuto = prefs.lang == I18n.AUTO
            btnAuto.background = rounded(cardBg, 12f, if (isAuto) 2f else 1f, if (isAuto) ORANGE else hair)
            btnAuto.setTextColor(if (isAuto) ORANGE else Theme.ink)
            btnChoose.text = if (isAuto) tr("Lựa chọn") else "${tr("Lựa chọn")} · ${I18n.nameOf(prefs.lang)}"
            btnChoose.background = rounded(cardBg, 12f, if (!isAuto) 2f else 1f, if (!isAuto) ORANGE else hair)
            btnChoose.setTextColor(if (!isAuto) ORANGE else Theme.ink)
        }

        fun openLanguagePicker() {
            var dismissPopup: ((() -> Unit) -> Unit)? = null
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(bg)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            // Header
            val hdr = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20f), dp(42f), dp(18f), dp(16f))
            }
            val titleTv = TextView(context).apply {
                text = tr("Chọn ngôn ngữ")
                textSize = 20f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Theme.ink)
            }
            hdr.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val closeBtn = TextView(context).apply {
                text = tr("Đóng")
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Theme.ink)
                background = rounded(cardBg, 10f, 1f, hair)
                setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                setOnClickListener { dismissPopup?.invoke {} }
            }
            hdr.addView(closeBtn)
            root.addView(hdr)

            val scroll = ScrollView(context).apply { isFillViewport = true }
            val listBox = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16f), dp(4f), dp(16f), dp(32f))
            }
            for (item in I18n.LANGUAGES) {
                val active = prefs.lang == item.id
                val itemRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = rounded(cardBg, 14f, if (active) 2f else 1f, if (active) ORANGE else hair)
                    setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
                    setOnClickListener {
                        val same = prefs.lang == item.id
                        it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                        dismissPopup?.invoke {
                            if (same) return@invoke
                            prefs.lang = item.id
                            I18n.init(item.id)
                            refreshLangButtons()
                            (context as? android.app.Activity)?.recreate()
                        }
                    }
                }
                val badge = TextView(context).apply {
                    text = item.code
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    setTextColor(if (active) ORANGE else sub)
                    background = rounded(bg, 8f, 1f, if (active) ORANGE else hair)
                    setPadding(0, dp(6f), 0, dp(6f))
                }
                itemRow.addView(badge, LinearLayout.LayoutParams(dp(40f), ViewGroup.LayoutParams.WRAP_CONTENT))

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14f), 0, dp(8f), 0)
                }
                val mainName = TextView(context).apply {
                    text = item.nativeName
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(if (active) ORANGE else Theme.ink)
                }
                val subName = TextView(context).apply {
                    text = item.subName
                    textSize = 12f
                    setTextColor(sub)
                }
                textCol.addView(mainName)
                textCol.addView(subName)
                itemRow.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                if (active) {
                    val chk = TextView(context).apply {
                        text = "✓"
                        textSize = 18f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(ORANGE)
                    }
                    itemRow.addView(chk)
                }
                val rlp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                rlp.bottomMargin = dp(10f)
                listBox.addView(itemRow, rlp)
            }
            scroll.addView(listBox)
            root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            val (_, dismissFn) = showAnimatedFullscreenDialog(root)
            dismissPopup = dismissFn
        }

        btnAuto.setOnClickListener {
            if (prefs.lang == I18n.AUTO) return@setOnClickListener
            prefs.lang = I18n.AUTO
            I18n.init(I18n.AUTO)
            refreshLangButtons()
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            (context as? android.app.Activity)?.recreate()
        }
        btnChoose.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            openLanguagePicker()
        }

        chips.addView(btnAuto, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val lpChoose = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        lpChoose.leftMargin = dp(8f)
        chips.addView(btnChoose, lpChoose)
        refreshLangButtons()
        cl.addView(chips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // --- Hiệu ứng chuyển cảnh (đổi ống kính)
        section(col, tr("HIỆU ỨNG CHUYỂN CẢNH"))
        val cf = card(col)
        row(cf, SIcon.TRANSITION, tr("Hiệu ứng chuyển cảnh"), tr("Kiểu hiệu ứng khi đổi ống kính (góc rộng / 1× / tele)."))
        val fxChips = LinearLayout(context)
        fxChips.orientation = LinearLayout.HORIZONTAL
        fxChips.setPadding(dp(14f), 0, dp(14f), dp(14f))
        val fxViews = ArrayList<Pair<TextView, Int>>()
        fun refreshFx() {
            for ((tv, v) in fxViews) {
                val sel = v == prefs.lensFx
                tv.background = rounded(cardBg, 12f, if (sel) 2f else 1f, if (sel) ORANGE else hair)
                tv.setTextColor(if (sel) ORANGE else Theme.ink)
            }
        }
        for ((i, pr) in listOf(0 to "Zoom blur", 1 to tr("Đóng màn chập")).withIndex()) {
            val tv = TextView(context)
            tv.text = pr.second
            tv.textSize = 14f
            tv.typeface = Typeface.DEFAULT_BOLD
            tv.gravity = Gravity.CENTER
            tv.setPadding(0, dp(11f), 0, dp(11f))
            tv.setOnClickListener {
                prefs.lensFx = pr.first
                refreshFx()
                it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) lp.leftMargin = dp(8f)
            fxChips.addView(tv, lp)
            fxViews.add(tv to pr.first)
        }
        refreshFx()
        cf.addView(fxChips, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // --- LUNA. FRAME (Hybrid Offline + Cloud AI)
        section(col, "LUNA. FRAME")
        val cLunaFrame = card(col)
        fun lfSubText(): String = if (prefs.geminiApiKey.isNotBlank()) {
            tr("Hybrid · Cloud Gemini Vision + AI Offline trên máy")
        } else {
            tr("AI Offline trên máy (thêm Gemini API Key để phân tích sâu hơn)")
        }
        val rLunaFrame = row(cLunaFrame, SIcon.SPARKLE, tr("LUNA. FRAME AI Key (Tùy chọn)"), lfSubText())
        val lfVal = TextView(context).apply {
            text = if (prefs.geminiApiKey.isNotBlank()) "✓" else "›"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (prefs.geminiApiKey.isNotBlank()) ORANGE else sub)
        }
        (rLunaFrame as LinearLayout).addView(lfVal)
        rLunaFrame.setOnClickListener {
            val input = android.widget.EditText(context).apply {
                setText(prefs.geminiApiKey)
                setHint("AIza...")
                setSingleLine(true)
                setTextColor(Theme.ink)
                setHintTextColor(sub)
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                background = rounded(bg, 12f, 1f, hair)
            }
            val box = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18f), dp(12f), dp(18f), dp(4f))
                val desc = TextView(context).apply {
                    text = tr("Để trống để dùng 100% AI Offline. Nhập Gemini API Key nếu muốn bật thêm phân tích ngữ nghĩa Cloud AI.")
                    textSize = 12.5f
                    setTextColor(sub)
                    setPadding(0, 0, 0, dp(10f))
                }
                addView(desc)
                addView(input)
            }
            android.app.AlertDialog.Builder(context)
                .setTitle("LUNA. FRAME · Gemini API Key")
                .setView(box)
                .setPositiveButton(tr("Lưu")) { _, _ ->
                    prefs.geminiApiKey = input.text?.toString()?.trim() ?: ""
                    lfVal.text = if (prefs.geminiApiKey.isNotBlank()) "✓" else "›"
                    lfVal.setTextColor(if (prefs.geminiApiKey.isNotBlank()) ORANGE else sub)
                    ((rLunaFrame.getChildAt(1) as? LinearLayout)?.getChildAt(1) as? TextView)?.text = lfSubText()
                }
                .setNeutralButton(tr("Xóa")) { _, _ ->
                    prefs.geminiApiKey = ""
                    lfVal.text = "›"
                    lfVal.setTextColor(sub)
                    ((rLunaFrame.getChildAt(1) as? LinearLayout)?.getChildAt(1) as? TextView)?.text = lfSubText()
                }
                .setNegativeButton(tr("Hủy"), null)
                .show()
        }

        // --- Thông tin ống kính (thu gọn)
        section(col, tr("THIẾT BỊ"))
        val c4 = card(col)
        val lensRow = row(c4, SIcon.LENS, tr("Thông tin ống kính"), tr("Chạm để xem thông số các camera sau của máy."))
        val chevron = TextView(context)
        chevron.text = "▾"
        chevron.textSize = 16f
        chevron.setTextColor(sub)
        (lensRow as LinearLayout).addView(chevron)
        val rep = TextView(context)
        rep.typeface = Typeface.MONOSPACE
        rep.textSize = 10.5f
        rep.setTextColor(sub)
        rep.text = lensReport()
        rep.visibility = GONE
        rep.setPadding(dp(16f), 0, dp(16f), dp(14f))
        c4.addView(rep)
        lensRow.setOnClickListener {
            val open = rep.visibility != VISIBLE
            rep.visibility = if (open) VISIBLE else GONE
            chevron.text = if (open) "▴" else "▾"
        }

        val cReplay = card(col)
        (cReplay.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10f)
        val rReplay = row(cReplay, SIcon.REPLAY, tr("Xem lại hiệu ứng khởi động"), tr("Phát lại hoạt ảnh chào mừng Yume. và chọn chế độ"))
        val repChev = TextView(context).apply {
            text = "›"
            textSize = 20f
            setTextColor(sub)
        }
        (rReplay as LinearLayout).addView(repChev)
        rReplay.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            hide()
            onReplayIntro?.invoke()
        }

        val foot = TextView(context)
        foot.text = "Hassle Kam."
        foot.textSize = 11f
        foot.gravity = Gravity.CENTER
        foot.setTextColor(sub)
        foot.setPadding(0, dp(20f), 0, 0)
        col.addView(foot)
        val credit = TextView(context)
        credit.text = "App Design by Yume. System"
        credit.textSize = 11.5f
        credit.letterSpacing = 0.04f
        credit.gravity = Gravity.CENTER
        credit.setTextColor(sub)
        credit.setPadding(0, dp(4f), 0, 0)
        col.addView(credit)
        val ver = TextView(context)
        ver.text = "Version " + (try { context.packageManager.getPackageInfo(context.packageName, 0).versionName } catch (_: Throwable) { null } ?: "")
        ver.textSize = 11f
        ver.letterSpacing = 0.04f
        ver.gravity = Gravity.CENTER
        ver.setTextColor(sub)
        ver.alpha = 0.8f
        ver.setPadding(0, dp(2f), 0, 0)
        col.addView(ver)
        val devLine = TextView(context)
        devLine.text = "Nhà phát triển Đỗ Đạt - Yume. System \uD83C\uDDFB\uD83C\uDDF3"
        devLine.textSize = 11.5f
        devLine.typeface = Typeface.DEFAULT_BOLD
        devLine.letterSpacing = 0.03f
        devLine.gravity = Gravity.CENTER
        devLine.setTextColor(sub)
        devLine.setPadding(0, dp(6f), 0, 0)
        col.addView(devLine)
    }

    private fun section(parent: LinearLayout, title: String) {
        val t = TextView(context)
        t.text = title
        t.textSize = 11f
        t.typeface = Typeface.DEFAULT_BOLD
        t.letterSpacing = 0.14f
        t.setTextColor(ORANGE)
        t.setPadding(dp(4f), dp(20f), 0, dp(8f))
        parent.addView(t)
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(context)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(cardBg, 16f, 1f, hair)
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return c
    }

    private fun divider(parent: LinearLayout) {
        val v = View(context)
        v.setBackgroundColor(hair)
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
        lp.setMargins(dp(70f), 0, 0, 0)
        parent.addView(v, lp)
    }

    /** Dòng cơ bản: biểu tượng + tên + mô tả (trả về LinearLayout ngang để gắn thêm công tắc / mũi tên). */
    private fun row(parent: LinearLayout, icon: SIcon, title: String, desc: String): View {
        val r = LinearLayout(context)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        r.addView(SettingIconView(context, icon), LinearLayout.LayoutParams(dp(42f), dp(42f)))
        val tx = LinearLayout(context)
        tx.orientation = LinearLayout.VERTICAL
        tx.setPadding(dp(14f), 0, dp(10f), 0)
        val a = TextView(context)
        a.text = title
        a.textSize = 15f
        a.typeface = Typeface.DEFAULT_BOLD
        a.setTextColor(Theme.ink)
        tx.addView(a)
        val b = TextView(context)
        b.text = desc
        b.textSize = 12f
        b.setTextColor(sub)
        b.setPadding(0, dp(2f), 0, 0)
        tx.addView(b)
        r.addView(tx, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        parent.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return r
    }

    private fun toggleRow(parent: LinearLayout, icon: SIcon, title: String, desc: String, value: Boolean, set: (Boolean) -> Unit) {
        val r = row(parent, icon, title, desc) as LinearLayout
        val tg = SettingToggle(context)
        tg.setChecked(value, false)
        r.addView(tg, LinearLayout.LayoutParams(dp(48f), dp(28f)))
        r.setOnClickListener {
            val n = !tg.checked
            tg.setChecked(n)
            set(n)
            it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    /** Hai ô minh hoạ cạnh nhau: ảnh không khung / ảnh có khung + watermark. */
    private fun saveChoice(parent: LinearLayout) {
        val rowL = LinearLayout(context)
        rowL.orientation = LinearLayout.HORIZONTAL
        val opts = ArrayList<Pair<LinearLayout, Boolean>>()
        fun refresh() {
            for ((box, framed) in opts) {
                val sel = framed == prefs.autoFrame
                box.background = rounded(cardBg, 16f, if (sel) 2f else 1f, if (sel) ORANGE else hair)
            }
        }
        fun option(framed: Boolean, title: String, desc: String) {
            val box = LinearLayout(context)
            box.orientation = LinearLayout.VERTICAL
            box.setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            box.addView(SavePreviewView(context, framed), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(86f)))
            val a = TextView(context)
            a.text = title
            a.textSize = 14f
            a.typeface = Typeface.DEFAULT_BOLD
            a.setTextColor(Theme.ink)
            a.setPadding(0, dp(10f), 0, 0)
            box.addView(a)
            val b = TextView(context)
            b.text = desc
            b.textSize = 11.5f
            b.setTextColor(sub)
            b.setPadding(0, dp(2f), 0, 0)
            box.addView(b)
            box.setOnClickListener {
                prefs.autoFrame = framed
                refresh()
                it.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            box.pressFeedback(0.97f, false)
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (framed) lp.leftMargin = dp(10f)
            rowL.addView(box, lp)
            opts.add(box to framed)
        }
        option(false, tr("Ảnh không khung"), tr("Chỉ ảnh đã cắt 65:24, sạch, không chữ."))
        option(true, tr("Ảnh có khung"), tr("Viền trắng kèm watermark thông số máy."))
        refresh()
        parent.addView(rowL, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}
