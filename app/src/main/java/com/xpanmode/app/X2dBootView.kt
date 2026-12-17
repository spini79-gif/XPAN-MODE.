package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * Màn hình khởi động chế độ Hasselblad X2D II (đặt khít trên khung ngắm 4:3):
 * - Trạng thái chờ (standby): màn hình đen tắt nguồn, chờ người dùng giữ nút nguồn X2D.
 * - Hoạt ảnh khởi động (5,6s): tái hiện đúng chuỗi ánh sáng kim loại quét chậm qua logo H
 *   → bùng sáng volumetric góc trên-trái → tối màn hình → vệt sáng mở chậm chữ HASSELBLAD
 *   → mờ dần vào khung ngắm trực tiếp.
 */
class X2dBootView(ctx: Context) : View(ctx) {
    private enum class State { HIDDEN, STANDBY, BOOTING }

    private var state = State.HIDDEN
    private var progress = 0f
    private var bootAnim: ValueAnimator? = null
    private var onCompleteCb: (() -> Unit)? = null

    var cornerR = 10f * resources.displayMetrics.density

    val isActive: Boolean get() = state != State.HIDDEN
    val isStandby: Boolean get() = state == State.STANDBY
    val isBooting: Boolean get() = state == State.BOOTING

    private val clipPath = Path()
    private val clipRect = RectF()
    private val hPath = Path()
    private val hBounds = RectF()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dstRect = RectF()

