package com.xpanmode.app

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.max

/**
 * Màn "Có gì mới" (Hassle Kam. 8.0 Noel Edition): thiết kế toàn màn hình đồng bộ phong cách Yume. Launch Intro,
 * hiển thị ở bước cuối sau khi chọn chế độ chụp và có thể mở lại bất cứ lúc nào trong Cài đặt.
 */
object WhatsNew {
    const val VERSION = "8.0 Noel Edition"

    private fun items(): List<Pair<String, String>> = listOf(
        tr("Phiên bản Giáng Sinh 8.0 Noel Edition") to tr("Màn khởi động Noel mới kèm logo Yume. phát sáng đỏ, tuyết rơi tương tác nghiêng máy và 5 khung ảnh Giáng Sinh."),
        tr("LUNA.4I AI HDR tích hợp mọi chế độ") to tr("Ghép đa phơi sáng AI HDR luôn hoạt động trên cả XPAN & X2D II: giữ rõ bóng đèn gắt và nét chữ trên nền trắng, giảm tối bóng lan xung quanh cho ảnh sáng trong tự nhiên."),
        tr("Chùm tia khẩu quang học 60 FPS") to tr("4 nấc khẩu f/1.48–f/4 trên X2D II & XPAN, pop-up cam đàn hồi, AI PeakLightNet v3.3 chống nhấp nháy và PSF nhiễu xạ tự nhiên."),
        tr("LUNA.FR Bố cục & Gợi ý màu AI") to tr("Nhận diện cảnh ngang/dọc, hướng dẫn xoay góc chụp, gợi ý màu Vivo Zeiss trong trẻo cho chân dung và nút tích ✓ xác nhận."),
        tr("LUNA Zoom SR & Khử nhiễu vùng tối AI") to tr("Siêu phân giải khử vỡ hạt offline khi zoom số ≥ 1.45× và khử nhiễu chọn lọc chỉ trên vùng tối, giữ nguyên chi tiết vùng sáng."),
        tr("X2D II khung 16:9 & Thân máy Xanh rêu") to tr("Thêm tỷ lệ điện ảnh 16:9, bảng màu thân máy Xanh rêu, nút nguồn phát sóng tín hiệu và căn chuẩn tâm logo khởi động."),
        tr("Độ phân giải cao 100MP nội suy trở lại") to tr("Khôi phục chế độ chụp độ phân giải cao 100MP nội suy trên X2D II khung 4:3, giữ trọn chi tiết sắc nét khi phóng lớn."),
        tr("Thước thủy bình phần cứng siêu ổn định") to tr("Khôi phục thước cân bằng XPAN, chuyển sang gia tốc kế phần cứng kèm tự phục hồi cảm biến, không còn bị đứng ở XPAN & X2D II."),
        tr("Tối ưu chuyên sâu Camera2 OPPO & Samsung") to tr("Hồ sơ OemCameraProfile riêng lọc ID khóa, chống treo khi mở phiên & chụp trên ColorOS/OneUI, giữ nguyên luồng gốc Xiaomi/Vivo."),
        tr("Cộng đồng & Trải nghiệm hoàn thiện") to tr("Tích hợp mục Cộng đồng trong Cài đặt, làm mới Tour tính năng & Có gì mới phong cách Yume. cùng trọn bộ 12 ngôn ngữ."),
    )

