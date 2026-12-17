package com.xpanmode.app

import android.content.Context
import android.graphics.*
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import kotlin.math.*
import kotlin.random.Random

/**
 * Công tắc tổng cho phiên bản kỷ niệm Giáng Sinh (Noel Edition).
 * Khi hết sự kiện, chỉ cần đổi ENABLED = false (lệnh 'hidenoel') để quay lại
 * nguyên vẹn hoạt ảnh khởi động LaunchIntroView ban đầu.
 */
object NoelEdition {
    const val ENABLED = true
}

/**
 * Lớp tuyết vật lý thời gian thực cho LaunchIntroNoelView:
 * - Bùng nổ mảng tuyết trắng mịn + hạt tuyết li ti + bông tuyết 6 cánh khi quả cầu Noel đập xuống đáy.
 * - Tuyết phủ đỉnh thẻ/nút và dải tuyết đáy luôn TRẮNG ĐỤC 100% (không bị trong mờ khi vơi).
 * - Khi nghiêng máy trái/phải: khối tuyết trên đỉnh thẻ trượt tới sát mép trước, chỉ khi chạm đúng mép mới
 *   chảy thành dòng hạt mịn liền mạch ngay từ đầu mũi tuyết (không hở khoảng trống) xuống đáy và chồng thành núi tuyết nhỏ.
 * - Tương tác chạm/di tay vào vùng tuyết đọng: xóa/gạt tuyết ngay điểm di kèm bụi tuyết bay nhẹ, tuyết rơi sẽ tự hồi phục lại.
 * - Khi kết thúc hoạt ảnh khởi động: tuyết rơi thưa dần rồi ẩn mượt hoàn toàn.
 */
