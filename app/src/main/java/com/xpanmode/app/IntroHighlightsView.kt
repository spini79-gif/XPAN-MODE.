package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaPlayer
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * Màn hình "Đáng chú ý" (Highlights) trong trình khởi động — thay thế bước Widget cũ.
 *
 * Gồm 2 giai đoạn nối tiếp mượt mà:
 *  - Giai đoạn 1: Hoạt ảnh điện ảnh `luna. 4I → luna. AI`:
 *      1. Hiện logo `luna.` kèm chữ `4I` trắng sắc nét bên cạnh.
 *      2. Số `4` ngả nghiêng sang trái và kéo dài cạnh ngoài xuống đường cơ sở thành chữ `A`.
 *      3. Ngay khoảnh khắc chạm đất: rung máy phản hồi vật lý + âm trầm bùng sáng + chuyển sắc
 *         `4I → AI` từ trắng sang đỏ rực kèm quầng ánh sáng đỏ phát bùng lên.
 *      4. Giữ trạng thái `luna. AI` rực đỏ ~2 giây rồi mờ dần, chuyển mượt sang slide "Đáng chú ý".
 *  - Giai đoạn 2: Slide "Đáng chú ý" giới thiệu `LUNA.FR` và `Giả lập lá khẩu` kèm 2 khung
 *    video chờ sẵn (chỉ cần gán `VIDEO_RES_LUNA_FR` / `VIDEO_RES_STARBURST` khi có file res/raw).
 */
