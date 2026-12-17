package com.xpanmode.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Lớp phủ khung ngắm chế độ Panorama XPAN (65:24 full cảm biến):
 * - Nền đen thuần phủ kín ngoài khung xem trước 4:3 bo góc mượt nằm ở mép trái (mặc định lia sang phải) hoặc mép phải (lia sang trái).
 * - Mũi tên trắng thanh mảnh lớn ở vùng đen chỉ hướng lia; chạm trực tiếp vào vùng mũi tên để đảo hướng lia (trái ⇄ phải) với animation mượt.
 * - Khi nhấn chụp và lia: khung 4:3 trượt mượt từ mép trái → mép phải (hoặc ngược lại) đồng bộ 1:1 với TextureView.
 * - Đường chuẩn ngang + chấm cân bằng dọc chống lệch lên/xuống khi chụp cầm tay.
 * - Màn phủ tiến trình ghép LUNA. 4I (1..100%) khi đang ghép ảnh.
 */
class XpanPanoView(ctx: Context) : View(ctx) {

    companion object {
        const val STATE_IDLE = 0
        const val STATE_SWEEPING = 1
        const val STATE_STITCHING = 2
        const val STATE_ABORTED = 3
    }

    private val dn = resources.displayMetrics.density
    private fun d(v: Float) = v * dn

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val maskPath = Path()
    private val arrowPath = Path()
    private val winRect = RectF()
    private val arcRect = RectF()
    private val pillRect = RectF()

    var state: Int = STATE_IDLE
        private set

    /** Hướng người dùng chọn sẵn ở trạng thái chờ: +1 = từ trái sang phải, -1 = từ phải sang trái. */
    var preferredDir: Int = 1
        private set

    /** Hướng đang lia thực tế: +1 = sang phải, -1 = sang trái. */
    var lockedDir: Int = 1
        private set

    /** Vị trí khung 4:3 trong [-1f (mép trái) .. +1f (mép phải)]. */
    private var targetShiftFrac = -1f
    private var curShiftFrac = -1f
    private var sweepProgress = 0f     // 0f..1f
    private var pitchDeg = 0f          // độ lệch lên/xuống hiện tại
    private var capturedCount = 0
    private var totalFrames = 4
    private var stitchPct = 1
    private var statusText: String = ""
    private var animStartMs = 0L
    private var lastTickMs = 0L
    private var running = false

    /** Gọi lại để MainActivity dịch chuyển ma trận TextureView đồng bộ 1:1 với khung 4:3. */
    var onShiftChanged: ((Float) -> Unit)? = null

    private val tickRun = object : Runnable {
        override fun run() {
            if (!running || visibility != VISIBLE || !isAttachedToWindow) return
            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastTickMs).coerceIn(10L, 64L)) / 1000f
            lastTickMs = now

