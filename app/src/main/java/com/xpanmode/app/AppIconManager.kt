package com.xpanmode.app

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Quản lý đổi biểu tượng ứng dụng (Dynamic App Icon) qua 11 activity-alias:
 * Mặc định + 10 mẫu phiên bản Giáng sinh (Noel Edition).
 */
object AppIconManager {

    data class IconOption(
        val id: String,
        val aliasName: String,
        val previewRes: Int,
        val labelKey: String
    )

    val ALL_ICONS: List<IconOption> = listOf(
        IconOption("default", "com.xpanmode.app.LauncherDefault", R.drawable.ic_icon_default, "Mặc định"),
        IconOption("noel_1", "com.xpanmode.app.LauncherNoel1", R.drawable.ic_icon_noel_1, "Mũ Noel"),
        IconOption("noel_2", "com.xpanmode.app.LauncherNoel2", R.drawable.ic_icon_noel_2, "Tuyết phủ"),
        IconOption("noel_3", "com.xpanmode.app.LauncherNoel3", R.drawable.ic_icon_noel_3, "Nhánh thông"),
        IconOption("noel_4", "com.xpanmode.app.LauncherNoel4", R.drawable.ic_icon_noel_4, "Đèn vàng"),
        IconOption("noel_5", "com.xpanmode.app.LauncherNoel5", R.drawable.ic_icon_noel_5, "Đỏ Bắc Âu"),
        IconOption("noel_6", "com.xpanmode.app.LauncherNoel6", R.drawable.ic_icon_noel_6, "Bông tuyết"),
        IconOption("noel_7", "com.xpanmode.app.LauncherNoel7", R.drawable.ic_icon_noel_7, "Khăn len"),
        IconOption("noel_8", "com.xpanmode.app.LauncherNoel8", R.drawable.ic_icon_noel_8, "Tuần lộc"),
        IconOption("noel_9", "com.xpanmode.app.LauncherNoel9", R.drawable.ic_icon_noel_9, "Sương giá"),
        IconOption("noel_10", "com.xpanmode.app.LauncherNoel10", R.drawable.ic_icon_noel_10, "Nguyệt quế")
    )