class NoelSnowOverlayView(
    ctx: Context,
    private val hostRoot: ViewGroup
) : View(ctx), SensorEventListener {

    private val dn = resources.displayMetrics.density
    private fun dpf(v: Float) = v * dn

    private val rng = Random(SystemClock.uptimeMillis())

    // --- Cảm biến gia tốc nghiêng máy trái/phải ---
    private val sensorManager = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private var sensorRegistered = false
    private var targetTiltX = 0f   // -1 (nghiêng trái) .. +1 (nghiêng phải)
    private var tiltX = 0f
    var onTiltListener: ((Float) -> Unit)? = null
    fun currentTiltX(): Float = tiltX

    // Ẩn tạm tuyết phủ thẻ khi lớp blur hướng dẫn nghiêng máy đang hiển thị
    var suppressUiCaps = false

    // --- Trạng thái hoạt động & kết thúc mượt ---
    private var snowActive = false
    private var running = false
    private var lastFrameMs = 0L
    private var fadingOut = false
    private var fadeStartMs = 0L
    private var fadeDurationMs = 1750L
    private var onFadeOutFinished: (() -> Unit)? = null

    // --- Bảng sprite tuyết dựng sẵn cho hiệu năng 60-120fps ---
    private val crystalBitmaps = ArrayList<Bitmap>(3)
    private var plumeBitmap: Bitmap? = null

    // --- Mảng tuyết trắng mịn bay lên lúc đập đáy ---
    private class SnowPlume {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var r = 0f
        var growRate = 0f
        var alpha = 0f
        var age = 0f
        var life = 1f
        var rot = 0f
        var rotVel = 0f
    }
    private val plumes = ArrayList<SnowPlume>(32)

    // --- Dòng tuyết mịn đục chảy liền mạch từ đúng mũi tuyết ở mép thẻ/nút xuống đáy ---
    private class StreamGrain {
        var x = 0f
        var y = 0f
        var prevX = 0f
        var prevY = 0f
        var vx = 0f
        var vy = 0f
        var r = 0f
        var active = false
    }
    private val streamGrains = Array(560) { StreamGrain() }

    // --- Hạt tuyết li ti & bông tuyết rơi liên tục ---
    private class SnowFlake {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var size = 0f
        var alpha = 1f
        var phase = 0f
        var swayAmp = 0f
        var swayFreq = 1f
        var rot = 0f
        var rotVel = 0f
        var spriteIdx = -1 // -1: hạt tròn mềm, 0..2: bông tuyết 6 cánh
        var burstMode = false
        var active = false
    }
    private val flakes = Array(280) { SnowFlake() }
    private var spawnCarry = 0f

    // --- Trường độ cao tuyết tích tụ dưới cạnh đáy ngang (96 cột mịn) ---
    private val bins = 96
    private val snowH = FloatArray(bins)
    private val snowBackH = FloatArray(bins)
    private val tmpH = FloatArray(bins)

    // --- Lưu vị trí chạm trước để nội suy đường di tay mượt không bị đứt đoạn ---
    private var lastTouchX = -1f
    private var lastTouchY = -1f

    // --- Theo dõi các thẻ / thanh / nút có phủ tuyết sẵn trên đỉnh ---
    private data class CapTarget(
        val view: View,
        val kind: Int, // 0: card, 1: pill, 2: button
        val rect: RectF,
        val alpha: Float,
        val seed: Int
    )
    private class CapState(
        var fill: Float = 1f,          // 1.0 = phủ đầy, giảm dần về 0 chỉ khi đã chạm mép và đang chảy xuống
        var slideOffsetPx: Float = 0f, // Độ trượt thực tế (px) dọc theo cạnh trên của thẻ
        var shedAccum: Float = 0f
    )
    private val capTargets = ArrayList<CapTarget>(16)
    private val capStates = HashMap<Int, CapState>()
    private val hostLoc = IntArray(2)
    private val viewLoc = IntArray(2)

    // --- Paint & Path dùng lại ---
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bankPath = Path()
    private val backBankPath = Path()
    private val rimPath = Path()
    private val capPath = Path()
    private val capHighlightPath = Path()
    private val capShadowPath = Path()
    private val spriteMatrix = Matrix()

    init {
        isClickable = false
        isFocusable = false
        elevation = dpf(24f)
        buildSprites()
    }

    private fun buildSprites() {
        val sz = (dpf(18f)).toInt().coerceIn(24, 56)
        for (variant in 0..2) {
            val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
            val cc = Canvas(bmp)
            val cx = sz * 0.5f
            val cy = sz * 0.5f
            val r = sz * 0.42f
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = (sz * (if (variant == 0) 0.055f else 0.048f)).coerceAtLeast(1.1f)
            }
            for (k in 0 until 6) {
                val ang = k * (PI / 3.0)
                val cosA = cos(ang).toFloat()
                val sinA = sin(ang).toFloat()
                cc.drawLine(cx, cy, cx + cosA * r, cy + sinA * r, p)
                val b1 = r * 0.52f
                val bLen1 = r * (if (variant == 1) 0.34f else 0.28f)
                val px1 = cx + cosA * b1
                val py1 = cy + sinA * b1
                for (side in intArrayOf(-1, 1)) {
                    val ba = ang + side * (PI / 3.2)
                    cc.drawLine(px1, py1, px1 + cos(ba).toFloat() * bLen1, py1 + sin(ba).toFloat() * bLen1, p)
                }
                if (variant != 2) {
                    val b2 = r * 0.78f
                    val bLen2 = r * 0.18f
                    val px2 = cx + cosA * b2
                    val py2 = cy + sinA * b2
                    for (side in intArrayOf(-1, 1)) {
                        val ba = ang + side * (PI / 3.0)
                        cc.drawLine(px2, py2, px2 + cos(ba).toFloat() * bLen2, py2 + sin(ba).toFloat() * bLen2, p)
                    }
                }
            }
            p.style = Paint.Style.FILL
            cc.drawCircle(cx, cy, r * 0.13f, p)
            crystalBitmaps.add(bmp)
        }

        val psz = 96
        val pb = Bitmap.createBitmap(psz, psz, Bitmap.Config.ARGB_8888)
        val pc = Canvas(pb)
        val pp = Paint(Paint.ANTI_ALIAS_FLAG)
        pp.shader = RadialGradient(
            psz * 0.5f, psz * 0.5f, psz * 0.5f,
            intArrayOf(0xF0FFFFFF.toInt(), 0xB8F2F8FF.toInt(), 0x48DCEEFF, 0x00DCEEFF),
            floatArrayOf(0f, 0.38f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        pc.drawCircle(psz * 0.5f, psz * 0.5f, psz * 0.5f, pp)
        plumeBitmap = pb
    }

    /** Nhận sự kiện di tay từ LaunchIntroNoelView (không chặn chạm nút) để gạt/xóa tuyết đọng tại điểm tay di qua. */
    fun onHostTouch(x: Float, y: Float, action: Int) {
        if (!snowActive || fadingOut || suppressUiCaps) return
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                eraseSnowAt(x, y, 0f, 0f)
                lastTouchX = x
                lastTouchY = y
            }
            MotionEvent.ACTION_MOVE -> {
                val px = if (lastTouchX >= 0f) lastTouchX else x
                val py = if (lastTouchY >= 0f) lastTouchY else y
                val dx = x - px
                val dy = y - py
                val dist = hypot(dx, dy)
                val step = dpf(10f)
                val steps = max(1, (dist / step).toInt().coerceAtMost(8))
                for (s in 1..steps) {
                    val f = s.toFloat() / steps
                    eraseSnowAt(px + dx * f, py + dy * f, dx, dy)
                }
                lastTouchX = x
                lastTouchY = y
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                lastTouchX = -1f
                lastTouchY = -1f
            }
        }
    }

    private fun eraseSnowAt(tx: Float, ty: Float, vxHint: Float, vyHint: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        // 1. Xóa/gạt dải tuyết đọng ở cạnh đáy ngang ngay vùng ngón tay di qua
        val brushR = dpf(28f)
        val centerBin = ((tx / w) * (bins - 1)).roundToInt().coerceIn(0, bins - 1)
        val binSpan = max(2, ((brushR / w) * bins).roundToInt())
        var erasedAny = false
        for (i in max(0, centerBin - binSpan)..min(bins - 1, centerBin + binSpan)) {
            val bx = (i.toFloat() / (bins - 1)) * w
            val distX = abs(bx - tx)
            if (distX > brushR) continue
            val surfaceY = h - snowH[i]
            if (snowH[i] > 0.5f && ty >= surfaceY - brushR * 0.85f) {
                val u = 1f - (distX / brushR)
                val smooth = u * u * (3f - 2f * u)
                val targetH = max(0f, (h - ty - brushR * 0.35f)).coerceAtMost(snowH[i])
                val newH = snowH[i] * (1f - smooth) + targetH * smooth
                if (newH < snowH[i] - 0.3f) {
                    erasedAny = true
                    snowH[i] = max(0f, newH)
                    snowBackH[i] = min(snowBackH[i], snowH[i] * 0.92f)
                }
            }
        }
        if (erasedAny) {
            // Tung vài hạt bụi tuyết nhỏ khi tay gạt qua đống tuyết
            for (k in 0..2) {
                for (f in flakes) {
                    if (!f.active) {
                        spawnFallingFlake(f, w, fromTop = false, startX = tx + (rng.nextFloat() - 0.5f) * dpf(14f), startY = ty)
                        f.burstMode = true
                        f.vx = (vxHint * 6f).coerceIn(-dpf(180f), dpf(180f)) + (rng.nextFloat() - 0.5f) * dpf(110f)
                        f.vy = -dpf(75f + rng.nextFloat() * 95f) + (vyHint * 2f).coerceIn(-dpf(80f), dpf(40f))
                        f.spriteIdx = -1
                        f.size = dpf(1.3f + rng.nextFloat() * 1.6f)
                        f.alpha = 0.92f
                        break
                    }
                }
            }
        }

        // 2. Xóa/gạt tuyết đọng trên đỉnh thẻ/nút nếu tay di trực tiếp vào dải tuyết trên đỉnh
        for (t in capTargets) {
            val r = t.rect
            if (tx >= r.left - dpf(8f) && tx <= r.right + dpf(8f) &&
                ty >= r.top - dpf(18f) && ty <= r.top + dpf(16f)
            ) {
                val st = capStates[t.seed] ?: continue
                if (st.fill > 0.04f) {
                    st.fill = (st.fill - 0.22f).coerceAtLeast(0f)
                    for (k in 0..1) {
                        for (f in flakes) {
                            if (!f.active) {
                                spawnFallingFlake(f, w, fromTop = false, startX = tx, startY = r.top)
                                f.burstMode = true
                                f.vx = (vxHint * 5f).coerceIn(-dpf(160f), dpf(160f)) + (rng.nextFloat() - 0.5f) * dpf(80f)
                                f.vy = -dpf(45f + rng.nextFloat() * 65f)
                                f.spriteIdx = -1
                                f.size = dpf(1.3f + rng.nextFloat() * 1.5f)
                                f.alpha = 0.92f
                                break
                            }
                        }
                    }
                }
            }
        }
    }

    /** Kích hoạt bùng nổ mảng tuyết trắng mịn + hạt tuyết li ti + bông tuyết khi quả cầu Noel đập đáy. */
    fun triggerImpactBurst(impactX: Float, impactY: Float) {
        val w = width.toFloat().coerceAtLeast(1f)
        snowActive = true
        fadingOut = false
        registerTiltSensor()

        plumes.clear()
        for (i in 0 until 22) {
            val spread = (rng.nextFloat() - 0.5f) * 2f
            val pl = SnowPlume().apply {
                x = impactX + spread * w * 0.16f
                y = impactY - rng.nextFloat() * dpf(14f)
                vx = spread * dpf(210f + rng.nextFloat() * 240f)
                vy = -dpf(290f + rng.nextFloat() * 340f)
                r = dpf(24f + rng.nextFloat() * 34f)
                growRate = dpf(48f + rng.nextFloat() * 44f)
                alpha = 0.58f + rng.nextFloat() * 0.34f
                age = 0f
                life = 0.95f + rng.nextFloat() * 0.75f
                rot = rng.nextFloat() * 360f
                rotVel = (rng.nextFloat() - 0.5f) * 55f
            }
            plumes.add(pl)
        }

        var idx = 0
        for (i in 0 until 92) {
            if (idx >= flakes.size) break
            val f = flakes[idx++]
            val spread = (rng.nextFloat() - 0.5f) * 2f
            f.active = true
            f.burstMode = true
            f.x = impactX + spread * w * 0.18f
            f.y = impactY - rng.nextFloat() * dpf(12f)
            f.vx = spread * dpf(180f + rng.nextFloat() * 320f)
            f.vy = -dpf(320f + rng.nextFloat() * 460f)
            f.size = dpf(1.2f + rng.nextFloat() * 2.1f)
            f.alpha = 0.75f + rng.nextFloat() * 0.25f
            f.phase = rng.nextFloat() * 6.283f
            f.swayAmp = dpf(14f + rng.nextFloat() * 20f)
            f.swayFreq = 1.4f + rng.nextFloat() * 1.4f
            f.rot = rng.nextFloat() * 360f
            f.rotVel = (rng.nextFloat() - 0.5f) * 90f
            f.spriteIdx = -1
        }
        for (i in 0 until 30) {
            if (idx >= flakes.size) break
            val f = flakes[idx++]
            val spread = (rng.nextFloat() - 0.5f) * 2f
            f.active = true
            f.burstMode = true
            f.x = impactX + spread * w * 0.22f
            f.y = impactY - rng.nextFloat() * dpf(16f)
            f.vx = spread * dpf(150f + rng.nextFloat() * 260f)
            f.vy = -dpf(260f + rng.nextFloat() * 380f)
            f.size = dpf(5.4f + rng.nextFloat() * 5.8f)
            f.alpha = 0.80f + rng.nextFloat() * 0.20f
            f.phase = rng.nextFloat() * 6.283f
            f.swayAmp = dpf(20f + rng.nextFloat() * 24f)
            f.swayFreq = 1.1f + rng.nextFloat() * 1.1f
            f.rot = rng.nextFloat() * 360f
            f.rotVel = (rng.nextFloat() - 0.5f) * 85f
            f.spriteIdx = rng.nextInt(3)
        }

        for (i in 0 until bins) {
            val u = i.toFloat() / (bins - 1)
            val wave = 0.75f + 0.25f * sin(u * PI.toFloat() * 3f + 0.5f)
            snowH[i] = max(snowH[i], dpf(6.5f) * wave)
            snowBackH[i] = max(snowBackH[i], dpf(4.8f) * wave)
        }
        depositSnow(impactX, w, dpf(11.0f), sharpPeak = false)

        if (!running) {
            running = true
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    /** Kết thúc mượt mà: tuyết rơi ít dần, lớp tuyết tan dần rồi tắt hẳn khi hết hoạt ảnh khởi động. */
    fun beginGentleFadeOut(durationMs: Long = 1750L, onFinished: (() -> Unit)? = null) {
        if (!snowActive) {
            onFinished?.invoke()
            return
        }
        fadingOut = true
        fadeStartMs = SystemClock.uptimeMillis()
        fadeDurationMs = durationMs.coerceAtLeast(400L)
        onFadeOutFinished = onFinished
        if (!running) {
            running = true
            lastFrameMs = SystemClock.uptimeMillis()
            postInvalidateOnAnimation()
        }
    }

    private fun spawnFallingFlake(f: SnowFlake, w: Float, fromTop: Boolean, startX: Float = -1f, startY: Float = -1f) {
        val isCrystal = rng.nextFloat() < 0.25f
        val depth = rng.nextFloat()
        f.active = true
        f.burstMode = false
        f.x = if (startX >= 0f) startX else (-w * 0.14f + rng.nextFloat() * w * 1.28f)
        f.y = if (startY >= 0f) startY else if (fromTop) (-dpf(10f) - rng.nextFloat() * dpf(28f)) else rng.nextFloat() * height
        f.vx = (rng.nextFloat() - 0.5f) * dpf(14f)
        f.vy = dpf(44f + depth * 64f + rng.nextFloat() * 20f)
        if (isCrystal) {
            f.spriteIdx = rng.nextInt(3)
            f.size = dpf(4.5f + depth * 5.6f)
            f.alpha = 0.62f + depth * 0.38f
        } else {
            f.spriteIdx = -1
            f.size = dpf(1.1f + depth * 2.0f)
            f.alpha = 0.55f + depth * 0.45f
        }
        f.phase = rng.nextFloat() * 6.283f
        f.swayAmp = dpf(12f + rng.nextFloat() * 18f)
        f.swayFreq = 1.0f + rng.nextFloat() * 1.3f
        f.rot = rng.nextFloat() * 360f
        f.rotVel = (rng.nextFloat() - 0.5f) * 62f
    }

    /** Sinh hạt tuyết mịn đục chảy ra ngay sát mũi tuyết tại mép thẻ/nút (không hở khoảng trống). */
    private fun spawnStreamGrain(x: Float, y: Float, tiltDir: Float, tiltMag: Float, subDt: Float = 0f) {
        for (g in streamGrains) {
            if (!g.active) {
                g.active = true
                val vx0 = tiltDir * dpf(36f + tiltMag * 58f + (rng.nextFloat() - 0.5f) * 11f)
                val vy0 = dpf(16f + rng.nextFloat() * 16f)
                val jitterX = (rng.nextFloat() - 0.5f) * dpf(1.0f)
                val jitterY = rng.nextFloat() * dpf(0.7f)
                g.prevX = x + jitterX
                g.prevY = y + jitterY
                g.vx = vx0
                g.vy = vy0 + dpf(640f) * subDt
                g.x = g.prevX + vx0 * subDt
                g.y = g.prevY + vy0 * subDt + 0.5f * dpf(640f) * subDt * subDt
                g.r = dpf(0.68f + rng.nextFloat() * 0.58f)
                break
            }
        }
    }

    private fun depositSnow(x: Float, w: Float, amount: Float, sharpPeak: Boolean) {
        if (w <= 1f) return
        val maxCap = min(height * 0.22f, dpf(76f))
        val pos = ((x / w) * (bins - 1)).coerceIn(0f, (bins - 1).toFloat())
        val center = pos.roundToInt()
        if (sharpPeak) {
            for (o in -1..1) {
                val idx = center + o
                if (idx in 0 until bins) {
                    val wt = if (o == 0) 0.62f else 0.19f
                    val cur = snowH[idx]
                    val damp = (1f - (cur / maxCap).coerceIn(0f, 0.92f))
                    snowH[idx] = (cur + amount * wt * damp).coerceAtMost(maxCap)
                    snowBackH[idx] = (snowBackH[idx] + amount * wt * 0.45f * damp).coerceAtMost(maxCap * 0.88f)
                }
            }
        } else {
            for (o in -2..2) {
                val idx = center + o
                if (idx in 0 until bins) {
                    val wt = when (abs(o)) {
                        0 -> 0.44f
                        1 -> 0.22f
                        else -> 0.06f
                    }
                    val cur = snowH[idx]
                    val damp = (1f - (cur / maxCap).coerceIn(0f, 0.94f))
                    snowH[idx] = (cur + amount * wt * damp).coerceAtMost(maxCap)
                    snowBackH[idx] = (snowBackH[idx] + amount * wt * 0.65f * damp).coerceAtMost(maxCap * 0.88f)
                }
            }
        }
    }

    private fun registerTiltSensor() {
        if (sensorRegistered || accelSensor == null) return
        try {
            sensorManager?.registerListener(this, accelSensor, SensorManager.SENSOR_DELAY_GAME)
            sensorRegistered = true
        } catch (_: Throwable) {}
    }

    fun stopAndRelease() {
        running = false
        snowActive = false
        onFadeOutFinished = null
        onTiltListener = null
        if (sensorRegistered) {
            try { sensorManager?.unregisterListener(this) } catch (_: Throwable) {}
            sensorRegistered = false
        }
        for (b in crystalBitmaps) {
            if (!b.isRecycled) b.recycle()
        }
        crystalBitmaps.clear()
        plumeBitmap?.let { if (!it.isRecycled) it.recycle() }
        plumeBitmap = null
    }

    override fun onDetachedFromWindow() {
        stopAndRelease()
        super.onDetachedFromWindow()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null || event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val rot = try {
            if (Build.VERSION.SDK_INT >= 30) {
                display?.rotation ?: Surface.ROTATION_90
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation ?: Surface.ROTATION_90
            }
        } catch (_: Throwable) {
            Surface.ROTATION_90
        }
        val screenGravityX = when (rot) {
            Surface.ROTATION_90 -> ay
            Surface.ROTATION_270 -> -ay
            Surface.ROTATION_180 -> ax
            else -> -ax
        }
        targetTiltX = (screenGravityX / 5.8f).coerceIn(-1f, 1f)
    }

    private fun collectCapTargets() {
        capTargets.clear()
        hostRoot.getLocationInWindow(hostLoc)
        val hx = hostLoc[0].toFloat()
        val hy = hostLoc[1].toFloat()
        walkView(hostRoot, 1f, hx, hy)
    }

    private fun walkView(v: View, parentAlpha: Float, hx: Float, hy: Float) {
        if (v === this || v.visibility != VISIBLE) return
        val effAlpha = parentAlpha * v.alpha
        if (effAlpha <= 0.03f) return

        val t = v.tag as? String
        if (t != null && t.startsWith("noel_snow_cap_")) {
            val w = v.width
            val h = v.height
            if (w > 24 && h > 16) {
                v.getLocationInWindow(viewLoc)
                val left = viewLoc[0] - hx
                val top = viewLoc[1] - hy
                val right = left + w * v.scaleX
                val bottom = top + h * v.scaleY
                if (right > 0f && left < width && bottom > 0f && top < height) {
                    val kind = when (t) {
                        "noel_snow_cap_pill" -> 1
                        "noel_snow_cap_btn" -> 2
                        else -> 0
                    }
                    capTargets.add(
                        CapTarget(
                            view = v,
                            kind = kind,
                            rect = RectF(left, top, right, bottom),
                            alpha = effAlpha.coerceIn(0f, 1f),
                            seed = System.identityHashCode(v)
                        )
                    )
                }
            }
        }

        if (v is ViewGroup) {
            for (i in 0 until v.childCount) {
                walkView(v.getChildAt(i), effAlpha, hx, hy)
            }
        }
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (!snowActive) return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val now = SystemClock.uptimeMillis()
        val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.004f, 0.05f)
        lastFrameMs = now

        var flakeMasterAlpha = 1f
        var bankMasterAlpha = 1f
        var spawnFactor = 1f
        if (fadingOut) {
            val u = ((now - fadeStartMs).toFloat() / fadeDurationMs.toFloat()).coerceIn(0f, 1f)
            spawnFactor = (1f - u / 0.35f).coerceIn(0f, 1f)
            val bankU = (u / 0.55f).coerceIn(0f, 1f)
            bankMasterAlpha = (1f - bankU) * (1f - bankU)
            val flakeU = ((u - 0.18f) / 0.82f).coerceIn(0f, 1f)
            flakeMasterAlpha = 1f - flakeU * flakeU * (3f - 2f * flakeU)
            if (u >= 1f) {
                snowActive = false
                running = false
                val cb = onFadeOutFinished
                onFadeOutFinished = null
                cb?.invoke()
                return
            }
        }

        tiltX += (targetTiltX - tiltX) * min(1f, dt * 7.2f)
        onTiltListener?.invoke(tiltX)
        val tiltWind = tiltX * dpf(160f)

        // 1. Quét & vẽ lớp tuyết phủ TRẮNG ĐỤC trên đỉnh thẻ/nút
        if (!suppressUiCaps && bankMasterAlpha > 0.01f) {
            collectCapTargets()
            drawUiSnowCaps(c, dt, bankMasterAlpha)
        } else {
            capTargets.clear()
        }

        // 2. Cập nhật & vẽ DÒNG TUYẾT CHẢY LIỀN MẠCH xuống đáy -> chồng thành núi tuyết nhỏ
        val gravY = dpf(640f)
        val gravX = tiltX * dpf(420f)
        val streamAlpha = (flakeMasterAlpha * 255f).toInt().coerceIn(0, 255)
        paint.shader = null
        paint.strokeCap = Paint.Cap.ROUND
        for (g in streamGrains) {
            if (!g.active) continue
            g.prevX = g.x
            g.prevY = g.y
            g.vx += gravX * dt
            g.vy += gravY * dt
            g.x += g.vx * dt
            g.y += g.vy * dt

            if (g.x < -dpf(20f) || g.x > w + dpf(20f)) {
                g.active = false
                continue
            }
            val binIdx = ((g.x / w) * (bins - 1)).roundToInt().coerceIn(0, bins - 1)
            val groundY = h - snowH[binIdx] * 0.90f
            if (g.y >= groundY) {
                if (!fadingOut) {
                    depositSnow(g.x, w, dpf(1.25f), sharpPeak = true)
                }
                g.active = false
                continue
            }

            if (streamAlpha > 4) {
                val tailX = g.x - (g.x - g.prevX) * 1.55f
                val tailY = g.y - (g.y - g.prevY) * 1.55f
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = g.r * 2.05f
                paint.color = (streamAlpha shl 24) or 0xFFFFFF
                c.drawLine(tailX, tailY, g.x, g.y, paint)

                paint.style = Paint.Style.FILL
                paint.color = (streamAlpha shl 24) or 0xFFFFFF
                c.drawCircle(g.x, g.y, g.r * 0.92f, paint)
            }
        }
        paint.strokeCap = Paint.Cap.BUTT

        // 3. Mảng tuyết trắng mịn bay lên lúc đập đáy
        if (plumes.isNotEmpty()) {
            val pb = plumeBitmap
            var i = plumes.size - 1
            while (i >= 0) {
                val pl = plumes[i]
                pl.age += dt
                if (pl.age >= pl.life) {
                    plumes.removeAt(i)
                    i--
                    continue
                }
                val drag = exp(-dt * 2.15)
                pl.vx = (pl.vx * drag + tiltWind * dt * 0.45f).toFloat()
                pl.vy = (pl.vy * drag + dpf(145f) * dt).toFloat()
                pl.x += pl.vx * dt
                pl.y += pl.vy * dt
                pl.r += pl.growRate * dt
                pl.rot += pl.rotVel * dt

                val p = (pl.age / pl.life).coerceIn(0f, 1f)
                val env = (1f - p) * (1f - p) * flakeMasterAlpha
                val a = (pl.alpha * env * 255f).toInt().coerceIn(0, 255)
                if (a > 3 && pb != null && !pb.isRecycled) {
                    spritePaint.alpha = a
                    val sc = (pl.r * 2f) / pb.width
                    spriteMatrix.reset()
                    spriteMatrix.postTranslate(-pb.width * 0.5f, -pb.height * 0.5f)
                    spriteMatrix.postScale(sc, sc)
                    spriteMatrix.postRotate(pl.rot)
                    spriteMatrix.postTranslate(pl.x, pl.y)
                    c.drawBitmap(pb, spriteMatrix, spritePaint)
                }
                i--
            }
        }

        // 4. Sinh thêm tuyết rơi nhanh hơn để tuyết phủ & hồi phục điểm bị tay xóa rõ rệt
        if (spawnFactor > 0.01f) {
            spawnCarry += dt * 48f * spawnFactor
            while (spawnCarry >= 1f) {
                spawnCarry -= 1f
                for (f in flakes) {
                    if (!f.active) {
                        spawnFallingFlake(f, w, fromTop = true)
                        break
                    }
                }
            }
        }

        // 5. Cập nhật & vẽ các hạt tuyết li ti + bông tuyết rơi
        paint.style = Paint.Style.FILL
        paint.shader = null
        for (f in flakes) {
            if (!f.active) continue
            if (f.burstMode) {
                val drag = exp(-dt * 2.4)
                f.vx = (f.vx * drag + tiltWind * dt * 0.8f).toFloat()
                f.vy = (f.vy * drag + dpf(480f) * dt).toFloat()
                if (f.vy > dpf(42f)) {
                    f.burstMode = false
                    f.vy = dpf(48f + rng.nextFloat() * 48f)
                }
            } else {
                f.phase += f.swayFreq * dt
                val swayVx = cos(f.phase) * f.swayAmp
                f.vx += ((tiltWind + swayVx) - f.vx) * min(1f, dt * 3.8f)
            }
            f.x += f.vx * dt
            f.y += f.vy * dt
            f.rot += f.rotVel * dt

            if (f.x < -w * 0.16f) f.x += w * 1.32f
            else if (f.x > w * 1.16f) f.x -= w * 1.32f

            val binIdx = ((f.x / w) * (bins - 1)).roundToInt().coerceIn(0, bins - 1)
            val groundY = h - snowH[binIdx] * 0.88f
            if (f.y >= groundY && !f.burstMode) {
                if (!fadingOut) {
                    val add = if (f.spriteIdx >= 0) dpf(2.55f) else dpf(1.45f)
                    depositSnow(f.x, w, add, sharpPeak = false)
                    spawnFallingFlake(f, w, fromTop = true)
                } else {
                    f.active = false
                }
                continue
            }

            if (f.y > h + dpf(16f)) {
                f.active = false
                continue
            }

            val a = (f.alpha * flakeMasterAlpha * 255f).toInt().coerceIn(0, 255)
            if (a <= 2) continue
            if (f.spriteIdx in 0 until crystalBitmaps.size) {
                val bmp = crystalBitmaps[f.spriteIdx]
                if (!bmp.isRecycled) {
                    spritePaint.alpha = a
                    val sc = (f.size * 2f) / bmp.width
                    spriteMatrix.reset()
                    spriteMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
                    spriteMatrix.postScale(sc, sc)
                    spriteMatrix.postRotate(f.rot)
                    spriteMatrix.postTranslate(f.x, f.y)
                    c.drawBitmap(bmp, spriteMatrix, spritePaint)
                }
            } else {
                paint.color = (a shl 24) or 0xFFFFFF
                c.drawCircle(f.x, f.y, f.size, paint)
            }
        }

        // 6. Vật lý góc nghỉ giữ các đỉnh núi tuyết nhỏ + giữ vết tay gạt cho tới khi tuyết rơi bồi lại
        updateBottomSnowPhysics(dt, h)
        if (bankMasterAlpha > 0.01f) {
            drawBottomSnowBank(c, w, h, bankMasterAlpha)
        }

        if (running) {
            postInvalidateOnAnimation()
        }
    }

    private fun updateBottomSnowPhysics(dt: Float, h: Float) {
        val maxEdgeCap = min(h * 0.25f, dpf(84f))
        val reposeSlope = dpf(2.6f)
        val relaxRate = min(0.42f, (4.8f + abs(tiltX) * 8.0f) * dt)
        val tiltDrive = tiltX * dpf(2.8f)

        System.arraycopy(snowH, 0, tmpH, 0, bins)
        for (i in 0 until bins - 1) {
            val diff = (snowH[i] - snowH[i + 1]) + tiltDrive
            val excess = when {
                diff > reposeSlope -> diff - reposeSlope
                diff < -reposeSlope -> diff + reposeSlope
                else -> 0f
            }
            if (excess != 0f) {
                val flow = (excess * relaxRate * 0.5f).coerceIn(-snowH[i + 1] * 0.45f, snowH[i] * 0.45f)
                tmpH[i] -= flow
                tmpH[i + 1] += flow
            }
        }
        for (i in 0 until bins) {
            snowH[i] = tmpH[i].coerceIn(0f, maxEdgeCap)
        }

        System.arraycopy(snowBackH, 0, tmpH, 0, bins)
        val backDrive = tiltX * dpf(2.0f)
        for (i in 0 until bins - 1) {
            val diff = (snowBackH[i] - snowBackH[i + 1]) + backDrive
            val excess = when {
                diff > reposeSlope * 0.7f -> diff - reposeSlope * 0.7f
                diff < -reposeSlope * 0.7f -> diff + reposeSlope * 0.7f
                else -> 0f
            }
            if (excess != 0f) {
                val flow = (excess * relaxRate * 0.35f).coerceIn(-snowBackH[i + 1] * 0.45f, snowBackH[i] * 0.45f)
                tmpH[i] -= flow
                tmpH[i + 1] += flow
            }
        }
        for (i in 0 until bins) {
            snowBackH[i] = tmpH[i].coerceIn(0f, maxEdgeCap * 0.90f)
        }
    }

    private fun drawBottomSnowBank(c: Canvas, w: Float, h: Float, masterAlpha: Float) {
        var maxH = 0f
        for (i in 0 until bins) if (snowH[i] > maxH) maxH = snowH[i]
        if (maxH < 0.6f) return

        val stepX = w / (bins - 1)
        val ma = (masterAlpha * 255f).toInt().coerceIn(0, 255)

        backBankPath.reset()
        backBankPath.moveTo(0f, h)
        var prevX = 0f
        var prevY = h - snowBackH[0] * 1.12f - dpf(1.0f)
        backBankPath.lineTo(prevX, prevY)
        for (i in 1 until bins) {
            val x = i * stepX
            val wave = sin(i * 0.34f + 1.1f) * dpf(1.3f) * min(1f, snowBackH[i] / dpf(6f))
            val y = h - snowBackH[i] * 1.12f - dpf(0.8f) - wave
            val midX = (prevX + x) * 0.5f
            val midY = (prevY + y) * 0.5f
            backBankPath.quadTo(prevX, prevY, midX, midY)
            prevX = x; prevY = y
        }
        backBankPath.lineTo(w, prevY)
        backBankPath.lineTo(w, h)
        backBankPath.close()

        paint.style = Paint.Style.FILL
        paint.alpha = 255
        paint.shader = LinearGradient(
            0f, h - maxH * 1.2f, 0f, h,
            intArrayOf((ma shl 24) or 0xDDEAF8, (ma shl 24) or 0xC6DAF0),
            null, Shader.TileMode.CLAMP
        )
        c.drawPath(backBankPath, paint)

        bankPath.reset()
        rimPath.reset()
        bankPath.moveTo(0f, h)
        prevX = 0f
        prevY = h - snowH[0]
        bankPath.lineTo(prevX, prevY)
        rimPath.moveTo(prevX, prevY)
        for (i in 1 until bins) {
            val x = i * stepX
            val y = h - snowH[i]
            val midX = (prevX + x) * 0.5f
            val midY = (prevY + y) * 0.5f
            bankPath.quadTo(prevX, prevY, midX, midY)
            rimPath.quadTo(prevX, prevY, midX, midY)
            prevX = x; prevY = y
        }
        bankPath.lineTo(w, prevY)
        rimPath.lineTo(w, prevY)
        bankPath.lineTo(w, h)
        bankPath.close()

        paint.alpha = 255
        paint.shader = LinearGradient(
            0f, h - maxH, 0f, h,
            intArrayOf((ma shl 24) or 0xFFFFFF, (ma shl 24) or 0xF5F9FF, (ma shl 24) or 0xE6EFFA),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawPath(bankPath, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(1.3f)
        paint.color = (ma shl 24) or 0xFFFFFF
        c.drawPath(rimPath, paint)
        paint.style = Paint.Style.FILL
    }

    /**
     * Phủ sẵn lớp tuyết TRẮNG ĐỤC 100% trên đỉnh thẻ/nút:
     * - Khi nghiêng máy, khối tuyết trượt dọc cạnh trên ra tới ĐÚNG mép thẻ trước,
     *   chỉ khi đầu mũi tuyết chạm sát mép thẻ mới chảy thành dòng liên tục ngay từ mũi tuyết (0px khoảng hở!).
     */
    private fun drawUiSnowCaps(c: Canvas, dt: Float, masterAlpha: Float) {
        if (capTargets.isEmpty()) return

        for (t in capTargets) {
            val st = capStates.getOrPut(t.seed) { CapState(fill = 1f, slideOffsetPx = 0f, shedAccum = 0f) }
            val r = t.rect
            val w = r.width()
            if (w < dpf(24f)) continue

            val inset = when (t.kind) {
                1 -> min(dpf(18f), w * 0.07f)
                2 -> min(dpf(10f), w * 0.12f)
                else -> min(dpf(8f), w * 0.05f)
            }
            val edgeLeft = r.left + inset * 0.35f
            val edgeRight = r.right - inset * 0.35f
            val fullSpan = (w - inset * 2f).coerceAtLeast(dpf(14f))
            val activeSpan = fullSpan * (0.28f + 0.72f * st.fill)
            val baseCenter = (r.left + r.right) * 0.5f
            val maxSlideLeft = edgeLeft - (baseCenter - activeSpan * 0.5f)   // <= 0
            val maxSlideRight = edgeRight - (baseCenter + activeSpan * 0.5f) // >= 0

            val tilting = !fadingOut && abs(tiltX) > 0.14f && t.alpha > 0.35f
            val topY = r.top + dpf(1.0f)

            if (tilting && st.fill > 0.02f) {
                val intensity = ((abs(tiltX) - 0.14f) / 0.86f).coerceIn(0.18f, 1f)
                // Trượt khối tuyết dọc theo cạnh trên hướng về phía mép nghiêng
                val slideSpeed = dpf(135f) * intensity
                st.slideOffsetPx = (st.slideOffsetPx + sign(tiltX) * slideSpeed * dt).coerceIn(maxSlideLeft, maxSlideRight)
            } else if (!tilting) {
                // Dựng thẳng -> tuyết rơi hồi phục nhanh hơn và cân bằng lại vị trí
                st.slideOffsetPx += (0f - st.slideOffsetPx) * min(1f, dt * 2.5f)
                st.fill = (st.fill + dt * 0.22f).coerceAtMost(1f)
            }

            if (st.fill <= 0.02f) continue

            val center = baseCenter + st.slideOffsetPx
            val x0 = center - activeSpan * 0.5f
            val x1 = center + activeSpan * 0.5f
            val span = (x1 - x0).coerceAtLeast(dpf(10f))

            // CHỈ đổ tuyết khi mũi tuyết THỰC SỰ đã trượt tới sát mép thẻ (không rơi giữa không trung, không hở!)
            val pouringRight = tilting && tiltX > 0f && x1 >= edgeRight - dpf(2.0f)
            val pouringLeft = tilting && tiltX < 0f && x0 <= edgeLeft + dpf(2.0f)
            if (pouringRight || pouringLeft) {
                val intensity = ((abs(tiltX) - 0.14f) / 0.86f).coerceIn(0.18f, 1f)
                st.fill = (st.fill - intensity * dt * 0.48f).coerceAtLeast(0f)
                val streamRate = (if (t.kind == 1) 155f else 108f) * intensity
                st.shedAccum += dt * streamRate
                // Điểm rót nằm ĐÚNG ngay đầu mũi tuyết đang chạm mép (x1 - 0.8dp hoặc x0 + 0.8dp)
                val spoutX = if (pouringRight) (x1 - dpf(0.8f)) else (x0 + dpf(0.8f))
                val spoutY = topY + dpf(0.6f)
                val countNow = st.shedAccum.toInt()
                if (countNow > 0) {
                    st.shedAccum -= countNow.toFloat()
                    val clampedN = countNow.coerceAtMost(8)
                    val dirF = if (pouringRight) 1f else -1f
                    for (k in 0 until clampedN) {
                        val subDt = dt * (k.toFloat() / clampedN.toFloat())
                        spawnStreamGrain(spoutX, spoutY, dirF, intensity, subDt)
                    }
                }
            }

            // Luôn giữ tuyết TRẮNG ĐỤC 100% theo alpha của thẻ (không mờ trong khi fill giảm)
            val effA = t.alpha * masterAlpha
            if (effA <= 0.02f) continue

            val baseThick = when (t.kind) {
                1 -> dpf(8.8f)
                2 -> dpf(7.8f)
                else -> dpf(8.0f)
            } * (0.48f + 0.52f * st.fill)

            val segs = when {
                span > dpf(300f) -> 18
                span > dpf(150f) -> 12
                else -> 8
            }
            val s0 = (t.seed and 0xFF) * 0.13f
            val s1 = ((t.seed shr 8) and 0xFF) * 0.17f
            val normSlide = if (maxSlideRight > 1f) (st.slideOffsetPx / maxSlideRight).coerceIn(-1f, 1f) else 0f

            capPath.reset()
            capHighlightPath.reset()
            capShadowPath.reset()

            val topPtsX = FloatArray(segs + 1)
            val topPtsY = FloatArray(segs + 1)
            val botPtsY = FloatArray(segs + 1)
            for (i in 0..segs) {
                val u = i.toFloat() / segs
                val sinU = sin(u * PI.toFloat()).coerceAtLeast(0f)
                val taper = sinU.pow(0.38f)
                val mound = 0.68f + 0.32f * sin(u * 11.0f + s0) * cos(u * 4.5f + s1)
                val tiltWeight = (1f + normSlide * (u - 0.5f) * 0.55f).coerceIn(0.50f, 1.45f)
                val rise = baseThick * taper * mound * tiltWeight
                val drape = baseThick * 0.48f * taper * (0.72f + 0.28f * cos(u * 13.5f + s1))
                topPtsX[i] = x0 + span * u
                topPtsY[i] = topY - rise
                botPtsY[i] = topY + drape
            }

            capPath.moveTo(topPtsX[0], topY + dpf(0.6f))
            capHighlightPath.moveTo(topPtsX[0], topY)
            for (i in 0 until segs) {
                val mx = (topPtsX[i] + topPtsX[i + 1]) * 0.5f
                val my = (topPtsY[i] + topPtsY[i + 1]) * 0.5f
                capPath.quadTo(topPtsX[i], topPtsY[i], mx, my)
                capHighlightPath.quadTo(topPtsX[i], topPtsY[i], mx, my)
            }
            capPath.lineTo(topPtsX[segs], topY + dpf(0.6f))
            capHighlightPath.lineTo(topPtsX[segs], topY)

            for (i in segs downTo 1) {
                val mx = (topPtsX[i] + topPtsX[i - 1]) * 0.5f
                val my = (botPtsY[i] + botPtsY[i - 1]) * 0.5f
                capPath.quadTo(topPtsX[i], botPtsY[i], mx, my)
            }
            capPath.close()

            capShadowPath.set(capPath)
            capShadowPath.offset(0f, dpf(1.4f))
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.color = ((effA * 46f).toInt().coerceIn(0, 255) shl 24) or 0x000000
            c.drawPath(capShadowPath, paint)

            val aSolid = (effA * 255f).toInt().coerceIn(0, 255)
            paint.alpha = 255
            paint.shader = LinearGradient(
                0f, topY - baseThick, 0f, topY + baseThick * 0.6f,
                intArrayOf((aSolid shl 24) or 0xFFFFFF, (aSolid shl 24) or 0xEFF6FF),
                null, Shader.TileMode.CLAMP
            )
            c.drawPath(capPath, paint)
            paint.shader = null

            // Vẽ thêm giọt/mũi tuyết tròn nối liền ngay điểm đang rót để dòng chảy liền khít 100% với khối tuyết
            if (pouringRight || pouringLeft) {
                val tipX = if (pouringRight) (x1 - dpf(0.8f)) else (x0 + dpf(0.8f))
                paint.color = (aSolid shl 24) or 0xFFFFFF
                c.drawCircle(tipX, topY + dpf(0.7f), dpf(1.35f), paint)
            }

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.0f)
            paint.color = (aSolid shl 24) or 0xFFFFFF
            c.drawPath(capHighlightPath, paint)
            paint.style = Paint.Style.FILL
        }
    }
}

/**
 * Lớp phủ mờ (frosted blur) xuất hiện ngay khi vào màn chọn ngôn ngữ, hiển thị biểu tượng
 * điện thoại xoay ngang lắc nhẹ trái/phải kèm mũi tên động chỉ dẫn nghiêng máy.
 * Tự ẩn mượt khi phát hiện nghiêng máy hoặc khi người dùng chạm bất kỳ chỗ trống nào.
 */
class NoelTiltHintView(
    ctx: Context,
    private val hasBackdropBlur: Boolean,
    private val onDismiss: () -> Unit
) : View(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dpf(v: Float) = v * dn

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val arcRect = RectF()
    private var startMs = SystemClock.uptimeMillis()
    private var running = true

    init {
        isClickable = true
        isFocusable = true
        elevation = dpf(32f)
        setOnClickListener { onDismiss() }
    }

    fun stop() {
        running = false
    }

    override fun onDetachedFromWindow() {
        running = false
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 4f || h <= 4f) return

        val t = (SystemClock.uptimeMillis() - startMs) / 1000f
        val cx = w * 0.5f
        val cy = h * 0.5f

        paint.style = Paint.Style.FILL
        paint.shader = null
        paint.color = if (hasBackdropBlur) 0x7A06080E else 0xB806080E.toInt()
        c.drawRect(0f, 0f, w, h, paint)

        val haloR = dpf(126f)
        paint.alpha = 255
        paint.shader = RadialGradient(
            cx, cy, haloR,
            intArrayOf(0x36DCEEFF, 0x16FFE4A8, 0x00000000),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawCircle(cx, cy, haloR, paint)
        paint.shader = null

        val swing = sin(t * 2.5f)
        val angleDeg = swing * 18.5f
        val leftActive = (-swing).coerceIn(0f, 1f)
        val rightActive = swing.coerceIn(0f, 1f)

        val arcR = dpf(66f)
        arcRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND

        for (side in intArrayOf(-1, 1)) {
            val active = if (side < 0) leftActive else rightActive
            val arcAlpha = (85 + active * 155).toInt().coerceIn(0, 255)
            val arcCol = if (active > 0.35f) 0xFFE6A8 else 0xFFFFFF
            paint.strokeWidth = dpf(2.2f + active * 0.8f)
            paint.color = (arcAlpha shl 24) or arcCol
            val startAng = if (side < 0) 150f else -30f
            c.drawArc(arcRect, startAng, 60f, false, paint)

            val slide = ((t * 1.45f) % 1f)
            val baseDist = dpf(54f)
            for (k in 0..1) {
                val ph = (slide + k * 0.45f) % 1f
                val dist = baseDist + dpf(14f) * ph + active * dpf(4f)
                val fade = sin(ph * PI.toFloat()).coerceAtLeast(0f)
                val chevA = ((0.35f + 0.65f * active) * fade * 240f).toInt().coerceIn(0, 255)
                if (chevA > 8) {
                    val tipX = cx + side * dist
                    val tipY = cy
                    val arm = dpf(6.5f)
                    paint.strokeWidth = dpf(2.3f)
                    paint.color = (chevA shl 24) or arcCol
                    c.drawLine(tipX - side * arm, tipY - arm * 0.92f, tipX, tipY, paint)
                    c.drawLine(tipX - side * arm, tipY + arm * 0.92f, tipX, tipY, paint)
                }
            }
        }

        val pw = dpf(76f)
        val ph = dpf(44f)
        val cr = dpf(9f)
        c.save()
        c.translate(cx, cy)
        c.rotate(angleDeg)

        paint.style = Paint.Style.FILL
        paint.color = 0xCC12151E.toInt()
        rect.set(-pw * 0.5f, -ph * 0.5f, pw * 0.5f, ph * 0.5f)
        c.drawRoundRect(rect, cr, cr, paint)

        paint.alpha = 255
        paint.shader = LinearGradient(
            -pw * 0.45f, -ph * 0.45f, pw * 0.35f, ph * 0.45f,
            intArrayOf(0x36FFFFFF, 0x08FFFFFF, 0x00FFFFFF),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRoundRect(rect, cr, cr, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(2.2f)
        paint.color = 0xF2FFFFFF.toInt()
        c.drawRoundRect(rect, cr, cr, paint)

        paint.style = Paint.Style.FILL
        paint.color = 0xE8FFFFFF.toInt()
        c.drawCircle(-pw * 0.38f, 0f, dpf(2.2f), paint)
        rect.set(pw * 0.37f, -dpf(7f), pw * 0.37f + dpf(2.2f), dpf(7f))
        c.drawRoundRect(rect, dpf(1.1f), dpf(1.1f), paint)

        paint.color = 0xEEFFE6A8.toInt()
        c.drawCircle(swing * pw * 0.18f, ph * 0.22f, dpf(2.6f), paint)

        c.restore()
        paint.strokeCap = Paint.Cap.BUTT
        paint.strokeJoin = Paint.Join.MITER

        if (running) {
            postInvalidateOnAnimation()
        }
    }
}
