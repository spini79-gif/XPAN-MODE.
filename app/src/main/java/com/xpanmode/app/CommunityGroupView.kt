package com.xpanmode.app

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max
import kotlin.math.min

/**
 * Giao diện "Tham gia nhóm" dùng chung cho cả màn hình khởi động khi có bản cập nhật mới
 * (LaunchIntroView) và hộp thoại trong Cài đặt (Settings).
 * - Zalo: hiển thị liên kết nhóm và nút "Tham gia nhóm" mở trực tiếp trong Zalo hoặc trình duyệt.
 * - Telegram & Ủng hộ nhà phát triển: giữ nguyên mã QR gọn gàng, cân đối trên màn hình ngang.
 */
object CommunityGroup {
    const val ZALO_URL = "https://zalo.me/g/yyxiq5fhhbvfsrbobcdc"
    private const val ZALO_DISPLAY_LINK = "zalo.me/g/yyxiq5fhhbvfsrbobcdc"

    fun openZaloGroup(ctx: Context) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(ZALO_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(intent)
        } catch (_: Throwable) {
            try {
                Toast.makeText(ctx, tr("Không tìm thấy ứng dụng để mở liên kết"), Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }
    }

    fun buildView(ctx: Context, actionLabel: String, onAction: () -> Unit): View {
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
                        width * 0.20f, height * 0.14f, max(width, height) * 0.72f,
                        intArrayOf(0x340068FF, 0x16F47B20, 0x00000000),
                        floatArrayOf(0f, 0.48f, 1f),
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
            setPadding(dp(26f), dp(16f), dp(26f), dp(14f))
        }
        shell.setOnApplyWindowInsetsListener { v, insets ->
            val cut = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            val padL = max(dp(26f), (cut?.safeInsetLeft ?: 0) + dp(16f))
            val padR = max(dp(26f), (cut?.safeInsetRight ?: 0) + dp(16f))
            val padT = max(dp(16f), (cut?.safeInsetTop ?: 0) + dp(10f))
            val padB = max(dp(14f), (cut?.safeInsetBottom ?: 0) + dp(10f))
            v.setPadding(padL, padT, padR, padB)
            insets
        }

        // Hàng tiêu đề trên cùng: đồng bộ phong cách WhatsNew
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12f))
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val eyebrow = TextView(ctx).apply {
            text = "HASSLE KAM."
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.16f
            setTextColor(0xFF3B8BFF.toInt())
        }
        val titleTv = TextView(ctx).apply {
            text = tr("Tham gia nhóm")
            textSize = 22f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(2f), 0, 0)
        }
        titleCol.addView(eyebrow)
        titleCol.addView(titleTv)
        header.addView(titleCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val actionBtn = TextView(ctx).apply {
            text = actionLabel
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpf(22f)
                setColor(0xFFE52822.toInt())
            }
            setPadding(dp(22f), dp(9f), dp(22f), dp(9f))
            elevation = dpf(6f)
            setOnClickListener {
                it.isEnabled = false
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                IntroSfx.hapticConfirm(ctx)
                onAction()
            }
        }
        header.addView(actionBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        shell.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // 3 thẻ ngang cân đối: Zalo (liên kết + nút mở trực tiếp) · Telegram QR · Ủng hộ QR
        val qrSize = min(dp(128f), (ctx.resources.displayMetrics.heightPixels * 0.33f).toInt().coerceAtLeast(dp(94f)))

        val cardsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isBaselineAligned = false
        }

        // ---- THẺ 1: ZALO (KHÔNG QR, LINK + NÚT THAM GIA NHÓM) ----
        val zaloCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(0xFF101522.toInt())
                setStroke(dp(1.2f).coerceAtLeast(1), 0x660068FF)
            }
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }

        val zaloBadgeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val zaloPill = TextView(ctx).apply {
            text = "Zalo"
            textSize = 11.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dpf(8f)
                setColor(0xFF0068FF.toInt())
            }
            setPadding(dp(9f), dp(3f), dp(9f), dp(3f))
        }
        val zaloTag = TextView(ctx).apply {
            text = tr("Cộng đồng chính thức")
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFF8AB4FF.toInt())
            setPadding(dp(8f), 0, 0, 0)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        zaloBadgeRow.addView(zaloPill)
        zaloBadgeRow.addView(zaloTag)
        zaloCard.addView(zaloBadgeRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val zaloHeading = TextView(ctx).apply {
            text = tr("Nhóm Zalo Hassle Kam.")
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(10f), 0, dp(4f))
        }
        zaloCard.addView(zaloHeading)

        val zaloDesc = TextView(ctx).apply {
            text = tr("Nhận bản cập nhật mới nhất, chia sẻ ảnh và trao đổi trực tiếp.")
            textSize = 12f
            setTextColor(0xFFA8B3C7.toInt())
            setLineSpacing(dpf(1.5f), 1f)
            setPadding(0, 0, 0, dp(11f))
        }
        zaloCard.addView(zaloDesc)

        val linkBox = TextView(ctx).apply {
            text = ZALO_DISPLAY_LINK
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFF7CB4FF.toInt())
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            background = GradientDrawable().apply {
                cornerRadius = dpf(10f)
                setColor(0xFF090D16.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x3360A5FA)
            }
            setPadding(dp(11f), dp(8f), dp(11f), dp(8f))
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                openZaloGroup(ctx)
            }
        }
        zaloCard.addView(linkBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(11f)
        })

        val joinZaloBtn = TextView(ctx).apply {
            text = tr("Tham gia nhóm")
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(0xFF0068FF.toInt())
            }
            setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
            elevation = dpf(4f)
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                IntroSfx.hapticConfirm(ctx)
                openZaloGroup(ctx)
            }
        }
        zaloCard.addView(joinZaloBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ---- THẺ 2: TELEGRAM QR ----
        val tgCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(0xFF111116.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x26FFFFFF)
            }
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        val tgTitle = TextView(ctx).apply {
            text = "Telegram · @HASSLEKAM"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(9f))
        }
        tgCard.addView(tgTitle)
        val tgImgWrap = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.WHITE)
            }
            setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
        }
        val tgIv = ImageView(ctx).apply {
            setImageResource(R.drawable.qr_telegram)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }
        tgImgWrap.addView(tgIv, FrameLayout.LayoutParams(qrSize, qrSize, Gravity.CENTER))
        tgCard.addView(tgImgWrap)
        val tgHint = TextView(ctx).apply {
            text = tr("Quét mã QR")
            textSize = 11f
            setTextColor(0xFF9A9AA8.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(7f), 0, 0)
        }
        tgCard.addView(tgHint)

        // ---- THẺ 3: ỦNG HỘ NHÀ PHÁT TRIỂN QR ----
        val donCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(0xFF111116.toInt())
                setStroke(dp(1.5f).coerceAtLeast(2), 0xFF155EEF.toInt())
            }
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        val donTitle = TextView(ctx).apply {
            text = tr("Ủng hộ nhà phát triển")
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFF47B20.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, dp(9f))
        }
        donCard.addView(donTitle)
        val donImgWrap = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                cornerRadius = dpf(12f)
                setColor(Color.WHITE)
            }
            setPadding(dp(5f), dp(5f), dp(5f), dp(5f))
        }
        val donIv = ImageView(ctx).apply {
            setImageResource(R.drawable.qr_donate)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
        }
        donImgWrap.addView(donIv, FrameLayout.LayoutParams(qrSize, qrSize, Gravity.CENTER))
        donCard.addView(donImgWrap)
        val donHint = TextView(ctx).apply {
            text = tr("Quét mã QR")
            textSize = 11f
            setTextColor(0xFF9A9AA8.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(7f), 0, 0)
        }
        donCard.addView(donHint)

        cardsRow.addView(zaloCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.38f).apply {
            marginEnd = dp(11f)
        })
        cardsRow.addView(tgCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(11f)
        })
        cardsRow.addView(donCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        val centerWrap = FrameLayout(ctx)
        val maxContentW = min(dp(820f), ctx.resources.displayMetrics.widthPixels - dp(40f))
        centerWrap.addView(
            cardsRow,
            FrameLayout.LayoutParams(maxContentW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        val sv = ScrollView(ctx).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(centerWrap, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        shell.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(shell, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Hiệu ứng hiện từng thẻ lần lượt mượt mà
        listOf(zaloCard, tgCard, donCard).forEachIndexed { idx, card ->
            card.alpha = 0f
            card.translationY = dpf(14f)
            card.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(80L + idx * 55L)
                .setDuration(280L)
                .setInterpolator(DecelerateInterpolator(2.0f))
                .start()
        }

        return root
    }
}