            // Nội suy mượt khung 4:3 về vị trí mục tiêu
            val diff = targetShiftFrac - curShiftFrac
            if (abs(diff) > 0.001f) {
                curShiftFrac += diff * min(1f, dt * 11f)
                notifyShift()
            } else if (curShiftFrac != targetShiftFrac) {
                curShiftFrac = targetShiftFrac
                notifyShift()
            }
            invalidate()
            if (state == STATE_IDLE && abs(targetShiftFrac - curShiftFrac) < 0.002f) {
                postDelayed(this, 42L)
            } else {
                postOnAnimation(this)
            }
        }
    }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
    }

    /** Chiều rộng tối đa có thể dịch chuyển tâm khung 4:3 từ giữa ra mép trái/phải. */
    fun maxShiftPx(): Float {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return 0f
        val inset = d(4f)
        val boxH = max(1f, h - inset * 2f)
        val boxW = min(w - inset * 2f, boxH * 4f / 3f)
        return max(0f, (w - boxW) / 2f - inset)
    }

    fun currentShiftPx(): Float = curShiftFrac * maxShiftPx()

    private fun notifyShift() {
        onShiftChanged?.invoke(currentShiftPx())
    }

    fun showIdle(keepDir: Boolean = true) {
        state = STATE_IDLE
        if (!keepDir) preferredDir = 1
        lockedDir = preferredDir
        targetShiftFrac = if (preferredDir > 0) -1f else 1f
        if (visibility != VISIBLE) curShiftFrac = targetShiftFrac
        sweepProgress = 0f
        pitchDeg = 0f
        capturedCount = 0
        stitchPct = 1
        statusText = tr("Chạm mũi tên để đổi hướng")
        visibility = VISIBLE
        startLoop()
        notifyShift()
        invalidate()
    }

    fun flipDirection() {
        if (state != STATE_IDLE) return
        preferredDir = -preferredDir
        lockedDir = preferredDir
        targetShiftFrac = if (preferredDir > 0) -1f else 1f
        IntroSfx.hapticTick(context)
        startLoop()
        invalidate()
    }

    fun startSweep(total: Int = 4) {
        state = STATE_SWEEPING
        lockedDir = preferredDir
        targetShiftFrac = if (lockedDir > 0) -1f else 1f
        curShiftFrac = targetShiftFrac
        sweepProgress = 0f
        pitchDeg = 0f
        capturedCount = 1
        totalFrames = total
        statusText = if (lockedDir > 0) tr("Tiếp tục lia sang phải ({0}/{1})", 1, total)
        else tr("Tiếp tục lia sang trái ({0}/{1})", 1, total)
        visibility = VISIBLE
        startLoop()
        notifyShift()
        invalidate()
    }

    fun updateSweep(dir: Int, progress01: Float, pitch: Float, framesTaken: Int) {
        if (state != STATE_SWEEPING) return
        lockedDir = if (dir != 0) dir else preferredDir
        sweepProgress = progress01.coerceIn(0f, 1f)
        pitchDeg = pitch
        capturedCount = framesTaken
        // Khung 4:3 trượt mượt từ mép xuất phát sang mép đối diện theo đúng tiến độ lia
        targetShiftFrac = if (lockedDir > 0) {
            (-1f + 2f * sweepProgress).coerceIn(-1f, 1f)
        } else {
            (1f - 2f * sweepProgress).coerceIn(-1f, 1f)
        }
        statusText = when {
            abs(pitch) > 6.5f -> tr("Giữ máy thẳng ngang")
            lockedDir > 0 -> tr("Tiếp tục lia sang phải ({0}/{1})", capturedCount, totalFrames)
            else -> tr("Tiếp tục lia sang trái ({0}/{1})", capturedCount, totalFrames)
        }
    }

    fun showAborted(msg: String) {
        state = STATE_ABORTED
        statusText = msg
        targetShiftFrac = if (preferredDir > 0) -1f else 1f
        invalidate()
    }

    fun showStitching() {
        state = STATE_STITCHING
        stitchPct = 1
        statusText = tr("Đang ghép Panorama LUNA. 4I...")
        visibility = VISIBLE
        startLoop()
        invalidate()
    }

    fun updateStitchProgress(pct: Int) {
        stitchPct = pct.coerceIn(1, 100)
        invalidate()
    }

    fun hideAll() {
        stopLoop()
        state = STATE_IDLE
        preferredDir = 1
        lockedDir = 1
        targetShiftFrac = -1f
        curShiftFrac = -1f
        visibility = GONE
        onShiftChanged?.invoke(0f)
    }

    private fun startLoop() {
        if (running) return
        running = true
        animStartMs = SystemClock.uptimeMillis()
        lastTickMs = animStartMs
        removeCallbacks(tickRun)
        postOnAnimation(tickRun)
    }

    private fun stopLoop() {
        running = false
        removeCallbacks(tickRun)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (visibility != VISIBLE || state != STATE_IDLE) return false
        val x = event.x
        val y = event.y
        // Chỉ bắt chạm ở vùng mũi tên đen bên ngoài khung xem trước 4:3; chạm trong khung 4:3 nhường lại cho đo sáng / lấy nét
        val inArrowZone = !winRect.contains(x, y)
        if (!inArrowZone) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> {
                flipDirection()
                return true
            }
        }
        return true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (visibility == VISIBLE) notifyShift()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopLoop()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val inset = d(4f)
        val boxH = max(1f, h - inset * 2f)
        val boxW = min(w - inset * 2f, boxH * 4f / 3f)
        val maxShift = max(0f, (w - boxW) / 2f - inset)
        val cx = w / 2f + curShiftFrac * maxShift
        winRect.set(cx - boxW / 2f, inset, cx + boxW / 2f, h - inset)
        val cornerR = d(12f)

        val tSec = (SystemClock.uptimeMillis() - animStartMs) / 1000f
        val pulse = (0.5f + 0.5f * sin(tSec * 3.6f)).toFloat()

        // 1. Mặt nạ đen thuần với lỗ bo góc chuẩn 4:3 (giống hệt giao diện mẫu)
        maskPath.reset()
        maskPath.fillType = Path.FillType.EVEN_ODD
        maskPath.addRect(0f, 0f, w, h, Path.Direction.CW)
        maskPath.addRoundRect(winRect, cornerR, cornerR, Path.Direction.CW)
        p.style = Paint.Style.FILL
        p.color = 0xFF000000.toInt()
        c.drawPath(maskPath, p)

        // 2. Đường tiến trình nhẹ trên vùng đã quét khi đang lia
        if (state == STATE_SWEEPING) {
            p.color = 0x22FF6E24
            if (lockedDir > 0 && winRect.left > inset) {
                c.drawRect(0f, 0f, winRect.left, h, p)
            } else if (lockedDir < 0 && winRect.right < w - inset) {
                c.drawRect(winRect.right, 0f, w, h, p)
            }
        }

        // 3. Viền bo góc tinh tế quanh khung 4:3
        val tiltWarn = state == STATE_SWEEPING && abs(pitchDeg) > 6.0f
        val borderColor = when {
            state == STATE_ABORTED -> 0xFFFF3B30.toInt()
            tiltWarn -> 0xFFFFB020.toInt()
            state == STATE_SWEEPING -> 0xCCFF6E24.toInt()
            else -> 0x33FFFFFF
        }
        p.style = Paint.Style.STROKE
        p.strokeWidth = if (state == STATE_SWEEPING || state == STATE_ABORTED) d(1.8f) else d(1.0f)
        p.color = borderColor
        c.drawRoundRect(winRect, cornerR, cornerR, p)

        // 4. Khi đang lia: đường chuẩn ngang + chấm cân bằng dọc chống lệch lên/xuống
        if (state == STATE_SWEEPING) {
            val midY = h / 2f
            p.strokeWidth = d(1f)
            p.color = 0x44FFFFFF
            c.drawLine(winRect.left + d(18f), midY, winRect.right - d(18f), midY, p)

            val dotOffset = (pitchDeg / 10f).coerceIn(-1f, 1f) * d(26f)
            val dotY = midY + dotOffset
            p.strokeWidth = d(1.5f)
            p.color = 0xBBFFFFFF.toInt()
            c.drawLine(cx - d(14f), midY, cx + d(14f), midY, p)

            p.style = Paint.Style.FILL
            p.color = when {
                abs(pitchDeg) > 8.5f -> 0xFFFF3B30.toInt()
                abs(pitchDeg) > 5.5f -> 0xFFFFB020.toInt()
                else -> 0xFF4CD97B.toInt()
            }
            c.drawCircle(cx, dotY, d(4.5f), p)
        }

        // 5. Mũi tên ngang trắng gọn đẹp trong khoảng đen, chừa khoảng an toàn bên phải để không đè vào cụm nút tiêu cự
        if (state == STATE_IDLE || state == STATE_SWEEPING) {
            val dir = if (state == STATE_IDLE) preferredDir else lockedDir
            val rightSafe = d(68f)
            val spaceLeft = if (dir > 0) winRect.right + d(16f) else d(16f)
            val spaceRight = if (dir > 0) (w - rightSafe).coerceAtLeast(spaceLeft + d(40f)) else winRect.left - d(16f)
            val avail = spaceRight - spaceLeft
            if (avail > d(32f)) {
                val midY = h / 2f
                val drift = (pulse - 0.5f) * d(4.5f) * dir
                val arrowLen = min(avail * 0.46f, d(64f))
                val midX = (spaceLeft + spaceRight) / 2f + drift
                val xStart = midX - dir * (arrowLen / 2f)
                val xTip = midX + dir * (arrowLen / 2f)
                val head = d(9.5f)

                p.style = Paint.Style.STROKE
                p.strokeWidth = d(2.1f)
                p.strokeCap = Paint.Cap.ROUND
                p.strokeJoin = Paint.Join.ROUND
                val alpha = if (state == STATE_SWEEPING) 245 else (185 + (pulse * 65).toInt()).coerceIn(170, 250)
                val rgb = if (state == STATE_SWEEPING) 0xFF6E24 else 0xFFFFFF
                p.color = (alpha shl 24) or rgb

                // Thân mũi tên
                c.drawLine(xStart, midY, xTip, midY, p)
                // Đầu mũi tên chữ V sắc nét
                arrowPath.reset()
                arrowPath.moveTo(xTip - dir * head, midY - head * 0.72f)
                arrowPath.lineTo(xTip, midY)
                arrowPath.lineTo(xTip - dir * head, midY + head * 0.72f)
                c.drawPath(arrowPath, p)
                p.strokeCap = Paint.Cap.BUTT
                p.strokeJoin = Paint.Join.MITER
            }
        }

        // 6. Nhãn hướng dẫn gọn ở phía trên khoảng trống (không che khung 4:3)
        if (statusText.isNotEmpty() && state != STATE_STITCHING) {
            p.style = Paint.Style.FILL
            p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            p.textSize = d(10.5f)
            p.textAlign = Paint.Align.CENTER
            val tw = p.measureText(statusText)
            val pw = tw + d(22f)
            val ph = d(22f)
            val py = h - d(14f) - ph / 2f
            val dir = if (state == STATE_IDLE) preferredDir else lockedDir
            val px = if (state == STATE_IDLE) {
                val spaceMid = if (dir > 0) (winRect.right + (w - d(56f))) / 2f else winRect.left / 2f
                spaceMid.coerceIn(pw / 2f + d(10f), w - pw / 2f - d(10f))
            } else {
                w / 2f
            }
            pillRect.set(px - pw / 2f, py - ph / 2f, px + pw / 2f, py + ph / 2f)
            p.color = if (state == STATE_ABORTED) 0xD9991B1B.toInt() else 0xB8121318.toInt()
            c.drawRoundRect(pillRect, ph / 2f, ph / 2f, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = d(0.85f)
            p.color = if (state == STATE_ABORTED) 0x99FF5A3C.toInt() else 0x38FFFFFF
            c.drawRoundRect(pillRect, ph / 2f, ph / 2f, p)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            val fm = p.fontMetrics
            c.drawText(statusText, px, py - (fm.ascent + fm.descent) / 2f, p)
            p.typeface = Typeface.DEFAULT
        }

        // 7. Màn phủ tiến trình ghép LUNA. 4I (1..100%)
        if (state == STATE_STITCHING) {
            p.style = Paint.Style.FILL
            p.color = 0xCC060608.toInt()
            c.drawRect(0f, 0f, w, h, p)

            val r = d(24f)
            val scx = w / 2f
            val scy = h / 2f - d(8f)
            arcRect.set(scx - r, scy - r, scx + r, scy + r)
            p.style = Paint.Style.STROKE
            p.strokeWidth = d(2.6f)
            p.color = 0x2EFFFFFF
            c.drawCircle(scx, scy, r, p)
            p.strokeCap = Paint.Cap.ROUND
            p.color = if (stitchPct >= 100) 0xFF4CD97B.toInt() else 0xFFFF6E24.toInt()
            c.drawArc(arcRect, -90f, 360f * (stitchPct / 100f), false, p)
            p.strokeCap = Paint.Cap.BUTT

            p.style = Paint.Style.FILL
            p.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            p.textSize = d(12f)
            p.textAlign = Paint.Align.CENTER
            p.color = Color.WHITE
            val fm = p.fontMetrics
            c.drawText("$stitchPct%", scx, scy - (fm.ascent + fm.descent) / 2f, p)

            p.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            p.textSize = d(11.5f)
            p.color = 0xCCFFFFFF.toInt()
            c.drawText(statusText, scx, scy + r + d(20f), p)
            p.typeface = Typeface.DEFAULT
        }
    }
}