    /** Dựng giao diện toàn màn hình phong cách Yume. Launch Intro để dùng chung cho cả Onboarding và Cài đặt. */
    fun buildView(ctx: Context, primaryLabel: String, onDone: () -> Unit): View {
        val dn = ctx.resources.displayMetrics.density
        fun dp(v: Float) = (v * dn).toInt()
        fun dpf(v: Float) = v * dn

        val root = object : FrameLayout(ctx) {
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private var glowShader: RadialGradient? = null
            private var lastW = 0
            private var lastH = 0

            override fun onDraw(c: Canvas) {
                super.onDraw(c)
                if (width <= 0 || height <= 0) return
                if (glowShader == null || width != lastW || height != lastH) {
                    lastW = width
                    lastH = height
                    glowShader = RadialGradient(
                        width * 0.22f, height * 0.08f, max(width, height) * 0.72f,
                        intArrayOf(0x36E52822, 0x1AF47B20, 0x00000000),
                        floatArrayOf(0f, 0.42f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                bgPaint.shader = glowShader
                c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
            }
        }.apply {
            setBackgroundColor(Color.BLACK)
            setWillNotDraw(false)
            isClickable = true
            isFocusable = true
        }

        val shell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(28f), dp(18f), dp(28f), dp(16f))
        }
        shell.setOnApplyWindowInsetsListener { v, insets ->
            val cut = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            val padL = max(dp(28f), (cut?.safeInsetLeft ?: 0) + dp(18f))
            val padR = max(dp(28f), (cut?.safeInsetRight ?: 0) + dp(18f))
            val padT = max(dp(18f), (cut?.safeInsetTop ?: 0) + dp(12f))
            val padB = max(dp(16f), (cut?.safeInsetBottom ?: 0) + dp(10f))
            v.setPadding(padL, padT, padR, padB)
            insets
        }

        // Hàng tiêu đề trên cùng: huy hiệu phiên bản + tiêu đề lớn bên trái, nút hành động đỏ bên phải
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12f))
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val eyebrow = TextView(ctx).apply {
            text = "HASSLE KAM. $VERSION"
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.16f
            setTextColor(0xFFFF5A3C.toInt())
        }
        val titleTv = TextView(ctx).apply {
            text = tr("Có gì mới")
            textSize = 23f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(2f), 0, 0)
        }
        titleCol.addView(eyebrow)
        titleCol.addView(titleTv)
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val actionBtn = TextView(ctx).apply {
            text = primaryLabel
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpf(22f)
                setColor(0xFFE52822.toInt())
            }
            setPadding(dp(22f), dp(10f), dp(22f), dp(10f))
            elevation = dpf(6f)
            setOnClickListener {
                it.isEnabled = false
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                IntroSfx.hapticConfirm(ctx)
                onDone()
            }
        }
        header.addView(actionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        shell.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // Lưới 2 cột các thẻ thay đổi (cuộn mượt)
        val grid = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2f), 0, dp(6f))
        }
        val all = items()
        val rowViews = ArrayList<View>()
        var idx = 0
        while (idx < all.size) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (col in 0..1) {
                val itemIdx = idx + col
                if (itemIdx < all.size) {
                    val (t, d) = all[itemIdx]
                    val card = LinearLayout(ctx).apply {
                        tag = "noel_snow_cap_card"
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.TOP
                        background = GradientDrawable().apply {
                            cornerRadius = dpf(14f)
                            setColor(0xFF111116.toInt())
                            setStroke(dp(1f).coerceAtLeast(1), 0x24FFFFFF)
                        }
                        setPadding(dp(13f), dp(11f), dp(13f), dp(11f))
                    }
                    val numBadge = TextView(ctx).apply {
                        text = String.format(java.util.Locale.US, "%02d", itemIdx + 1)
                        textSize = 10.5f
                        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        setTextColor(0xFFFF6E3A.toInt())
                        gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            cornerRadius = dpf(8f)
                            setColor(0x26E52822)
                            setStroke(dp(0.8f).coerceAtLeast(1), 0x55FF5A3C)
                        }
                    }
                    card.addView(numBadge, LinearLayout.LayoutParams(dp(26f), dp(22f)).apply {
                        marginEnd = dp(10f)
                        topMargin = dp(1f)
                    })

                    val textCol = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    val tvT = TextView(ctx).apply {
                        text = t
                        textSize = 13.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(Color.WHITE)
                    }
                    val tvD = TextView(ctx).apply {
                        text = d
                        textSize = 11.8f
                        setTextColor(0xFFA6A6B2.toInt())
                        setLineSpacing(dpf(1.5f), 1f)
                        setPadding(0, dp(2f), 0, 0)
                    }
                    textCol.addView(tvT)
                    textCol.addView(tvD)
                    card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                    row.addView(card, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (col == 0) marginEnd = dp(9f)
                    })
                } else {
                    row.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
                }
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(9f)
            })
            rowViews.add(row)
            idx += 2
        }

        val sv = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(grid, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        shell.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(shell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Hiệu ứng hiện lần lượt từng hàng thẻ mượt mà kiểu Yume.
        rowViews.forEachIndexed { i, rv ->
            rv.alpha = 0f
            rv.translationY = dpf(14f)
            rv.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(90L + i * 45L)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }

        return root
    }

    /** Mở pop-up "Có gì mới" toàn màn hình từ Cài đặt (có animation đóng/mở sống động). */
    fun show(act: Activity) {
        val dn = act.resources.displayMetrics.density
        var closing = false
        lateinit var dismissAnim: () -> Unit
        val dlg = object : Dialog(act, android.R.style.Theme_Black_NoTitleBar_Fullscreen) {
            override fun onBackPressed() { dismissAnim() }
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val content = buildView(act, tr("Xong")) { dismissAnim() }
        dismissAnim = {
            if (!closing) {
                closing = true
                content.animate()
                    .alpha(0f)
                    .scaleX(0.95f)
                    .scaleY(0.95f)
                    .translationY(18f * dn)
                    .setDuration(190L)
                    .setInterpolator(AccelerateInterpolator(1.5f))
                    .withEndAction { try { dlg.dismiss() } catch (_: Throwable) {} }
                    .start()
            }
        }

        content.alpha = 0f
        content.scaleX = 0.96f
        content.scaleY = 0.96f
        content.translationY = 18f * dn
        dlg.setContentView(content)
        dlg.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (Build.VERSION.SDK_INT >= 28) {
                attributes = attributes.also {
                    it.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
        }
        dlg.show()
        content.requestApplyInsets()
        content.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(280L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
    }
}