    private val wordmarkBmp: Bitmap? by lazy {
        try {
            val opts = BitmapFactory.Options().apply { inScaled = false }
            BitmapFactory.decodeResource(resources, R.drawable.hb_wordmark, opts)
        } catch (_: Throwable) {
            null
        }
    }

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true
    }

    /** Đưa màn hình 4:3 X2D về trạng thái tắt (đen tuyền), chờ giữ nút nguồn. */
    fun armStandby(animateFadeIn: Boolean = false) {
        bootAnim?.cancel()
        bootAnim = null
        onCompleteCb = null
        state = State.STANDBY
        progress = 0f
        animate().cancel()
        visibility = VISIBLE
        if (animateFadeIn) {
            alpha = 0f
            animate().alpha(1f).setDuration(220L).start()
        } else {
            alpha = 1f
        }
        invalidate()
    }

    /** Chạy hoạt ảnh khởi động X2D (5,6 giây) rồi mờ dần lộ khung ngắm camera. */
    fun playBoot(onComplete: () -> Unit = {}) {
        bootAnim?.cancel()
        animate().cancel()
        state = State.BOOTING
        progress = 0f
        alpha = 1f
        visibility = VISIBLE
        onCompleteCb = onComplete
        invalidate()

        bootAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 5600L
            interpolator = LinearInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (cancelled) return
                    state = State.HIDDEN
                    visibility = GONE
                    alpha = 1f
                    val cb = onCompleteCb
                    onCompleteCb = null
                    cb?.invoke()
                }
            })
            start()
        }
    }

    /** Hủy và ẩn ngay (khi người dùng chuyển sang XPAN). */
    fun dismiss() {
        bootAnim?.cancel()
        bootAnim = null
        onCompleteCb = null
        animate().cancel()
        state = State.HIDDEN
        progress = 0f
        alpha = 1f
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        bootAnim?.cancel()
        bootAnim = null
        super.onDetachedFromWindow()
    }

    private fun smooth(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Dựng đường dẫn chữ H nghiêng đặc trưng của Hasselblad (thanh ngang vươn sang trái). */
    private fun buildHasselbladH(cx: Float, cy: Float, h: Float) {
        hPath.reset()
        val slant = 0.255f
        val barW = h * 0.195f
        val gap = h * 0.255f
        val crossH = h * 0.145f
        val leftProtrude = h * 0.145f
        val halfH = h * 0.5f
        // Căn tâm thị giác cho khối 2 thanh dọc
        val leftX0 = -gap * 0.5f - barW
        val rightX0 = gap * 0.5f

        fun addSlantedRect(x0: Float, y0: Float, x1: Float, y1: Float) {
            // y âm là phía trên -> dịch sang phải nhiều hơn (nghiêng chữ italic sang phải)
            val dxTop = -y0 * slant
            val dxBot = -y1 * slant
            hPath.moveTo(cx + x0 + dxTop, cy + y0)
            hPath.lineTo(cx + x1 + dxTop, cy + y0)
            hPath.lineTo(cx + x1 + dxBot, cy + y1)
            hPath.lineTo(cx + x0 + dxBot, cy + y1)
            hPath.close()
        }

        // Thanh dọc trái
        addSlantedRect(leftX0, -halfH, leftX0 + barW, halfH)
        // Thanh dọc phải
        addSlantedRect(rightX0, -halfH, rightX0 + barW, halfH)
        // Thanh ngang nối hai chân và nhô sang trái đặc trưng Hasselblad
        val cyBar = h * 0.01f
        addSlantedRect(leftX0 - leftProtrude, cyBar - crossH * 0.5f, rightX0 + barW * 0.5f, cyBar + crossH * 0.5f)
        // Căn tâm hình học tuyệt đối (bù phần thanh ngang nhô trái) để logo H nằm chính giữa khung ngắm
        hPath.computeBounds(hBounds, true)
        hPath.offset(cx - hBounds.centerX(), cy - hBounds.centerY())
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Bo góc khớp đúng khung ngắm 4:3 của X2D II
        clipPath.reset()
        clipRect.set(0f, 0f, w, h)
        clipPath.addRoundRect(clipRect, cornerR, cornerR, Path.Direction.CW)

        c.save()
        c.clipPath(clipPath)

        // Giai đoạn 5 (0.92..1.00): mờ dần toàn màn hình đen vào khung ngắm trực tiếp
        val masterAlpha = if (state == State.BOOTING) 1f - smooth(0.92f, 1.00f, progress) else 1f
        val bgAlpha = (masterAlpha * 255f).toInt().coerceIn(0, 255)
        p.reset()
        p.isAntiAlias = true
        p.style = Paint.Style.FILL
        p.color = Color.argb(bgAlpha, 0, 0, 0)
        c.drawRect(0f, 0f, w, h, p)

        if (state != State.BOOTING) {
            c.restore()
            return
        }

        val t = progress
        val cx = w * 0.5f
        val cy = h * 0.5f

        // ============================================================
        // PHA 1 & 2 (t = 0.00 .. 0.58): Logo H ánh kim quét chậm -> bùng sáng góc trên-trái -> sáng trắng -> tắt
        // ============================================================
        if (t < 0.60f) {
            val hSize = min(w, h) * 0.255f
            buildHasselbladH(cx, cy, hSize)

            // Độ sáng nền volumetric góc trên-trái (dãn nhịp chậm & mượt hơn)
            val bloomIn = smooth(0.20f, 0.40f, t)
            val bloomOut = 1f - smooth(0.49f, 0.58f, t)
            val bloom = bloomIn * bloomOut
            val peakFlash = smooth(0.28f, 0.41f, t) * (1f - smooth(0.41f, 0.51f, t))

            if (bloom > 0.005f) {
                // Luồng sáng volumetric hội tụ về đúng tâm chữ H để tổng thể cân đối, không bị cảm giác lệch trái
                val bloomSettle = smooth(0.20f, 0.42f, t)
                val gx = cx - hSize * 0.12f * (1f - bloomSettle)
                val gy = cy - hSize * 0.10f * (1f - bloomSettle)
                val rad = max(w, h) * (0.48f + 0.28f * bloomIn)
                val coreA = ((0.52f * bloom + 0.30f * peakFlash) * 255f).toInt().coerceIn(0, 255)
                val midA = ((0.22f * bloom + 0.14f * peakFlash) * 255f).toInt().coerceIn(0, 255)
                val edgeA = ((0.08f * bloom) * 255f).toInt().coerceIn(0, 255)
                p.shader = RadialGradient(
                    gx, gy, rad.coerceAtLeast(1f),
                    intArrayOf(
                        Color.argb(coreA, 224, 232, 240),
                        Color.argb(midA, 118, 130, 145),
                        Color.argb(edgeA, 38, 44, 52),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.36f, 0.72f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, p)
                p.shader = null
            }

            // Giai đoạn chữ H ánh kim tối xuất hiện từ bóng tối (0.03..0.17) và tắt (0.51..0.58)
            val hFadeIn = smooth(0.03f, 0.17f, t)
            val hFadeOut = 1f - smooth(0.51f, 0.58f, t)
            val hVis = hFadeIn * hFadeOut

            if (hVis > 0.005f) {
                // Mức độ chuyển từ kim loại tối -> trắng rực rỡ
                val whiteFill = smooth(0.30f, 0.44f, t)

                // Lớp hào quang mềm ôm sát chữ H khi bùng sáng
                val halo = (smooth(0.28f, 0.41f, t) * (1f - smooth(0.48f, 0.57f, t)))
                if (halo > 0.01f) {
                    p.style = Paint.Style.STROKE
                    p.strokeJoin = Paint.Join.ROUND
                    p.strokeCap = Paint.Cap.ROUND
                    for (step in 3 downTo 1) {
                        val sw = hSize * 0.055f * step
                        val ha = ((halo * (0.14f / step) + peakFlash * 0.10f / step) * 255f).toInt().coerceIn(0, 255)
                        p.strokeWidth = sw
                        p.color = Color.argb(ha, 235, 242, 252)
                        c.drawPath(hPath, p)
                    }
                    p.style = Paint.Style.FILL
                }

                // Lớp thân chữ H: vệt ánh sáng kim loại quét chậm từ trái sang phải (0.04..0.43 ≈ 2,18s)
                val sweep = smooth(0.04f, 0.43f, t)
                val sx0 = cx - hSize * 0.95f + sweep * hSize * 1.40f
                val sy0 = cy - hSize * 0.65f + sweep * hSize * 0.85f
                val sx1 = sx0 + hSize * 0.95f
                val sy1 = sy0 + hSize * 0.70f

                val darkMetal = Color.argb((hVis * 255f).toInt().coerceIn(0, 255), 22, 25, 30)
                val midSilver = Color.argb((hVis * 255f).toInt().coerceIn(0, 255), 165, 174, 186)
                val brightSpec = Color.argb((hVis * 255f).toInt().coerceIn(0, 255), 246, 250, 255)
                val deepShadow = Color.argb((hVis * 255f).toInt().coerceIn(0, 255), 10, 12, 15)

                p.shader = LinearGradient(
                    sx0, sy0, sx1, sy1,
                    intArrayOf(deepShadow, brightSpec, midSilver, darkMetal),
                    floatArrayOf(0f, 0.28f, 0.58f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawPath(hPath, p)
                p.shader = null

                // Viền sáng mảnh ở cạnh trái chữ H trong pha ánh kim (tạo cảm giác vát cạnh 3D giống video)
                val rimA = (hVis * (1f - whiteFill * 0.8f) * 190f).toInt().coerceIn(0, 255)
                if (rimA > 4) {
                    p.style = Paint.Style.STROKE
                    p.strokeWidth = max(1.2f, hSize * 0.014f)
                    p.shader = LinearGradient(
                        cx - hSize * 0.55f, cy - hSize * 0.55f,
                        cx + hSize * 0.45f, cy + hSize * 0.45f,
                        Color.argb(rimA, 240, 246, 255),
                        Color.argb(0, 240, 246, 255),
                        Shader.TileMode.CLAMP
                    )
                    c.drawPath(hPath, p)
                    p.shader = null
                    p.style = Paint.Style.FILL
                }

                // Phủ trắng thuần sáng rực khi spotlight bùng lên
                if (whiteFill > 0.005f) {
                    val wa = (hVis * whiteFill * 255f).toInt().coerceIn(0, 255)
                    p.color = Color.argb(wa, 255, 255, 255)
                    c.drawPath(hPath, p)
                }
            }
        }

        // ============================================================
        // PHA 4 (t = 0.62 .. 0.96): Quét ánh sáng hiện chậm chữ HASSELBLAD rồi mờ vào viewfinder
        // ============================================================
        if (t >= 0.62f) {
            val reveal = smooth(0.62f, 0.83f, t)
            val fadeOut = 1f - smooth(0.89f, 0.96f, t)
            val vis = reveal * fadeOut

            if (vis > 0.005f) {
                val bmp = wordmarkBmp
                if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                    val targetW = w * 0.42f
                    val targetH = targetW * bmp.height.toFloat() / bmp.width.toFloat()
                    dstRect.set(
                        cx - targetW * 0.5f,
                        cy - targetH * 0.5f,
                        cx + targetW * 0.5f,
                        cy + targetH * 0.5f
                    )
                    // Hiệu ứng mở dải sáng đối xứng từ chính tâm ra hai bên và trên/dưới
                    val clipHalfW = targetW * (0.20f + 0.32f * smooth(0.62f, 0.81f, t))
                    val clipHalfH = targetH * (0.18f + 0.36f * smooth(0.64f, 0.84f, t))
                    c.save()
                    c.clipRect(
                        cx - clipHalfW,
                        cy - clipHalfH - 2f,
                        cx + clipHalfW,
                        cy + clipHalfH + 2f
                    )
                    bmpPaint.alpha = (vis * 255f).toInt().coerceIn(0, 255)
                    c.drawBitmap(bmp, null, dstRect, bmpPaint)
                    c.restore()
                } else {
                    p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
                    p.textSize = w * 0.044f
                    p.letterSpacing = 0.34f
                    p.textAlign = Paint.Align.CENTER
                    p.color = Color.argb((vis * 255f).toInt().coerceIn(0, 255), 255, 255, 255)
                    val fm = p.fontMetrics
                    c.drawText("HASSELBLAD", cx, cy - (fm.ascent + fm.descent) * 0.5f, p)
                }
            }
        }

        c.restore()
    }
}
