package com.xpanmode.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.*
import kotlin.random.Random

/**
 * Hoạt ảnh khởi động Yume. toàn màn hình (chiều ngang chuẩn của camera):
 *  0. Nút khởi động màu đỏ giữa màn hình ("Giữ để khởi động") kèm tiếng cạch cơ học + phản hồi rung.
 *  1. Logo "Yume." hiện dần trên nền đen; chữ Y-u-m-e chuyển đỏ rồi bị hút vào chấm đỏ đứng yên.
 *  2. Chấm đỏ tản sáng 3D, phóng mượt từ đúng vị trí ban đầu (không giật), lộn 1 vòng năng động,
 *     chậm lại trên không rồi rơi bụp xuống cạnh dưới.
 *  3. Chạm cạnh tạo gợn sóng mây sáng mịn màu ấm lan rộng hết toàn màn hình (không bị cắt phẳng).
 *  4. 8 ảnh mẫu trôi qua lại quanh "vùng giữa" có lớp blur/hào quang đen tròn mịn tỏa ra xung quanh;
 *     lời chào "Xin chào, nhiếp ảnh gia." + thanh chọn ngôn ngữ dạng ngang gọn đẹp (mờ 2 mép) + nút Xong.
 *  5. Bấm Xong -> ảnh mẫu ẩn dần -> blur khung ngắm XPan thật -> 2 thẻ Chọn chế độ (XPan 64:24 & X2D 4:3).
 */
