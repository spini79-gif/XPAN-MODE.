package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.*

/**
 * Chuỗi giới thiệu nhanh các tính năng nổi bật ngay sau bước chọn ngôn ngữ trong hoạt ảnh khởi động:
 *  0. Khung hình XPan 65:24 (Panorama chuẩn tuyệt tác Hasselblad) — ảnh xe ô tô LUNA. UP.
 *  1. Khung hình X2D 4:3 (hiển thị đồng thời 2 ảnh 4:3: quần bò jean & người bán hàng).
 *  2. 5 chế độ chụp: Fast (Chụp nhanh), Normal (Thường), HQ, HQ RAW, UP.
 *  3. Thuật toán xử lý LUNA. 4I (bên trái) + 3 ảnh bộ lọc màu AI chồng nhau có thể vuốt lên
 *     (Hassle Cinema, Real Color, Vibrant) + tên bộ lọc góc trên-trái + mũi tên/ngón tay vuốt lên.
 *  4. Màn hình đen lời chúc kết thúc -> chuyển sang màn Chọn chế độ (XPan / X2D).
 */
class IntroFeatureTourView(
    ctx: Context,
    private val onFinished: () -> Unit
) : FrameLayout(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn

    private val slides = ArrayList<View>()
    private var currentSlide = -1
    private var transitioning = false
    private var completed = false
    private var swipeHintView: SwipeUpHintView? = null
    private var autoEndRunnable: Runnable? = null

    private var padL = dp(28f)
    private var padR = dp(28f)
    private var padT = dp(16f)
    private var padB = dp(16f)

    init {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false

        slides.add(buildXpanSlide())
        slides.add(buildX2dSlide())
        slides.add(buildModesSlide())
        slides.add(buildClosingSlide())

        for (v in slides) {
            v.visibility = GONE
            v.alpha = 0f
            addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        setOnApplyWindowInsetsListener { _, insets ->
            val cut = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            padL = max(dp(26f), (cut?.safeInsetLeft ?: 0) + dp(14f))
            padR = max(dp(26f), (cut?.safeInsetRight ?: 0) + dp(14f))
            padT = max(dp(16f), (cut?.safeInsetTop ?: 0) + dp(10f))
            padB = max(dp(16f), (cut?.safeInsetBottom ?: 0) + dp(10f))
            for (v in slides) v.setPadding(padL, padT, padR, padB)
            insets
        }
    }

    fun startTour() {
        showSlide(0)
    }

    fun stopAndCleanup() {
        autoEndRunnable?.let { removeCallbacks(it) }
        swipeHintView?.stop()
    }

    private fun advanceSlide() {
        if (transitioning || completed) return
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        IntroSfx.hapticTick(context)
        val next = currentSlide + 1
        if (next >= slides.size) {
            finishTour()
        } else {
            showSlide(next)
        }
    }

    private fun finishTour() {
        if (completed) return
        completed = true
        autoEndRunnable?.let { removeCallbacks(it) }
        swipeHintView?.stop()
        onFinished()
    }

    private fun showSlide(idx: Int) {
        if (idx < 0 || idx >= slides.size) return
        transitioning = true
        val prev = if (currentSlide in slides.indices) slides[currentSlide] else null
        currentSlide = idx
        val nextView = slides[idx]
        if (idx == slides.lastIndex) {
            IntroSfx.playClosingChord()
        } else {
            IntroSfx.playSlideWhoosh(idx)
        }

        if (prev != null) {
            prev.animate()
                .alpha(0f)
                .translationX(-dpf(26f))
                .setDuration(240L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction {
                    prev.visibility = GONE
                    prev.translationX = 0f
                }
                .start()
        }

        nextView.visibility = VISIBLE
        nextView.alpha = 0f
        nextView.translationX = if (prev != null) dpf(28f) else 0f
        nextView.scaleX = 0.98f
        nextView.scaleY = 0.98f
        nextView.animate()
            .alpha(1f)
            .translationX(0f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(if (prev != null) 90L else 0L)
            .setDuration(380L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .withEndAction {
                transitioning = false
                if (idx == slides.lastIndex) {
                    val r = Runnable { finishTour() }
                    autoEndRunnable = r
                    postDelayed(r, 2400L)
                }
            }
            .start()
    }

    private fun roundedPhoto(resId: Int, radiusDp: Float = 16f): ImageView {
        return ImageView(context).apply {
            setImageResource(resId)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            background = GradientDrawable().apply {
                cornerRadius = dpf(radiusDp)
                setColor(0xFF141418.toInt())
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }
    }

    private fun buildTapHint(): TextView = TextView(context).apply {
        text = tr("Chạm bất kỳ để tiếp tục ›")
        textSize = 12.5f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(0x99FFFFFF.toInt())
        gravity = Gravity.END
    }

    // ------------------------------------------------------------------ Slide 0: XPan Panorama

    private fun buildXpanSlide(): View {
        val root = FrameLayout(context).apply {
            setPadding(padL, padT, padR, padB)
            setOnClickListener { advanceSlide() }
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val badge = TextView(context).apply {
            text = "XPAN · 65:24"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.14f
            setTextColor(0xFFFF5A3C.toInt())
            setPadding(0, 0, 0, dp(4f))
        }
        val title = TextView(context).apply {
            text = tr("Panorama chuẩn tuyệt tác Hasselblad")
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(14f))
        }
        col.addView(badge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        col.addView(title, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val photoFrame = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(0xFF0B0B0E.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x45FFFFFF)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = dpf(12f)
        }
        val iv = ImageView(context).apply {
            setImageResource(R.drawable.tour_xpan)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        photoFrame.addView(iv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val dm = resources.displayMetrics
        val availW = (dm.widthPixels - padL - padR).coerceAtLeast(dp(320f))
        val maxH = (dm.heightPixels * 0.62f).toInt().coerceAtLeast(dp(160f))
        var frameW = (availW * 0.96f).toInt()
        var frameH = (frameW * 24f / 65f).toInt()
        if (frameH > maxH) {
            frameH = maxH
            frameW = (frameH * 65f / 24f).toInt().coerceAtMost(availW)
        }
        col.addView(photoFrame, LinearLayout.LayoutParams(frameW, frameH).apply {
            bottomMargin = dp(10f)
        })

        root.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addView(
            buildTapHint(),
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        )
        return root
    }

    // ------------------------------------------------------------------ Slide 1: X2D 4:3 (2 ảnh song song)

    private fun buildX2dSlide(): View {
        val root = FrameLayout(context).apply {
            setPadding(padL, padT, padR, padB)
            setOnClickListener { advanceSlide() }
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val badge = TextView(context).apply {
            text = "X2D II · 4:3"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.14f
            setTextColor(0xFFF47B20.toInt())
            setPadding(0, 0, 0, dp(3f))
        }
        val title = TextView(context).apply {
            text = tr("Khung hình 4:3 kinh điển — giàu chiều sâu và chất liệu")
            textSize = 19.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12f))
        }
        col.addView(badge, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        col.addView(title, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val cardH = (resources.displayMetrics.heightPixels * 0.54f).toInt().coerceIn(dp(155f), dp(235f))

        fun wrapPhoto(resId: Int, marginEndDp: Float): View {
            val frame = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dpf(16f)
                    setColor(0xFF141418.toInt())
                    setStroke(dp(1f).coerceAtLeast(1), 0x33FFFFFF)
                }
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                elevation = dpf(8f)
            }
            val iv = ImageView(context).apply {
                setImageResource(resId)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }
            frame.addView(iv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
            frame.layoutParams = LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, cardH).apply {
                marginEnd = dp(marginEndDp)
            }
            return frame
        }

        row.addView(wrapPhoto(R.drawable.tour_x2d_1, 14f))
        row.addView(wrapPhoto(R.drawable.tour_x2d_2, 0f))
        col.addView(row, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        root.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addView(
            buildTapHint(),
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        )
        return root
    }

    // ------------------------------------------------------------------ Slide 2: 5 Chế độ chụp

    private fun buildModesSlide(): View {
        val root = FrameLayout(context).apply {
            setPadding(padL, padT, padR, padB)
            setOnClickListener { advanceSlide() }
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val title = TextView(context).apply {
            text = tr("5 chế độ chụp cho mọi tình huống")
            textSize = 20.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12f))
        }
        col.addView(title, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        data class ModeItem(val tag: String, val accent: Int, val name: String, val desc: String)
        val items = listOf(
            ModeItem("FAST", 0xFFFFB020.toInt(), tr("Chụp nhanh"), tr("Bấm là chụp tức thì, gần như không độ trễ để bắt trọn khoảnh khắc chuyển động.")),
            ModeItem("NORMAL", 0xFFE8E8EE.toInt(), tr("Chế độ thường"), tr("Cân bằng tốc độ và chất lượng nhờ LUNA.4I, tối ưu ánh sáng và màu sắc hằng ngày.")),
            ModeItem("HQ", 0xFFF47B20.toInt(), tr("Chế độ HQ"), tr("Ghép đa khung thông minh giúp khử nhiễu sạch và giữ chi tiết sắc nét hơn.")),
            ModeItem("HQ RAW", 0xFFE82828.toInt(), tr("HQ RAW"), tr("Xử lý từ dữ liệu thô cảm biến, bảo toàn dải tương phản rộng và chiều sâu màu tối đa.")),
            ModeItem("UP", 0xFF4CC9F0.toInt(), tr("Chế độ UP"), tr("Tăng cường độ phân giải và chi tiết siêu mịn, rõ nét từng đường vân nhỏ."))
        )

        fun buildCard(m: ModeItem): View {
            val box = LinearLayout(context).apply {
                tag = "noel_snow_cap_card"
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dpf(16f)
                    setColor(0xFF15151A.toInt())
                    setStroke(dp(1f).coerceAtLeast(1), 0x2EFFFFFF)
                }
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            }
            val headRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val pill = TextView(context).apply {
                text = m.tag
                textSize = 10f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(m.accent)
                background = GradientDrawable().apply {
                    cornerRadius = dpf(7f)
                    setColor((0x26 shl 24) or (m.accent and 0x00FFFFFF))
                    setStroke(dp(1f).coerceAtLeast(1), (0x80 shl 24) or (m.accent and 0x00FFFFFF))
                }
                setPadding(dp(7f), dp(2.5f), dp(7f), dp(2.5f))
            }
            val nameTv = TextView(context).apply {
                text = m.name
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                setPadding(dp(8f), 0, 0, 0)
            }
            headRow.addView(pill)
            headRow.addView(nameTv)
            box.addView(headRow)

            val descTv = TextView(context).apply {
                text = m.desc
                textSize = 11.5f
                setTextColor(0xFFB4B4BE.toInt())
                setLineSpacing(dpf(2f), 1f)
                setPadding(0, dp(6f), 0, 0)
            }
            box.addView(descTv)
            return box
        }

        val gridWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val row1 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (i in 0..2) {
            row1.addView(
                buildCard(items[i]),
                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i < 2) marginEnd = dp(10f)
                }
            )
        }
        gridWrap.addView(row1, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f)
        })

        val row2 = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val row2W = (resources.displayMetrics.widthPixels * 0.62f).toInt().coerceAtLeast(dp(360f))
        for (i in 3..4) {
            row2.addView(
                buildCard(items[i]),
                LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    if (i == 3) marginEnd = dp(10f)
                }
            )
        }
        gridWrap.addView(row2, LinearLayout.LayoutParams(row2W, LayoutParams.WRAP_CONTENT))

        val maxGridW = min(dp(720f), (resources.displayMetrics.widthPixels * 0.90f).toInt())
        col.addView(gridWrap, LinearLayout.LayoutParams(maxGridW, LayoutParams.WRAP_CONTENT))

        root.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.CENTER))
        root.addView(
            buildTapHint(),
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END)
        )
        return root
    }

    // ------------------------------------------------------------------ Slide 4: Màn hình đen lời chúc kết thúc

    private fun buildClosingSlide(): View {
        val root = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            setPadding(padL, padT, padR, padB)
            setOnClickListener { IntroSfx.hapticTick(context); finishTour() }
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val line1 = TextView(context).apply {
            text = tr("Trải nghiệm thêm nhiều tính năng nữa ở trong ứng dụng.")
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(10f))
        }
        val line2 = TextView(context).apply {
            val raw = tr("Chúc bạn có một trải nghiệm sử dụng tuyệt vời.")
            val sp = SpannableString(raw)
            if (raw.isNotEmpty()) {
                sp.setSpan(ForegroundColorSpan(0xFFE82828.toInt()), raw.length - 1, raw.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            text = sp
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFC4C4CE.toInt())
            gravity = Gravity.CENTER
        }
        col.addView(line1, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        col.addView(line2, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        root.addView(col, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return root
    }

    // ------------------------------------------------------------------ Slide 3: LUNA. 4I + 3 ảnh chồng vuốt lên

    companion object {
        /**
         * Dựng slide LUNA. 4I (Xử lý hình ảnh cùng các bộ lọc màu AI + 3 ảnh chồng vuốt lên)
         * để đặt ngay sau slide "Đáng chú ý" của LUNA AI trong IntroHighlightsView.
         * Trả về cặp (view, stopHintAction).
         */
        fun createLuna4iAiSlide(
            context: Context,
            onContinue: () -> Unit,
            onBack: (() -> Unit)? = null
        ): Pair<View, () -> Unit> {
            val resources = context.resources
            val dn = resources.displayMetrics.density
            fun dp(v: Float) = (v * dn).toInt()
            fun dpf(v: Float) = v * dn
            val padL = dp(28f)
            val padR = dp(28f)
            val padT = dp(16f)
            val padB = dp(16f)
            var swipeHintView: SwipeUpHintView? = null
        val root = FrameLayout(context).apply {
            setPadding(padL, padT, padR, padB)
            clipChildren = false
            clipToPadding = false
        }

        val mainRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        // --- CỘT TRÁI: Tiêu đề LUNA. 4I + ghi chú nhỏ + nút Tiếp tục
        val leftCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(8f), 0, dp(16f), 0)
        }

        val lunaTitle = TextView(context).apply {
            val txt = "LUNA. 4I"
            val sp = SpannableString(txt)
            sp.setSpan(ForegroundColorSpan(0xFFE82828.toInt()), 4, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text = sp
            textSize = 32f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setTextColor(Color.WHITE)
            letterSpacing = 0.04f
        }
        val lunaSub = TextView(context).apply {
            text = tr("Xử lý hình ảnh cùng với các bộ lọc màu AI")
            textSize = 14f
            setTextColor(0xFFB8B8C4.toInt())
            setLineSpacing(dpf(3f), 1f)
            setPadding(0, dp(6f), 0, dp(16f))
        }
        leftCol.addView(lunaTitle)
        leftCol.addView(lunaSub)

        // Danh sách 3 bộ lọc màu AI (tự sáng theo ảnh đang ở trên cùng)
        val filterNames = arrayOf("Hassle Cinema", "Real Color", "Vibrant")
        val filterDescs = arrayOf(
            tr("Đậm đà, sâu lắng, chất điện ảnh bụi bặm"),
            tr("Màu sắc chân thực sát với mắt nhìn thực tế"),
            tr("Rực rỡ hài hòa tùy biến theo môi trường")
        )
        val filterPills = ArrayList<TextView>()
        val pillContainer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        // Vòng đỏ trượt mượt giữa các bộ lọc màu AI (Hassle Cinema <-> Real Color <-> Vibrant)
        val slidingRedPill = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dpf(11f)
                setColor(0x38E82828)
                setStroke(dp(1.3f).coerceAtLeast(1), 0xFFE82828.toInt())
            }
        }
        pillContainer.addView(slidingRedPill, FrameLayout.LayoutParams(dp(86f), dp(26f), Gravity.START or Gravity.CENTER_VERTICAL))

        val pillRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (i in filterNames.indices) {
            val tv = TextView(context).apply {
                text = filterNames[i]
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                background = GradientDrawable().apply {
                    cornerRadius = dpf(11f)
                    setColor(0x14FFFFFF)
                    setStroke(dp(1f).coerceAtLeast(1), 0x22FFFFFF)
                }
                setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
            }
            filterPills.add(tv)
            pillRow.addView(tv, LinearLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                if (i < 2) marginEnd = dp(6f)
            })
        }
        pillContainer.addView(pillRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        leftCol.addView(pillContainer, LinearLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        val activeDescTv = TextView(context).apply {
            text = filterDescs[0]
            textSize = 12f
            setTextColor(0xFF8E8E98.toInt())
            setPadding(0, dp(8f), 0, dp(18f))
        }
        leftCol.addView(activeDescTv)

        val nextBtn = TextView(context).apply {
            tag = "noel_snow_cap_btn"
            text = tr("Tiếp tục ›")
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dpf(20f)
                setColor(0xFFE82828.toInt())
            }
            setPadding(dp(20f), dp(9f), dp(20f), dp(9f))
            setOnClickListener { onContinue() }
        }
        leftCol.addView(nextBtn, LinearLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        mainRow.addView(leftCol, LinearLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT, 0.43f))

        // --- CỘT PHẢI: Nhãn bộ lọc góc trên-trái bên ngoài ảnh + 3 ảnh chồng lên nhau + mũi tên & ngón tay vuốt lên
        val rightWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }

        val deckCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

        // Góc trên cùng bên ngoài bên trái của ảnh: ghi rõ tên bộ lọc màu AI đang xem
        val topLabelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            setPadding(dp(4f), 0, 0, dp(8f))
        }
        val activeFilterBadge = TextView(context).apply {
            text = filterNames[0]
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(0x38E82828)
                setStroke(dp(1f).coerceAtLeast(1), 0xFFE82828.toInt())
            }
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
        }
        val counterTv = TextView(context).apply {
            text = "1 / 3"
            textSize = 12f
            setTextColor(0x99FFFFFF.toInt())
            setPadding(dp(10f), 0, 0, 0)
        }
        topLabelRow.addView(activeFilterBadge)
        topLabelRow.addView(counterTv)

        val cardW = (resources.displayMetrics.heightPixels * 0.64f).toInt().coerceIn(dp(200f), dp(276f))
        val cardH = (cardW * 0.88f).toInt()
        deckCol.addView(topLabelRow, LinearLayout.LayoutParams(cardW + dp(30f), FrameLayout.LayoutParams.WRAP_CONTENT))

        // Stack 3 ảnh chồng rõ rệt có thể vuốt lên trên (hoặc chạm) để đổi ảnh
        val stackHost = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val resOrder = intArrayOf(
            R.drawable.tour_ai_cinema,
            R.drawable.tour_ai_real,
            R.drawable.tour_ai_vibrant
        )
        val cards = ArrayList<View>()
        val orderIndices = mutableListOf(0, 1, 2) // index 0 = mặt trên cùng

        for (i in 0..2) {
            val frame = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dpf(16f)
                    setColor(0xFF1A1A20.toInt())
                    setStroke(dp(1.2f).coerceAtLeast(1), 0x55FFFFFF)
                }
                outlineProvider = ViewOutlineProvider.BACKGROUND
                clipToOutline = true
                elevation = dpf(10f)
            }
            val iv = ImageView(context).apply {
                setImageResource(resOrder[i])
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            frame.addView(iv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            cards.add(frame)
            stackHost.addView(frame, FrameLayout.LayoutParams(cardW, cardH, Gravity.BOTTOM or Gravity.START))
        }

        var pillAnim: android.animation.ValueAnimator? = null
        var activePillIdx = 0
        fun moveSlidingPill(targetIdx: Int, animate: Boolean) {
            activePillIdx = targetIdx
            val target = filterPills[targetIdx]
            val applyPos = {
                val toX = target.left.toFloat()
                val toW = target.width
                val toH = target.height
                if (toW > 0 && toH > 0) {
                    val lp = slidingRedPill.layoutParams
                    if (!animate) {
                        slidingRedPill.translationX = toX
                        if (lp.width != toW || lp.height != toH) {
                            lp.width = toW
                            lp.height = toH
                            slidingRedPill.layoutParams = lp
                        }
                    } else {
                        pillAnim?.cancel()
                        val fromX = slidingRedPill.translationX
                        val fromW = slidingRedPill.width.takeIf { it > 0 } ?: toW
                        lp.height = toH
                        pillAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                            duration = 320L
                            interpolator = DecelerateInterpolator(2.2f)
                            addUpdateListener { a ->
                                val k = a.animatedValue as Float
                                slidingRedPill.translationX = fromX + (toX - fromX) * k
                                val wNow = (fromW + (toW - fromW) * k).toInt()
                                if (lp.width != wNow) {
                                    lp.width = wNow
                                    slidingRedPill.layoutParams = lp
                                }
                            }
                            start()
                        }
                    }
                }
            }
            if (target.width > 0) applyPos() else target.post { applyPos() }
        }
        // Căn lại khung đỏ ngay khi pillRow hoàn tất layout lần đầu (khi slide mới hiện lên từ View.GONE) để chữ Hassle Cinema không bị lệch/chật
        pillRow.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (pillAnim?.isRunning != true) {
                val t = filterPills[activePillIdx]
                if (t.width > 0 && t.height > 0) {
                    val lp = slidingRedPill.layoutParams
                    slidingRedPill.translationX = t.left.toFloat()
                    if (lp.width != t.width || lp.height != t.height) {
                        lp.width = t.width
                        lp.height = t.height
                        slidingRedPill.layoutParams = lp
                    }
                }
            }
        }

        fun updateFilterLabels(topFilterIdx: Int, animateLabel: Boolean) {
            counterTv.text = "${topFilterIdx + 1} / 3"
            for (i in filterPills.indices) {
                val active = i == topFilterIdx
                filterPills[i].setTextColor(if (active) Color.WHITE else 0xFF8E8E98.toInt())
                filterPills[i].background = GradientDrawable().apply {
                    cornerRadius = dpf(11f)
                    setColor(if (active) Color.TRANSPARENT else 0x14FFFFFF)
                    setStroke(dp(1f).coerceAtLeast(1), if (active) Color.TRANSPARENT else 0x22FFFFFF)
                }
            }
            moveSlidingPill(topFilterIdx, animateLabel)
            if (animateLabel) {
                activeFilterBadge.animate().cancel()
                activeDescTv.animate().cancel()
                activeFilterBadge.animate().alpha(0f).translationY(-dpf(5f)).setDuration(105L).withEndAction {
                    activeFilterBadge.text = filterNames[topFilterIdx]
                    activeFilterBadge.translationY = dpf(6f)
                    activeFilterBadge.animate().alpha(1f).translationY(0f).setDuration(200L).setInterpolator(DecelerateInterpolator(2.0f)).start()
                }.start()
                activeDescTv.animate().alpha(0f).setDuration(105L).withEndAction {
                    activeDescTv.text = filterDescs[topFilterIdx]
                    activeDescTv.animate().alpha(1f).setDuration(200L).start()
                }.start()
            } else {
                activeFilterBadge.text = filterNames[topFilterIdx]
                activeDescTv.text = filterDescs[topFilterIdx]
            }
        }

        fun layoutStack(animated: Boolean) {
            // Vẽ theo thứ tự Z: back (pos 2) -> mid (pos 1) -> front (pos 0)
            for (slot in 2 downTo 0) {
                val cardIdx = orderIndices[slot]
                val v = cards[cardIdx]
                v.bringToFront()
                val tx = dpf(slot * 16f)
                val ty = -dpf(slot * 14f)
                val sc = 1f - slot * 0.065f
                val rot = slot * 3.0f
                val al = 1f - slot * 0.22f
                v.elevation = dpf((3 - slot) * 4f)
                if (animated) {
                    v.animate()
                        .translationX(tx)
                        .translationY(ty)
                        .scaleX(sc)
                        .scaleY(sc)
                        .rotation(rot)
                        .alpha(al)
                        .setDuration(320L)
                        .setInterpolator(DecelerateInterpolator(2.0f))
                        .start()
                } else {
                    v.translationX = tx
                    v.translationY = ty
                    v.scaleX = sc
                    v.scaleY = sc
                    v.rotation = rot
                    v.alpha = al
                }
            }
            updateFilterLabels(orderIndices[0], animated)
        }

        var deckBusy = false
        fun cycleTopCardUp() {
            if (deckBusy) return
            deckBusy = true
            root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            IntroSfx.playCardSwipe(orderIndices[1])
            IntroSfx.hapticTick(context)
            val topIdx = orderIndices[0]
            val topView = cards[topIdx]
            topView.animate()
                .translationY(-cardH * 0.85f)
                .rotation(-6f)
                .alpha(0f)
                .scaleX(0.90f)
                .scaleY(0.90f)
                .setDuration(230L)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .withEndAction {
                    orderIndices.removeAt(0)
                    orderIndices.add(topIdx)
                    // Đưa thẻ vừa vuốt lên ra vị trí sau cùng rồi xếp lại mượt
                    topView.translationY = -dpf(42f)
                    topView.translationX = dpf(42f)
                    topView.rotation = 8f
                    topView.alpha = 0f
                    layoutStack(animated = true)
                    root.postDelayed({ deckBusy = false }, 220L)
                }
                .start()
        }

        var downY = 0f
        var downX = 0f
        var dragging = false
        var swipeTicked = false
        stackHost.setOnTouchListener { _, ev ->
            if (deckBusy) return@setOnTouchListener true
            val topView = cards[orderIndices[0]]
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    downX = ev.rawX
                    dragging = true
                    swipeTicked = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragging) {
                        val dy = (ev.rawY - downY).coerceAtMost(dpf(18f))
                        if (dy < -dpf(42f) && !swipeTicked) {
                            swipeTicked = true
                            IntroSfx.hapticTick(context)
                        }
                        topView.translationY = dy
                        topView.rotation = (dy / cardH) * 8f
                        topView.alpha = (1f - (-dy / (cardH * 1.15f)).coerceIn(0f, 0.65f))
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        dragging = false
                        val dy = ev.rawY - downY
                        val dx = abs(ev.rawX - downX)
                        if (dy < -dpf(42f) || (abs(dy) < dpf(14f) && dx < dpf(14f))) {
                            cycleTopCardUp()
                        } else {
                            topView.animate()
                                .translationY(0f)
                                .rotation(0f)
                                .alpha(1f)
                                .setDuration(200L)
                                .setInterpolator(OvershootInterpolator(1.1f))
                                .start()
                        }
                    }
                    true
                }
                else -> false
            }
        }

        layoutStack(animated = false)
        deckCol.addView(stackHost, LinearLayout.LayoutParams(cardW + dp(36f), cardH + dp(32f)))
        rightWrap.addView(deckCol, LinearLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        // Mũi tên + ngón tay vuốt lên trên có animation liên tục bên cạnh chồng ảnh
        val hint = SwipeUpHintView(context)
        swipeHintView = hint
        rightWrap.addView(
            hint,
            LinearLayout.LayoutParams(dp(44f), dp(116f)).apply {
                marginStart = dp(10f)
            }
        )

        mainRow.addView(rightWrap, LinearLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT, 0.57f))
        root.addView(mainRow, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (onBack != null) {
            val backBtn = TextView(context).apply {
                text = "‹  " + tr("Quay lại")
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(0xFFD0D5DF.toInt())
                setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
                background = GradientDrawable().apply {
                    cornerRadius = dpf(18f)
                    setColor(0xFF171920.toInt())
                    setStroke(dp(1f).coerceAtLeast(1), 0x26FFFFFF)
                }
                setOnClickListener { onBack() }
            }
            root.addView(backBtn, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        }
        return root to { swipeHintView?.stop() }
        }
    }


    // ------------------------------------------------------------------ Biểu tượng mũi tên & ngón tay vuốt lên

    private class SwipeUpHintView(ctx: Context) : View(ctx) {
        private val dn = resources.displayMetrics.density
        private fun dpf(v: Float) = v * dn
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val path = Path()
        private var running = true
        private val startMs = SystemClock.uptimeMillis()

        fun stop() {
            running = false
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cycle = ((SystemClock.uptimeMillis() - startMs) % 1500L) / 1500f
            // Chuyển động vuốt mượt lên trên rồi mờ dần
            val move = 1f - (1f - cycle.coerceIn(0f, 0.78f) / 0.78f).pow(2.2f)
            val alphaEnv = when {
                cycle < 0.14f -> cycle / 0.14f
                cycle > 0.74f -> ((1f - cycle) / 0.26f).coerceIn(0f, 1f)
                else -> 1f
            }

            // Hai mũi tên chevron hướng lên (mờ nối tiếp)
            p.style = Paint.Style.STROKE
            p.strokeCap = Paint.Cap.ROUND
            p.strokeJoin = Paint.Join.ROUND
            p.strokeWidth = dpf(2.2f)
            for (k in 0..1) {
                val yChev = h * (0.28f - k * 0.11f) - move * dpf(10f)
                val a = (alphaEnv * (if (k == 0) 210 else 120)).toInt().coerceIn(0, 255)
                p.color = (a shl 24) or 0xFFFFFF
                path.reset()
                path.moveTo(cx - dpf(7f), yChev + dpf(5f))
                path.lineTo(cx, yChev - dpf(2f))
                path.lineTo(cx + dpf(7f), yChev + dpf(5f))
                c.drawPath(path, p)
            }

            // Đường vệt trượt mờ dọc
            val trackTop = h * 0.36f
            val trackBot = h * 0.78f
            val fingerY = trackBot - move * (trackBot - trackTop)
            p.strokeWidth = dpf(2f)
            p.color = ((alphaEnv * 90).toInt().coerceIn(0, 255) shl 24) or 0xFF5A48
            c.drawLine(cx, fingerY, cx, min(trackBot, fingerY + dpf(24f)), p)

            // Đầu ngón trỏ phát sáng nhẹ trượt lên trên
            val dotA = (alphaEnv * 245).toInt().coerceIn(0, 255)
            p.style = Paint.Style.FILL
            p.color = ((dotA / 3) shl 24) or 0xFFE82828.toInt().and(0x00FFFFFF)
            c.drawCircle(cx, fingerY, dpf(11f), p)
            p.color = (dotA shl 24) or 0xFFFFFF
            c.drawCircle(cx, fingerY, dpf(5.2f), p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = dpf(1.6f)
            p.color = (dotA shl 24) or 0xE82828
            c.drawCircle(cx, fingerY, dpf(7.5f), p)

            if (running && isShown) postInvalidateOnAnimation()
        }
    }
}