class IntroHighlightsView(
    context: Context,
    private val onStartShooting: () -> Unit
) : FrameLayout(context) {

    companion object {
        val VIDEO_RES_LUNA_FR: Int = R.raw.intro_luna_fr
        val VIDEO_RES_STARBURST: Int = R.raw.intro_starburst
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()
    private fun dpf(v: Float): Float = v * density

    private val morphView: Luna4iToAiMorphView
    private val slideRoot: LinearLayout
    private val luna4iSlideRoot: View
    private var stopLuna4iHint: (() -> Unit)? = null
    private val iconSlideRoot: LinearLayout
    private val activeVideos = ArrayList<LoopingVideoTextureView>()
    private var chosenIconId: String = AppIconManager.currentIconId(context)

    init {
        setBackgroundColor(0xF6090A0E.toInt())
        isClickable = true
        isFocusable = true

        // Giai đoạn 2: Slide "Đáng chú ý" (ẩn sẵn, hiện mượt sau khi hoạt ảnh Luna. 4I -> AI mờ dần)
        slideRoot = buildHighlightsSlide()
        slideRoot.visibility = GONE
        slideRoot.alpha = 0f
        addView(slideRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Giai đoạn 3: Slide "LUNA. 4I — Bộ lọc màu AI" (đặt ngay sau Đáng chú ý vì cùng thuộc mảng AI)
        val (l4View, l4Stop) = IntroFeatureTourView.createLuna4iAiSlide(
            context = context,
            onContinue = { revealIconPickerSlide() },
            onBack = { backFromLuna4iToHighlights() }
        )
        luna4iSlideRoot = l4View
        stopLuna4iHint = l4Stop
        luna4iSlideRoot.visibility = GONE
        luna4iSlideRoot.alpha = 0f
        addView(luna4iSlideRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Giai đoạn 4: Slide "Biểu tượng ứng dụng" (sau LUNA. 4I)
        iconSlideRoot = buildAppIconSlide()
        iconSlideRoot.visibility = GONE
        iconSlideRoot.alpha = 0f
        addView(iconSlideRoot, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Giai đoạn 1: Hoạt ảnh mở màn Luna. 4I -> AI
        morphView = Luna4iToAiMorphView(context) {
            revealHighlightsSlide()
        }
        addView(morphView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        morphView.startSequence()
    }

    override fun onDetachedFromWindow() {
        morphView.cancelSequence()
        stopLuna4iHint?.invoke()
        for (vv in activeVideos) {
            try { vv.releasePlayer() } catch (_: Throwable) {}
        }
        activeVideos.clear()
        super.onDetachedFromWindow()
    }

    private fun revealHighlightsSlide() {
        morphView.visibility = GONE
        slideRoot.visibility = VISIBLE
        slideRoot.alpha = 0f
        slideRoot.scaleX = 0.965f
        slideRoot.scaleY = 0.965f
        slideRoot.translationY = dpf(14f)
        slideRoot.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(420L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
        for (vv in activeVideos) {
            try { vv.setPlaying(true) } catch (_: Throwable) {}
        }
    }

    private fun replayMorphAnimation() {
        IntroSfx.hapticTick(context)
        for (vv in activeVideos) {
            try { vv.setPlaying(false) } catch (_: Throwable) {}
        }
        slideRoot.animate()
            .alpha(0f)
            .setDuration(200L)
            .withEndAction {
                slideRoot.visibility = GONE
                morphView.visibility = VISIBLE
                morphView.alpha = 1f
                morphView.startSequence()
            }
            .start()
    }

    private fun revealLuna4iSlide() {
        IntroSfx.hapticTick(context)
        IntroSfx.playSlideWhoosh(2)
        for (vv in activeVideos) {
            try { vv.setPlaying(false) } catch (_: Throwable) {}
        }
        slideRoot.animate()
            .alpha(0f)
            .translationX(-dpf(26f))
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator(2f))
            .withEndAction {
                slideRoot.visibility = GONE
                slideRoot.translationX = 0f
                luna4iSlideRoot.visibility = VISIBLE
                luna4iSlideRoot.alpha = 0f
                luna4iSlideRoot.translationX = dpf(28f)
                luna4iSlideRoot.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(320L)
                    .setInterpolator(DecelerateInterpolator(2.2f))
                    .start()
            }
            .start()
    }

    private fun backFromLuna4iToHighlights() {
        IntroSfx.hapticTick(context)
        luna4iSlideRoot.animate()
            .alpha(0f)
            .translationX(dpf(26f))
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f))
            .withEndAction {
                luna4iSlideRoot.visibility = GONE
                luna4iSlideRoot.translationX = 0f
                slideRoot.visibility = VISIBLE
                slideRoot.alpha = 0f
                slideRoot.translationX = -dpf(24f)
                slideRoot.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(300L)
                    .setInterpolator(DecelerateInterpolator(2.2f))
                    .start()
                for (vv in activeVideos) {
                    try { vv.setPlaying(true) } catch (_: Throwable) {}
                }
            }
            .start()
    }

    private fun revealIconPickerSlide() {
        IntroSfx.hapticTick(context)
        luna4iSlideRoot.animate()
            .alpha(0f)
            .translationX(-dpf(26f))
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator(2f))
            .withEndAction {
                luna4iSlideRoot.visibility = GONE
                luna4iSlideRoot.translationX = 0f
                iconSlideRoot.visibility = VISIBLE
                iconSlideRoot.alpha = 0f
                iconSlideRoot.translationX = dpf(28f)
                iconSlideRoot.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(320L)
                    .setInterpolator(DecelerateInterpolator(2.2f))
                    .start()
            }
            .start()
    }

    private fun backToHighlightsSlide() {
        IntroSfx.hapticTick(context)
        iconSlideRoot.animate()
            .alpha(0f)
            .translationX(dpf(26f))
            .setDuration(220L)
            .setInterpolator(DecelerateInterpolator(2f))
            .withEndAction {
                iconSlideRoot.visibility = GONE
                iconSlideRoot.translationX = 0f
                luna4iSlideRoot.visibility = VISIBLE
                luna4iSlideRoot.alpha = 0f
                luna4iSlideRoot.translationX = -dpf(24f)
                luna4iSlideRoot.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(300L)
                    .setInterpolator(DecelerateInterpolator(2.2f))
                    .start()
            }
            .start()
    }

    private fun buildHighlightsSlide(): LinearLayout {
        val ctx = context
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26f), dp(18f), dp(26f), dp(16f))
        }

        // Hàng tiêu đề trên: Badge + Tiêu đề "Đáng chú ý" + nút phát lại hoạt ảnh
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val badge = TextView(ctx).apply {
            text = "LUNA AI · HIGHLIGHTS"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.16f
            setTextColor(0xFFFF453A.toInt())
        }
        val titleTv = TextView(ctx).apply {
            text = tr("Đáng chú ý")
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(2f), 0, dp(2f))
        }
        val subTv = TextView(ctx).apply {
            text = tr("Hai điểm nhấn cốt lõi mới trên phiên bản 8.0 — xem trực tiếp cách hoạt động bên dưới.")
            textSize = 12f
            setTextColor(0xFFA8AEB8.toInt())
        }
        titleCol.addView(badge)
        titleCol.addView(titleTv)
        titleCol.addView(subTv)
        header.addView(titleCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val replayBtn = TextView(ctx).apply {
            text = "↻  " + tr("Xem lại")
            textSize = 11f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(0xFFD0D5DF.toInt())
            setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(0xFF171920.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x26FFFFFF)
            }
            setOnClickListener { replayMorphAnimation() }
        }
        header.addView(replayBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(12f)
        })
        col.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14f)
        })

        // 2 thẻ tính năng nổi bật song song: LUNA.FR & Giả lập lá khẩu
        val cardsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val card1 = buildFeatureCard(
            title = "LUNA.FR",
            tag = "LUNA AI",
            accentColor = 0xFFFF6E24.toInt(),
            description = tr("Trợ lý bố cục AI thời gian thực — nhận diện chủ thể, gợi ý góc chụp và cân bằng khung hình tự động."),
            videoRawRes = VIDEO_RES_LUNA_FR
        )
        val card2 = buildFeatureCard(
            title = tr("Giả lập lá khẩu"),
            tag = "60 FPS",
            accentColor = 0xFFFF3B30.toInt(),
            description = tr("Hiệu ứng tia sao quang học 6–12 cánh theo khẩu độ f/1.8 – f/4, theo dõi mượt 60 FPS từ khung ngắm đến ảnh xuất."),
            videoRawRes = VIDEO_RES_STARBURST
        )
        cardsRow.addView(card1, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        cardsRow.addView(card2, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
            leftMargin = dp(14f)
        })
        col.addView(cardsRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            bottomMargin = dp(14f)
        })

        // Nút "Tiếp tục ›" chuyển sang slide chọn Biểu tượng ứng dụng
        val nextBtn = TextView(ctx).apply {
            text = tr("Tiếp tục ›")
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(30f), dp(10f), dp(30f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(24f)
                setColor(0xFFE82828.toInt())
            }
            setOnClickListener {
                revealLuna4iSlide()
            }
        }
        col.addView(nextBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return col
    }

    private fun buildAppIconSlide(): LinearLayout {
        val ctx = context
        val initialId = AppIconManager.currentIconId(ctx)
        chosenIconId = initialId

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(26f), dp(18f), dp(26f), dp(16f))
        }

        // Hàng tiêu đề trên: Badge + Tiêu đề "Biểu tượng ứng dụng" + nút Quay lại
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        val badge = TextView(ctx).apply {
            text = "NOEL EDITION · APP ICON"
            textSize = 10.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.16f
            setTextColor(0xFFFF453A.toInt())
        }
        val titleTv = TextView(ctx).apply {
            text = tr("Biểu tượng ứng dụng")
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(2f), 0, dp(2f))
        }
        val subTv = TextView(ctx).apply {
            text = tr("Vuốt ngang để chọn biểu tượng ứng dụng yêu thích cho mùa Giáng sinh.")
            textSize = 12f
            setTextColor(0xFFA8AEB8.toInt())
        }
        titleCol.addView(badge)
        titleCol.addView(titleTv)
        titleCol.addView(subTv)
        header.addView(titleCol, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val backBtn = TextView(ctx).apply {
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
            setOnClickListener { backToHighlightsSlide() }
        }
        header.addView(backBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(12f)
        })
        col.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // Vùng trung tâm chứa dải 11 biểu tượng vuốt ngang với lớp mờ hai đầu
        val centerBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val exitHintTv = TextView(ctx).apply {
            text = tr("Có thể thay đổi lại bất cứ lúc nào trong phần Cài đặt.")
            textSize = 11.5f
            setTextColor(0xFF8E95A3.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(16f), dp(10f), dp(16f), 0)
        }

        val startBtn = TextView(ctx).apply {
            text = tr("Bắt đầu chụp ›")
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(30f), dp(10f), dp(30f), dp(10f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(24f)
                setColor(0xFFE82828.toInt())
            }
        }

        val strip = AppIconStripView(
            context = ctx,
            initialIconId = initialId,
            iconSizeDp = 82f,
            edgeFadeColor = 0xF6090A0E.toInt(),
            accentColor = 0xFFFF453A.toInt(),
            labelTextColor = 0xFF9EA5B2.toInt(),
            activeLabelColor = Color.WHITE,
            edgeFadeWidthDp = 48f
        ) { selId, _ ->
            chosenIconId = selId
            val changed = (selId != initialId)
            startBtn.text = if (changed) tr("Đổi biểu tượng & Bắt đầu ›") else tr("Bắt đầu chụp ›")
            exitHintTv.text = if (changed) {
                tr("Ứng dụng sẽ tự thoát sau khi đổi logo · Có thể thay đổi lại trong phần Cài đặt.")
            } else {
                tr("Có thể thay đổi lại bất cứ lúc nào trong phần Cài đặt.")
            }
        }

        centerBox.addView(strip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        centerBox.addView(exitHintTv, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        col.addView(centerBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        startBtn.setOnClickListener {
            IntroSfx.hapticConfirm(ctx)
            IntroSfx.playClosingChord()
            val changed = (chosenIconId != AppIconManager.currentIconId(ctx))
            // Đánh dấu hoàn tất intro trước để lần mở lại sau khi đổi biểu tượng không chạy lại intro
            onStartShooting()
            if (changed) {
                AppIconManager.applyIcon(ctx, chosenIconId, exitAppAfter = true)
            }
        }
        col.addView(startBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12f)
        })
        return col
    }

    private fun buildFeatureCard(
        title: String,
        tag: String,
        accentColor: Int,
        description: String,
        videoRawRes: Int
    ): LinearLayout {
        val ctx = context
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(20f)
                setColor(0xFF14161C.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x24FFFFFF)
            }
        }

        // Khung video giới thiệu phát lặp lại mượt mà bằng TextureView + MediaPlayer (giữ trọn bo góc & hiệu ứng alpha)
        val slotBox = FrameLayout(ctx).apply {
            setBackgroundColor(0xFF0B0C10.toInt())
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setRoundRect(0, 0, v.width, v.height, dpf(14f))
                }
            }
        }
        if (videoRawRes != 0) {
            val vv = LoopingVideoTextureView(ctx, videoRawRes)
            activeVideos.add(vv)
            slotBox.addView(vv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        } else {
            slotBox.addView(
                VideoPlaceholderCanvasView(ctx, accentColor, tr("Video giới thiệu · Sắp cập nhật")),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
        }
        card.addView(slotBox, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
            bottomMargin = dp(10f)
        })

        // Hàng tên tính năng + nhãn phụ (LUNA AI / 60 FPS)
        val nameRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val nameTv = TextView(ctx).apply {
            text = title
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
        }
        val tagTv = TextView(ctx).apply {
            text = tag
            textSize = 9.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            setTextColor(accentColor)
            setPadding(dp(8f), dp(2.5f), dp(8f), dp(2.5f))
            background = GradientDrawable().apply {
                cornerRadius = dpf(10f)
                setColor((accentColor and 0x00FFFFFF) or 0x24000000)
                setStroke(dp(1f).coerceAtLeast(1), (accentColor and 0x00FFFFFF) or 0x55000000)
            }
        }
        nameRow.addView(nameTv, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        nameRow.addView(tagTv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            leftMargin = dp(8f)
        })
        card.addView(nameRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(4f)
        })

        // Mô tả ngắn gọn
        val descTv = TextView(ctx).apply {
            text = description
            textSize = 11.2f
            setTextColor(0xFFA0A7B4.toInt())
            maxLines = 2
            setLineSpacing(dpf(1.5f), 1f)
        }
        card.addView(descTv, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        return card
    }

    /**
     * Khung chờ video phong cách ống ngắm điện ảnh (có dấu góc viewfinder, biểu tượng Play mảnh và nhãn chờ).
     */
    /**
     * Trình phát video lặp vô hạn bằng TextureView + MediaPlayer:
     * - Không bị lỗi xuyên góc bo tròn hay chớp đen như SurfaceView/VideoView khi fade-in.
     * - Tự động tính ma trận tỉ lệ chuẩn (center-crop không méo hình) và phát mượt song song 2 video.
     */
    private class LoopingVideoTextureView(
        context: Context,
        private val rawResId: Int
    ) : TextureView(context), TextureView.SurfaceTextureListener {

        private var mediaPlayer: MediaPlayer? = null
        private var surface: Surface? = null
        private var isPrepared = false
        private var shouldPlay = false
        private var videoW = 0
        private var videoH = 0

        init {
            isOpaque = false
            surfaceTextureListener = this
        }

        fun setPlaying(play: Boolean) {
            shouldPlay = play
            val mp = mediaPlayer ?: return
            if (!isPrepared) return
            try {
                if (play) {
                    if (!mp.isPlaying) mp.start()
                } else {
                    if (mp.isPlaying) mp.pause()
                }
            } catch (_: Throwable) {}
        }

        fun releasePlayer() {
            shouldPlay = false
            isPrepared = false
            try { mediaPlayer?.stop() } catch (_: Throwable) {}
            try { mediaPlayer?.release() } catch (_: Throwable) {}
            mediaPlayer = null
            try { surface?.release() } catch (_: Throwable) {}
            surface = null
        }

        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
            releasePlayerKeepIntent()
            val s = Surface(st)
            surface = s
            val mp = MediaPlayer()
            mediaPlayer = mp
            try {
                val afd = resources.openRawResourceFd(rawResId)
                mp.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                mp.setSurface(s)
                mp.isLooping = true
                mp.setVolume(0f, 0f)
                mp.setOnVideoSizeChangedListener { _, vw, vh ->
                    videoW = vw
                    videoH = vh
                    applyVideoMatrix()
                }
                mp.setOnPreparedListener { player ->
                    isPrepared = true
                    videoW = player.videoWidth
                    videoH = player.videoHeight
                    applyVideoMatrix()
                    player.isLooping = true
                    player.setVolume(0f, 0f)
                    if (shouldPlay) {
                        try { player.start() } catch (_: Throwable) {}
                    } else {
                        // Hiển thị sẵn khung hình đầu sắc nét ngay cả trước khi phát
                        try { player.seekTo(1) } catch (_: Throwable) {}
                    }
                }
                mp.prepareAsync()
            } catch (_: Throwable) {
                releasePlayerKeepIntent()
            }
        }

        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
            applyVideoMatrix()
        }

        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
            releasePlayerKeepIntent()
            return true
        }

        override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}

        private fun releasePlayerKeepIntent() {
            isPrepared = false
            try { mediaPlayer?.stop() } catch (_: Throwable) {}
            try { mediaPlayer?.release() } catch (_: Throwable) {}
            mediaPlayer = null
            try { surface?.release() } catch (_: Throwable) {}
            surface = null
        }

        private fun applyVideoMatrix() {
            val viewW = width.toFloat()
            val viewH = height.toFloat()
            if (viewW <= 0f || viewH <= 0f || videoW <= 0 || videoH <= 0) return
            val viewRatio = viewW / viewH
            val videoRatio = videoW.toFloat() / videoH.toFloat()
            val sx: Float
            val sy: Float
            if (videoRatio > viewRatio) {
                // Video rộng hơn khung nhẹ -> khớp chiều cao, giữ nguyên tỉ lệ
                sx = videoRatio / viewRatio
                sy = 1f
            } else {
                // Video cao hơn khung nhẹ -> khớp chiều rộng, giữ nguyên tỉ lệ
                sx = 1f
                sy = viewRatio / videoRatio
            }
            val m = Matrix()
            m.setScale(sx, sy, viewW * 0.5f, viewH * 0.5f)
            setTransform(m)
        }
    }

    private class VideoPlaceholderCanvasView(
        context: Context,
        private val accentColor: Int,
        private val label: String
    ) : View(context) {
        private val d = resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.1f * d
            color = (accentColor and 0x00FFFFFF) or 0x3A000000
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * d
            strokeCap = Paint.Cap.ROUND
            color = (accentColor and 0x00FFFFFF) or 0x88000000.toInt()
        }
        private val circleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = (accentColor and 0x00FFFFFF) or 0x24000000
        }
        private val circleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.25f * d
            color = (accentColor and 0x00FFFFFF) or 0x99000000.toInt()
        }
        private val playPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xE6FFFFFF.toInt()
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.5f * d
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            color = 0x99CBD2DE.toInt()
        }
        private val rect = RectF()
        private val playPath = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            bgPaint.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(0xFF0E1015.toInt(), 0xFF161318.toInt(), 0xFF0C0D12.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            rect.set(0f, 0f, w, h)
            val rad = 14f * d
            canvas.drawRoundRect(rect, rad, rad, bgPaint)

            // Quầng màu nhẹ ở tâm
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            glowPaint.shader = RadialGradient(
                w * 0.5f, h * 0.45f, max(w, h) * 0.46f,
                intArrayOf((accentColor and 0x00FFFFFF) or 0x26000000, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, rad, rad, glowPaint)

            // Viền bo ngoài
            rect.inset(0.8f * d, 0.8f * d)
            canvas.drawRoundRect(rect, rad, rad, borderPaint)

            // 4 góc viewfinder tinh tế
            val m = 11f * d
            val bLen = 11f * d
            canvas.drawLine(m, m, m + bLen, m, bracketPaint)
            canvas.drawLine(m, m, m, m + bLen, bracketPaint)
            canvas.drawLine(w - m, m, w - m - bLen, m, bracketPaint)
            canvas.drawLine(w - m, m, w - m, m + bLen, bracketPaint)
            canvas.drawLine(m, h - m, m + bLen, h - m, bracketPaint)
            canvas.drawLine(m, h - m, m, h - m - bLen, bracketPaint)
            canvas.drawLine(w - m, h - m, w - m - bLen, h - m, bracketPaint)
            canvas.drawLine(w - m, h - m, w - m, h - m - bLen, bracketPaint)

            // Nút Play ở giữa
            val cx = w * 0.5f
            val cy = h * 0.43f
            val r = min(w, h) * 0.16f.coerceAtMost(21f * d)
            val pr = r.coerceIn(15f * d, 21f * d)
            canvas.drawCircle(cx, cy, pr, circleFill)
            canvas.drawCircle(cx, cy, pr, circleStroke)

            val tri = pr * 0.44f
            playPath.reset()
            playPath.moveTo(cx - tri * 0.55f, cy - tri * 0.86f)
            playPath.lineTo(cx + tri * 0.95f, cy)
            playPath.lineTo(cx - tri * 0.55f, cy + tri * 0.86f)
            playPath.close()
            canvas.drawPath(playPath, playPaint)

            // Nhãn chờ video
            canvas.drawText(label, cx, cy + pr + 18f * d, textPaint)
        }
    }

    /**
     * Hoạt ảnh mở màn `luna. 4I → luna. AI`:
     * - Logo `luna.` (dùng đúng tài nguyên `R.drawable.luna_wordmark_white` của app) đứng bên trái.
     * - Bên phải là `4I` vẽ bằng nét vector mượt hài hòa với độ mảnh của `luna.`.
     * - Số `4` ngả nghiêng sang trái, đồng thời cạnh chéo ngoài kéo dài xuống đường cơ sở tạo thành
     *   chữ `A` (thành `AI`).
     * - Đúng khoảnh khắc ngã chạm đáy: rung máy (`IntroSfx.hapticImpact`), rung nhẹ nét chữ,
     *   `4I → AI` chuyển sắc trắng sang đỏ rực kèm ánh sáng đỏ phát bùng lên.
     * - Giữ ~2 giây rồi mờ dần, gọi `onFinished()` để mở slide "Đáng chú ý".
     */
    private class Luna4iToAiMorphView(
        context: Context,
        private val onFinished: () -> Unit
    ) : View(context) {

        private val d = resources.displayMetrics.density
        private val argbEval = ArgbEvaluator()
        private var lunaBmp: Bitmap? = null
        private var animator: ValueAnimator? = null
        private var impactTriggered = false
        private var finishedCalled = false

        // Thời lượng từng mốc (ms) — tổng ~4200ms
        private val tRevealEnd = 520f       // 0..520ms: luna. + 4I hiện lên
        private val tBeatEnd = 920f         // 520..920ms: dừng nhẹ đọc rõ "luna. 4I"
        private val tAnticipateEnd = 1070f  // 920..1070ms: nhún nhẹ sang phải lấy đà
        private val tMorphEnd = 1580f       // 1070..1580ms: số 4 ngả trái & kéo dài cạnh ngoài -> A
        private val tHoldEnd = 3620f        // 1580..3620ms: giữ sáng đỏ ~2.04s
        private val tTotal = 4240f          // 3620..4240ms: mờ dần toàn bộ chữ

        private var curMs = 0f

        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glowGlyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val burstPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val flarePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dstLuna = RectF()

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
            try {
                val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
                lunaBmp = BitmapFactory.decodeResource(resources, R.drawable.luna_wordmark_white, opts)
            } catch (_: Throwable) {}
        }

        fun startSequence() {
            cancelSequence()
            impactTriggered = false
            finishedCalled = false
            curMs = 0f
            invalidate()

            animator = ValueAnimator.ofFloat(0f, tTotal).apply {
                duration = tTotal.toLong()
                interpolator = LinearInterpolator()
                addUpdateListener { va ->
                    curMs = va.animatedValue as Float
                    if (!impactTriggered && curMs >= tMorphEnd) {
                        impactTriggered = true
                        IntroSfx.hapticImpact(context)
                        IntroSfx.playAiMorphImpact()
                    }
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (!finishedCalled) {
                            finishedCalled = true
                            onFinished()
                        }
                    }
                })
                start()
            }
        }

        fun cancelSequence() {
            animator?.cancel()
            animator = null
        }

        override fun onDetachedFromWindow() {
            cancelSequence()
            lunaBmp?.recycle()
            lunaBmp = null
            super.onDetachedFromWindow()
        }

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
        private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
            val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            // Độ trong suốt tổng thể: hiện dần ở đầu, mờ dần ở cuối
            val fadeIn = smoothstep(0f, tRevealEnd, curMs)
            val fadeOut = 1f - smoothstep(tHoldEnd, tTotal, curMs)
            val masterAlpha = (fadeIn * fadeOut).coerceIn(0f, 1f)
            if (masterAlpha <= 0.002f) return

            val introScale = lerp(0.93f, 1f, 1f - (1f - fadeIn).pow(3f))
            val outroScale = lerp(1f, 1.035f, smoothstep(tHoldEnd, tTotal, curMs))
            val totalScale = introScale * outroScale

            // Tính kích thước tinh gọn, thanh lịch cho cụm "luna. 4I" căn giữa màn hình ngang
            val bmp = lunaBmp
            val logoH = min(h * 0.172f, w * 0.094f).coerceIn(42f * d, 80f * d)
            val logoAspect = if (bmp != null && bmp.height > 0) bmp.width.toFloat() / bmp.height else 2.693f
            val logoW = logoH * logoAspect

            // Đường cơ sở (baseline) của luna_wordmark_white nằm tại 0.903 * logoH, chiều cao chữ cái hoa 4I ~ 0.60 * logoH
            val glyphH = logoH * 0.60f
            val char4W = glyphH * 0.72f
            val charIW = glyphH * 0.28f
            val gapLogoTo4 = logoH * 0.13f
            val gap4ToI = glyphH * 0.22f
            val aiBlockW = char4W + gap4ToI + charIW
            // Hiệu chỉnh nhẹ vì luna_wordmark_white có khoảng trống nhẹ ~4% bên trái/phải
            val visualLogoW = logoW * 0.94f
            val totalW = visualLogoW + gapLogoTo4 + aiBlockW

            val cx = w * 0.5f
            val cy = h * 0.5f

            // Tiến độ ngả trái & biến hình 4 -> A (gạch ngang chéo lên theo góc nghiêng của số 4)
            val antT = smoothstep(tBeatEnd, tAnticipateEnd, curMs)
            val morphRaw = ((curMs - tAnticipateEnd) / (tMorphEnd - tAnticipateEnd)).coerceIn(0f, 1f)
            // Gia tốc rơi theo trọng lực (cubic ease-in rồi khóa chắc lúc chạm đáy)
            val morphT = if (morphRaw < 0.82f) {
                val u = morphRaw / 0.82f
                (u * u * u) * 0.88f
            } else {
                val u = (morphRaw - 0.82f) / 0.18f
                0.88f + (1f - (1f - u).pow(2f)) * 0.12f
            }

            // Chuyển màu trắng -> đỏ rực (bắt đầu rực lên khi số 4 ngả qua nửa đường, đạt đỉnh lúc chạm đất)
            val colorT = smoothstep(tAnticipateEnd + 160f, tMorphEnd + 90f, curMs)
            val whiteCol = 0xFFF7F8FA.toInt()
            val redCol = 0xFFFF2A22.toInt()
            val curGlyphColor = (argbEval.evaluate(colorT, whiteCol, redCol) as Int)

            // Rung nhẹ & nảy vật lý ngay khi số 4 ngã chạm đất
            val sinceImpact = (curMs - tMorphEnd).coerceAtLeast(0f)
            var shakeX = 0f
            var shakeY = 0f
            if (curMs >= tMorphEnd && sinceImpact < 320f) {
                val decay = exp(-sinceImpact / 85f)
                shakeX = -sin(sinceImpact * 0.055f) * 3.0f * d * decay
                shakeY = cos(sinceImpact * 0.048f) * 2.5f * d * decay
            }

            // Quầng ánh sáng đỏ phát bùng lên phía sau cụm AI
            val aiCenterX = cx - totalW * 0.5f + visualLogoW + gapLogoTo4 + aiBlockW * 0.5f
            val aiCenterY = cy + logoH * 0.04f
            drawRedLightBurst(canvas, aiCenterX, aiCenterY, glyphH, curMs, masterAlpha)

            canvas.save()
            canvas.scale(totalScale, totalScale, cx, cy)

            val startX = cx - totalW * 0.5f
            val logoTop = cy - logoH * 0.52f
            val baselineY = logoTop + logoH * 0.903f
            val glyphTop = baselineY - glyphH

            // 1. Vẽ logo luna. nguyên bản
            if (bmp != null) {
                bmpPaint.alpha = (255 * masterAlpha).toInt().coerceIn(0, 255)
                dstLuna.set(startX - logoW * 0.03f, logoTop, startX + logoW * 0.97f, logoTop + logoH)
                canvas.drawBitmap(bmp, null, dstLuna, bmpPaint)
            }

            // 2. Vẽ "4I" biến hình thành "AI" bằng saveLayerAlpha để các nét liền khối 100%, tuyệt đối không lộ điểm ghép khi mờ/hiện
            val x4 = startX + visualLogoW + gapLogoTo4
            val xI = x4 + char4W + gap4ToI

            val strokeW = (glyphH * 0.082f).coerceIn(2.4f * d, 5.2f * d)

            // Quay nguyên khối cả số 4 sang trái (-21°) quanh chân trụ dưới:
            //  - Thanh ngang của số 4 nghiêng chéo lên theo đúng góc quay và GIỮ NGUYÊN nét thừa bên phải.
            //  - Thân đứng bên phải nghiêng thành chân phải chữ A (+21°).
            //  - Cạnh chéo ngoài bên trái quay về góc -20.1° và kéo dài thẳng xuống đường cơ sở thành chân trái chữ A.
            val rotDeg = if (curMs < tAnticipateEnd) {
                lerp(0f, 3.8f, antT)
            } else {
                lerp(3.8f, -21.0f, morphT)
            }
            // Kéo dài cạnh ngoài bên trái thẳng theo phương của chính nó xuống chạm đường cơ sở (1.0 -> 1.209)
            val extT = smoothstep(0.22f, 1.00f, morphT)
            val leftExt = lerp(1.0f, 1.209f, extT)
            // Dịch nhẹ chân trụ sang phải khi số 4 ngả trái để cụm AI cân tâm, không chạm chấm đỏ của luna.
            val footShiftX = lerp(0f, glyphH * 0.12f, morphT)
            // Bù nhẹ chiều cao (1 / cos 21° ≈ 1.07) để đỉnh chữ A bằng đúng đỉnh chữ I
            val rigidScale = lerp(1.0f, 1.065f, morphT)

            // Tọa độ cục bộ của số 4 nguyên khối lấy gốc tại chân trụ dưới (0, 0), chiều cao H = glyphH (trục y hướng xuống)
            val footX = x4 + char4W * 0.72f + footShiftX
            val footY = baselineY
            val apexLX = 0f
            val apexLY = -glyphH
            val cornerLX = -0.54f * glyphH
            val cornerLY = -0.38f * glyphH
            val overhangLX = 0.20f * glyphH   // Giữ nguyên nét thừa bên phải của thanh ngang số 4
            val leftTipLX = apexLX + (cornerLX - apexLX) * leftExt
            val leftTipLY = apexLY + (cornerLY - apexLY) * leftExt

            val iCx = xI + charIW * 0.5f + lerp(0f, glyphH * 0.04f, morphT)
            val serifHalf = charIW * 0.42f

            fun drawCombinedGlyphs(p: Paint) {
                // Số 4 quay nguyên khối sang trái -> Chữ A (giữ nguyên thanh ngang chéo lên kèm nét thừa)
                canvas.save()
                canvas.translate(footX + shakeX, footY + shakeY)
                canvas.scale(rigidScale, rigidScale)
                canvas.rotate(rotDeg)
                // Cạnh chéo ngoài bên trái (kéo dài thẳng xuống đáy thành chân trái chữ A)
                canvas.drawLine(apexLX, apexLY, leftTipLX, leftTipLY, p)
                // Thân đứng bên phải (nghiêng nguyên khối thành chân phải chữ A)
                canvas.drawLine(apexLX, apexLY, 0f, 0f, p)
                // Thanh ngang của số 4 (giữ nguyên độ dài & nét thừa bên phải, nghiêng chéo lên cùng số 4)
                canvas.drawLine(cornerLX, cornerLY, overhangLX, cornerLY, p)
                canvas.restore()

                // Chữ I
                canvas.save()
                canvas.translate(shakeX * 0.45f, shakeY * 0.45f)
                canvas.drawLine(iCx, glyphTop + glyphH * 0.01f, iCx, baselineY, p)
                canvas.drawLine(iCx - serifHalf, glyphTop + glyphH * 0.01f, iCx + serifHalf, glyphTop + glyphH * 0.01f, p)
                canvas.drawLine(iCx - serifHalf, baselineY, iCx + serifHalf, baselineY, p)
                canvas.restore()
            }

            // Lớp hào quang đỏ ôm sát nét chữ AI (vẽ đặc 100% trong saveLayerAlpha để không bị đốm sáng tại giao điểm)
            val glowStrength = smoothstep(tAnticipateEnd + 240f, tMorphEnd + 110f, curMs) * masterAlpha
            val pulse = 1f + 0.14f * sin(sinceImpact * 0.0045f)
            if (glowStrength > 0.01f) {
                val flareBoost = if (curMs >= tMorphEnd) 1f + 0.90f * exp(-sinceImpact / 260f) else 1f
                val glowLayerAlpha = (165f * glowStrength * flareBoost).toInt().coerceIn(0, 255)
                glowGlyphPaint.strokeWidth = strokeW * 1.42f
                glowGlyphPaint.color = 0xFFFF2A22.toInt()
                glowGlyphPaint.maskFilter = BlurMaskFilter(strokeW * 2.1f * pulse, BlurMaskFilter.Blur.NORMAL)
                val gLayer = canvas.saveLayerAlpha(null, glowLayerAlpha)
                drawCombinedGlyphs(glowGlyphPaint)
                canvas.restoreToCount(gLayer)
            } else {
                glowGlyphPaint.maskFilter = null
            }

            // Lớp nét chữ chính (vẽ đặc 100% trong saveLayerAlpha rồi mới áp masterAlpha -> hoàn toàn không lộ điểm ghép)
            glyphPaint.strokeWidth = strokeW
            glyphPaint.color = (curGlyphColor and 0x00FFFFFF) or 0xFF000000.toInt()
            val layerAlpha = (255 * masterAlpha).toInt().coerceIn(0, 255)
            val cLayer = canvas.saveLayerAlpha(null, layerAlpha)
            drawCombinedGlyphs(glyphPaint)
            canvas.restoreToCount(cLayer)

            canvas.restore()
        }

        private fun drawRedLightBurst(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            glyphH: Float,
            nowMs: Float,
            masterAlpha: Float
        ) {
            // Bắt đầu le lói đỏ khi số 4 sắp chạm đất, rồi bùng sáng mạnh ngay tại tMorphEnd
            val preGlow = smoothstep(tAnticipateEnd + 220f, tMorphEnd, nowMs) * 0.35f
            val since = (nowMs - tMorphEnd).coerceAtLeast(0f)
            val burstPeak = if (nowMs >= tMorphEnd) {
                // Bùng nhanh trong 90ms rồi dịu xuống quầng sáng ấm
                val rise = smoothstep(0f, 75f, since)
                val settle = 0.44f + 0.56f * exp(-since / 380f)
                rise * settle
            } else 0f

            val intensity = max(preGlow, burstPeak) * masterAlpha
            if (intensity <= 0.005f) return

            // 1. Quầng sáng tròn tỏa rộng màu đỏ rực
            val radius = glyphH * (1.55f + 1.45f * burstPeak)
            burstPaint.shader = RadialGradient(
                cx, cy, radius.coerceAtLeast(1f),
                intArrayOf(
                    0x00FF3B30 or ((185f * intensity).toInt().coerceIn(0, 255) shl 24),
                    0x00E51C15 or ((95f * intensity).toInt().coerceIn(0, 255) shl 24),
                    0x008A0808 or ((24f * intensity).toInt().coerceIn(0, 255) shl 24),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.36f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, burstPaint)

            // 2. Tia sáng ngang kiểu ống kính điện ảnh (anamorphic red streak) bùng lên lúc va chạm
            if (nowMs >= tMorphEnd && since < 1100f) {
                val flareEnv = smoothstep(0f, 55f, since) * exp(-since / 320f) * masterAlpha
                if (flareEnv > 0.01f) {
                    val halfW = glyphH * (1.8f + 2.4f * (1f - exp(-since / 140f)))
                    val halfH = glyphH * (0.14f + 0.08f * flareEnv)
                    flarePaint.shader = RadialGradient(
                        cx, cy, halfW.coerceAtLeast(1f),
                        intArrayOf(
                            0x00FF5A4E or ((190f * flareEnv).toInt().coerceIn(0, 255) shl 24),
                            0x00E82018 or ((70f * flareEnv).toInt().coerceIn(0, 255) shl 24),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(0f, 0.42f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    canvas.save()
                    canvas.translate(cx, cy)
                    canvas.scale(1f, (halfH / halfW).coerceAtLeast(0.02f))
                    canvas.drawCircle(0f, 0f, halfW, flarePaint)
                    canvas.restore()
                }
            }

            // 3. Vòng sóng ánh sáng đỏ lan tỏa nhẹ khi số 4 ngã thành A
            if (nowMs >= tMorphEnd && since < 680f) {
                val u = (since / 680f).coerceIn(0f, 1f)
                val ringR = glyphH * (0.55f + 2.35f * (1f - (1f - u).pow(3f)))
                val ringA = ((1f - u).pow(1.8f) * 145f * masterAlpha).toInt().coerceIn(0, 255)
                if (ringA > 1) {
                    ringPaint.strokeWidth = (2.6f * (1f - 0.65f * u)) * d
                    ringPaint.color = 0x00FF453A or (ringA shl 24)
                    canvas.drawCircle(cx, cy, ringR, ringPaint)
                }
            }
        }
    }
}