class LaunchIntroNoelView(
    ctx: Context,
    private val prefs: Prefs,
    private val onPrepareModeBlur: () -> Unit,
    private val onComplete: (chooseX2d: Boolean, langChanged: Boolean) -> Unit
) : FrameLayout(ctx) {

    private val dn = resources.displayMetrics.density
    private fun dp(v: Float) = (v * dn).toInt()
    private fun dpf(v: Float) = v * dn

    private val initialLang = prefs.lang
    private var selectedLangId = prefs.lang

    private val stageView: IntroCanvasView
    private val holdOverlay: FrameLayout
    private val holdBtnView: HoldStartButtonView
    private val holdHintTv: TextView
    private val langOverlay: FrameLayout
    private val centerCol: LinearLayout
    private val greetingText: TextView
    private val langScrollWrap: FrameLayout
    private val langScroll: HorizontalScrollView
    private val langRow: LinearLayout
    private val doneBtn: TextView
    private val modeOverlay: FrameLayout
    private val modeTitleTv: TextView
    private val blackCurtain: View
    private val snowOverlay: NoelSnowOverlayView

    private val langChips = LinkedHashMap<Int, TextView>()
    private var introStarted = false
    private var greetingTriggered = false
    private var finished = false
    private var greetingAnimSeq = 0
    private var featureTourView: IntroFeatureTourView? = null
    private var updateQrOverlay: View? = null
    private var whatsNewOverlay: View? = null
    private var widgetShowcaseOverlay: View? = null
    private var tiltHintOverlay: NoelTiltHintView? = null
    private var tiltHintShown = false
    private var tiltHintDismissed = false
    private var modePicked = false

    init {
        isClickable = true
        isFocusable = true
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)

        // 1. Canvas hoạt ảnh chính
        stageView = IntroCanvasView(ctx)
        addView(stageView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 2. Màn hình nút đỏ "Giữ để khởi động" ngay giữa màn hình
        holdOverlay = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            clipChildren = false
            clipToPadding = false
        }
        val holdCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        holdBtnView = HoldStartButtonView(ctx) {
            onHoldActivated()
        }
        holdCol.addView(holdBtnView, LinearLayout.LayoutParams(dp(120f), dp(120f)))

        holdHintTv = TextView(ctx).apply {
            text = localizedHoldHint()
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(0xFFB8B8C2.toInt())
            letterSpacing = 0.04f
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        }
        holdCol.addView(holdHintTv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        holdOverlay.addView(holdCol, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(holdOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 3. Lớp phủ lời chào + thanh chọn ngôn ngữ ngang gọn đẹp + nút Xong
        langOverlay = FrameLayout(ctx).apply {
            visibility = GONE
            alpha = 0f
            clipChildren = false
            clipToPadding = false
            setPadding(dp(24f), dp(14f), dp(24f), dp(14f))
        }

        centerCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
        }

        greetingText = TextView(ctx).apply {
            textSize = 26f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 2
            setLineSpacing(dpf(4f), 1f)
            alpha = 0f
            translationY = dpf(20f)
            setShadowLayer(dpf(14f), 0f, dpf(2f), 0xE0000000.toInt())
        }
        centerCol.addView(
            greetingText,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(16f)
            }
        )

        // Thanh chọn ngôn ngữ dạng NGANG gọn gàng (chiều cao cố định 56dp, không bao giờ kéo dọc)
        val barH = dp(56f)
        langScrollWrap = FrameLayout(ctx).apply {
            tag = "noel_snow_cap_pill"
            alpha = 0f
            translationY = dpf(16f)
            visibility = GONE
            background = GradientDrawable().apply {
                cornerRadius = dpf(28f)
                setColor(0xEE101015.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x38FFFFFF)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        langScroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setPadding(dp(26f), 0, dp(26f), 0)
        }
        langRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        langScroll.addView(langRow, LayoutParams(LayoutParams.WRAP_CONTENT, barH))
        langScrollWrap.addView(langScroll, LayoutParams(LayoutParams.MATCH_PARENT, barH))

        // Lớp mờ dần ở 2 cạnh trái/phải của thanh ngôn ngữ (chiều cao khớp đúng barH)
        val fadeW = dp(38f)
        val leftFade = View(ctx).apply {
            isClickable = false
            isFocusable = false
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF101015.toInt(), 0xD8101015.toInt(), 0x00101015)
            )
        }
        val rightFade = View(ctx).apply {
            isClickable = false
            isFocusable = false
            background = GradientDrawable(
                GradientDrawable.Orientation.RIGHT_LEFT,
                intArrayOf(0xFF101015.toInt(), 0xD8101015.toInt(), 0x00101015)
            )
        }
        langScrollWrap.addView(leftFade, LayoutParams(fadeW, barH, Gravity.START or Gravity.CENTER_VERTICAL))
        langScrollWrap.addView(rightFade, LayoutParams(fadeW, barH, Gravity.END or Gravity.CENTER_VERTICAL))

        val maxBarW = min(dp(540f), (resources.displayMetrics.widthPixels * 0.72f).toInt())
        centerCol.addView(langScrollWrap, LinearLayout.LayoutParams(maxBarW, barH))

        langOverlay.addView(
            centerCol,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        )

        // Nút Xong ở góc phải bên dưới
        doneBtn = TextView(ctx).apply {
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dpf(24f)
                setColor(0xFFE82828.toInt())
            }
            setPadding(dp(26f), dp(12f), dp(26f), dp(12f))
            elevation = dpf(8f)
            alpha = 0f
            scaleX = 0.88f
            scaleY = 0.88f
            visibility = GONE
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                IntroSfx.hapticConfirm(context)
                transitionToFeatureTour()
            }
        }
        langOverlay.addView(
            doneBtn,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                rightMargin = dp(8f)
                bottomMargin = dp(8f)
            }
        )
        addView(langOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        buildLanguageChips()
        applyGreetingTextImmediate(1f)
        doneBtn.text = tr("Xong")

        // 4. Lớp phủ chọn chế độ trên nền blur giao diện XPan ngang thật
        modeOverlay = FrameLayout(ctx).apply {
            visibility = GONE
            alpha = 0f
            setBackgroundColor(Color.BLACK)
            setPadding(dp(24f), dp(14f), dp(24f), dp(14f))
        }
        val modeCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        modeTitleTv = TextView(ctx).apply {
            text = tr("Chọn chế độ")
            textSize = 23f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(dpf(10f), 0f, dpf(2f), 0xAA000000.toInt())
        }
        modeCol.addView(
            modeTitleTv,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(20f)
            }
        )

        val cardsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        cardsRow.addView(
            buildModeCard(R.drawable.cam_xpan, "XPan 64:24", false),
            LinearLayout.LayoutParams(dp(236f), LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(18f) }
        )
        cardsRow.addView(
            buildModeCard(R.drawable.cam_x2d, "X2D 4:3", true),
            LinearLayout.LayoutParams(dp(236f), LayoutParams.WRAP_CONTENT)
        )
        modeCol.addView(cardsRow, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        modeOverlay.addView(modeCol, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(modeOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 4b. Lớp phủ tuyết vật lý Noel (luôn nổi trên mọi slide, nằm ngay dưới màn đen kết thúc)
        snowOverlay = NoelSnowOverlayView(ctx, this)
        addView(snowOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 5. Màn đen chuyển cảnh mượt vào camera
        blackCurtain = View(ctx).apply {
            setBackgroundColor(Color.BLACK)
            visibility = GONE
            alpha = 0f
        }
        addView(blackCurtain, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // Né vùng camera nốt ruồi (cutout) ở mọi cạnh
        setOnApplyWindowInsetsListener { _, insets ->
            val cut = if (Build.VERSION.SDK_INT >= 28) insets.displayCutout else null
            val padL = max(dp(24f), (cut?.safeInsetLeft ?: 0) + dp(12f))
            val padR = max(dp(24f), (cut?.safeInsetRight ?: 0) + dp(12f))
            val padT = max(dp(14f), (cut?.safeInsetTop ?: 0) + dp(8f))
            val padB = max(dp(14f), (cut?.safeInsetBottom ?: 0) + dp(8f))
            langOverlay.setPadding(padL, padT, padR, padB)
            modeOverlay.setPadding(padL, padT, padR, padB)
            insets
        }
    }

    private fun onHoldActivated() {
        if (introStarted) return
        introStarted = true
        IntroSfx.playHoldComplete()
        triggerHaptic(confirm = true)

        holdOverlay.animate()
            .alpha(0f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .withEndAction {
                holdOverlay.visibility = GONE
                stageView.startTimeline()
            }
            .start()
    }

    /** Tạo tiếng "cạch" cơ học giòn gọn như công tắc máy ảnh bằng AudioTrack (không cần file âm thanh ngoài). */
    private fun playMechanicalClick(strong: Boolean) {
        Thread {
            try {
                val sr = 44100
                val durMs = if (strong) 34 else 24
                val n = (sr * durMs) / 1000
                val pcm = ShortArray(n)
                val amp = if (strong) 0.92 else 0.65
                for (i in 0 until n) {
                    val t = i.toDouble() / sr
                    // Xung kim loại sắc (2.6kHz + 4.4kHz) tắt rất nhanh + tiếng thân máy ấm (320Hz)
                    val envHi = exp(-t * 420.0)
                    val envLo = exp(-t * 140.0)
                    val clickHi = sin(2.0 * PI * 2650.0 * t) * 0.55 + sin(2.0 * PI * 4400.0 * t) * 0.35
                    val clickLo = sin(2.0 * PI * 320.0 * t) * 0.50
                    val sample = (clickHi * envHi + clickLo * envLo) * amp
                    pcm[i] = (sample.coerceIn(-1.0, 1.0) * 32767.0).toInt().toShort()
                }
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setSampleRate(sr)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(n * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                track.write(pcm, 0, n)
                track.play()
                Thread.sleep((durMs + 45).toLong())
                track.stop()
                track.release()
            } catch (_: Throwable) {}
        }.start()
    }

    private fun triggerHaptic(confirm: Boolean) {
        try {
            performHapticFeedback(
                if (confirm) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.CLOCK_TICK
            )
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    if (confirm) {
                        vib.vibrate(VibrationEffect.createWaveform(longArrayOf(0L, 26L, 38L, 18L), intArrayOf(0, 220, 0, 160), -1))
                    } else {
                        vib.vibrate(VibrationEffect.createOneShot(22L, 175))
                    }
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(if (confirm) 35L else 18L)
                }
            }
        } catch (_: Throwable) {}
    }

    /** Rung nhẹ có nhịp lan tỏa ngay khoảnh khắc chấm đỏ rơi chạm cạnh đáy tạo gợn sóng. */
    private fun triggerWaveImpactHaptic() {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= 26) {
                    vib.vibrate(
                        VibrationEffect.createWaveform(
                            longArrayOf(0L, 30L, 22L, 48L),
                            intArrayOf(0, 230, 0, 95),
                            -1
                        )
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(45L)
                }
            }
        } catch (_: Throwable) {}
    }

    private fun localizedHoldHint(): String = when (I18n.activeLang) {
        I18n.VI -> "Giữ để khởi động"
        I18n.ES -> "Mantén pulsado para iniciar"
        I18n.RU -> "Удерживайте для запуска"
        I18n.AR -> "اضغط مطولاً للبدء"
        I18n.ID -> "Tahan untuk memulai"
        I18n.MS -> "Tahan untuk bermula"
        I18n.ZH -> "长按以启动"
        I18n.TH -> "กดค้างเพื่อเริ่มต้น"
        I18n.FA -> "برای شروع نگه دارید"
        I18n.JA -> "長押しで起動"
        I18n.TR -> "Başlatmak için basılı tutun"
        else -> "Hold to start"
    }

    private fun buildModeCard(resId: Int, label: String, isX2d: Boolean): View {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dpf(22f)
                setColor(0xD616161B.toInt())
                setStroke(dp(1.2f).coerceAtLeast(1), 0x42FFFFFF)
            }
            setPadding(dp(16f), dp(16f), dp(16f), dp(14f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                if (modePicked) return@setOnClickListener
                IntroSfx.hapticConfirm(context)
                modePicked = true
                IntroSfx.playModeSelect()
                it.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).withEndAction {
                    it.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                }.start()
                showBeta2WhatsNewStep(isX2d)
            }
        }
        val iv = ImageView(context).apply {
            setImageResource(resId)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = false
        }
        card.addView(iv, LinearLayout.LayoutParams(dp(184f), dp(116f)))
        val tv = TextView(context).apply {
            text = label
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        }
        card.addView(tv, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return card
    }

    private fun buildLanguageChips() {
        langRow.removeAllViews()
        langChips.clear()

        fun addChip(id: Int, label: String) {
            val tv = TextView(context).apply {
                text = label
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(15f), dp(8f), dp(15f), dp(8f))
                setOnClickListener {
                    if (selectedLangId == id) return@setOnClickListener
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    IntroSfx.hapticTick(context)
                    IntroSfx.playLangTick()
                    selectedLangId = id
                    prefs.lang = id
                    I18n.init(id)
                    updateChipStyles(animatedId = id)
                    scrollChipToCenter(this)
                    animateLanguageSwitch()
                }
            }
            langChips[id] = tv
            langRow.addView(
                tv,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = dp(4f)
                    marginEnd = dp(4f)
                }
            )
        }

        addChip(I18n.AUTO, tr("Tự động"))
        for (item in I18n.LANGUAGES) {
            addChip(item.id, item.nativeName)
        }
        updateChipStyles(animatedId = null)
    }

    private fun scrollChipToCenter(chip: View) {
        langScroll.post {
            val targetX = (chip.left + chip.width / 2) - langScroll.width / 2
            langScroll.smoothScrollTo(max(0, targetX), 0)
        }
    }

    private fun updateChipStyles(animatedId: Int?) {
        langChips[I18n.AUTO]?.text = tr("Tự động")
        for ((id, tv) in langChips) {
            val active = id == selectedLangId
            tv.setTextColor(if (active) Color.WHITE else 0xFFD0D0D8.toInt())
            tv.typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
            tv.background = GradientDrawable().apply {
                cornerRadius = dpf(18f)
                setColor(if (active) 0x38E82828 else 0x1AFFFFFF)
                setStroke(
                    dp(if (active) 1.5f else 1f).coerceAtLeast(1),
                    if (active) 0xFFE82828.toInt() else 0x26FFFFFF
                )
            }
            if (animatedId != null && id == animatedId) {
                tv.animate().cancel()
                tv.scaleX = 0.92f
                tv.scaleY = 0.92f
                tv.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(220L)
                    .setInterpolator(OvershootInterpolator(1.3f))
                    .start()
            }
        }
    }

    private fun localizedGreeting(): String = when (I18n.activeLang) {
        I18n.VI -> "Xin chào, nhiếp ảnh gia."
        I18n.ES -> "Hola, fotógrafo."
        I18n.RU -> "Привет, фотограф."
        I18n.AR -> "مرحباً أيها المصور."
        I18n.ID -> "Halo, fotografer."
        I18n.MS -> "Helo, jurugambar."
        I18n.ZH -> "你好，摄影师。"
        I18n.TH -> "สวัสดี ช่างภาพ."
        I18n.FA -> "سلام، عکاس."
        I18n.JA -> "こんにちは、フォトグラファー。"
        I18n.TR -> "Merhaba, fotoğrafçı."
        else -> "Hello, photographer."
    }

    private fun buildGreetingSpannable(dotAlpha: Float): SpannableString {
        val full = localizedGreeting()
        val span = SpannableString(full)
        val dotA = (dotAlpha.coerceIn(0f, 1f) * 255f).toInt()
        val dotColor = (dotA shl 24) or 0xE82828
        if (full.isNotEmpty()) {
            span.setSpan(ForegroundColorSpan(dotColor), full.length - 1, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return span
    }

    private fun applyGreetingTextImmediate(dotAlpha: Float) {
        greetingText.text = buildGreetingSpannable(dotAlpha)
    }

    /** Chuyển ngôn ngữ mượt: mờ nhẹ chữ cũ -> tự động lùi xuống/nâng lên khi 1-2 dòng -> hiện mượt chữ mới. */
    private fun animateLanguageSwitch() {
        val seq = ++greetingAnimSeq
        greetingText.animate().cancel()
        greetingText.animate()
            .alpha(0f)
            .translationY(-dpf(6f))
            .setDuration(115L)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .withEndAction {
                if (seq != greetingAnimSeq) return@withEndAction
                val trAnim = AutoTransition().apply {
                    duration = 260L
                    interpolator = DecelerateInterpolator(2.0f)
                }
                TransitionManager.beginDelayedTransition(centerCol, trAnim)
                applyGreetingTextImmediate(1f)
                doneBtn.text = tr("Xong")
                modeTitleTv.text = tr("Chọn chế độ")

                greetingText.translationY = dpf(8f)
                greetingText.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(220L)
                    .setInterpolator(DecelerateInterpolator(2.0f))
                    .start()
            }
            .start()
    }

    private fun triggerGreetingAndLanguageUi() {
        if (greetingTriggered) return
        greetingTriggered = true
        // Ẩn tạm tuyết phủ trên thanh ngôn ngữ ngay từ đầu để không bao giờ lóe lên trước lớp blur
        snowOverlay.suppressUiCaps = true
        langOverlay.visibility = VISIBLE
        langOverlay.alpha = 1f
        applyGreetingTextImmediate(0f)

        greetingText.alpha = 0f
        greetingText.translationY = dpf(24f)
        greetingText.animate()
            .alpha(1f)
            .translationY(dpf(14f))
            .setDuration(520L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()

        ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = 340L
            duration = 500L
            addUpdateListener { anim ->
                applyGreetingTextImmediate(anim.animatedValue as Float)
            }
            start()
        }

        postDelayed({
            if (finished) return@postDelayed
            val trAnim = AutoTransition().apply {
                duration = 460L
                interpolator = DecelerateInterpolator(2.2f)
            }
            TransitionManager.beginDelayedTransition(centerCol, trAnim)

            greetingText.animate()
                .translationY(0f)
                .setDuration(460L)
                .setInterpolator(DecelerateInterpolator(2.2f))
                .start()

            langScrollWrap.visibility = VISIBLE
            langScrollWrap.alpha = 0f
            langScrollWrap.translationY = dpf(14f)
            langScrollWrap.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(460L)
                .setInterpolator(DecelerateInterpolator(2.2f))
                .start()

            doneBtn.visibility = VISIBLE
            doneBtn.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(440L)
                .setInterpolator(OvershootInterpolator(1.1f))
                .start()

            langChips[selectedLangId]?.let { scrollChipToCenter(it) }
            if (!finished && !tiltHintShown && langOverlay.visibility == VISIBLE) {
                showTiltHintOverlay()
            }
        }, 1120L)
    }

    private fun showTiltHintOverlay() {
        if (tiltHintShown || finished) return
        tiltHintShown = true
        tiltHintDismissed = false
        snowOverlay.suppressUiCaps = true

        val useGpuBlur = Build.VERSION.SDK_INT >= 31
        if (useGpuBlur) {
            try {
                val blur = RenderEffect.createBlurEffect(dpf(14f), dpf(14f), Shader.TileMode.CLAMP)
                stageView.setRenderEffect(blur)
                langOverlay.setRenderEffect(blur)
            } catch (_: Throwable) {}
        }

        val hint = NoelTiltHintView(context, hasBackdropBlur = useGpuBlur) {
            dismissTiltHint()
        }.apply {
            alpha = 0f
        }
        tiltHintOverlay = hint
        // Đưa lớp blur hướng dẫn lên TRÊN cùng (ngay trên cả snowOverlay, dưới blackCurtain)
        val insertIdx = indexOfChild(blackCurtain).coerceAtLeast(0)
        addView(hint, insertIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        hint.animate()
            .alpha(1f)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()

        val shownAtMs = SystemClock.uptimeMillis()
        val baseTilt = snowOverlay.currentTiltX()
        snowOverlay.onTiltListener = { curTilt ->
            if (!tiltHintDismissed && (SystemClock.uptimeMillis() - shownAtMs) >= 450L) {
                if (abs(curTilt - baseTilt) > 0.20f || abs(curTilt) > 0.26f) {
                    post { dismissTiltHint() }
                }
            }
        }
    }

    private fun dismissTiltHint() {
        if (tiltHintDismissed) return
        tiltHintDismissed = true
        snowOverlay.onTiltListener = null
        snowOverlay.suppressUiCaps = false
        val hint = tiltHintOverlay ?: return
        tiltHintOverlay = null
        hint.stop()
        hint.isClickable = false
        try { performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) } catch (_: Throwable) {}
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                stageView.setRenderEffect(null)
                langOverlay.setRenderEffect(null)
            } catch (_: Throwable) {}
        }
        hint.animate()
            .alpha(0f)
            .scaleX(1.04f)
            .scaleY(1.04f)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .withEndAction { removeView(hint) }
            .start()
    }

    private fun transitionToFeatureTour() {
        doneBtn.isEnabled = false
        langOverlay.animate()
            .alpha(0f)
            .setDuration(260L)
            .withEndAction { langOverlay.visibility = GONE }
            .start()
        stageView.animate()
            .alpha(0f)
            .setDuration(480L)
            .setInterpolator(DecelerateInterpolator(1.6f))
            .withEndAction {
                stageView.stopAndRelease()
                stageView.visibility = GONE
            }
            .start()

        // Chuyển thẳng sang màn giới thiệu XPan ngay lập tức (không còn khoảng trống đen ở giữa)
        val tour = IntroFeatureTourView(context) {
            showUpdateQrStep()
        }
        tour.alpha = 0f
        featureTourView = tour
        val insertIdx = indexOfChild(modeOverlay).coerceAtLeast(0)
        addView(tour, insertIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        tour.requestApplyInsets()
        tour.startTour()
        tour.animate()
            .alpha(1f)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    /** Bước Tham gia nhóm (dùng chung giao diện với Cài đặt) hiện ngay trước khi chọn chế độ chụp. */
    private fun showUpdateQrStep() {
        IntroSfx.playUpdatePopup()
        featureTourView?.let { tour ->
            tour.animate()
                .alpha(0f)
                .setDuration(260L)
                .withEndAction {
                    tour.stopAndCleanup()
                    removeView(tour)
                    featureTourView = null
                }
                .start()
        }

        val rootQr = CommunityGroup.buildView(context, tr("Xong")) {
            IntroSfx.playLangTick()
            showModePickerOverlay()
        }

        rootQr.alpha = 0f
        rootQr.scaleX = 0.94f
        rootQr.scaleY = 0.94f
        rootQr.translationY = dpf(20f)
        updateQrOverlay = rootQr
        val insertIdx = indexOfChild(modeOverlay).coerceAtLeast(0)
        addView(rootQr, insertIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rootQr.requestApplyInsets()
        rootQr.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setStartDelay(100L)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
    }

    private fun showModePickerOverlay() {
        updateQrOverlay?.let { qr ->
            qr.animate()
                .alpha(0f)
                .scaleX(0.95f)
                .scaleY(0.95f)
                .setDuration(220L)
                .withEndAction {
                    removeView(qr)
                    updateQrOverlay = null
                }
                .start()
        }
        onPrepareModeBlur()
        modeTitleTv.text = tr("Chọn chế độ")

        featureTourView?.let { tour ->
            tour.animate()
                .alpha(0f)
                .setDuration(320L)
                .withEndAction {
                    tour.stopAndCleanup()
                    removeView(tour)
                    featureTourView = null
                }
                .start()
        }

        modeOverlay.visibility = VISIBLE
        modeOverlay.alpha = 0f
        modeOverlay.scaleX = 0.95f
        modeOverlay.scaleY = 0.95f
        modeOverlay.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setStartDelay(120L)
            .setDuration(380L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    /** Bước cuối cùng sau khi chọn chế độ chụp: màn toàn màn hình "Có gì mới" phiên bản Beta 2. */
    private fun showBeta2WhatsNewStep(isX2d: Boolean) {
        if (whatsNewOverlay != null) return
        modeOverlay.animate()
            .alpha(0f)
            .scaleX(0.96f)
            .scaleY(0.96f)
            .setDuration(220L)
            .withEndAction { modeOverlay.visibility = GONE }
            .start()

        val wn = WhatsNew.buildView(context, tr("Tiếp tục ›")) {
            IntroSfx.hapticTick(context)
            showWidgetShowcaseStep(isX2d)
        }
        wn.alpha = 0f
        wn.scaleX = 0.96f
        wn.scaleY = 0.96f
        wn.translationY = dpf(18f)
        whatsNewOverlay = wn
        val curtainIdx = indexOfChild(snowOverlay).coerceAtLeast(0)
        addView(wn, curtainIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        wn.requestApplyInsets()
        wn.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setStartDelay(90L)
            .setDuration(300L)
            .setInterpolator(DecelerateInterpolator(2.2f))
            .start()
    }

    /** Bước "Đáng chú ý" (thay thế bước Widget): hoạt ảnh Luna. 4I → AI rồi mở slide giới thiệu LUNA.FR & Giả lập lá khẩu. */
    private fun showWidgetShowcaseStep(isX2d: Boolean) {
        if (widgetShowcaseOverlay != null) return
        whatsNewOverlay?.let { wn ->
            wn.animate()
                .alpha(0f)
                .scaleX(0.96f)
                .scaleY(0.96f)
                .setDuration(220L)
                .withEndAction {
                    removeView(wn)
                    whatsNewOverlay = null
                }
                .start()
        }

        val root = IntroHighlightsView(context) {
            finishWithMode(isX2d)
        }
        root.alpha = 0f
        widgetShowcaseOverlay = root
        val curtainIdx = indexOfChild(snowOverlay).coerceAtLeast(0)
        addView(root, curtainIdx, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        root.animate()
            .alpha(1f)
            .setStartDelay(80L)
            .setDuration(260L)
            .setInterpolator(DecelerateInterpolator(2.0f))
            .start()
    }

    private fun finishWithMode(isX2d: Boolean) {
        if (finished) return
        finished = true
        // Đưa lớp tuyết lên trên cùng để rơi thưa dần rồi ẩn mượt khi chuyển vào màn hình camera
        snowOverlay.bringToFront()
        snowOverlay.beginGentleFadeOut(1750L) {
            post { (parent as? ViewGroup)?.removeView(this@LaunchIntroNoelView) }
        }
        blackCurtain.visibility = VISIBLE
        blackCurtain.alpha = 0f
        blackCurtain.animate()
            .alpha(1f)
            .setDuration(250L)
            .withEndAction {
                // Nhả chặn chạm ngay để người dùng thao tác camera mượt mà trong lúc tuyết còn rơi thưa dần
                isClickable = false
                isFocusable = false
                stageView.visibility = GONE
                langOverlay.visibility = GONE
                modeOverlay.visibility = GONE
                whatsNewOverlay?.let { removeView(it); whatsNewOverlay = null }
                widgetShowcaseOverlay?.let { removeView(it); widgetShowcaseOverlay = null }
                val langChanged = prefs.lang != initialLang
                onComplete(isX2d, langChanged)
                blackCurtain.animate()
                    .alpha(0f)
                    .setStartDelay(100L)
                    .setDuration(360L)
                    .setListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            blackCurtain.visibility = GONE
                        }
                    })
                    .start()
            }
            .start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        snowOverlay.onHostTouch(ev.x, ev.y, ev.actionMasked)
        return super.dispatchTouchEvent(ev)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        holdBtnView.stop()
        featureTourView?.stopAndCleanup()
        snowOverlay.onTiltListener = null
        tiltHintOverlay?.stop()
        snowOverlay.stopAndRelease()
        stageView.stopAndRelease()
    }

    // ------------------------------------------------------------------ Nút đỏ "Giữ để khởi động"

    private inner class HoldStartButtonView(
        ctx: Context,
        private val onCompleted: () -> Unit
    ) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val arcRect = RectF()
        private var progress = 0f
        private var holding = false
        private var done = false
        private var holdStartMs = 0L
        private var breathStartMs = SystemClock.uptimeMillis()
        private var active = true

        private val holdDurationMs = 650f

        fun stop() {
            active = false
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (done) return true
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    holding = true
                    holdStartMs = SystemClock.uptimeMillis() - (progress * holdDurationMs).toLong()
                    IntroSfx.playHoldPress()
                    triggerHaptic(confirm = false)
                    animate().scaleX(0.91f).scaleY(0.91f).setDuration(110L).start()
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (holding && !done) {
                        holding = false
                        animate().scaleX(1f).scaleY(1f).setDuration(180L).setInterpolator(OvershootInterpolator(1.2f)).start()
                        invalidate()
                    }
                    return true
                }
            }
            return true
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val now = SystemClock.uptimeMillis()

            if (holding && !done) {
                progress = ((now - holdStartMs) / holdDurationMs).coerceIn(0f, 1f)
                if (progress >= 1f) {
                    done = true
                    holding = false
                    post { onCompleted() }
                }
            } else if (!done && progress > 0f) {
                progress = max(0f, progress - 0.06f)
            }

            val breath = 0.5f + 0.5f * sin((now - breathStartMs) / 700.0).toFloat()
            val btnR = min(w, h) * 0.30f

            // Hào quang đỏ thở nhẹ phía sau nút
            val auraR = btnR * (1.55f + 0.16f * breath + 0.25f * progress)
            val auraA = (68 + (38 * breath).toInt() + (60 * progress).toInt()).coerceIn(0, 220)
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                cx, cy, auraR,
                intArrayOf((auraA shl 24) or 0xFF362E, ((auraA / 3) shl 24) or 0xE82828, 0x00E82828),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, auraR, p)
            p.shader = null

            // Vòng viền nền mờ
            val ringR = btnR + dpf(9f)
            p.style = Paint.Style.STROKE
            p.strokeWidth = dpf(2.5f)
            p.strokeCap = Paint.Cap.ROUND
            p.color = 0x33FFFFFF
            c.drawCircle(cx, cy, ringR, p)

            // Vòng tiến trình giữ màu đỏ sáng
            if (progress > 0.005f) {
                p.color = 0xFFFF4638.toInt()
                p.strokeWidth = dpf(3.2f)
                arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR)
                c.drawArc(arcRect, -90f, 360f * progress, false, p)
            }

            // Nút tròn đỏ 3D bóng nhẹ
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                cx - btnR * 0.28f, cy - btnR * 0.28f, btnR * 1.38f,
                intArrayOf(0xFFFF6455.toInt(), 0xFFE82828.toInt(), 0xFFA41212.toInt()),
                floatArrayOf(0f, 0.54f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, btnR, p)
            p.shader = null

            // Vòng sáng mảnh trong lõi nút tạo cảm giác nút bấm máy ảnh
            p.style = Paint.Style.STROKE
            p.strokeWidth = dpf(1.2f)
            p.color = 0x45FFFFFF
            c.drawCircle(cx, cy, btnR - dpf(4f), p)

            if (active && !done) {
                postInvalidateOnAnimation()
            }
        }
    }

    // ------------------------------------------------------------------ Canvas hoạt ảnh ngang

    private inner class IntroCanvasView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        private val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val clipPath = Path()
        private val tmpRect = RectF()
        private val imgMatrix = Matrix()
        private val shaderMatrix = Matrix()

        private var timelineActive = false
        private var sfxLogoPlayed = false
        private var sfxSuckPlayed = false
        private var waveImpactVibrated = false
        private var snowBurstTriggered = false
        private var prevDragX = 0f
        private var ornamentTiltDeg = 0f
        private var running = true
        private var startMs = 0L
        private var lastFrameMs = 0L

        // Pha tương tác kéo chấm đỏ tự do sau khi hút chữ Yume xong:
        // 0 = Logo Yume -> hút vào chấm đỏ; 1 = Chấm đỏ ở giữa, kéo tự do; 2 = Đã thả tại vùng đáy giữa -> bay lên & rơi tạo sóng
        private var stagePhase = 0
        private var interactiveStartMs = 0L
        private var launchStartMs = 0L

        private var dotPosInit = false
        private var dragX = 0f
        private var dragY = 0f
        private var dragOffX = 0f
        private var dragOffY = 0f
        private var dragging = false
        private var wasInTriggerZone = false
        private var edgeGlow = 0f
        private var hintAlpha = 1f
        private var curDotR = 0f

        private var launchX0 = 0f
        private var launchY0 = 0f
        private var launchR0 = 0f

        private val sampleBitmaps = ArrayList<Bitmap>()
        private val floaters = ArrayList<FloatingPhoto>()
        private var floatersInit = false
        private var centerMaskShader: RadialGradient? = null
        private var maskW = 0
        private var maskH = 0

        private val letters = arrayOf("Y", "u", "m", "e")
        private val letterWidths = FloatArray(4)
        private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val srcRect = Rect()
        private val dstRect = RectF()
        private val yumeCuts = floatArrayOf(0f, 0.3236f, 0.4819f, 0.8056f, 1f)
        private var yumeWordmark: Bitmap? = null
        private var yumeGlow: Bitmap? = null
        private val yumeLetterGlows = arrayOfNulls<Bitmap>(4)
        private val yumeGlowPadFx = floatArrayOf(0.4828f, 0.9825f, 0.4828f, 0.8000f)
        private val yumeGlowPadFy = 0.3182f

        init {
            try {
                yumeWordmark = BitmapFactory.decodeResource(resources, R.drawable.yume_wordmark_white)
                yumeGlow = BitmapFactory.decodeResource(resources, R.drawable.yume_wordmark_glow)
                val lgIds = intArrayOf(R.drawable.yume_glow_0, R.drawable.yume_glow_1, R.drawable.yume_glow_2, R.drawable.yume_glow_3)
                for (i in 0..3) yumeLetterGlows[i] = BitmapFactory.decodeResource(resources, lgIds[i])
            } catch (_: Throwable) {}
            val resIds = intArrayOf(
                R.drawable.intro_p1, R.drawable.intro_p2, R.drawable.intro_p3, R.drawable.intro_p4,
                R.drawable.intro_p5, R.drawable.intro_p6, R.drawable.intro_p7, R.drawable.intro_p8,
                R.drawable.intro_p9, R.drawable.intro_p10, R.drawable.intro_p11, R.drawable.intro_p12,
                R.drawable.intro_p13, R.drawable.intro_p14
            )
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
            for (id in resIds) {
                try {
                    BitmapFactory.decodeResource(resources, id, opts)?.let { sampleBitmaps.add(it) }
                } catch (_: Throwable) {}
            }
        }

        fun startTimeline() {
            timelineActive = true
            stagePhase = 0
            dotPosInit = false
            dragging = false
            wasInTriggerZone = false
            edgeGlow = 0f
            hintAlpha = 0f
            waveImpactVibrated = false
            startMs = SystemClock.uptimeMillis()
            lastFrameMs = startMs
            postInvalidateOnAnimation()
        }

        fun stopAndRelease() {
            running = false
            for (b in sampleBitmaps) {
                if (!b.isRecycled) b.recycle()
            }
            sampleBitmaps.clear()
            yumeWordmark?.let { if (!it.isRecycled) it.recycle() }; yumeWordmark = null
            yumeGlow?.let { if (!it.isRecycled) it.recycle() }; yumeGlow = null
            for (i in 0..3) { yumeLetterGlows[i]?.let { if (!it.isRecycled) it.recycle() }; yumeLetterGlows[i] = null }
        }

        private fun ss(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private fun blendColor(c0: Int, c1: Int, t: Float): Int {
            val k = t.coerceIn(0f, 1f)
            val r = (((c0 shr 16) and 255) + (((c1 shr 16) and 255) - ((c0 shr 16) and 255)) * k).toInt()
            val g = (((c0 shr 8) and 255) + (((c1 shr 8) and 255) - ((c0 shr 8) and 255)) * k).toInt()
            val b = ((c0 and 255) + ((c1 and 255) - (c0 and 255)) * k).toInt()
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        private fun isInBottomCenterTriggerZone(x: Float, y: Float, w: Float, h: Float): Boolean {
            if (w <= 0f || h <= 0f) return false
            val cx = w * 0.5f
            return abs(x - cx) <= w * 0.25f && y >= h * 0.74f
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!timelineActive || stagePhase != 1) return false
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return false
            val shortSide = min(w, h)
            val interactiveR = shortSide * 0.056f
            val grabR = max(interactiveR * 2.9f, dpf(58f))

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val dist = hypot(event.x - dragX, event.y - dragY)
                    if (dist <= grabR) {
                        dragging = true
                        dragOffX = dragX - event.x
                        dragOffY = dragY - event.y
                        IntroSfx.hapticTick(context)
                        parent?.requestDisallowInterceptTouchEvent(true)
                        postInvalidateOnAnimation()
                        return true
                    }
                    return false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    val margin = max(interactiveR * 0.85f, dpf(14f))
                    dragX = (event.x + dragOffX).coerceIn(margin, w - margin)
                    dragY = (event.y + dragOffY).coerceIn(margin, h - margin * 0.65f)
                    val inZone = isInBottomCenterTriggerZone(dragX, dragY, w, h)
                    if (inZone && !wasInTriggerZone) {
                        IntroSfx.hapticTick(context)
                    }
                    wasInTriggerZone = inZone
                    postInvalidateOnAnimation()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return false
                    dragging = false
                    val inZone = event.actionMasked == MotionEvent.ACTION_UP &&
                        isInBottomCenterTriggerZone(dragX, dragY, w, h)
                    wasInTriggerZone = false
                    if (inZone) {
                        // Thả tay đúng vùng ánh sáng đáy giữa -> phóng nhanh lên trên rồi rơi tạo gợn sóng
                        stagePhase = 2
                        launchStartMs = SystemClock.uptimeMillis()
                        launchX0 = dragX
                        launchY0 = dragY
                        launchR0 = if (curDotR > 1f) curDotR else interactiveR
                        IntroSfx.hapticTick(context)
                    }
                    postInvalidateOnAnimation()
                    return true
                }
            }
            return dragging
        }

        private fun initFloaters(w: Float, h: Float) {
            floaters.clear()
            if (sampleBitmaps.isEmpty()) return
            val count = min(8, sampleBitmaps.size)
            for (i in 0 until count) {
                val fp = FloatingPhoto(i)
                spawnFloater(fp, w, h, initial = true, slot = i)
                floaters.add(fp)
            }
            floatersInit = true
        }

        private fun spawnFloater(fp: FloatingPhoto, w: Float, h: Float, initial: Boolean, slot: Int = 0) {
            val rng = Random(SystemClock.uptimeMillis() + fp.bmpIdx * 9973L + slot * 31L)
            val shortSide = min(w, h)
            val baseSize = shortSide * (0.27f + rng.nextFloat() * 0.08f)
            fp.w = baseSize * 1.18f
            fp.h = baseSize * 0.96f
            fp.rot = (rng.nextFloat() - 0.5f) * 12f
            fp.rotVel = (rng.nextFloat() - 0.5f) * 3.8f
            fp.lifeAlpha = 0f

            // 4 làn trôi qua lại trên màn hình ngang: 2 làn trên, 2 làn dưới quanh "vùng giữa"
            val lane = if (initial) slot % 4 else rng.nextInt(4)
            val laneYNorm = when (lane) {
                0 -> 0.13f + rng.nextFloat() * 0.05f
                1 -> 0.24f + rng.nextFloat() * 0.04f
                2 -> 0.76f + rng.nextFloat() * 0.04f
                else -> 0.87f + rng.nextFloat() * 0.05f
            }
            fp.baseY = h * laneYNorm
            fp.bobAmp = dpf(7f + rng.nextFloat() * 9f)
            fp.bobFreq = 0.80f + rng.nextFloat() * 0.65f
            fp.phase = rng.nextFloat() * 2f * PI.toFloat()

            val dir = if (lane % 2 == 0) 1f else -1f
            val spd = dpf(46f + rng.nextFloat() * 36f)
            fp.vx = dir * spd
            fp.vy = (rng.nextFloat() - 0.5f) * dpf(5f)

            if (initial) {
                val pairIdx = slot / 4
                fp.x = w * (0.16f + pairIdx * 0.64f + (rng.nextFloat() - 0.5f) * 0.16f)
            } else {
                fp.x = if (dir > 0f) -fp.w * 0.30f else w + fp.w * 0.30f
            }
            fp.y = fp.baseY + sin(fp.phase) * fp.bobAmp
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            c.drawColor(Color.BLACK)
            if (!timelineActive) return

            val now = SystemClock.uptimeMillis()
            val dt = ((now - lastFrameMs) / 1000f).coerceIn(0.001f, 0.05f)
            lastFrameMs = now
            val t = (now - startMs) / 1000f

            val cx = w * 0.5f
            val cy = h * 0.5f
            val shortSide = min(w, h)

            // Logo chữ viết tay "Yume." chuẩn phông Luna (giữ đúng nét vẽ & vị trí chấm đỏ)
            val wm = yumeWordmark?.takeIf { !it.isRecycled }
            val gw = yumeGlow?.takeIf { !it.isRecycled }
            val logoSize = shortSide * 0.138f
            val wordH: Float
            val wordW: Float
            val dotR0: Float
            val wordLeft: Float
            val wordTop: Float
            val baselineY: Float
            val dotX0: Float
            val dotY0: Float
            if (wm != null) {
                wordH = shortSide * 0.215f
                wordW = wordH * (wm.width.toFloat() / wm.height.coerceAtLeast(1).toFloat())
                dotR0 = (wordH * 0.046f).coerceAtLeast(dpf(4.2f))
                val dotOffX = wordW * 0.0572f
                val fullW = wordW + dotOffX + dotR0
                wordLeft = cx - fullW * 0.5f
                wordTop = cy - wordH * 0.5f
                baselineY = cy + wordH * 0.16f
                dotX0 = wordLeft + wordW + dotOffX
                dotY0 = wordTop + wordH * 0.6474f
            } else {
                textPaint.textSize = logoSize
                var totalWordW = 0f
                for (i in 0..3) {
                    letterWidths[i] = textPaint.measureText(letters[i])
                    totalWordW += letterWidths[i]
                }
                wordH = logoSize
                wordW = totalWordW
                dotR0 = logoSize * 0.098f
                val dotGap = logoSize * 0.12f
                val fullW = totalWordW + dotGap + dotR0 * 2f
                wordLeft = cx - fullW * 0.5f
                wordTop = cy - wordH * 0.5f
                baselineY = cy + logoSize * 0.34f
                dotX0 = wordLeft + totalWordW + dotGap + dotR0
                dotY0 = baselineY - dotR0 * 0.92f
            }
            val interactiveR = shortSide * 0.056f

            // Âm thanh pha 0–1
            if (t >= 0.06f && !sfxLogoPlayed) {
                sfxLogoPlayed = true
                IntroSfx.playLogoBloom()
            }
            if (t >= 1.22f && !sfxSuckPlayed) {
                sfxSuckPlayed = true
                IntroSfx.playLetterSuck(context)
            }

            // Chuyển từ pha hút chữ (0) sang pha tương tác kéo tự do (1) ngay khi hút xong (t >= 1.95s)
            if (stagePhase == 0 && t >= 1.95f) {
                stagePhase = 1
                interactiveStartMs = now
                dragX = dotX0
                dragY = dotY0
                dotPosInit = true
            }

            // ----------------------------------------------------------
            // PHA 0 (0.0s – 1.95s): Logo "Yume." viết tay hiện dần -> phát sáng đỏ rực toả ánh sáng xung quanh -> hút gọn vào chấm đỏ
            // ----------------------------------------------------------
            if (stagePhase == 0) {
                val fadeIn = ss(0.05f, 0.78f, t)
                val logoScale = 0.94f + 0.06f * fadeIn
                val redMix = ss(0.85f, 1.24f, t)
                val glowFadeOut = 1f - ss(1.24f, 1.84f, t)
                val ambientRed = redMix * glowFadeOut * fadeIn

                // 1. Vầng ánh sáng đỏ phát ra không gian xung quanh logo khi chữ chuyển đỏ
                if (ambientRed > 0.01f) {
                    val auraR = max(wordW * 1.18f, wordH * 1.95f) * (0.86f + 0.24f * redMix)
                    val aCore = (ambientRed * 112f).toInt().coerceIn(0, 255)
                    val aMid = (ambientRed * 58f).toInt().coerceIn(0, 255)
                    val aOut = (ambientRed * 20f).toInt().coerceIn(0, 255)
                    paint.style = Paint.Style.FILL
                    paint.alpha = 255
                    paint.shader = RadialGradient(
                        cx, cy, auraR.coerceAtLeast(1f),
                        intArrayOf(
                            Color.argb(aCore, 255, 28, 28),
                            Color.argb(aMid, 224, 16, 16),
                            Color.argb(aOut, 165, 8, 8),
                            0x00000000
                        ),
                        floatArrayOf(0f, 0.34f, 0.68f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    shaderMatrix.reset()
                    shaderMatrix.setScale(1.32f, 0.78f, cx, cy)
                    paint.shader.setLocalMatrix(shaderMatrix)
                    c.drawRect(0f, 0f, w, h, paint)
                    paint.shader = null
                }

                // Màu nét chữ khi phát sáng đỏ: đỏ rực pha lõi sáng nhẹ để tạo cảm giác tự phát quang
                val col = blendColor(Color.WHITE, 0xFFFF2B2B.toInt(), redMix)

                if (wm != null) {
                    val wordCy = wordTop + wordH * 0.5f
                    val padFx = 0.1778f
                    val padFy = 0.3636f
                    val padX = wordW * padFx
                    val padY = wordH * padFy

                    // Khi chưa bắt đầu hút (t < 1.22s): vẽ liền khối sắc nét tuyệt đối + lớp hào quang đỏ toả từ chính nét chữ
                    if (t < 1.22f) {
                        c.save()
                        c.translate(cx, wordCy)
                        c.scale(logoScale, logoScale)
                        c.translate(-cx, -wordCy)

                        if (gw != null && redMix > 0.01f) {
                            // Lớp toả sáng đỏ rộng quanh nét chữ
                            glowPaint.colorFilter = PorterDuffColorFilter(0xFFFF1E1E.toInt(), PorterDuff.Mode.SRC_IN)
                            glowPaint.alpha = (fadeIn * redMix * 235f).toInt().coerceIn(0, 255)
                            dstRect.set(wordLeft - padX, wordTop - padY, wordLeft + wordW + padX, wordTop + wordH + padY)
                            c.drawBitmap(gw, null, dstRect, glowPaint)

                            // Lớp lõi sáng đỏ ấm sát nét chữ tạo độ rực neon
                            glowPaint.colorFilter = PorterDuffColorFilter(0xFFFF6B5E.toInt(), PorterDuff.Mode.SRC_IN)
                            glowPaint.alpha = (fadeIn * redMix * 125f).toInt().coerceIn(0, 255)
                            val tightX = padX * 0.88f
                            val tightY = padY * 0.88f
                            dstRect.set(wordLeft - tightX, wordTop - tightY, wordLeft + wordW + tightX, wordTop + wordH + tightY)
                            c.drawBitmap(gw, null, dstRect, glowPaint)
                        }

                        logoPaint.colorFilter = PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN)
                        logoPaint.alpha = (fadeIn * 255f).toInt().coerceIn(0, 255)
                        dstRect.set(wordLeft, wordTop, wordLeft + wordW, wordTop + wordH)
                        c.drawBitmap(wm, null, dstRect, logoPaint)
                        c.restore()
                    } else {
                        // Pha hút chữ (1.22s – 1.95s): hút lần lượt e -> m -> u -> Y vào chấm đỏ giống hệt hoạt ảnh cũ, kèm hào quang đỏ bay theo từng chữ
                        val wmW = wm.width
                        val wmH = wm.height

                        for (i in 0..3) {
                            val f0 = yumeCuts[i]
                            val f1 = yumeCuts[i + 1]
                            val segLeft = wordLeft + wordW * f0
                            val segW = wordW * (f1 - f0)
                            val lx0 = segLeft + segW * 0.5f

                            val order = 3 - i
                            val s0 = 1.22f + order * 0.085f
                            val s1 = s0 + 0.42f
                            val sp = ss(s0, s1, t)
                            val pull = sp * sp
                            val a = fadeIn * (1f - ss(0.68f, 1.0f, sp))
                            if (a > 0.01f) {
                                val px = lx0 + (dotX0 - lx0) * pull
                                val py = wordCy + (dotY0 - wordCy) * pull
                                val sc = logoScale * (1f - 0.92f * pull)

                                c.save()
                                c.translate(px, py)
                                c.scale(sc, sc)

                                val lg = yumeLetterGlows[i]?.takeIf { !it.isRecycled }
                                if (lg != null && redMix > 0.01f) {
                                    val gHalfW = segW * (0.5f + yumeGlowPadFx[i])
                                    val gHalfH = wordH * (0.5f + yumeGlowPadFy)
                                    dstRect.set(-gHalfW, -gHalfH, gHalfW, gHalfH)
                                    glowPaint.colorFilter = PorterDuffColorFilter(0xFFFF2020.toInt(), PorterDuff.Mode.SRC_IN)
                                    glowPaint.alpha = (a * redMix * 225f).toInt().coerceIn(0, 255)
                                    c.drawBitmap(lg, null, dstRect, glowPaint)
                                }

                                val sx0 = (wmW * f0).toInt().coerceIn(0, wmW - 1)
                                val sx1 = (wmW * f1).toInt().coerceIn(sx0 + 1, wmW)
                                srcRect.set(sx0, 0, sx1, wmH)
                                dstRect.set(-segW * 0.5f, -wordH * 0.5f, segW * 0.5f, wordH * 0.5f)
                                logoPaint.colorFilter = PorterDuffColorFilter(col, PorterDuff.Mode.SRC_IN)
                                logoPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                                c.drawBitmap(wm, srcRect, dstRect, logoPaint)
                                c.restore()
                            }
                        }
                    }
                } else {
                    var xCur = wordLeft
                    for (i in 0..3) {
                        val lw = letterWidths[i]
                        val lx0 = xCur + lw * 0.5f
                        xCur += lw
                        val order = 3 - i
                        val s0 = 1.22f + order * 0.085f
                        val s1 = s0 + 0.42f
                        val sp = ss(s0, s1, t)
                        val pull = sp * sp
                        val a = fadeIn * (1f - ss(0.68f, 1.0f, sp))
                        if (a > 0.01f) {
                            val px = lx0 + (dotX0 - lx0) * pull
                            val py = baselineY + (dotY0 + logoSize * 0.30f - baselineY) * pull
                            val sc = logoScale * (1f - 0.92f * pull)
                            c.save()
                            c.translate(px, py)
                            c.scale(sc, sc)
                            textPaint.color = col
                            textPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                            c.drawText(letters[i], 0f, 0f, textPaint)
                            c.restore()
                        }
                    }
                }
                val absorbPulse = sin(ss(1.22f, 1.88f, t) * PI.toFloat())
                val rNow = dotR0 * (1f + 0.38f * absorbPulse)
                val glowNow = max(redMix * 0.55f, ss(1.55f, 1.95f, t))
                drawGlowingDot(c, dotX0, dotY0, rNow, fadeIn, glowNow)
            }

            // ----------------------------------------------------------
            // PHA 1 (TƯƠNG TÁC): Chấm đỏ lướt ra giữa màn hình, phóng lớn & cho kéo tự do
            // - Chỉ báo hoạt ảnh không ngôn ngữ (vòng sóng + 4 mũi tên hướng)
            // - Đưa sát vùng đáy giữa mới hiện ánh sáng báo hiệu thả tay; các cạnh khác không hiện
            // - Thả ngoài vùng đáy giữa -> chấm đỏ tự đàn hồi quay về chính giữa
            // ----------------------------------------------------------
            if (stagePhase == 1) {
                val itSec = (now - interactiveStartMs) / 1000f
                val settle = ss(0f, 0.48f, itSec)
                if (!dotPosInit) {
                    dragX = dotX0
                    dragY = dotY0
                    dotPosInit = true
                }
                if (!dragging) {
                    if (itSec < 0.48f) {
                        // Lướt liền mạch tuyệt đối từ chính vị trí dấu chấm sau chữ Yume ra giữa màn hình (0ms nhấp nháy)
                        dragX = dotX0 + (cx - dotX0) * settle
                        dragY = dotY0 + (cy - dotY0) * settle
                    } else {
                        // Sau khi thả tay ngoài vùng đáy giữa -> đàn hồi mượt về chính giữa màn hình
                        val follow = min(1f, dt * 8.5f)
                        dragX += (cx - dragX) * follow
                        dragY += (cy - dragY) * follow
                    }
                }

                // Tính độ sáng báo hiệu ở cạnh đáy giữa (chỉ xuất hiện khi kéo lại gần vùng đáy giữa)
                val proxX = 1f - ss(w * 0.16f, w * 0.28f, abs(dragX - cx))
                val proxY = ss(h * 0.58f, h * 0.84f, dragY)
                val targetGlow = if (dragging) (proxX * proxY).coerceIn(0f, 1f) else 0f
                edgeGlow += (targetGlow - edgeGlow) * min(1f, dt * 12f)

                val targetHint = if (dragging || itSec < 0.34f) 0f else 1f
                hintAlpha += (targetHint - hintAlpha) * min(1f, dt * 6.5f)

                // 1. Hiệu ứng ánh sáng ấm dưới cạnh đáy ngang khi kéo chấm đỏ lại gần vùng kích hoạt
                if (edgeGlow > 0.01f) {
                    drawBottomEdgeActivationGlow(c, cx, h, w, h, edgeGlow, itSec)
                }

                // 2. Chỉ báo hoạt ảnh không ngôn ngữ (vòng sóng lan nhẹ + 4 mũi tên hướng quanh chấm đỏ)
                if (hintAlpha > 0.01f) {
                    drawFreeDragAffordance(c, dragX, dragY, interactiveR, hintAlpha * settle, itSec)
                }

                // 3. Chấm đỏ phóng to xong -> xoay nhanh 1 vòng biến thành quả cầu Noel 3D phát sáng đỏ-vàng-cam
                val breath = sin(itSec * 3.1f)
                val inZone = dragging && isInBottomCenterTriggerZone(dragX, dragY, w, h)
                val zoneBoost = if (inZone) 1.12f + 0.04f * sin(itSec * 12f) else if (dragging) 1.07f else (1f + 0.035f * breath)
                curDotR = (dotR0 + (interactiveR - dotR0) * settle) * zoneBoost
                val glowStr = if (inZone) 1.42f else if (dragging) 1.22f else (1.02f + 0.16f * breath)

                val dragVelX = if (dt > 0.001f) ((dragX - prevDragX) / dt) else 0f
                prevDragX = dragX
                val targetTilt = (dragVelX / dpf(900f)).coerceIn(-1f, 1f) * 20f
                ornamentTiltDeg += (targetTilt - ornamentTiltDeg) * min(1f, dt * 11f)

                val spinStart = 0.50f
                val spinDur = 0.44f
                val spinU = ((itSec - spinStart) / spinDur).coerceIn(0f, 1f)
                if (itSec < spinStart) {
                    drawGlowingDot(c, dragX, dragY, curDotR, 1f, glowStr)
                } else if (spinU < 1f) {
                    val easeSpin = 1f - (1f - spinU).pow(2.2f)
                    val flipCos = cos(easeSpin * PI.toFloat() * 2f)
                    val sx = abs(flipCos).coerceAtLeast(0.10f)
                    val popScale = 1f + 0.14f * sin(easeSpin * PI.toFloat())
                    val flashEnv = (1f - abs(spinU - 0.50f) * 4.2f).coerceIn(0f, 1f)
                    if (flashEnv > 0.01f) {
                        val fr = curDotR * (2.1f + 2.2f * spinU)
                        val fa = (flashEnv * 215f).toInt().coerceIn(0, 255)
                        paint.style = Paint.Style.FILL
                        paint.shader = RadialGradient(
                            dragX, dragY, max(1f, fr),
                            intArrayOf((fa shl 24) or 0xFFE680, ((fa * 2 / 3) shl 24) or 0xFF7B1A, 0x00E82828),
                            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
                        )
                        c.drawCircle(dragX, dragY, fr, paint)
                        paint.shader = null
                    }
                    c.save()
                    c.translate(dragX, dragY)
                    c.rotate(sin(easeSpin * PI.toFloat() * 2f) * 14f)
                    c.scale(sx * popScale, popScale)
                    if (spinU < 0.50f) {
                        drawGlowingDot(c, 0f, 0f, curDotR, 1f, glowStr * 1.15f)
                    } else {
                        drawNoelOrnament3D(c, 0f, 0f, curDotR, 1f, glowStr * 1.15f, itSec)
                    }
                    c.restore()
                } else {
                    c.save()
                    c.translate(dragX, dragY)
                    c.rotate(ornamentTiltDeg + sin(itSec * 2.1f) * 2.5f)
                    drawNoelOrnament3D(c, 0f, 0f, curDotR, 1f, glowStr, itSec)
                    c.restore()
                }
            }

            // ----------------------------------------------------------
            // PHA 2 (SAU KHI THẢ TAY TẠI ĐÁY GIỮA):
            // Chấm đỏ bay vút nhanh lên trên -> chững nhẹ -> rơi xuống tạo gợn sóng ánh sáng + lời chào
            // ----------------------------------------------------------
            if (stagePhase == 2) {
                val lt = (now - launchStartMs) / 1000f

                // 8 ảnh mẫu trôi qua lại + lớp mặt nạ tròn đen mịn (từ lt >= 1.18s)
                if (lt >= 1.18f) {
                    if (!floatersInit || (maskW != 0 && maskW != width)) {
                        initFloaters(w, h)
                    }
                    val galleryReveal = ss(1.24f, 2.15f, lt)
                    val safeRx = w * 0.36f
                    val safeRy = h * 0.30f
                    val edgePad = dpf(14f)

                    for (fp in floaters) {
                        fp.x += fp.vx * dt
                        fp.baseY += fp.vy * dt
                        fp.phase += fp.bobFreq * dt
                        fp.y = fp.baseY + sin(fp.phase) * fp.bobAmp
                        fp.rot += fp.rotVel * dt
                        if (fp.rot > 12f || fp.rot < -12f) fp.rotVel = -fp.rotVel
                        fp.lifeAlpha = min(1f, fp.lifeAlpha + dt * 1.35f)

                        val dx = (fp.x - cx) / safeRx
                        val dy = (fp.y - cy) / safeRy
                        val d2 = dx * dx + dy * dy
                        if (d2 < 1.22f && d2 > 0.001f) {
                            val pushDirY = if (fp.y < cy) -1f else 1f
                            fp.baseY += pushDirY * (1.22f - d2) * dpf(52f) * dt
                        }

                        val distX = min(fp.x, w - fp.x)
                        val distY = min(fp.y, h - fp.y)
                        val edgeAlphaX = ss(-fp.w * 0.32f, edgePad + fp.w * 0.42f, distX)
                        val edgeAlphaY = ss(-fp.h * 0.20f, edgePad + fp.h * 0.35f, distY)
                        val a = galleryReveal * fp.lifeAlpha * edgeAlphaX * edgeAlphaY * 0.84f

                        val outX = (fp.vx > 0f && fp.x > w + fp.w * 0.40f) || (fp.vx < 0f && fp.x < -fp.w * 0.40f)
                        val outY = fp.y < -fp.h * 0.35f || fp.y > h + fp.h * 0.35f
                        if (outX || outY) {
                            spawnFloater(fp, w, h, initial = false)
                            continue
                        }
                        if (a > 0.01f && fp.bmpIdx < sampleBitmaps.size) {
                            val bmp = sampleBitmaps[fp.bmpIdx]
                            if (!bmp.isRecycled) {
                                c.save()
                                c.translate(fp.x, fp.y)
                                c.rotate(fp.rot)
                                tmpRect.set(-fp.w * 0.5f, -fp.h * 0.5f, fp.w * 0.5f, fp.h * 0.5f)
                                clipPath.reset()
                                clipPath.addRoundRect(tmpRect, dpf(12f), dpf(12f), Path.Direction.CW)
                                c.clipPath(clipPath)
                                imgPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
                                val sc = max(fp.w / bmp.width, fp.h / bmp.height)
                                imgMatrix.reset()
                                imgMatrix.postTranslate(-bmp.width * 0.5f, -bmp.height * 0.5f)
                                imgMatrix.postScale(sc, sc)
                                c.drawBitmap(bmp, imgMatrix, imgPaint)
                                c.restore()
                            }
                        }
                    }

                    if (centerMaskShader == null || maskW != width || maskH != height) {
                        maskW = width; maskH = height
                        val mr = max(w * 0.44f, h * 0.60f)
                        centerMaskShader = RadialGradient(
                            cx, cy, mr,
                            intArrayOf(
                                0xFF000000.toInt(),
                                0xFC000000.toInt(),
                                0xE8000000.toInt(),
                                0x99000000.toInt(),
                                0x38000000,
                                0x00000000
                            ),
                            floatArrayOf(0f, 0.38f, 0.56f, 0.74f, 0.89f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    paint.alpha = 255
                    paint.style = Paint.Style.FILL
                    shaderMatrix.reset()
                    shaderMatrix.setScale(1.18f, 0.86f, cx, cy)
                    centerMaskShader?.setLocalMatrix(shaderMatrix)
                    paint.shader = centerMaskShader
                    c.drawRect(0f, 0f, w, h, paint)
                    paint.shader = null
                }

                // Quỹ đạo chấm đỏ: 0..0.34s bay vút nhanh lên đỉnh -> 0.34..0.46s chững nhẹ -> 0.46..0.72s rơi xuống cạnh đáy
                val apexY = h * 0.18f
                if (lt < 0.76f) {
                    val dotX: Float
                    val dotY: Float
                    val dotR: Float
                    val dotA: Float
                    if (lt < 0.34f) {
                        val u = (lt / 0.34f).coerceIn(0f, 1f)
                        val easeOut = 1f - (1f - u).pow(3f)
                        dotX = launchX0 + (cx - launchX0) * easeOut
                        dotY = launchY0 + (apexY - launchY0) * easeOut
                        dotR = launchR0 * (1f - 0.18f * easeOut)
                        dotA = 1f
                        // Vệt sáng đuổi nhẹ khi bay vút lên
                        for (k in 1..3) {
                            val tu = (u - k * 0.065f).coerceAtLeast(0f)
                            val te = 1f - (1f - tu).pow(3f)
                            val tx = launchX0 + (cx - launchX0) * te
                            val ty = launchY0 + (apexY - launchY0) * te
                            drawGlowingDot(c, tx, ty, dotR * (1f - k * 0.22f), 0.30f / k, 0.85f)
                        }
                    } else if (lt < 0.46f) {
                        val u = ((lt - 0.34f) / 0.12f).coerceIn(0f, 1f)
                        dotX = cx
                        dotY = apexY - dpf(7f) * sin(u * PI.toFloat())
                        dotR = launchR0 * (0.82f + 0.08f * sin(u * PI.toFloat()))
                        dotA = 1f
                    } else {
                        val u = ((lt - 0.46f) / 0.26f).coerceIn(0f, 1f)
                        val fall = u * u * u
                        dotX = cx
                        dotY = apexY + (h - apexY + launchR0 * 0.5f) * fall
                        dotR = launchR0 * (0.82f - 0.16f * fall)
                        dotA = 1f - ss(0.84f, 1f, u)
                    }
                    if (dotA > 0.01f) {
                        c.save()
                        c.translate(dotX, dotY)
                        val spinFlight = if (lt < 0.34f) (lt / 0.34f) * 360f else if (lt < 0.46f) sin(((lt - 0.34f) / 0.12f) * PI.toFloat()) * 14f else 0f
                        c.rotate(spinFlight)
                        drawNoelOrnament3D(c, 0f, 0f, dotR, dotA, 1.32f, lt)
                        c.restore()
                    }
                }

                // Chạm đáy tạo âm thanh + rung + bùng nổ mảng tuyết trắng mịn, hạt tuyết, bông tuyết + gợn sóng ánh sáng màu Noel
                if (lt >= 0.70f && !waveImpactVibrated) {
                    waveImpactVibrated = true
                    IntroSfx.playDotDropImpact(context)
                    post { triggerWaveImpactHaptic() }
                }
                if (lt >= 0.70f && !snowBurstTriggered) {
                    snowBurstTriggered = true
                    post { snowOverlay.triggerImpactBurst(cx, h) }
                }
                if (lt in 0.72f..2.75f) {
                    val u = ((lt - 0.72f) / 2.03f).coerceIn(0f, 1f)
                    val fadeEnv = ss(0f, 0.09f, u) * (1f - ss(0.45f, 1.0f, u))
                    if (fadeEnv > 0.004f) {
                        drawNoelFestiveWave(c, cx, h, w, h, u, fadeEnv)
                    }
                }

                if (lt >= 1.65f && !greetingTriggered) {
                    post { triggerGreetingAndLanguageUi() }
                }
            }

            if (running) {
                postInvalidateOnAnimation()
            }
        }

        /** Chỉ báo hoạt ảnh không ngôn ngữ quanh chấm đỏ: vòng sóng lan nhẹ + 4 mũi tên hướng báo hiệu kéo tự do. */
        private fun drawFreeDragAffordance(c: Canvas, x: Float, y: Float, r: Float, alpha: Float, tSec: Float) {
            val a = alpha.coerceIn(0f, 1f)
            if (a <= 0.01f) return

            // 1. Hai vòng sóng đồng tâm lan tỏa nhẹ nhàng quanh chấm đỏ
            paint.style = Paint.Style.STROKE
            paint.shader = null
            for (k in 0..1) {
                val cycle = ((tSec * 0.58f + k * 0.5f) % 1f)
                val ringR = r * (1.35f + 1.45f * cycle)
                val ringA = (a * (1f - cycle) * (1f - cycle) * 115f).toInt().coerceIn(0, 255)
                if (ringA > 2) {
                    paint.strokeWidth = dpf(1.4f)
                    paint.color = (ringA shl 24) or 0xFF7B6B
                    c.drawCircle(x, y, ringR, paint)
                }
            }

            // 2. Bốn mũi tên chevron tinh tế ở 4 hướng (Trái / Trên / Phải / Dưới) nhịp thở ra vào
            val pulse = 0.5f + 0.5f * sin(tSec * 3.2f)
            val dist = r * (1.85f + 0.34f * pulse)
            val arm = dpf(5.2f)
            val chevA = (a * (95f + 95f * pulse)).toInt().coerceIn(0, 255)
            paint.strokeWidth = dpf(1.9f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = (chevA shl 24) or 0xFFFFFF

            val dirs = arrayOf(
                floatArrayOf(-1f, 0f),
                floatArrayOf(0f, -1f),
                floatArrayOf(1f, 0f),
                floatArrayOf(0f, 1f)
            )
            for (dVec in dirs) {
                val dx = dVec[0]
                val dy = dVec[1]
                val tipX = x + dx * dist
                val tipY = y + dy * dist
                // Vector vuông góc
                val px = -dy
                val py = dx
                val p1x = tipX - dx * arm + px * arm * 0.85f
                val p1y = tipY - dy * arm + py * arm * 0.85f
                val p2x = tipX - dx * arm - px * arm * 0.85f
                val p2y = tipY - dy * arm - py * arm * 0.85f
                c.drawLine(p1x, p1y, tipX, tipY, paint)
                c.drawLine(p2x, p2y, tipX, tipY, paint)
            }
            paint.strokeCap = Paint.Cap.BUTT
            paint.strokeJoin = Paint.Join.MITER
            paint.alpha = 255
        }

        /** Hiệu ứng ánh sáng ấm hiện lên ngay cạnh đáy ngang giữa màn hình khi đưa chấm đỏ lại gần. */
        private fun drawBottomEdgeActivationGlow(c: Canvas, cx: Float, bottomY: Float, w: Float, h: Float, glow: Float, tSec: Float) {
            val g = glow.coerceIn(0f, 1f)
            val shimmer = 0.92f + 0.08f * sin(tSec * 7.5f)
            val e = (g * shimmer).coerceIn(0f, 1f)
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            // Quầng ánh sáng ấm lan lên từ cạnh đáy giữa (chỉ gói gọn trong vùng đáy giữa)
            val rx = w * (0.24f + 0.13f * g)
            val ry = h * (0.17f + 0.14f * g)
            val aCore = (e * 220f).toInt().coerceIn(0, 255)
            val aMid = (e * 145f).toInt().coerceIn(0, 255)
            val aEdge = (e * 62f).toInt().coerceIn(0, 255)
            val sGlow = RadialGradient(
                cx, bottomY, max(1f, ry),
                intArrayOf(
                    (aCore shl 24) or 0xFFE27E,
                    (aMid shl 24) or 0xFF6B28,
                    (aEdge shl 24) or 0xE82828,
                    0x00E82828
                ),
                floatArrayOf(0f, 0.35f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(rx / max(1f, ry), 1f, cx, bottomY)
            sGlow.setLocalMatrix(shaderMatrix)
            paint.shader = sGlow
            c.drawRect(0f, bottomY - ry * 1.4f, w, bottomY, paint)

            // Vệt sáng mảnh sắc nét chạy dọc mép đáy giữa làm điểm neo báo hiệu thả tay
            val barHalfW = w * (0.16f + 0.08f * g)
            val barH = dpf(4.5f)
            val barA = (e * 235f).toInt().coerceIn(0, 255)
            paint.shader = LinearGradient(
                cx - barHalfW, bottomY, cx + barHalfW, bottomY,
                intArrayOf(0x00FFE27E, (barA shl 24) or 0xFFE599, 0x00FFE27E),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(cx - barHalfW, bottomY - barH, cx + barHalfW, bottomY, paint)
            paint.shader = null
        }

        private fun drawMistyWarmWave(c: Canvas, cx: Float, bottomY: Float, w: Float, h: Float, u: Float, env: Float) {
            val spread = 1f - (1f - u).pow(2.2f)
            val fullDiag = hypot(w, h)
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            // 1. Vầng mây ấm lõi tỏa rộng hết toàn màn hình từ cạnh đáy
            val baseR = max(1f, fullDiag * (0.28f + 0.98f * spread))
            val aCore = (env * 175f).toInt().coerceIn(0, 255)
            val aMid = (env * 125f).toInt().coerceIn(0, 255)
            val aSoft = (env * 64f).toInt().coerceIn(0, 255)
            val s1 = RadialGradient(
                cx, bottomY, baseR,
                intArrayOf(
                    (aCore shl 24) or 0xFFE27E,
                    (aMid shl 24) or 0xFF7B29,
                    (aSoft shl 24) or 0xE82828,
                    0x00E82828
                ),
                floatArrayOf(0f, 0.34f, 0.68f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.22f, 1.05f, cx, bottomY)
            s1.setLocalMatrix(shaderMatrix)
            paint.shader = s1
            c.drawRect(0f, 0f, w, h, paint)

            // 2. Dải sóng mây ấm thứ hai dâng cao phủ mượt toàn màn hình (đỏ san hô -> cam dịu -> vàng nhạt)
            val waveR = max(1f, fullDiag * (0.22f + 1.12f * spread))
            val wPeak = (env * 120f).toInt().coerceIn(0, 255)
            val wEdge = (env * 62f).toInt().coerceIn(0, 255)
            val s2 = RadialGradient(
                cx, bottomY, waveR,
                intArrayOf(
                    0x00FF7028,
                    0x00FF7028,
                    (wEdge shl 24) or 0xE82828,
                    (wPeak shl 24) or 0xFF6E2B,
                    (wEdge shl 24) or 0xFFBE3E,
                    0x00FFD670
                ),
                floatArrayOf(0f, 0.24f, 0.46f, 0.64f, 0.82f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.30f, 1.02f, cx, bottomY)
            s2.setLocalMatrix(shaderMatrix)
            paint.shader = s2
            c.drawRect(0f, 0f, w, h, paint)

            // 3. Hai cụm mây ánh sáng mềm dập dìu sang hai bên, không cắt cạnh
            val lobeR = max(1f, fullDiag * (0.26f + 0.76f * spread))
            val lobeA = (env * 86f).toInt().coerceIn(0, 255)
            val lobeOffX = w * (0.18f + 0.16f * spread)
            val lobeY = bottomY - h * (0.06f + 0.34f * spread)
            for (sign in intArrayOf(-1, 1)) {
                val lx = cx + sign * lobeOffX
                val c0 = if (sign < 0) 0xFF5A20 else 0xFFC44E
                val c1 = if (sign < 0) 0xE82828 else 0xFF7B28
                val sLobe = RadialGradient(
                    lx, lobeY, lobeR,
                    intArrayOf((lobeA shl 24) or c0, ((lobeA / 2) shl 24) or c1, 0x00000000),
                    floatArrayOf(0f, 0.50f, 1f),
                    Shader.TileMode.CLAMP
                )
                shaderMatrix.reset()
                shaderMatrix.setScale(1.18f, 0.92f, lx, lobeY)
                sLobe.setLocalMatrix(shaderMatrix)
                paint.shader = sLobe
                c.drawRect(0f, 0f, w, h, paint)
            }
            paint.shader = null
        }

        private fun drawGlowingDot(c: Canvas, x: Float, y: Float, r: Float, alpha: Float, glowStrength: Float) {
            val a = alpha.coerceIn(0f, 1f)
            paint.alpha = 255
            if (glowStrength > 0.01f) {
                val gr = r * (2.6f + 1.4f * glowStrength)
                val ga = (a * glowStrength * 140f).toInt().coerceIn(0, 255)
                paint.style = Paint.Style.FILL
                paint.shader = RadialGradient(
                    x, y, max(1f, gr),
                    intArrayOf((ga shl 24) or 0xFF4236, ((ga / 3) shl 24) or 0xE82828, 0x00E82828),
                    floatArrayOf(0f, 0.45f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(x, y, gr, paint)
                paint.shader = null
            }
            val coreA = (a * 255f).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.FILL
            paint.shader = RadialGradient(
                x - r * 0.28f, y - r * 0.28f, max(1f, r * 1.35f),
                intArrayOf((coreA shl 24) or 0xFF6B5B, (coreA shl 24) or 0xE82828, (coreA shl 24) or 0xB01414),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(x, y, r, paint)
            paint.shader = null
        }

        private fun drawNoelOrnament3D(c: Canvas, x: Float, y: Float, r: Float, alpha: Float, glowStrength: Float, tSec: Float) {
            val a = alpha.coerceIn(0f, 1f)
            if (a <= 0.01f) return
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            if (glowStrength > 0.01f) {
                val shimmer = 0.94f + 0.06f * sin(tSec * 5.2f)
                val grOuter = r * (3.1f + 1.45f * glowStrength) * shimmer
                val gaOuter = (a * glowStrength * 145f).toInt().coerceIn(0, 255)
                paint.shader = RadialGradient(
                    x, y, max(1f, grOuter),
                    intArrayOf(
                        (gaOuter shl 24) or 0xFFD966,
                        ((gaOuter * 3 / 4) shl 24) or 0xFF7A1C,
                        ((gaOuter / 3) shl 24) or 0xE62222,
                        0x00E62222
                    ),
                    floatArrayOf(0f, 0.30f, 0.64f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(x, y, grOuter, paint)

                val grInner = r * 1.75f
                val gaInner = (a * glowStrength * 120f).toInt().coerceIn(0, 255)
                paint.shader = RadialGradient(
                    x, y, max(1f, grInner),
                    intArrayOf((gaInner shl 24) or 0xFFE68A, ((gaInner / 2) shl 24) or 0xFF8C24, 0x00FF5A1F),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
                c.drawCircle(x, y, grInner, paint)
                paint.shader = null
            }

            val coreA = (a * 255f).toInt().coerceIn(0, 255)
            val capW = r * 0.44f
            val capH = r * 0.28f
            val capBotY = y - r * 0.88f
            val capTopY = capBotY - capH
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1.4f, r * 0.075f)
            paint.color = (coreA shl 24) or 0xFFE38C
            c.drawCircle(x, capTopY - r * 0.13f, r * 0.14f, paint)

            paint.style = Paint.Style.FILL
            paint.shader = LinearGradient(
                x - capW * 0.5f, capTopY, x + capW * 0.5f, capTopY,
                intArrayOf(
                    (coreA shl 24) or 0x9E6B18,
                    (coreA shl 24) or 0xFFE99A,
                    (coreA shl 24) or 0xD99A2B,
                    (coreA shl 24) or 0x7A4F0E
                ),
                floatArrayOf(0f, 0.34f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
            tmpRect.set(x - capW * 0.5f, capTopY, x + capW * 0.5f, capBotY + r * 0.06f)
            c.drawRoundRect(tmpRect, r * 0.08f, r * 0.08f, paint)
            paint.shader = null

            paint.shader = RadialGradient(
                x - r * 0.30f, y - r * 0.32f, max(1f, r * 1.42f),
                intArrayOf(
                    (coreA shl 24) or 0xFF9C7E,
                    (coreA shl 24) or 0xF02222,
                    (coreA shl 24) or 0xB80E16,
                    (coreA shl 24) or 0x5E040A
                ),
                floatArrayOf(0f, 0.28f, 0.70f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(x, y, r, paint)

            val rimA = (a * 120f).toInt().coerceIn(0, 255)
            paint.shader = RadialGradient(
                x + r * 0.42f, y + r * 0.42f, max(1f, r * 0.85f),
                intArrayOf((rimA shl 24) or 0xFFC14D, ((rimA / 3) shl 24) or 0xFF6B1A, 0x00FF6B1A),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(x, y, r, paint)
            paint.shader = null

            c.save()
            clipPath.reset()
            clipPath.addCircle(x, y, r * 0.985f, Path.Direction.CW)
            c.clipPath(clipPath)

            val bandA = (a * 175f).toInt().coerceIn(0, 255)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1.1f, r * 0.055f)
            paint.color = (bandA shl 24) or 0xFFE38A
            tmpRect.set(x - r * 1.05f, y - r * 0.22f, x + r * 1.05f, y + r * 0.36f)
            c.drawArc(tmpRect, 12f, 156f, false, paint)

            val starX = x + r * 0.14f
            val starY = y + r * 0.16f
            val starR = r * 0.20f
            paint.strokeWidth = max(1f, r * 0.042f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = ((a * 210f).toInt().coerceIn(0, 255) shl 24) or 0xFFF0B3
            for (k in 0 until 6) {
                val ang = k * (PI / 3.0) + tSec * 0.25
                c.drawLine(starX, starY, starX + cos(ang).toFloat() * starR, starY + sin(ang).toFloat() * starR, paint)
            }
            paint.strokeCap = Paint.Cap.BUTT

            paint.style = Paint.Style.FILL
            val specA = (a * 225f).toInt().coerceIn(0, 255)
            c.save()
            c.translate(x - r * 0.32f, y - r * 0.34f)
            c.rotate(-34f)
            paint.shader = RadialGradient(
                0f, 0f, max(1f, r * 0.34f),
                intArrayOf((specA shl 24) or 0xFFFDF5, ((specA / 3) shl 24) or 0xFFE6C2, 0x00FFE6C2),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            tmpRect.set(-r * 0.30f, -r * 0.17f, r * 0.30f, r * 0.17f)
            c.drawOval(tmpRect, paint)
            paint.shader = null
            c.restore()

            c.restore()
            paint.alpha = 255
        }

        private fun drawNoelFestiveWave(c: Canvas, cx: Float, bottomY: Float, w: Float, h: Float, u: Float, env: Float) {
            val spread = 1f - (1f - u).pow(2.15f)
            val fullDiag = hypot(w, h)
            paint.alpha = 255
            paint.style = Paint.Style.FILL

            val baseR = max(1f, fullDiag * (0.28f + 1.02f * spread))
            val aCore = (env * 195f).toInt().coerceIn(0, 255)
            val aMid = (env * 140f).toInt().coerceIn(0, 255)
            val aSoft = (env * 78f).toInt().coerceIn(0, 255)
            val s1 = RadialGradient(
                cx, bottomY, baseR,
                intArrayOf(
                    (aCore shl 24) or 0xFFF4C2,
                    (aMid shl 24) or 0xFFAE2B,
                    (aSoft shl 24) or 0xD91620,
                    0x00B80D18
                ),
                floatArrayOf(0f, 0.30f, 0.66f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.24f, 1.06f, cx, bottomY)
            s1.setLocalMatrix(shaderMatrix)
            paint.shader = s1
            c.drawRect(0f, 0f, w, h, paint)

            val waveR = max(1f, fullDiag * (0.24f + 1.15f * spread))
            val wPeak = (env * 135f).toInt().coerceIn(0, 255)
            val wEdge = (env * 72f).toInt().coerceIn(0, 255)
            val s2 = RadialGradient(
                cx, bottomY, waveR,
                intArrayOf(
                    0x00D91620,
                    0x00D91620,
                    (wEdge shl 24) or 0xE61E2A,
                    (wPeak shl 24) or 0xFFC23A,
                    (wEdge shl 24) or 0x1FA855,
                    0x001FA855
                ),
                floatArrayOf(0f, 0.22f, 0.44f, 0.64f, 0.84f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.32f, 1.04f, cx, bottomY)
            s2.setLocalMatrix(shaderMatrix)
            paint.shader = s2
            c.drawRect(0f, 0f, w, h, paint)

            val lobeR = max(1f, fullDiag * (0.28f + 0.78f * spread))
            val lobeA = (env * 102f).toInt().coerceIn(0, 255)
            val lobeOffX = w * (0.20f + 0.18f * spread)
            val lobeY = bottomY - h * (0.08f + 0.36f * spread)

            val lx1 = cx - lobeOffX
            val sLeft = RadialGradient(
                lx1, lobeY, lobeR,
                intArrayOf((lobeA shl 24) or 0x189E52, ((lobeA / 2) shl 24) or 0x0F6B3A, 0x000F6B3A),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.20f, 0.94f, lx1, lobeY)
            sLeft.setLocalMatrix(shaderMatrix)
            paint.shader = sLeft
            c.drawRect(0f, 0f, w, h, paint)

            val lx2 = cx + lobeOffX
            val sRight = RadialGradient(
                lx2, lobeY, lobeR,
                intArrayOf((lobeA shl 24) or 0xFF332E, ((lobeA / 2) shl 24) or 0xFFB830, 0x00FFB830),
                floatArrayOf(0f, 0.50f, 1f),
                Shader.TileMode.CLAMP
            )
            shaderMatrix.reset()
            shaderMatrix.setScale(1.20f, 0.94f, lx2, lobeY)
            sRight.setLocalMatrix(shaderMatrix)
            paint.shader = sRight
            c.drawRect(0f, 0f, w, h, paint)
            paint.shader = null
        }
    }

    private class FloatingPhoto(val bmpIdx: Int) {
        var x = 0f
        var y = 0f
        var baseY = 0f
        var bobAmp = 0f
        var bobFreq = 1f
        var phase = 0f
        var vx = 0f
        var vy = 0f
        var w = 0f
        var h = 0f
        var rot = 0f
        var rotVel = 0f
        var lifeAlpha = 0f
    }
}
