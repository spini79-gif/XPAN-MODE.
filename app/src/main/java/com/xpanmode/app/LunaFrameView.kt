package com.xpanmode.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.transition.ChangeBounds
import android.transition.TransitionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Lớp giao diện phủ **LUNA. FRAME** thiết kế riêng cho từng giao diện (XPAN View to, XPAN Cổ điển, X2D II):
 * - Đồng nhất thương hiệu **LUNA. 4I** trên mọi giao diện.
 * - XPAN View to: thanh LUNA. 4I nằm trên nền đen phía trên khung ngắm; chip bộ lọc & nút Tái cấu trúc
 *   tách hẳn viền trắng, nút Tái cấu trúc căn cân đối theo cột icon album.
 * - XPAN Cổ điển: chip bộ lọc gọn hơn, nâng khỏi viền trắng; thanh LUNA. 4I hạ gọn dưới viền trắng trên.
 * - X2D II: thanh LUNA. 4I nhỏ gọn cùng hàng với chỉ báo ánh sáng & pin, tự động căn giữa + animation kéo dài/ngắn mượt mà;
 *   chip bộ lọc dựng dọc mép trái; nút Tái cấu trúc gộp gọn đặt cao phía trên số `[ảnh]` và né thanh thủy bình dọc.
 */
class LunaFrameView(ctx: Context) : FrameLayout(ctx) {

    enum class Phase { HIDDEN, IDLE, SCANNING, ORIENTING, GUIDING, LOCKED }
    enum class UiStyle { XPAN_FULL, XPAN_CLASSIC, X2D }

    var phase: Phase = Phase.HIDDEN
        private set

    var uiStyle: UiStyle = UiStyle.XPAN_CLASSIC
        private set

    /** Khoảng nền đen phía trên khung ngắm (chỉ > 0 ở XPAN View to để đặt thanh LUNA. 4I lên trên viền đen). */
    var vfTopInset: Float = 0f
        set(v) {
            if (abs(field - v) > 0.5f) {
                field = v
                applyStyleLayout(animate = false)
                invalidate()
            }
        }

    /** Khoảng nền đen phía dưới khung ngắm (chỉ > 0 ở XPAN View to để đặt nút LUNA.FR & Tái cấu trúc xuống dưới viền trắng). */
    var vfBottomInset: Float = 0f
        set(v) {
            if (abs(field - v) > 0.5f) {
                field = v
                applyStyleLayout(animate = false)
                invalidate()
            }
        }

    /** Khoảng cách từ mép phải khung ngắm tới tâm cột icon Album (dùng căn cân đối nút Tái cấu trúc ở XPAN View to). */
    var albumCenterFromRight: Float = 0f
        set(v) {
            if (abs(field - v) > 0.5f) {
                field = v
                if (uiStyle == UiStyle.XPAN_FULL) applyStyleLayout(animate = false)
            }
        }

    var onStartScan: (() -> Unit)? = null
    var onCancelScan: (() -> Unit)? = null
    var onKeepOrientation: (() -> Unit)? = null
    var onReframe: (() -> Unit)? = null
    var onResetToIdle: (() -> Unit)? = null
    var onLocked: ((LunaFrameProposal) -> Unit)? = null
    var onApplyFilter: ((String) -> Unit)? = null
    var onRevertFilter: (() -> Unit)? = null

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn

    var cornerR = 10f * dn
    /** X2D II 16:9: giới hạn hiệu ứng sắc màu phân tích AI & tâm dẫn hướng gói gọn đúng khung 16:9. */
    var letterbox169: Boolean = false
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }
    private var proposal: LunaFrameProposal? = null
    private var dotDx = 0f
    private var dotDy = 0f
    private var alignHoldMs = 0L
    private var lastTickMs = 0L
    private var lockProgress = 0f
    private var glowPhase = 0f
    private var scanStartMs = 0L
    private var filterApplied = false
    private var x2dLightBadgeW = 92f * dn

    private var glowAnim: ValueAnimator? = null
    private var lockAnim: ValueAnimator? = null

    private val clipPath = Path()
    private val clipRect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // --- Thành phần UI con ---
    private val idleTriggerPill: LinearLayout
    private val idleTv: TextView
    private val topPill: LinearLayout
    private val topBadgeTv: TextView
    private val topMsgTv: TextView
    private val scanStatusPill: LinearLayout
    private val scanStatusTv: TextView
    private val cancelBtn: TextView
    private val keepOrientCenterBtn: TextView
    private var isAlreadyOptimal = false
    private val filterSuggestPill: LinearLayout
    private val filterSuggestIcon: TextView
    private val filterSuggestTv: TextView
    private val filterConfirmIcon: TextView
    private val reframeGroup: LinearLayout
    private val reframeResetBtn: TextView
    private val reframeBtn: LinearLayout
    private val refIcon: TextView
    private val refTv: TextView
    private var isResettingToIdle = false
    private val modernEase = PathInterpolator(0.22f, 1f, 0.36f, 1f)
    private val poseHintPill: LinearLayout
    private val poseIconTv: TextView
    private val poseMsgTv: TextView
    private var liveRollDeg = 0f
    private var livePitchDeg = 0f
    private var livePortraitHold = false
    private var orientTargetPortrait = false
    private var orientAnimPhase = 0f
    private var initPitchDeg = 0f
    private var poseAlignedHapticDone = false

    private val miniCard: FrameLayout
    private val miniImage: ImageView
    private val miniZoomTv: TextView
    private val srcRect = Rect()
    private val dstRect = Rect()
    private var miniBmp: Bitmap? = null

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        visibility = GONE
        isClickable = false
        isFocusable = false

        // 1. Pill kích hoạt nhanh ở trạng thái IDLE
        idleTriggerPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(0xC2121318.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x88F47B20.toInt())
            }
            setPadding(dp(10f), dp(4.5f), dp(10f), dp(4.5f))
            elevation = dpf(4f)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onStartScan?.invoke()
            }
        }
        val starTv = TextView(ctx).apply {
            text = "✦"
            textSize = 11f
            setTextColor(0xFFF47B20.toInt())
            setPadding(0, 0, dp(4f), 0)
        }
        idleTv = TextView(ctx).apply {
            text = "LUNA.FR"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(Color.WHITE)
        }
        idleTriggerPill.addView(starTv)
        idleTriggerPill.addView(idleTv)
        addView(idleTriggerPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        // 2. Pill hướng dẫn / nhận xét AI (thương hiệu LUNA. 4I)
        topPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(15f)
                setColor(0xC4101116.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x38FFFFFF)
            }
            setPadding(dp(10f), dp(4.5f), dp(11f), dp(4.5f))
            visibility = GONE
        }
        topBadgeTv = TextView(ctx).apply {
            text = "LUNA.FR"
            textSize = 9.2f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFF47B20.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dpf(5f)
                setColor(0x2CF47B20)
            }
            setPadding(dp(5f), dp(1.5f), dp(5f), dp(1.5f))
            visibility = GONE
        }
        topMsgTv = TextView(ctx).apply {
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
        }
        topPill.addView(topBadgeTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(6f)
        })
        topPill.addView(topMsgTv)
        addView(topPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        // 3. Pill trạng thái khi đang quét
        scanStatusPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(0xCC121318.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x44FFFFFF)
            }
            setPadding(dp(12f), dp(6f), dp(10f), dp(6f))
            visibility = GONE
        }
        val scanIcon = TextView(ctx).apply {
            text = "✦"
            textSize = 12f
            setTextColor(0xFF7CC4FF.toInt())
            setPadding(0, 0, dp(5f), 0)
        }
        scanStatusTv = TextView(ctx).apply {
            text = tr("Giữ thiết bị ổn định...")
            textSize = 11.2f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.WHITE)
        }
        val scanClose = TextView(ctx).apply {
            text = "✕"
            textSize = 11.5f
            setTextColor(0xFFB8B8C4.toInt())
            setPadding(dp(9f), dp(2f), dp(3f), dp(2f))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (phase == Phase.ORIENTING) onKeepOrientation?.invoke() else onCancelScan?.invoke()
            }
        }
        scanStatusPill.addView(scanIcon)
        scanStatusPill.addView(scanStatusTv)
        scanStatusPill.addView(scanClose)
        addView(scanStatusPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(22f)
        })

        // 4. Nút hủy tròn khi đang căn chỉnh
        cancelBtn = TextView(ctx).apply {
            text = "✕"
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xB414151A.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x44FFFFFF)
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onCancelScan?.invoke()
            }
            visibility = GONE
        }
        addView(cancelBtn, LayoutParams(dp(30f), dp(30f), Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = dp(22f)
            marginEnd = dp(24f)
        })

        // 4b. Nút bấm ngay dưới biểu tượng xoay máy để giữ chụp dọc / chụp ngang và phân tích AI ngay
        keepOrientCenterBtn = TextView(ctx).apply {
            text = tr("Chụp ảnh, tôi muốn chụp ảnh dọc")
            textSize = 11.2f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(0xD416181F.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0xCCF47B20.toInt())
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onKeepOrientation?.invoke()
            }
            visibility = GONE
        }
        addView(keepOrientCenterBtn, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // 5. Chip gợi ý/đã áp dụng bộ lọc màu (nằm ngang ở XPAN, dựng dọc mép trái ở X2D)
        filterSuggestPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(0xCC14151A.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x88F47B20.toInt())
            }
            setPadding(dp(10f), dp(5f), dp(11f), dp(5f))
            visibility = GONE
            setOnClickListener {
                val p = proposal ?: return@setOnClickListener
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (filterApplied) {
                    filterApplied = false
                    onRevertFilter?.invoke()
                } else {
                    filterApplied = true
                    onApplyFilter?.invoke(p.suggestedFilterName)
                }
                refreshFilterChipStyle()
            }
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                applyX2dVerticalFilterPosition()
            }
        }
        filterSuggestIcon = TextView(ctx).apply {
            text = "✦"
            textSize = 11f
            setTextColor(0xFFF47B20.toInt())
            setPadding(0, 0, dp(4f), 0)
        }
        filterSuggestTv = TextView(ctx).apply {
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        filterConfirmIcon = TextView(ctx).apply {
            text = "✓"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFF47B20.toInt())
            }
        }
        filterSuggestPill.addView(filterSuggestIcon)
        filterSuggestPill.addView(filterSuggestTv)
        filterSuggestPill.addView(filterConfirmIcon, LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
            marginStart = dp(6f)
        })
        addView(filterSuggestPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))

        // 6. Cụm nút [ ✕ ] + [ ⊞ Tái cấu trúc ] (căn riêng cho từng giao diện)
        reframeGroup = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = GONE
        }
        reframeResetBtn = TextView(ctx).apply {
            text = "✕"
            textSize = 10.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xE8FFFFFF.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC14151A.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x5CFFFFFF)
            }
            elevation = dpf(3f)
            setOnClickListener {
                if (isResettingToIdle) return@setOnClickListener
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                animateResetToIdle()
            }
        }
        reframeBtn = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(0xCC14151A.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x66FFFFFF)
            }
            setPadding(dp(10f), dp(5f), dp(11f), dp(5f))
            elevation = dpf(4f)
            setOnClickListener {
                if (isResettingToIdle) return@setOnClickListener
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onReframe?.invoke()
            }
        }
        refIcon = TextView(ctx).apply {
            text = "⊞"
            textSize = 12f
            setTextColor(0xFFF47B20.toInt())
            setPadding(0, 0, dp(4.5f), 0)
        }
        refTv = TextView(ctx).apply {
            text = tr("Tái cấu trúc")
            textSize = 10.8f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        reframeBtn.addView(refIcon)
        reframeBtn.addView(refTv)
        reframeGroup.addView(reframeResetBtn, LinearLayout.LayoutParams(dp(26f), dp(26f)).apply {
            marginEnd = dp(6f)
        })
        reframeGroup.addView(reframeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(reframeGroup, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))

        // 7. Thẻ xem trước mini vùng bố cục đề xuất
        miniCard = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dpf(10f)
                setColor(Color.BLACK)
                setStroke(dp(1.5f).coerceAtLeast(2), 0xCCF47B20.toInt())
            }
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
            clipToOutline = true
            elevation = dpf(6f)
            visibility = GONE
        }
        miniImage = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        miniZoomTv = TextView(ctx).apply {
            textSize = 9.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dpf(6f)
                setColor(0xB8000000.toInt())
            }
            setPadding(dp(5f), dp(1.5f), dp(5f), dp(1.5f))
        }
        miniCard.addView(miniImage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        miniCard.addView(miniZoomTv, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(4f)
            bottomMargin = dp(4f)
        })
        addView(miniCard, LayoutParams(dp(96f), dp(62f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(22f)
        })

        // 8. Thanh chỉ báo góc nghiêng (thẳng / nghiêng sáng tạo) & cao độ máy (nâng cao / hạ thấp)
        poseHintPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(14f)
                setColor(0xC814161D.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x88F47B20.toInt())
            }
            setPadding(dp(8.5f), dp(3.5f), dp(9.5f), dp(3.5f))
            visibility = GONE
        }
        poseIconTv = TextView(ctx).apply {
            text = "↻"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFF47B20.toInt())
            setPadding(0, 0, dp(4f), 0)
        }
        poseMsgTv = TextView(ctx).apply {
            textSize = 9.8f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        poseHintPill.addView(poseIconTv)
        poseHintPill.addView(poseMsgTv)
        addView(poseHintPill, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        applyStyleLayout(animate = false)
    }

    fun setUiStyle(style: UiStyle) {
        if (uiStyle != style) {
            uiStyle = style
            applyStyleLayout(animate = false)
            invalidate()
        }
    }

    /** Đặt lại hoàn toàn vị trí & biến đổi của mọi chỉ báo khi người dùng đổi giao diện (X2D ↔ XPAN View to ↔ XPAN Cổ điển). */
    fun resetLayoutForStyle() {
        applyStyleLayout(animate = false)
        requestLayout()
        (parent as? View)?.requestLayout()
        invalidate()
    }

    /** Cập nhật bề rộng badge ánh sáng trên X2D để tự động cân giữa thanh LUNA. 4I giữa chỉ báo ánh sáng và pin với hiệu ứng mượt. */
    fun updateX2dLightEdge(badgeWidthPx: Float) {
        if (abs(x2dLightBadgeW - badgeWidthPx) < 1.5f) return
        x2dLightBadgeW = badgeWidthPx
        if (uiStyle == UiStyle.X2D && width > 0) {
            updateX2dTopBarBalance(animate = true)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            applyStyleLayout(animate = false)
        }
    }

    private fun applyStyleLayout(animate: Boolean) {
        // Xóa sạch mọi dịch chuyển/xoay/phóng còn sót từ giao diện trước (đặc biệt khi chuyển X2D ↔ XPAN)
        for (child in arrayOf<View>(idleTriggerPill, topPill, poseHintPill, filterSuggestPill, reframeGroup, reframeResetBtn, reframeBtn, cancelBtn, scanStatusPill, miniCard)) {
            child.animate().cancel()
            child.translationX = 0f
            child.translationY = 0f
            child.rotation = 0f
            child.scaleX = 1f
            child.scaleY = 1f
            child.alpha = 1f
        }
        when (uiStyle) {
            UiStyle.XPAN_FULL -> {
                // Thanh thông báo topPill giữ ở nền đen trên; còn nút LUNA.FR & cụm [✕ | Tái cấu trúc]
                // chuyển xuống nền đen phía DƯỚI viền trắng góc phải để dễ bấm và không bao giờ đè lên album ảnh.
                val barTop = max(dp(4f), ((vfTopInset - dp(26f)) * 0.5f).toInt())
                val botBarInset = vfBottomInset.toInt().coerceAtLeast(0)
                val botBarMargin = max(dp(4f), ((vfBottomInset - dp(28f)) * 0.5f).toInt())
                val botEndMargin = dp(8f)
                (idleTriggerPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    topMargin = 0
                    bottomMargin = botBarMargin
                    marginStart = 0
                    marginEnd = botEndMargin
                }
                idleTriggerPill.translationX = 0f
                (topPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = barTop
                    marginStart = dp(12f); marginEnd = dp(12f)
                }
                topPill.translationX = 0f
                topBadgeTv.textSize = 9.2f
                topMsgTv.textSize = 11f
                topMsgTv.maxWidth = dp(340f)
                topPill.setPadding(dp(10f), dp(4.5f), dp(11f), dp(4.5f))

                // Chip bộ lọc tách hẳn khỏi viền trắng dưới-trái bên trong khung ngắm
                filterSuggestPill.rotation = 0f
                filterSuggestPill.translationX = 0f
                filterSuggestPill.translationY = 0f
                filterSuggestTv.textSize = 10.4f
                filterSuggestIcon.textSize = 10.8f
                filterSuggestPill.setPadding(dp(10f), dp(4f), dp(5f), dp(4f))
                (filterConfirmIcon.layoutParams as LinearLayout.LayoutParams).apply { width = dp(19f); height = dp(19f); marginStart = dp(6f) }
                filterConfirmIcon.textSize = 10.5f
                (filterSuggestPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    bottomMargin = botBarInset + dp(20f)
                    marginStart = dp(22f)
                    marginEnd = 0
                }

                // Cụm [✕ | Tái cấu trúc] đặt trùng chính xác vị trí nút LUNA.FR ở nền đen dưới viền trắng góc phải
                refTv.text = tr("Tái cấu trúc")
                refTv.textSize = 10.4f
                refIcon.textSize = 11.4f
                reframeBtn.setPadding(dp(10f), dp(4.5f), dp(10.5f), dp(4.5f))
                (reframeResetBtn.layoutParams as LinearLayout.LayoutParams).apply {
                    width = dp(26f); height = dp(26f); marginEnd = dp(6f)
                }
                reframeResetBtn.textSize = 10.2f
                (reframeGroup.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = botBarMargin
                    marginEnd = botEndMargin
                }
                (cancelBtn.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = botBarMargin
                    marginEnd = botEndMargin
                }
                (scanStatusPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = botBarInset + dp(20f)
                }
                (miniCard.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = botBarInset + dp(20f)
                }
                (poseHintPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = vfTopInset.toInt() + dp(22f)
                    marginStart = dp(18f); marginEnd = dp(18f)
                }
                poseIconTv.textSize = 10.5f
                poseMsgTv.textSize = 10.0f
                poseMsgTv.maxWidth = dp(310f)
                poseHintPill.setPadding(dp(9f), dp(3.5f), dp(10f), dp(3.5f))
            }

            UiStyle.XPAN_CLASSIC -> {
                // Chỉ báo LUNA. 4I dời lên trên chút nhưng vẫn nằm dưới viền trắng trên
                (idleTriggerPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(18f)
                    marginStart = 0; marginEnd = 0
                }
                idleTriggerPill.translationX = 0f
                (topPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(15f)
                    marginStart = dp(20f); marginEnd = dp(20f)
                }
                topPill.translationX = 0f
                topBadgeTv.textSize = 9.0f
                topMsgTv.textSize = 10.6f
                topMsgTv.maxWidth = dp(320f)
                topPill.setPadding(dp(9f), dp(4f), dp(10f), dp(4f))

                // Chip bộ lọc nhỏ gọn hơn và nâng khỏi viền trắng dưới-trái
                filterSuggestPill.rotation = 0f
                filterSuggestPill.translationX = 0f
                filterSuggestPill.translationY = 0f
                filterSuggestTv.textSize = 9.6f
                filterSuggestIcon.textSize = 10f
                filterSuggestPill.setPadding(dp(8.5f), dp(3.5f), dp(4.5f), dp(3.5f))
                (filterConfirmIcon.layoutParams as LinearLayout.LayoutParams).apply { width = dp(17f); height = dp(17f); marginStart = dp(5f) }
                filterConfirmIcon.textSize = 9.5f
                (filterSuggestPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.START
                    bottomMargin = dp(26f)
                    marginStart = dp(34f)
                    marginEnd = 0
                }

                // Nút Tái cấu trúc nâng khỏi viền trắng dưới-phải
                refTv.text = tr("Tái cấu trúc")
                refTv.textSize = 10f
                refIcon.textSize = 11f
                reframeBtn.setPadding(dp(9f), dp(4f), dp(10f), dp(4f))
                (reframeResetBtn.layoutParams as LinearLayout.LayoutParams).apply {
                    width = dp(25f); height = dp(25f); marginEnd = dp(6f)
                }
                reframeResetBtn.textSize = 10.0f
                (reframeGroup.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = dp(24f)
                    marginEnd = dp(28f)
                }
                (cancelBtn.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = dp(24f)
                    marginEnd = dp(28f)
                }
                (scanStatusPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(24f)
                }
                (miniCard.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(24f)
                }
                (poseHintPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(43f)
                    marginStart = dp(24f); marginEnd = dp(24f)
                }
                poseIconTv.textSize = 9.2f
                poseMsgTv.textSize = 8.9f
                poseMsgTv.maxWidth = dp(280f)
                poseHintPill.setPadding(dp(7.5f), dp(2.5f), dp(8.5f), dp(2.5f))
            }

            UiStyle.X2D -> {
                // Nút kích hoạt LUNA. 4I đặt cùng vị trí với nút Tái cấu trúc ở góc dưới-phải (trên [số ảnh], né thanh thủy bình)
                (idleTriggerPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    topMargin = 0
                    bottomMargin = dp(38f)
                    marginStart = 0
                    marginEnd = dp(14f)
                }
                (topPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(13f)
                    marginStart = 0; marginEnd = 0
                }
                topBadgeTv.textSize = 8.2f
                topMsgTv.textSize = 9.4f
                topPill.setPadding(dp(7f), dp(3f), dp(8f), dp(3f))

                // Chỉ báo bộ lọc màu dựng DỌC ở mép trái (tránh đè P -0.2 f/2.0 1/52 ở cạnh dưới)
                filterSuggestTv.textSize = 9.2f
                filterSuggestIcon.textSize = 9.5f
                filterSuggestPill.setPadding(dp(7.5f), dp(3f), dp(4f), dp(3f))
                (filterConfirmIcon.layoutParams as LinearLayout.LayoutParams).apply { width = dp(16f); height = dp(16f); marginStart = dp(5f) }
                filterConfirmIcon.textSize = 9.2f
                (filterSuggestPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    bottomMargin = 0
                    marginStart = 0
                    marginEnd = 0
                }
                filterSuggestPill.rotation = -90f
                applyX2dVerticalFilterPosition()

                // Nút Tái cấu trúc gộp gọn với biểu tượng LUNA. 4I, đặt cao phía trên số [12329] và né thanh thủy bình dọc bên phải
                refTv.text = tr("Tái cấu trúc")
                refTv.textSize = 9.2f
                refIcon.textSize = 10.2f
                reframeBtn.setPadding(dp(7.5f), dp(3.5f), dp(8.5f), dp(3.5f))
                (reframeResetBtn.layoutParams as LinearLayout.LayoutParams).apply {
                    width = dp(22f); height = dp(22f); marginEnd = dp(5f)
                }
                reframeResetBtn.textSize = 9.0f
                (reframeGroup.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = dp(38f)
                    marginEnd = dp(14f)
                }
                (cancelBtn.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    bottomMargin = dp(38f)
                    marginEnd = dp(14f)
                }
                (scanStatusPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(58f)
                }
                (miniCard.layoutParams as LayoutParams).apply {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(58f)
                }
                (poseHintPill.layoutParams as LayoutParams).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    topMargin = dp(37f)
                    marginStart = dp(46f); marginEnd = dp(56f)
                }
                poseIconTv.textSize = 9.2f
                poseMsgTv.textSize = 8.9f
                poseMsgTv.maxWidth = dp(230f)
                poseHintPill.setPadding(dp(7.5f), dp(2.8f), dp(8.5f), dp(2.8f))
                updateX2dTopBarBalance(animate)
            }
        }
        // Ép cập nhật LayoutParams cho từng view con; nếu đang chạy trong onLayout() của cha thì post lại để chắc chắn đo & đặt lại vị trí
        for (child in arrayOf<View>(idleTriggerPill, topPill, poseHintPill, filterSuggestPill, reframeGroup, cancelBtn, scanStatusPill, miniCard)) {
            child.layoutParams = child.layoutParams
        }
        if (isInLayout) {
            post {
                if (uiStyle == UiStyle.X2D) {
                    applyX2dVerticalFilterPosition()
                    updateX2dTopBarBalance(animate = false)
                }
                requestLayout()
                (parent as? View)?.requestLayout()
                invalidate()
            }
        } else {
            requestLayout()
        }
    }

    /** Đặt chip bộ lọc dựng dọc -90° bám sát gọn mép trái khung ngắm X2D. */
    private fun applyX2dVerticalFilterPosition() {
        if (uiStyle != UiStyle.X2D) return
        val w = filterSuggestPill.width
        val h = filterSuggestPill.height
        if (w <= 0 || h <= 0) return
        filterSuggestPill.pivotX = w * 0.5f
        filterSuggestPill.pivotY = h * 0.5f
        // Sau khi xoay -90°, cạnh trái thực nằm tại (w - h)/2 -> kéo sang trái để mép chip cách viền trái đúng 10dp
        filterSuggestPill.translationX = dp(10f) - (w - h) * 0.5f
        filterSuggestPill.translationY = -dp(4f).toFloat()
    }

    /** Tự động cân bằng vị trí & độ rộng mượt mà của thanh LUNA. 4I giữa chỉ báo ánh sáng (trái) và pin (phải) trên X2D II. */
    private fun updateX2dTopBarBalance(animate: Boolean) {
        if (uiStyle != UiStyle.X2D || width <= 0) return
        val pad = dpf(14f)
        val leftBound = pad + x2dLightBadgeW + dpf(6f)
        val rightBound = width - pad - dpf(28f) - dpf(6f)
        val availW = (rightBound - leftBound).coerceAtLeast(dpf(68f))
        val targetCenterX = (leftBound + rightBound) * 0.5f
        val targetTx = targetCenterX - width * 0.5f

        val badgeReserve = if (topBadgeTv.visibility == VISIBLE) dp(56f) else dp(18f)
        topMsgTv.maxWidth = (availW - badgeReserve).toInt().coerceAtLeast(dp(44f))

        if (animate && isAttachedToWindow) {
            try {
                TransitionManager.beginDelayedTransition(
                    this,
                    ChangeBounds().setDuration(240L).setInterpolator(DecelerateInterpolator(1.8f))
                )
            } catch (_: Throwable) {}
            topPill.animate().translationX(targetTx).setDuration(240L)
                .setInterpolator(DecelerateInterpolator(1.8f)).start()
            idleTriggerPill.translationX = 0f
        } else {
            topPill.translationX = targetTx
            idleTriggerPill.translationX = 0f
        }
    }

    private fun refreshFilterChipStyle() {
        val p = proposal ?: return
        if (filterApplied) {
            filterSuggestIcon.text = "✦"
            filterSuggestIcon.setTextColor(Color.WHITE)
            filterSuggestTv.text = "${p.envLabel} · ${p.suggestedFilterName}"
            filterSuggestPill.background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(0xD8F47B20.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x88FFFFFF.toInt())
            }
            filterConfirmIcon.text = "✓"
            filterConfirmIcon.setTextColor(0xFF0E1A14.toInt())
            filterConfirmIcon.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF34D399.toInt())
            }
        } else {
            filterSuggestIcon.text = "✦"
            filterSuggestIcon.setTextColor(0xFFF47B20.toInt())
            filterSuggestTv.text = "${p.envLabel} · ${p.suggestedFilterName}"
            filterSuggestPill.background = GradientDrawable().apply {
                cornerRadius = dpf(16f)
                setColor(0xCC14151A.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x88F47B20.toInt())
            }
            filterConfirmIcon.text = "✓"
            filterConfirmIcon.setTextColor(Color.WHITE)
            filterConfirmIcon.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFFF47B20.toInt())
            }
        }
        filterSuggestPill.post { applyX2dVerticalFilterPosition() }
    }

    fun showIdle() {
        stopAnimations()
        phase = Phase.IDLE
        proposal = null
        filterApplied = false
        visibility = VISIBLE
        idleTriggerPill.visibility = VISIBLE
        idleTriggerPill.alpha = 0f
        idleTriggerPill.animate().alpha(1f).setDuration(220L).start()
        topPill.visibility = GONE
        scanStatusPill.visibility = GONE
        cancelBtn.visibility = GONE
        filterSuggestPill.visibility = GONE
        isResettingToIdle = false
        reframeGroup.visibility = GONE
        miniCard.visibility = GONE
        poseHintPill.visibility = GONE
        keepOrientCenterBtn.visibility = GONE
        isAlreadyOptimal = false
        if (uiStyle == UiStyle.X2D) updateX2dTopBarBalance(animate = true)
        invalidate()
    }

    private fun releaseMiniBmp() {
        miniImage.setImageDrawable(null)
        val old = miniBmp
        miniBmp = null
        if (old != null && !old.isRecycled) {
            try { old.recycle() } catch (_: Throwable) {}
        }
    }

    fun hideAll() {
        isResettingToIdle = false
        stopAnimations()
        reframeGroup.visibility = GONE
        phase = Phase.HIDDEN
        proposal = null
        filterApplied = false
        releaseMiniBmp()
        poseHintPill.visibility = GONE
        keepOrientCenterBtn.visibility = GONE
        isAlreadyOptimal = false
        visibility = GONE
        invalidate()
    }

    fun startScanning() {
        stopAnimations()
        phase = Phase.SCANNING
        proposal = null
        filterApplied = false
        visibility = VISIBLE
        idleTriggerPill.visibility = GONE
        topPill.visibility = GONE
        cancelBtn.visibility = GONE
        filterSuggestPill.visibility = GONE
        isResettingToIdle = false
        reframeGroup.visibility = GONE
        miniCard.visibility = GONE
        poseHintPill.visibility = GONE
        keepOrientCenterBtn.visibility = GONE
        isAlreadyOptimal = false
        scanStatusTv.text = tr("Giữ thiết bị ổn định...")
        scanStatusPill.visibility = VISIBLE
        scanStatusPill.alpha = 0f
        scanStatusPill.animate().alpha(1f).setDuration(200L).start()

        scanStartMs = android.os.SystemClock.uptimeMillis()
        glowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 4200L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                glowPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Cập nhật thông báo trạng thái khi AI chủ động mở rộng góc / lùi 1× để đọc thêm chi tiết. */
    fun updateScanStatus(msg: String) {
        if (phase != Phase.SCANNING) startScanning()
        scanStatusTv.text = msg
        scanStatusPill.visibility = VISIBLE
    }

    /** Bước 1 trên X2D II: Gợi ý xoay dọc / xoay ngang máy trước khi phân tích bố cục & màu sắc. */
    fun startOrienting(targetPortrait: Boolean, reason: String) {
        stopAnimations()
        phase = Phase.ORIENTING
        orientTargetPortrait = targetPortrait
        orientAnimPhase = 0f
        proposal = null
        visibility = VISIBLE

        isAlreadyOptimal = false
        keepOrientCenterBtn.visibility = GONE
        idleTriggerPill.visibility = GONE
        scanStatusPill.visibility = GONE
        filterSuggestPill.visibility = GONE
        isResettingToIdle = false
        reframeGroup.visibility = GONE
        miniCard.visibility = GONE

        topBadgeTv.text = "LUNA.FR"
        topBadgeTv.visibility = VISIBLE
        topMsgTv.text = if (targetPortrait) tr("Xoay dọc máy để chụp đẹp hơn") else tr("Xoay ngang máy để chụp rộng hơn")
        topPill.visibility = VISIBLE
        if (uiStyle == UiStyle.X2D) updateX2dTopBarBalance(animate = true)

        poseIconTv.text = if (targetPortrait) "↻" else "↺"
        poseIconTv.setTextColor(0xFFF47B20.toInt())
        poseMsgTv.text = reason
        (poseHintPill.background as? GradientDrawable)?.setStroke(dp(1f).coerceAtLeast(1), 0xBBF47B20.toInt())
        poseHintPill.visibility = VISIBLE
        poseHintPill.alpha = 0f
        poseHintPill.animate().alpha(1f).setDuration(220L).start()

        isAlreadyOptimal = false
        keepOrientCenterBtn.text = if (!targetPortrait) {
            tr("Chụp ảnh, tôi muốn chụp ảnh dọc")
        } else {
            tr("Chụp ảnh, tôi muốn chụp ảnh ngang")
        }
        keepOrientCenterBtn.translationY = vfTopInset * 0.5f + dpf(58f)
        keepOrientCenterBtn.visibility = VISIBLE
        keepOrientCenterBtn.alpha = 0f
        keepOrientCenterBtn.animate().alpha(1f).setDuration(240L).start()

        cancelBtn.text = "✕"
        cancelBtn.visibility = VISIBLE

        glowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1600L
            repeatCount = ValueAnimator.INFINITE
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                orientAnimPhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    fun startGuiding(prop: LunaFrameProposal, targetDisplayZoom: String, initDxNorm: Float, initDyNorm: Float, rollDeg: Float = 0f, pitchDeg: Float = 0f, isPortraitHold: Boolean = false) {
        stopAnimations()
        phase = Phase.GUIDING
        proposal = prop
        filterApplied = false
        alignHoldMs = 0L
        lastTickMs = System.currentTimeMillis()
        lockProgress = 0f
        dotDx = initDxNorm.coerceIn(-1f, 1f)
        dotDy = initDyNorm.coerceIn(-1f, 1f)

        idleTriggerPill.visibility = GONE
        scanStatusPill.visibility = GONE
        filterSuggestPill.visibility = GONE
        isResettingToIdle = false
        reframeGroup.visibility = GONE
        topBadgeTv.visibility = GONE
        topMsgTv.text = tr("Di chuyển điện thoại đến vị trí đề xuất")
        topPill.visibility = VISIBLE
        cancelBtn.text = "×"
        cancelBtn.visibility = VISIBLE
        if (uiStyle == UiStyle.X2D) updateX2dTopBarBalance(animate = true)

        val vfH = max(1, (height - vfTopInset - vfBottomInset).toInt())
        val lp = miniCard.layoutParams as LayoutParams
        val maxH = max(dp(42f), (vfH * 0.28f).toInt())
        val cardH = min(dp(60f), maxH)
        val cardW = (cardH * 1.48f).toInt()
        lp.width = cardW
        lp.height = cardH
        miniCard.layoutParams = lp
        miniZoomTv.text = targetDisplayZoom
        miniCard.visibility = VISIBLE
        miniCard.alpha = 0f
        miniCard.scaleX = 0.88f
        miniCard.scaleY = 0.88f
        miniCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2f)).start()

        liveRollDeg = rollDeg
        livePitchDeg = pitchDeg
        livePortraitHold = isPortraitHold
        initPitchDeg = pitchDeg
        poseAlignedHapticDone = false
        refreshPoseHintPill()

        invalidate()
    }

    /** Cập nhật góc nghiêng (roll) và cao độ (pitch) trực tiếp từ cảm biến trọng lực để dẫn hướng góc máy theo thời gian thực. */
    fun updatePose(rollDeg: Float, pitchDeg: Float, isPortraitHold: Boolean = false) {
        liveRollDeg = rollDeg
        livePitchDeg = pitchDeg
        livePortraitHold = isPortraitHold
        if (phase != Phase.GUIDING && phase != Phase.LOCKED) return
        val prop = proposal ?: return
        if (prop.rollMode == LunaFrameEngine.ROLL_OK && prop.elevMode == LunaFrameEngine.ELEV_OK) return
        refreshPoseHintPill()
        invalidate()
    }

    private fun refreshPoseHintPill() {
        val prop = proposal
        if (prop == null || (prop.rollMode == LunaFrameEngine.ROLL_OK && prop.elevMode == LunaFrameEngine.ELEV_OK)) {
            poseHintPill.visibility = GONE
            return
        }
        val rollNeeded = prop.rollMode != LunaFrameEngine.ROLL_OK
        val elevNeeded = prop.elevMode != LunaFrameEngine.ELEV_OK

        val rollOk = when (prop.rollMode) {
            LunaFrameEngine.ROLL_FIX_LEVEL -> abs(liveRollDeg) <= 2.2f
            LunaFrameEngine.ROLL_CREATIVE_RIGHT, LunaFrameEngine.ROLL_CREATIVE_LEFT -> abs(liveRollDeg - prop.targetRollDeg) <= 3.0f
            else -> true
        }
        val elevOk = when (prop.elevMode) {
            LunaFrameEngine.ELEV_LOWER -> livePitchDeg >= 10f || (livePitchDeg - initPitchDeg) >= 9f
            LunaFrameEngine.ELEV_RAISE -> livePitchDeg <= -18f || (initPitchDeg - livePitchDeg) >= 9f
            LunaFrameEngine.ELEV_EYE_LEVEL -> abs(livePitchDeg) <= 6.5f
            else -> true
        }
        val allOk = rollOk && elevOk

        val parts = ArrayList<String>(2)
        if (rollNeeded && !rollOk) {
            when (prop.rollMode) {
                LunaFrameEngine.ROLL_FIX_LEVEL -> {
                    val deg = abs(liveRollDeg).toInt().coerceAtLeast(2)
                    parts.add(if (liveRollDeg > 0f) tr("Xoay phải {0}° cho thẳng", deg) else tr("Xoay trái {0}° cho thẳng", deg))
                }
                LunaFrameEngine.ROLL_CREATIVE_RIGHT -> parts.add(tr("Nghiêng +{0}° góc nghệ thuật", abs(prop.targetRollDeg).toInt()))
                LunaFrameEngine.ROLL_CREATIVE_LEFT -> parts.add(tr("Nghiêng -{0}° góc nghệ thuật", abs(prop.targetRollDeg).toInt()))
            }
        }
        if (elevNeeded && !elevOk) {
            when (prop.elevMode) {
                LunaFrameEngine.ELEV_LOWER -> parts.add(tr("Hạ thấp máy, hướng lên nhẹ"))
                LunaFrameEngine.ELEV_RAISE -> parts.add(tr("Nâng cao máy, góc 45°"))
                LunaFrameEngine.ELEV_EYE_LEVEL -> parts.add(tr("Giữ máy ngang tầm mắt"))
            }
        }

        val bg = poseHintPill.background as? GradientDrawable
        if (allOk) {
            if (!poseAlignedHapticDone) {
                poseAlignedHapticDone = true
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            poseIconTv.text = "✓"
            val isCreative = prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_RIGHT || prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_LEFT
            poseIconTv.setTextColor(if (isCreative) 0xFFF47B20.toInt() else 0xFF34D399.toInt())
            poseMsgTv.text = if (isCreative) tr("Góc nghiêng nghệ thuật chuẩn") else tr("Góc máy chuẩn")
            bg?.setStroke(dp(1f).coerceAtLeast(1), if (isCreative) 0xCCF47B20.toInt() else 0xBB34D399.toInt())
        } else {
            poseAlignedHapticDone = false
            poseIconTv.text = when {
                rollNeeded && !rollOk && prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_RIGHT -> "↻"
                rollNeeded && !rollOk && prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_LEFT -> "↺"
                rollNeeded && !rollOk -> if (liveRollDeg > 0f) "↻" else "↺"
                prop.elevMode == LunaFrameEngine.ELEV_LOWER -> "↓"
                prop.elevMode == LunaFrameEngine.ELEV_RAISE -> "↑"
                else -> "↔"
            }
            poseIconTv.setTextColor(0xFFF47B20.toInt())
            poseMsgTv.text = parts.joinToString(" · ")
            bg?.setStroke(dp(1f).coerceAtLeast(1), 0x88F47B20.toInt())
        }
        if (poseHintPill.visibility != VISIBLE) {
            poseHintPill.visibility = VISIBLE
            poseHintPill.alpha = 0f
            poseHintPill.animate().alpha(1f).setDuration(220L).start()
        }
    }

    fun updateMiniPreview(previewBmp: Bitmap?, liveCx: Float, liveCy: Float) {
        if (phase != Phase.GUIDING || previewBmp == null || previewBmp.isRecycled) return
        val prop = proposal ?: return
        val sw = previewBmp.width
        val sh = previewBmp.height
        if (sw < 16 || sh < 16) return

        val cw = (sw * prop.cropScale).toInt().coerceIn(16, sw)
        val ch = (sh * prop.cropScale).toInt().coerceIn(16, sh)
        val cx = (liveCx.coerceIn(0.05f, 0.95f) * sw).toInt().coerceIn(cw / 2, sw - cw / 2)
        val cy = (liveCy.coerceIn(0.05f, 0.95f) * sh).toInt().coerceIn(ch / 2, sh - ch / 2)
        srcRect.set(cx - cw / 2, cy - ch / 2, cx + cw / 2, cy + ch / 2)

        val outW = 192
        val outH = max(72, (192f * ch / cw.coerceAtLeast(1)).toInt())
        try {
            val cur = miniBmp
            val target = if (cur == null || cur.isRecycled || cur.width != outW || cur.height != outH) {
                val fresh = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                miniImage.setImageBitmap(fresh)
                miniBmp = fresh
                if (cur != null && !cur.isRecycled) {
                    try { cur.recycle() } catch (_: Throwable) {}
                }
                fresh
            } else cur
            val canvas = Canvas(target)
            dstRect.set(0, 0, outW, outH)
            canvas.drawBitmap(previewBmp, srcRect, dstRect, null)
            miniImage.invalidate()
        } catch (_: Throwable) {}
    }

    fun updateGyroOffset(dxNorm: Float, dyNorm: Float) {
        if (phase != Phase.GUIDING) return
        dotDx = dotDx * 0.55f + dxNorm.coerceIn(-1f, 1f) * 0.45f
        dotDy = dotDy * 0.55f + dyNorm.coerceIn(-1f, 1f) * 0.45f

        val now = System.currentTimeMillis()
        val dt = (now - lastTickMs).coerceIn(0L, 120L)
        lastTickMs = now

        val dist = hypot(dotDx, dotDy)
        if (dist < 0.17f) {
            alignHoldMs += dt
            if (alignHoldMs >= 210L) {
                triggerLock()
            }
        } else {
            alignHoldMs = 0L
        }
        invalidate()
    }

    private fun triggerLock() {
        val prop = proposal ?: return
        phase = Phase.LOCKED
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        cancelBtn.visibility = GONE
        miniCard.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(200L)
            .withEndAction { miniCard.visibility = GONE }.start()

        // Đồng nhất thương hiệu LUNA. 4I trên mọi giao diện
        topBadgeTv.text = "LUNA.FR"
        topBadgeTv.visibility = VISIBLE
        topMsgTv.text = prop.caption
        if (uiStyle == UiStyle.X2D) updateX2dTopBarBalance(animate = true)

        filterApplied = false
        refreshFilterChipStyle()
        filterSuggestPill.visibility = VISIBLE
        filterSuggestPill.alpha = 0f
        filterSuggestPill.animate().alpha(1f).setDuration(260L).start()

        showReframeCluster()

        lockAnim?.cancel()
        lockAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650L
            interpolator = DecelerateInterpolator(2.0f)
            addUpdateListener {
                lockProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        onLocked?.invoke(prop)
    }

    /** Hiển thị thông báo bố cục hiện tại đã chuẩn, không cần di chuyển hay zoom thêm. */
    fun showAlreadyOptimal(prop: LunaFrameProposal) {
        stopAnimations()
        phase = Phase.LOCKED
        proposal = prop
        isAlreadyOptimal = true
        filterApplied = false
        lockProgress = 0f
        visibility = VISIBLE
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)

        idleTriggerPill.visibility = GONE
        scanStatusPill.visibility = GONE
        cancelBtn.visibility = GONE
        keepOrientCenterBtn.visibility = GONE
        poseHintPill.visibility = GONE
        miniCard.visibility = GONE

        topBadgeTv.text = "LUNA.FR"
        topBadgeTv.visibility = VISIBLE
        topMsgTv.text = tr("Bố cục hiện tại đã chuẩn")
        topPill.visibility = VISIBLE
        if (uiStyle == UiStyle.X2D) updateX2dTopBarBalance(animate = true)

        refreshFilterChipStyle()
        filterSuggestPill.visibility = VISIBLE
        filterSuggestPill.alpha = 0f
        filterSuggestPill.animate().alpha(1f).setDuration(260L).start()

        showReframeCluster()

        lockAnim?.cancel()
        lockAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 650L
            interpolator = DecelerateInterpolator(2.0f)
            addUpdateListener {
                lockProgress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    private fun restoreReframeButtonLook() {
        refIcon.animate().cancel()
        refTv.animate().cancel()
        reframeBtn.animate().cancel()
        reframeResetBtn.animate().cancel()
        reframeGroup.animate().cancel()
        refIcon.text = "⊞"
        refIcon.alpha = 1f
        refIcon.setPadding(0, 0, dp(4.5f), 0)
        refTv.text = tr("Tái cấu trúc")
        refTv.alpha = 1f
        refTv.letterSpacing = 0f
        when (uiStyle) {
            UiStyle.X2D -> {
                refTv.textSize = 9.2f
                refIcon.textSize = 10.2f
                reframeBtn.setPadding(dp(7.5f), dp(3.5f), dp(8.5f), dp(3.5f))
            }
            UiStyle.XPAN_CLASSIC -> {
                refTv.textSize = 10f
                refIcon.textSize = 11f
                reframeBtn.setPadding(dp(9f), dp(4f), dp(10f), dp(4f))
            }
            UiStyle.XPAN_FULL -> {
                refTv.textSize = 10.4f
                refIcon.textSize = 11.4f
                reframeBtn.setPadding(dp(10f), dp(4.5f), dp(10.5f), dp(4.5f))
            }
        }
        (reframeBtn.background as? GradientDrawable)?.apply {
            setColor(0xCC14151A.toInt())
            setStroke(dp(1f).coerceAtLeast(1), 0x66FFFFFF)
        }
        reframeBtn.alpha = 1f
        reframeBtn.scaleX = 1f
        reframeBtn.scaleY = 1f
        reframeBtn.translationX = 0f
        reframeResetBtn.visibility = VISIBLE
        reframeResetBtn.alpha = 1f
        reframeResetBtn.scaleX = 1f
        reframeResetBtn.scaleY = 1f
        reframeResetBtn.translationX = 0f
        reframeResetBtn.rotation = 0f
        reframeGroup.alpha = 1f
        reframeGroup.scaleX = 1f
        reframeGroup.scaleY = 1f
        reframeGroup.translationX = 0f
    }

    /** Hiện cụm nút [ ✕ ] + [ ⊞ Tái cấu trúc ] mượt mà: dấu ✕ trượt từ bên trong nút Tái cấu trúc ra cạnh trái. */
    private fun showReframeCluster() {
        isResettingToIdle = false
        restoreReframeButtonLook()
        reframeGroup.visibility = VISIBLE
        reframeBtn.alpha = 0f
        reframeBtn.scaleX = 0.92f
        reframeBtn.scaleY = 0.92f
        reframeBtn.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(260L)
            .setInterpolator(modernEase)
            .start()

        val slideOut = dpf(30f)
        reframeResetBtn.alpha = 0f
        reframeResetBtn.scaleX = 0.55f
        reframeResetBtn.scaleY = 0.55f
        reframeResetBtn.translationX = slideOut
        reframeResetBtn.rotation = -90f
        reframeResetBtn.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .translationX(0f).rotation(0f)
            .setStartDelay(55L)
            .setDuration(300L)
            .setInterpolator(modernEase)
            .start()
    }

    /**
     * Animation hiện đại khi bấm nút tròn ✕ bên cạnh Tái cấu trúc:
     * 1) Dấu ✕ xoay nhẹ và trượt mượt vào bên trong nút AI rồi thu nhỏ ẩn đi.
     * 2) Chữ "⊞ Tái cấu trúc" biến đổi mượt thành "✦ LUNA.FR" (viền cam + co giãn bề rộng mềm mại).
     * 3) Các chỉ báo AI (thanh thông báo, bộ lọc màu, góc nghiêng) mờ dần rồi chuyển gọn về trạng thái IDLE.
     */
    private fun animateResetToIdle() {
        if (isResettingToIdle) return
        isResettingToIdle = true
        stopAnimations()
        onResetToIdle?.invoke()

        // Mờ dần các thanh phụ
        for (v in arrayOf<View>(topPill, filterSuggestPill, poseHintPill, miniCard, cancelBtn, keepOrientCenterBtn)) {
            if (v.visibility == VISIBLE) {
                v.animate().cancel()
                v.animate().alpha(0f).setDuration(200L).setInterpolator(modernEase)
                    .withEndAction { v.visibility = GONE; v.alpha = 1f }.start()
            }
        }
        // Mờ dần vòng khóa trung tâm trên canvas
        val startProg = lockProgress
        if (startProg > 0.01f) {
            lockAnim = ValueAnimator.ofFloat(startProg, 0f).apply {
                duration = 200L
                interpolator = modernEase
                addUpdateListener {
                    lockProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        // 1) Dấu ✕ trượt mượt vào trong thân nút AI, xoay 90° và thu nhỏ biến mất
        val gapPx = (reframeResetBtn.layoutParams as? LinearLayout.LayoutParams)?.marginEnd ?: dp(6f)
        val slideInDx = (reframeResetBtn.width.takeIf { it > 0 } ?: dp(25f)) + gapPx +
            ((reframeBtn.width.takeIf { it > 0 } ?: dp(96f)) * 0.26f)
        reframeResetBtn.animate().cancel()
        reframeResetBtn.animate()
            .translationX(slideInDx)
            .scaleX(0.32f)
            .scaleY(0.32f)
            .rotation(90f)
            .alpha(0f)
            .setDuration(260L)
            .setInterpolator(modernEase)
            .withEndAction {
                reframeResetBtn.visibility = GONE
            }
            .start()

        // 2) Biến đổi mượt "⊞ Tái cấu trúc" -> "✦ LUNA.FR" đồng bộ kích thước, padding, cỡ chữ khớp 100% với idleTriggerPill
        //    nhờ ChangeBounds nên trên X2D & XPAN View to nút phóng to/co giãn êm ái tuyệt đối không bị giật cục!
        refIcon.animate().cancel()
        refTv.animate().cancel()
        refIcon.animate().alpha(0f).setDuration(95L).setStartDelay(50L).start()
        refTv.animate().alpha(0f).setDuration(95L).setStartDelay(50L)
            .withEndAction {
                if (!isResettingToIdle) return@withEndAction
                try {
                    TransitionManager.beginDelayedTransition(
                        reframeGroup,
                        ChangeBounds().setDuration(290L).setInterpolator(modernEase)
                    )
                } catch (_: Throwable) {}
                refIcon.text = "✦"
                refIcon.textSize = 11f
                refIcon.setPadding(0, 0, dp(4f), 0)
                refTv.text = "LUNA.FR"
                refTv.textSize = 10.5f
                refTv.letterSpacing = 0.08f
                reframeBtn.setPadding(dp(10f), dp(4.5f), dp(10f), dp(4.5f))
                (reframeBtn.background as? GradientDrawable)?.apply {
                    setColor(0xC2121318.toInt())
                    setStroke(dp(1f).coerceAtLeast(1), 0x88F47B20.toInt())
                }

                refIcon.animate().alpha(1f).setDuration(200L).setInterpolator(modernEase).start()
                refTv.animate().alpha(1f).setDuration(200L).setInterpolator(modernEase).start()
            }
            .start()

        // 3) Hoàn tất chuyển sang Phase.IDLE mượt mà không nhấp nháy
        val sameSpotMorph = (uiStyle == UiStyle.X2D || uiStyle == UiStyle.XPAN_FULL)
        val finishDelay = if (sameSpotMorph) 450L else 430L
        postDelayed({
            if (!isResettingToIdle) return@postDelayed
            isResettingToIdle = false
            phase = Phase.IDLE
            proposal = null
            filterApplied = false
            isAlreadyOptimal = false
            lockProgress = 0f

            if (sameSpotMorph) {
                // X2D & XPAN View to: nút reframeBtn đã biến đổi khớp 100% vị trí & kích thước idleTriggerPill -> hoán đổi tức thì không giật
                idleTriggerPill.animate().cancel()
                idleTriggerPill.alpha = 1f
                idleTriggerPill.scaleX = 1f
                idleTriggerPill.scaleY = 1f
                idleTriggerPill.visibility = VISIBLE
                reframeGroup.visibility = GONE
                restoreReframeButtonLook()
                if (uiStyle == UiStyle.X2D) updateX2dTopBarBalance(animate = true)
            } else {
                // XPAN Cổ điển: nút dưới mờ gọn khi nút LUNA.FR trên thanh trên hiện mượt vào
                reframeGroup.animate().alpha(0f).scaleX(0.90f).scaleY(0.90f)
                    .setDuration(170L).setInterpolator(modernEase)
                    .withEndAction {
                        reframeGroup.visibility = GONE
                        reframeGroup.scaleX = 1f
                        reframeGroup.scaleY = 1f
                        restoreReframeButtonLook()
                    }.start()
                idleTriggerPill.animate().cancel()
                idleTriggerPill.visibility = VISIBLE
                idleTriggerPill.alpha = 0f
                idleTriggerPill.scaleX = 0.90f
                idleTriggerPill.scaleY = 0.90f
                idleTriggerPill.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(220L).setInterpolator(modernEase).start()
            }
            invalidate()
        }, finishDelay)
    }

    private fun stopAnimations() {
        glowAnim?.cancel()
        glowAnim = null
        lockAnim?.cancel()
        lockAnim = null
    }

    override fun onDetachedFromWindow() {
        stopAnimations()
        releaseMiniBmp()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat()
        val h = height.toFloat()
        val is169 = uiStyle == UiStyle.X2D && letterbox169
        val bar169 = if (is169) ((h - min(h, w * 9f / 16f)) * 0.5f).coerceAtLeast(0f) else 0f
        val vfTop = if (is169) bar169 else vfTopInset.coerceIn(0f, h * 0.45f)
        val vfBot = if (is169) (h - bar169) else (h - vfBottomInset.coerceIn(0f, h * 0.45f))
        val vfH = vfBot - vfTop
        val effCornerR = if (is169) 0f else cornerR
        if (w <= 4f || vfH <= 4f) return

        val cx = w * 0.5f
        val cy = vfTop + vfH * 0.5f

        if (phase == Phase.SCANNING) {
            c.save()
            clipPath.reset()
            clipRect.set(0f, vfTop, w, vfBot)
            clipPath.addRoundRect(clipRect, effCornerR, effCornerR, Path.Direction.CW)
            c.clipPath(clipPath)

            // Hiệu ứng mở màn mượt (ease-out 280ms) khi bắt đầu quét
            val rawFade = ((android.os.SystemClock.uptimeMillis() - scanStartMs).coerceAtLeast(0L) / 280f).coerceIn(0f, 1f)
            val fadeIn = 1f - (1f - rawFade) * (1f - rawFade) * (1f - rawFade)

            val theta = glowPhase * (Math.PI * 2.0)
            val cosT = kotlin.math.cos(theta).toFloat()
            val sinT = kotlin.math.sin(theta).toFloat()
            val cosT2 = kotlin.math.cos(theta + 1.5707963).toFloat()
            val sinT2 = kotlin.math.sin(theta + 1.5707963).toFloat()
            val maxDim = max(w, vfH).coerceAtLeast(1f)
            val minDim = min(w, vfH).coerceAtLeast(1f)

            fun withAlpha(rgb: Int, a: Float): Int {
                val ai = (a * fadeIn * 255f).toInt().coerceIn(0, 255)
                return (ai shl 24) or (rgb and 0x00FFFFFF)
            }

            fun sampleAurora(tRaw: Float): Int {
                val palette = intArrayOf(0xF6CC6B, 0x6BC8FF, 0xB884FF, 0xFF9EC7)
                val t = ((tRaw % 1f) + 1f) % 1f
                val scaled = t * palette.size
                val idx0 = scaled.toInt() % palette.size
                val idx1 = (idx0 + 1) % palette.size
                val frac = scaled - scaled.toInt()
                val u = frac * frac * (3f - 2f * frac)
                val c0 = palette[idx0]
                val c1 = palette[idx1]
                val r = (((c0 shr 16) and 0xFF) * (1f - u) + ((c1 shr 16) and 0xFF) * u).toInt()
                val g = (((c0 shr 8) and 0xFF) * (1f - u) + ((c1 shr 8) and 0xFF) * u).toInt()
                val b = ((c0 and 0xFF) * (1f - u) + (c1 and 0xFF) * u).toInt()
                return (r shl 16) or (g shl 8) or b
            }

            // 1. Lớp phủ cực quang mềm toàn màn hình kiểu Oppo: hòa dần từ viền vào tâm, tuyệt đối không có đường cắt cứng
            paint.style = Paint.Style.FILL
            val lobeR = maxDim * 0.72f
            val stopsCloud = floatArrayOf(0f, 0.34f, 0.68f, 1f)

            // Đám mây màu 1 (trên-trái: vàng ấm dịu)
            val colTL = sampleAurora(glowPhase + 0.00f)
            paint.shader = RadialGradient(
                w * (0.14f + 0.14f * cosT), vfTop + vfH * (0.12f + 0.12f * sinT), lobeR,
                intArrayOf(withAlpha(colTL, 0.34f), withAlpha(colTL, 0.16f), withAlpha(colTL, 0.04f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, vfTop, w, vfBot, paint)

            // Đám mây màu 2 (dưới-phải: tím oải hương / hồng phấn)
            val colBR = sampleAurora(glowPhase + 0.50f)
            paint.shader = RadialGradient(
                w * (0.86f - 0.14f * cosT), vfTop + vfH * (0.88f - 0.12f * sinT), lobeR,
                intArrayOf(withAlpha(colBR, 0.38f), withAlpha(colBR, 0.18f), withAlpha(colBR, 0.04f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, vfTop, w, vfBot, paint)

            // Đám mây màu 3 (trên-phải: xanh da trời / cyan dịu)
            val colTR = sampleAurora(glowPhase + 0.25f)
            paint.shader = RadialGradient(
                w * (0.86f + 0.12f * cosT2), vfTop + vfH * (0.16f + 0.14f * sinT2), lobeR * 0.92f,
                intArrayOf(withAlpha(colTR, 0.32f), withAlpha(colTR, 0.14f), withAlpha(colTR, 0.03f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, vfTop, w, vfBot, paint)

            // Đám mây màu 4 (dưới-trái: xanh tím lam dịu)
            val colBL = sampleAurora(glowPhase + 0.75f)
            paint.shader = RadialGradient(
                w * (0.14f - 0.12f * cosT2), vfTop + vfH * (0.84f - 0.14f * sinT2), lobeR * 0.92f,
                intArrayOf(withAlpha(colBL, 0.34f), withAlpha(colBL, 0.15f), withAlpha(colBL, 0.03f), 0x00000000),
                stopsCloud, Shader.TileMode.CLAMP
            )
            c.drawRect(0f, vfTop, w, vfBot, paint)

            // 2. Lớp hòa viền 4 cạnh bằng LinearGradient bậc 3 liên tục (đậm ở mép ngoài -> tan biến hoàn toàn vào trong)
            val edgeDepth = (minDim * 0.24f).coerceAtLeast(dpf(54f))
            val edgeStops = floatArrayOf(0f, 0.22f, 0.48f, 0.76f, 1f)
            fun edgeColors(rgb: Int) = intArrayOf(
                withAlpha(rgb, 0.56f),
                withAlpha(rgb, 0.30f),
                withAlpha(rgb, 0.12f),
                withAlpha(rgb, 0.025f),
                0x00000000
            )
            // Cạnh trái
            paint.shader = LinearGradient(0f, cy, edgeDepth, cy, edgeColors(colBL), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, vfTop, edgeDepth, vfBot, paint)
            // Cạnh phải
            paint.shader = LinearGradient(w, cy, w - edgeDepth, cy, edgeColors(colTR), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(w - edgeDepth, vfTop, w, vfBot, paint)
            // Cạnh trên
            paint.shader = LinearGradient(cx, vfTop, cx, vfTop + edgeDepth, edgeColors(colTL), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, vfTop, w, vfTop + edgeDepth, paint)
            // Cạnh dưới
            paint.shader = LinearGradient(cx, vfBot, cx, vfBot - edgeDepth, edgeColors(colBR), edgeStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, vfBot - edgeDepth, w, vfBot, paint)

            // 3. Viền sáng trắng mờ hòa mềm sát mép ngoài kiểu Oppo (dùng gradient tan mịn, KHÔNG dùng stroke dày gây đường cắt)
            val rimDepth = dpf(15f)
            val rimStops = floatArrayOf(0f, 0.24f, 0.58f, 1f)
            val rimCols = intArrayOf(
                withAlpha(0xFFFDF8, 0.76f),
                withAlpha(0xFFFBF2, 0.34f),
                withAlpha(0xFFFFFF, 0.08f),
                0x00FFFFFF
            )
            paint.shader = LinearGradient(0f, cy, rimDepth, cy, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, vfTop, rimDepth, vfBot, paint)
            paint.shader = LinearGradient(w, cy, w - rimDepth, cy, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(w - rimDepth, vfTop, w, vfBot, paint)
            paint.shader = LinearGradient(cx, vfTop, cx, vfTop + rimDepth, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, vfTop, w, vfTop + rimDepth, paint)
            paint.shader = LinearGradient(cx, vfBot, cx, vfBot - rimDepth, rimCols, rimStops, Shader.TileMode.CLAMP)
            c.drawRect(0f, vfBot - rimDepth, w, vfBot, paint)
            paint.shader = null

            // Đường sáng mảnh siêu tinh tế ôm sát mép ngoài cùng của kính ngắm
            glowPaint.shader = null
            glowPaint.style = Paint.Style.STROKE
            glowPaint.strokeWidth = dpf(1.2f)
            glowPaint.color = withAlpha(0xFFFFFF, 0.68f)
            c.drawRoundRect(dpf(0.6f), vfTop + dpf(0.6f), w - dpf(0.6f), vfBot - dpf(0.6f), effCornerR, effCornerR, glowPaint)

            // 4. Lưới chấm quét AI đồng bộ: giữ cố định khoảng cách & vị trí tương đối, trôi đều liền mạch không giật lặp
            val step = dpf(19f)
            val dotR = dpf(1.1f)
            // Dịch chuyển đúng bội số nguyên của `step` (2*step ngang, 1*step dọc) trong mỗi chu kỳ -> lặp vô hạn không bao giờ nhảy khung
            val shiftX = (glowPhase * step * 2f) % step
            val shiftY = (glowPhase * step * 1f) % step
            val waveCx = cx + w * 0.34f * cosT
            val waveCy = cy + vfH * 0.30f * sinT
            val halfW = (w * 0.5f).coerceAtLeast(1f)
            val halfH = (vfH * 0.5f).coerceAtLeast(1f)
            var gy = vfTop - step + shiftY
            while (gy < vfBot + step * 0.5f) {
                if (gy >= vfTop + dpf(4f) && gy <= vfBot - dpf(4f)) {
                    val ny = (gy - cy) / halfH
                    var gx = -step + shiftX
                    while (gx < w + step * 0.5f) {
                        if (gx >= dpf(4f) && gx <= w - dpf(4f)) {
                            val nx = (gx - cx) / halfW
                            val edgeFactor = (hypot(nx, ny) * 0.72f).coerceIn(0.22f, 1f)
                            val dWave = hypot(gx - waveCx, gy - waveCy) / maxDim
                            val pulse = (1f - (dWave * 2.0f).coerceIn(0f, 1f)) * 0.50f + 0.50f
                            val dotA = (edgeFactor * pulse * 104f * fadeIn).toInt().coerceIn(0, 114)
                            if (dotA > 6) {
                                paint.color = Color.argb(dotA, 255, 252, 245)
                                c.drawCircle(gx, gy, dotR, paint)
                            }
                        }
                        gx += step
                    }
                }
                gy += step
            }

            c.restore()
            return
        }

        if (phase == Phase.ORIENTING) {
            // Biểu tượng điện thoại xoay mượt 0° ↔ 90° ngay tâm khung ngắm để người dùng xoay ngang/dọc trực quan
            val ease = if (orientAnimPhase < 0.72f) (orientAnimPhase / 0.72f) else 1f
            val angle = if (orientTargetPortrait) (ease * 90f) else (90f - ease * 90f)
            val pw = dpf(38f)
            val ph = dpf(24f)

            // Vòng cung mũi tên mờ bao quanh
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.8f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0xAAFFFFFF.toInt()
            val arcR = dpf(30f)
            clipRect.set(cx - arcR, cy - arcR, cx + arcR, cy + arcR)
            c.drawArc(clipRect, -135f, 90f, false, paint)
            c.drawArc(clipRect, 45f, 90f, false, paint)

            // Khung đích (mờ) ở góc mục tiêu
            c.save()
            c.rotate(if (orientTargetPortrait) 90f else 0f, cx, cy)
            paint.strokeWidth = dpf(1.4f)
            paint.color = 0x66F47B20
            c.drawRoundRect(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f, dpf(4.5f), dpf(4.5f), paint)
            c.restore()

            // Khung máy đang xoay mượt
            c.save()
            c.rotate(angle, cx, cy)
            paint.style = Paint.Style.FILL
            paint.color = 0x5514161D
            c.drawRoundRect(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f, dpf(4.5f), dpf(4.5f), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.2f)
            paint.color = 0xFFF47B20.toInt()
            c.drawRoundRect(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f, dpf(4.5f), dpf(4.5f), paint)
            // Chấm camera nhỏ trên cạnh máy
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            c.drawCircle(cx - pw * 0.34f, cy, dpf(2.2f), paint)
            c.restore()
            return
        }

        if (phase == Phase.GUIDING) {
            val ringR = dpf(16f)
            val maxOff = min(w, vfH) * 0.24f
            val tx = cx + dotDx * maxOff
            val ty = cy + dotDy * maxOff
            val aligned = hypot(dotDx, dotDy) < 0.17f

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(1.4f)
            paint.color = if (aligned) 0xDDF47B20.toInt() else 0x88FFFFFF.toInt()
            c.drawLine(cx, cy, tx, ty, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.2f)
            paint.color = if (aligned) 0xFFF47B20.toInt() else 0xEEFFFFFF.toInt()
            c.drawCircle(cx, cy, ringR, paint)

            paint.style = Paint.Style.FILL
            paint.color = if (aligned) 0xFFF47B20.toInt() else Color.WHITE
            c.drawCircle(tx, ty, dpf(5.6f), paint)
            drawRollGuide(c, cx, cy)
            return
        }

        if (phase == Phase.LOCKED) {
            val alpha = (230 * (1f - lockProgress * 0.55f)).toInt().coerceIn(70, 230)
            val frameW = w * 0.44f
            val frameH = vfH * 0.50f
            val left = cx - frameW * 0.5f
            val top = cy - frameH * 0.5f
            val right = cx + frameW * 0.5f
            val bottom = cy + frameH * 0.5f
            val len = min(frameW, frameH) * 0.17f

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.4f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = if (isAlreadyOptimal) Color.argb(alpha, 0x34, 0xD3, 0x99) else Color.argb(alpha, 0xF4, 0x7B, 0x20)
            c.drawLine(left, top, left + len, top, paint)
            c.drawLine(left, top, left, top + len, paint)
            c.drawLine(right - len, top, right, top, paint)
            c.drawLine(right, top, right, top + len, paint)
            c.drawLine(left, bottom - len, left, bottom, paint)
            c.drawLine(left, bottom, left + len, bottom, paint)
            c.drawLine(right - len, bottom, right, bottom, paint)
            c.drawLine(right, bottom - len, right, bottom, paint)

            val r = dpf(16f) * (0.85f + 0.15f * min(1f, lockProgress * 2.5f))
            paint.style = Paint.Style.FILL
            paint.color = if (isAlreadyOptimal) Color.argb((220 * (1f - lockProgress * 0.45f)).toInt(), 0x34, 0xD3, 0x99) else Color.argb((220 * (1f - lockProgress * 0.45f)).toInt(), 0xF4, 0x7B, 0x20)
            c.drawCircle(cx, cy, r, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpf(2.4f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = Color.argb((255 * (1f - lockProgress * 0.4f)).toInt(), 255, 255, 255)
            val ck = Path().apply {
                moveTo(cx - r * 0.36f, cy + r * 0.02f)
                lineTo(cx - r * 0.08f, cy + r * 0.30f)
                lineTo(cx + r * 0.40f, cy - r * 0.26f)
            }
            c.drawPath(ck, paint)
            drawRollGuide(c, cx, cy)
        }
    }

    /** Vẽ 2 cánh thủy bình gọn quanh tâm: vạch mờ là góc mục tiêu (0° thẳng hoặc ±10° nghiêng nghệ thuật), vạch sáng xoay theo góc máy thật. */
    private fun drawRollGuide(c: Canvas, cx: Float, cy: Float) {
        val prop = proposal ?: return
        val innerR = dpf(25f)
        val outerR = dpf(41f)
        val isCreative = prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_RIGHT || prop.rollMode == LunaFrameEngine.ROLL_CREATIVE_LEFT
        val rollOk = if (isCreative) abs(liveRollDeg - prop.targetRollDeg) <= 3.0f else abs(liveRollDeg) <= 2.2f

        // Đa hướng: cầm ngang = trục chân trời 0° (ngang), cầm dọc = trục chân trời 90° (dọc trên màn hình ngang)
        val baseAxis = if (livePortraitHold) 90f else 0f

        // 1. Vạch mục tiêu (thẳng 0° hoặc góc nghiêng sáng tạo ±10° theo đúng hướng cầm máy)
        c.save()
        c.rotate(baseAxis + prop.targetRollDeg, cx, cy)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = dpf(1.4f)
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = if (isCreative) 0x88F47B20.toInt() else 0x66FFFFFF
        c.drawLine(cx - outerR, cy, cx - innerR, cy, paint)
        c.drawLine(cx + innerR, cy, cx + outerR, cy, paint)
        c.restore()

        // 2. Vạch máy thực tế xoay mượt theo cảm biến trọng lực đa hướng
        c.save()
        c.rotate(baseAxis + liveRollDeg.coerceIn(-35f, 35f), cx, cy)
        paint.strokeWidth = dpf(2.2f)
        paint.color = when {
            rollOk && isCreative -> 0xFFF47B20.toInt()
            rollOk -> 0xFF34D399.toInt()
            else -> 0xEEFFFFFF.toInt()
        }
        c.drawLine(cx - outerR + dpf(2f), cy, cx - innerR - dpf(1f), cy, paint)
        c.drawLine(cx + innerR + dpf(1f), cy, cx + outerR - dpf(2f), cy, paint)
        c.restore()
    }
}