    fun currentIconId(ctx: Context): String {
        val pm = ctx.packageManager
        val pkg = ctx.packageName
        for (opt in ALL_ICONS) {
            try {
                val state = pm.getComponentEnabledSetting(ComponentName(pkg, opt.aliasName))
                if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                    return opt.id
                }
            } catch (_: Throwable) {}
        }
        return Prefs(ctx).appIcon
    }

    /**
     * Đổi launcher icon sang [targetId].
     * Trả về true nếu có thay đổi thực sự; nếu [exitAppAfter] = true sẽ tự thoát ứng dụng êm ái
     * sau ~350ms để launcher Android cập nhật biểu tượng mới ngay lập tức.
     */
    fun applyIcon(ctx: Context, targetId: String, exitAppAfter: Boolean = true): Boolean {
        val target = ALL_ICONS.find { it.id == targetId } ?: return false
        val current = currentIconId(ctx)
        if (current == target.id) return false

        val pm = ctx.packageManager
        val pkg = ctx.packageName
        try {
            // Bật alias đích trước để đảm bảo hệ thống luôn có ít nhất 1 launcher alias hoạt động
            pm.setComponentEnabledSetting(
                ComponentName(pkg, target.aliasName),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            // Tắt toàn bộ các alias còn lại
            for (opt in ALL_ICONS) {
                if (opt.id != target.id) {
                    pm.setComponentEnabledSetting(
                        ComponentName(pkg, opt.aliasName),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            }
            Prefs(ctx).appIcon = target.id
            Toast.makeText(ctx.applicationContext, tr("Đã đổi biểu tượng ứng dụng"), Toast.LENGTH_SHORT).show()
            if (exitAppAfter) {
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        (ctx as? Activity)?.finishAffinity()
                    } catch (_: Throwable) {}
                }, 360L)
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }
}

/**
 * Dải chọn biểu tượng ứng dụng vuốt ngang từ trái sang phải, tích hợp lớp mờ (soft fade/blur edge)
 * hai bên đầu dải để các logo ở mép không bị cắt gãy đột ngột.
 */
class AppIconStripView(
    context: Context,
    initialIconId: String,
    private val iconSizeDp: Float = 72f,
    private val edgeFadeColor: Int = 0xF6090A0E.toInt(),
    private val accentColor: Int = 0xFFFF6E24.toInt(),
    private val labelTextColor: Int = 0xFFA8AEB8.toInt(),
    private val activeLabelColor: Int = Color.WHITE,
    private val edgeFadeWidthDp: Float = 38f,
    private val onSelectionChanged: (selectedId: String, isSecondTap: Boolean) -> Unit
) : FrameLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val scrollView: HorizontalScrollView
    private val row: LinearLayout
    private val itemViews = ArrayList<ItemHolder>()
    private val leftFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rightFadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fadeWidthPx = dpf(edgeFadeWidthDp)
    private var lastW = 0

    var selectedId: String = initialIconId
        private set

    private class ItemHolder(
        val id: String,
        val container: LinearLayout,
        val ringBox: FrameLayout,
        val checkBadge: TextView,
        val label: TextView
    )

    init {
        clipChildren = false
        clipToPadding = false

        scrollView = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_ALWAYS
            clipChildren = false
            clipToPadding = false
        }
        row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            val sidePad = dp(edgeFadeWidthDp * 0.72f)
            setPadding(sidePad, dp(4f), sidePad, dp(4f))
        }

        val iconPx = dp(iconSizeDp)
        val ringPad = dp(3.5f)
        val scaleBleedPad = dp(7f) // Đệm an toàn đủ rộng cho scale 1.07x + overshoot, không bao giờ cắt viền cam/đỏ
        val cornerPx = dpf(iconSizeDp * 0.225f)
        val gapPx = dp(if (iconSizeDp >= 70f) 4f else 2f)

        for ((idx, opt) in AppIconManager.ALL_ICONS.withIndex()) {
            val itemCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }

            // Khung đệm ngoài giữ khoảng trống an toàn cho ringBox khi phóng to 1.07x
            val ringSlot = FrameLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                setPadding(scaleBleedPad, scaleBleedPad, scaleBleedPad, scaleBleedPad)
            }

            val ringBox = FrameLayout(context).apply {
                setPadding(ringPad, ringPad, ringPad, ringPad)
            }

            val iconCard = FrameLayout(context).apply {
                clipToOutline = true
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) {
                        o.setRoundRect(0, 0, v.width, v.height, cornerPx)
                    }
                }
            }

            val img = ImageView(context).apply {
                setImageResource(opt.previewRes)
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            iconCard.addView(img, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            ringBox.addView(iconCard, LayoutParams(iconPx, iconPx))

            // Dấu tích nhỏ góc dưới-phải khi đang chọn
            val badgeSz = dp(if (iconSizeDp >= 70f) 20f else 16f)
            val checkBadge = TextView(context).apply {
                text = "✓"
                textSize = if (iconSizeDp >= 70f) 11f else 9f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(accentColor)
                    setStroke(dp(1.5f).coerceAtLeast(1), edgeFadeColor or 0xFF000000.toInt())
                }
                alpha = 0f
                scaleX = 0.5f
                scaleY = 0.5f
            }
            ringBox.addView(checkBadge, LayoutParams(badgeSz, badgeSz, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(2f)
                bottomMargin = dp(2f)
            })

            ringSlot.addView(ringBox, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
            itemCol.addView(ringSlot, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

            val lbl = TextView(context).apply {
                text = tr(opt.labelKey)
                textSize = if (iconSizeDp >= 70f) 11.2f else 10f
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(0, dp(1f), 0, 0)
            }
            itemCol.addView(lbl, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

            val holder = ItemHolder(opt.id, itemCol, ringBox, checkBadge, lbl)
            itemViews.add(holder)

            itemCol.setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val secondTap = (selectedId == opt.id)
                select(opt.id, animate = true, scrollIntoView = true)
                onSelectionChanged(opt.id, secondTap)
            }

            row.addView(itemCol, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                if (idx > 0) leftMargin = gapPx
            })
        }

        scrollView.addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(scrollView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        select(initialIconId, animate = false, scrollIntoView = false)
        post { scrollToSelected(smooth = false) }
    }

    private fun updateFadeShaders(w: Int) {
        if (w <= 0 || w == lastW) return
        lastW = w
        val rgb = edgeFadeColor and 0x00FFFFFF
        val cOpaque = (0xFF shl 24) or rgb
        val cMid1 = (0xD8 shl 24) or rgb
        val cMid2 = (0x66 shl 24) or rgb
        val cClear = rgb
        val fw = fadeWidthPx.coerceAtMost(w * 0.25f)
        leftFadePaint.shader = LinearGradient(
            0f, 0f, fw, 0f,
            intArrayOf(cOpaque, cMid1, cMid2, cClear),
            floatArrayOf(0f, 0.28f, 0.68f, 1f),
            Shader.TileMode.CLAMP
        )
        rightFadePaint.shader = LinearGradient(
            w - fw, 0f, w.toFloat(), 0f,
            intArrayOf(cClear, cMid2, cMid1, cOpaque),
            floatArrayOf(0f, 0.32f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        updateFadeShaders(w)
        val fw = fadeWidthPx.coerceAtMost(w * 0.25f)
        canvas.drawRect(0f, 0f, fw, h.toFloat(), leftFadePaint)
        canvas.drawRect(w - fw, 0f, w.toFloat(), h.toFloat(), rightFadePaint)
    }

    fun select(iconId: String, animate: Boolean = true, scrollIntoView: Boolean = true) {
        selectedId = iconId
        val ringPad = dp(3.5f)
        val outerCorner = dpf(iconSizeDp * 0.225f) + ringPad.toFloat()
        val strokeW = dp(2.2f).coerceAtLeast(2)

        for (h in itemViews) {
            val isSel = h.id == iconId
            h.ringBox.background = GradientDrawable().apply {
                cornerRadius = outerCorner
                setColor(Color.TRANSPARENT)
                if (isSel) {
                    setStroke(strokeW, accentColor)
                } else {
                    setStroke(dp(1f).coerceAtLeast(1), 0x1EFFFFFF)
                }
            }
            h.label.setTextColor(if (isSel) activeLabelColor else labelTextColor)
            h.label.typeface = Typeface.create("sans-serif-medium", if (isSel) Typeface.BOLD else Typeface.NORMAL)

            val targetScale = if (isSel) 1.07f else 0.94f
            val targetAlpha = if (isSel) 1f else 0.78f
            if (animate) {
                h.ringBox.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .alpha(targetAlpha)
                    .setDuration(240L)
                    .setInterpolator(if (isSel) OvershootInterpolator(1.5f) else DecelerateInterpolator(1.6f))
                    .start()
                h.checkBadge.animate()
                    .alpha(if (isSel) 1f else 0f)
                    .scaleX(if (isSel) 1f else 0.45f)
                    .scaleY(if (isSel) 1f else 0.45f)
                    .setDuration(200L)
                    .setInterpolator(DecelerateInterpolator(1.8f))
                    .start()
            } else {
                h.ringBox.scaleX = targetScale
                h.ringBox.scaleY = targetScale
                h.ringBox.alpha = targetAlpha
                h.checkBadge.alpha = if (isSel) 1f else 0f
                h.checkBadge.scaleX = if (isSel) 1f else 0.45f
                h.checkBadge.scaleY = if (isSel) 1f else 0.45f
            }
        }
        if (scrollIntoView) scrollToSelected(smooth = animate)
    }

    private fun scrollToSelected(smooth: Boolean) {
        val holder = itemViews.find { it.id == selectedId } ?: return
        val svW = scrollView.width
        if (svW <= 0) return
        val targetX = (holder.container.left + holder.container.width / 2 - svW / 2).coerceAtLeast(0)
        if (smooth) scrollView.smoothScrollTo(targetX, 0) else scrollView.scrollTo(targetX, 0)
    }
}
