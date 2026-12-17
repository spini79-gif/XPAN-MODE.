package com.xpanmode.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.net.Uri
import android.provider.MediaStore
import android.widget.RemoteViews
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Widget #1 (Bản Đen): Quick Launch Bar (4x1) — XPAN / X2D II / FAST / HQ + nút màn trập cam. */
class HassleQuickBarWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        HassleWidgets.refreshIdsAsync(context) {
            for (id in appWidgetIds) HassleWidgets.updateQuickBar(context, appWidgetManager, id, light = false)
        }
    }
}

/** Widget #1 (Bản Trắng Sứ): Quick Launch Bar · White Ceramic (4x1). */
class HassleQuickBarLightWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        HassleWidgets.refreshIdsAsync(context) {
            for (id in appWidgetIds) HassleWidgets.updateQuickBar(context, appWidgetManager, id, light = true)
        }
    }
}

/** Widget #2 (Bản Đen): XPAN Film Strip (4x2) — Chỉ hiển thị ảnh chế độ XPAN 65:24, tự cắt khung ngoài & đồng bộ trực tiếp. */
class HassleFilmStripWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        HassleWidgets.refreshIdsAsync(context) {
            for (id in appWidgetIds) HassleWidgets.updateFilmStrip(context, appWidgetManager, id, light = false)
        }
    }
}

/** Widget #2 (Bản Trắng Sứ): XPAN Film Strip · White Ceramic (4x2). */
class HassleFilmStripLightWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        HassleWidgets.refreshIdsAsync(context) {
            for (id in appWidgetIds) HassleWidgets.updateFilmStrip(context, appWidgetManager, id, light = true)
        }
    }
}

/** Widget #3 (Bản Đen): Hasselblad Shutter Dial (2x2) — Xoay vòng chọn màu nhanh + nút cam khởi động máy ảnh. */
class HassleShutterDialWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        HassleWidgets.refreshIdsAsync(context) {
            for (id in appWidgetIds) HassleWidgets.updateShutterDial(context, appWidgetManager, id, light = false)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == HassleWidgets.ACTION_DIAL_SELECT) {
            val notch = intent.getIntExtra(HassleWidgets.EXTRA_DIAL_NOTCH, -1)
            HassleWidgets.handleDialTap(context, notch)
        }
    }
}

/** Widget #3 (Bản Trắng Sứ): Hasselblad Shutter Dial · White Ceramic (2x2). */
class HassleShutterDialLightWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        HassleWidgets.refreshIdsAsync(context) {
            for (id in appWidgetIds) HassleWidgets.updateShutterDial(context, appWidgetManager, id, light = true)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == HassleWidgets.ACTION_DIAL_SELECT) {
            val notch = intent.getIntExtra(HassleWidgets.EXTRA_DIAL_NOTCH, -1)
            HassleWidgets.handleDialTap(context, notch)
        }
    }
}

object HassleWidgets {
    const val EXTRA_WIDGET_ACTION = "xpan_widget_action"
    const val EXTRA_WIDGET_FILTER = "xpan_widget_filter"
    const val ACTION_DIAL_SELECT = "com.xpanmode.app.ACTION_DIAL_SELECT"
    const val EXTRA_DIAL_NOTCH = "xpan_dial_notch"

    const val ACTION_XPAN = "xpan"
    const val ACTION_X2D = "x2d"
    const val ACTION_FAST = "fast"
    const val ACTION_HQ = "hq"
    const val ACTION_SHUTTER = "shutter"
    const val ACTION_FILTER = "filter"
    const val ACTION_OPEN_LAST = "open_last"

    private const val PREF_NAME = "xpan_widget_state"
    private const val KEY_EXIF = "latest_exif"
    private const val KEY_URI = "latest_uri"
    private const val KEY_DIAL_NOTCH = "dial_notch"
    private const val LATEST_FILE = "widget_latest_xpan_v2.jpg"

    // Thứ tự 4 nấc xoay vòng ngoài của Hasselblad Shutter (2x2):
    // 0: Trái (9h, 180°) -> HASSLE CINEMA (filter 1)
    // 1: Trên (12h, 270°) -> VIBRANT (filter 2)
    // 2: Phải (3h, 0°) -> REAL COLOR (filter 3)
    // 3: Dưới (6h, 90°) -> ORIGINAL (filter 0)
    private data class DialSlot(val notch: Int, val angleDeg: Float, val label: String, val filterIdx: Int)
    private val DIAL_SLOTS = arrayOf(
        DialSlot(0, 180f, "HASSLE CINEMA", 1),
        DialSlot(1, 270f, "VIBRANT", 2),
        DialSlot(2, 0f, "REAL COLOR", 3),
        DialSlot(3, 90f, "ORIGINAL", 0)
    )

    private val widgetExec = Executors.newSingleThreadExecutor()

    fun refreshIdsAsync(ctx: Context, block: () -> Unit) {
        val appCtx = ctx.applicationContext
        widgetExec.execute {
            try { block() } catch (_: Throwable) {}
            appCtx.hashCode()
        }
    }

    /** Xử lý xoay/chạm 4 nấc trên vòng xoay Hasselblad Shutter (2x2). */
    fun handleDialTap(ctx: Context, tappedNotch: Int) {
        val appCtx = ctx.applicationContext
        widgetExec.execute {
            try {
                val sp = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                val cur = sp.getInt(KEY_DIAL_NOTCH, 0).coerceIn(0, 3)
                val next = if (tappedNotch in 0..3) {
                    if (tappedNotch == cur) (cur + 1) % 4 else tappedNotch
                } else {
                    (cur + 1) % 4
                }
                sp.edit().putInt(KEY_DIAL_NOTCH, next).apply()
                refreshShutterDialSync(appCtx)
            } catch (_: Throwable) {}
        }
    }

    /** Đồng bộ nấc vòng xoay khi người dùng đổi màu trong ứng dụng. */
    fun syncDialFilterFromApp(ctx: Context, filterIdx: Int) {
        val appCtx = ctx.applicationContext
        val slot = DIAL_SLOTS.firstOrNull { it.filterIdx == filterIdx } ?: return
        widgetExec.execute {
            try {
                appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_DIAL_NOTCH, slot.notch).apply()
                refreshShutterDialSync(appCtx)
            } catch (_: Throwable) {}
        }
    }

    /** Lưu ảnh XPAN gần nhất (bỏ qua hoàn toàn ảnh X2D II 4:3) và cập nhật tức thời mọi widget. */
    fun recordLatestShot(
        ctx: Context,
        cleanBig: Bitmap?,
        meta: CameraController.ShotMeta,
        isX2d: Boolean,
        savedUri: Uri? = null
    ) {
        val appCtx = ctx.applicationContext
        // Chỉ lưu ảnh chụp chế độ XPAN cho Widget #2; ảnh X2D II (4:3) không ghi đè Widget #2
        if (isX2d) {
            refreshAll(appCtx)
            return
        }
        val copyBmp = try {
            if (cleanBig != null && !cleanBig.isRecycled && cleanBig.width > 64 && cleanBig.height > 64) {
                val maxW = 1080
                val scale = min(1f, maxW.toFloat() / max(cleanBig.width, cleanBig.height).toFloat())
                val tw = max(1, (cleanBig.width * scale).roundToInt())
                val th = max(1, (cleanBig.height * scale).roundToInt())
                Bitmap.createScaledBitmap(cleanBig, tw, th, true)
            } else null
        } catch (_: Throwable) { null }

        widgetExec.execute {
            try {
                if (copyBmp != null) {
                    val clean = stripOuterWatermarkFrame(copyBmp)
                    if (isXpanAspect(clean.width, clean.height)) {
                        val out = File(appCtx.filesDir, LATEST_FILE)
                        FileOutputStream(out).use { clean.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                        val exifLine = buildExifLine(meta)
                        val ed = appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit()
                            .putString(KEY_EXIF, exifLine)
                        if (savedUri != null) ed.putString(KEY_URI, savedUri.toString())
                        ed.apply()
                    }
                    if (clean !== copyBmp) clean.recycle()
                    copyBmp.recycle()
                }
            } catch (_: Throwable) {
                try { copyBmp?.recycle() } catch (_: Throwable) {}
            }
            refreshAllSync(appCtx)
        }
    }

    /** Ghi nhận MediaStore URI mới lưu từ PhotoProcessor (chỉ ghi nhận nếu đúng ảnh XPAN 65:24). */
    fun recordLatestUri(ctx: Context, uri: Uri) {
        val appCtx = ctx.applicationContext
        widgetExec.execute {
            try {
                if (isXpanUri(appCtx, uri)) {
                    appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                        .edit().putString(KEY_URI, uri.toString()).apply()
                }
            } catch (_: Throwable) {}
        }
    }

    fun refreshAll(ctx: Context) {
        val appCtx = ctx.applicationContext
        widgetExec.execute {
            try { refreshAllSync(appCtx) } catch (_: Throwable) {}
        }
    }

    private fun refreshAllSync(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        for (id in mgr.getAppWidgetIds(ComponentName(ctx, HassleQuickBarWidget::class.java))) {
            updateQuickBar(ctx, mgr, id, light = false)
        }
        for (id in mgr.getAppWidgetIds(ComponentName(ctx, HassleQuickBarLightWidget::class.java))) {
            updateQuickBar(ctx, mgr, id, light = true)
        }
        for (id in mgr.getAppWidgetIds(ComponentName(ctx, HassleFilmStripWidget::class.java))) {
            updateFilmStrip(ctx, mgr, id, light = false)
        }
        for (id in mgr.getAppWidgetIds(ComponentName(ctx, HassleFilmStripLightWidget::class.java))) {
            updateFilmStrip(ctx, mgr, id, light = true)
        }
        refreshShutterDialSync(ctx)
    }


    private fun refreshShutterDialSync(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        for (id in mgr.getAppWidgetIds(ComponentName(ctx, HassleShutterDialWidget::class.java))) {
            updateShutterDial(ctx, mgr, id, light = false)
        }
        for (id in mgr.getAppWidgetIds(ComponentName(ctx, HassleShutterDialLightWidget::class.java))) {
            updateShutterDial(ctx, mgr, id, light = true)
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // WIDGET #1 — QUICK LAUNCH BAR (4x1) · DARK & WHITE CERAMIC
    // ═════════════════════════════════════════════════════════════════════════

    fun updateQuickBar(ctx: Context, mgr: AppWidgetManager, widgetId: Int, light: Boolean) {
        val prefs = Prefs(ctx)
        val isX2d = prefs.x2d
        val isFast = prefs.fastMode
        val isHq = prefs.hq || prefs.hqRaw

        val layoutId = if (light) R.layout.widget_quick_bar_light else R.layout.widget_quick_bar
        val rv = RemoteViews(ctx.packageName, layoutId)

        // Tách riêng nền khung, logo, 4 nút chế độ (căn giữa quang học) và nút cam vuông 1:1 (46dp×46dp) để tuyệt đối không bao giờ bị méo oval!
        rv.setImageViewBitmap(R.id.wb_bg, renderQuickBarChassis(light))
        rv.setImageViewBitmap(R.id.wb_logo, renderHasselLogoTile(ctx, light))
        rv.setImageViewBitmap(R.id.wb_xpan, renderQuickModePill(light, "XPAN", !isX2d, 0))
        rv.setImageViewBitmap(R.id.wb_x2d, renderQuickModePill(light, "X2D II", isX2d, 1))
        rv.setImageViewBitmap(R.id.wb_fast, renderQuickModePill(light, "FAST", isFast, 2))
        rv.setImageViewBitmap(R.id.wb_hq, renderQuickModePill(light, "HQ", isHq, 3))
        rv.setImageViewBitmap(R.id.wb_shutter, renderQuickShutterButton(light))

        rv.setOnClickPendingIntent(R.id.wb_logo, launchIntent(ctx, ACTION_XPAN, -1, if (light) 150 else 100))
        rv.setOnClickPendingIntent(R.id.wb_xpan, launchIntent(ctx, ACTION_XPAN, -1, if (light) 151 else 101))
        rv.setOnClickPendingIntent(R.id.wb_x2d, launchIntent(ctx, ACTION_X2D, -1, if (light) 152 else 102))
        rv.setOnClickPendingIntent(R.id.wb_fast, launchIntent(ctx, ACTION_FAST, -1, if (light) 153 else 103))
        rv.setOnClickPendingIntent(R.id.wb_hq, launchIntent(ctx, ACTION_HQ, -1, if (light) 154 else 104))
        rv.setOnClickPendingIntent(R.id.wb_shutter, launchIntent(ctx, ACTION_SHUTTER, -1, if (light) 155 else 105))

        mgr.updateAppWidget(widgetId, rv)
    }

    /** Nền khung Quick Bar (Đen Titan / Trắng Sứ Crôm) bo góc nhẹ đồng đều, độ dày khớp biểu tượng app (~64dp). */
    private fun renderQuickBarChassis(light: Boolean): Bitmap {
        val w = 1120
        val h = 216
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        val pad = 5f
        val body = RectF(pad, pad, w - pad, h - pad)
        val rOuter = (h - pad * 2f) * 0.36f
        val outerPath = Path().apply { addRoundRect(body, rOuter, rOuter, Path.Direction.CW) }

        if (!light) {
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFF2E3035.toInt(), 0xFF212327.toInt(), 0xFF1A1C1F.toInt()),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rOuter, rOuter, p)

            p.style = Paint.Style.STROKE
            p.strokeWidth = 4.2f
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFF6B707A.toInt(), 0xFF3A3D44.toInt(), 0xFF17191C.toInt()),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rOuter, rOuter, p)

            val innerRim = RectF(body.left + 4.5f, body.top + 4.5f, body.right - 4.5f, body.bottom - 4.5f)
            p.strokeWidth = 2f
            p.shader = LinearGradient(0f, innerRim.top, 0f, innerRim.bottom,
                intArrayOf(0x44FFFFFF, 0x10FFFFFF, 0x33000000), null, Shader.TileMode.CLAMP)
            c.drawRoundRect(innerRim, rOuter - 4f, rOuter - 4f, p)
        } else {
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFFD5DAE2.toInt(), 0xFFFFFFFF.toInt(), 0xFFB8BFC9.toInt(), 0xFF98A0AC.toInt()),
                floatArrayOf(0f, 0.24f, 0.72f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rOuter, rOuter, p)

            val mid = RectF(body.left + 6.5f, body.top + 6.5f, body.right - 6.5f, body.bottom - 6.5f)
            p.shader = LinearGradient(0f, mid.top, 0f, mid.bottom, 0xFF9EA6B2.toInt(), 0xFFE6EAF0.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(mid, rOuter - 6.5f, rOuter - 6.5f, p)

            val face = RectF(body.left + 11f, body.top + 11f, body.right - 11f, body.bottom - 11f)
            p.shader = LinearGradient(0f, face.top, 0f, face.bottom,
                intArrayOf(0xFFFCFDFE.toInt(), 0xFFF3F5F8.toInt(), 0xFFE5E9F0.toInt()),
                floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(face, rOuter - 11f, rOuter - 11f, p)

            // Ánh sáng đánh bóng specular cắt gọn tuyệt đối BÊN TRONG khung viền
            c.save()
            c.clipPath(outerPath)
            p.shader = RadialGradient(240f, body.top + 6f, 130f,
                intArrayOf(0xEEFFFFFF.toInt(), 0x66FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawOval(RectF(110f, body.top - 10f, 370f, body.top + 22f), p)
            c.restore()
        }
        p.shader = null
        return out
    }

    /** Ô logo Hasselblad thật (biểu tượng H hình học + wordmark gốc hb_wordmark.png). */
    private fun renderHasselLogoTile(ctx: Context, light: Boolean): Bitmap {
        val w = 220
        val h = 136
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val logoColor = if (light) 0xFF3E444F.toInt() else 0xFFC8CDD6.toInt()
        drawHasselbladEmblem(c, w * 0.5f, h * 0.36f, 26f, logoColor)
        drawHasselbladWordmark(ctx, c, w * 0.5f, h * 0.78f, 186f, logoColor)
        return out
    }

    /** Một viên nút chế độ (XPAN / X2D II / FAST / HQ) với căn giữa quang học tuyệt đối cho cả icon & chữ. */
    private fun renderQuickModePill(light: Boolean, label: String, active: Boolean, iconType: Int): Bitmap {
        val w = if (iconType == 3) 204 else 232
        val h = 128
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        val padX = 6f
        val padTop = 6f
        val padBot = 12f
        val rect = RectF(padX, padTop, w - padX, h - padBot)
        val pillR = rect.height() * 0.5f

        // Bóng đổ mềm
        val shRect = RectF(rect.left, rect.top + 5f, rect.right, rect.bottom + 7f)
        p.style = Paint.Style.FILL
        p.color = if (!light) 0x66000000 else if (active) 0x33FF5500 else 0x22000000
        c.drawRoundRect(shRect, pillR, pillR, p)

        // Thân nút
        if (!light) {
            p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom,
                intArrayOf(
                    if (active) 0xFF3A3D45.toInt() else 0xFF32353B.toInt(),
                    if (active) 0xFF262930.toInt() else 0xFF222429.toInt()
                ), null, Shader.TileMode.CLAMP)
        } else {
            p.shader = LinearGradient(0f, rect.top, 0f, rect.bottom,
                intArrayOf(0xFFFFFFFF.toInt(), 0xFFF4F6FA.toInt(), 0xFFE5E9F0.toInt()),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(rect, pillR, pillR, p)
        p.shader = null

        // Viền nút
        p.style = Paint.Style.STROKE
        p.strokeWidth = if (active) 4.5f else 3.2f
        p.shader = when {
            active -> LinearGradient(0f, rect.top, 0f, rect.bottom, 0xFFFF7A2E.toInt(), 0xFFD94400.toInt(), Shader.TileMode.CLAMP)
            !light -> LinearGradient(0f, rect.top, 0f, rect.bottom, 0xFF565B64.toInt(), 0xFF1D1F24.toInt(), Shader.TileMode.CLAMP)
            else -> LinearGradient(0f, rect.top, 0f, rect.bottom, 0xFFFFFFFF.toInt(), 0xFFB8C0CC.toInt(), Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(rect, pillR, pillR, p)
        p.shader = null

        // Đo kích thước quang học thực tế của icon và chữ (getTextBounds) để căn giữa tuyệt đối 2 trục
        p.style = Paint.Style.FILL
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = 33f
        p.textAlign = Paint.Align.LEFT
        val tb = Rect()
        p.getTextBounds(label, 0, label.length, tb)
        val textVisW = tb.width().toFloat()
        val iconR = 19.5f
        val iconVisW = when (iconType) {
            0 -> iconR * 2.10f
            1 -> iconR * 1.90f
            2 -> iconR * 1.15f
            else -> iconR * 2.00f
        }
        val innerGap = 13f
        val totalW = iconVisW + innerGap + textVisW
        val startX = rect.centerX() - totalW * 0.5f
        val iconCx = startX + iconVisW * 0.5f
        val cy = rect.centerY()

        val fg = when {
            !light && active -> 0xFFF8F9FB.toInt()
            !light -> 0xFFD4D8E0.toInt()
            active -> 0xFF1A1D22.toInt()
            else -> 0xFF3E444F.toInt()
        }
        val iconCol = when {
            active -> 0xFFFF6416.toInt()
            !light -> 0xFFC8CDD6.toInt()
            else -> 0xFF4B525E.toInt()
        }
        drawModeIcon(c, iconType, iconCx, cy, iconR, iconCol)

        p.color = fg
        val textX = startX + iconVisW + innerGap - tb.left
        val textY = cy - (tb.top + tb.bottom) * 0.5f
        c.drawText(label, textX, textY, p)

        return out
    }

    /** Nút màn trập cam vuông 1:1 (240×240px) đặt trong ImageView 46dp×46dp — đảm bảo tròn tuyệt đối trên mọi launcher! */
    private fun renderQuickShutterButton(light: Boolean): Bitmap {
        val s = 240
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        val cx = s * 0.5f
        val cy = s * 0.5f
        val rBezel = 104f
        val rBtn = 78f

        p.style = Paint.Style.FILL
        p.shader = RadialGradient(cx, cy + 7f, rBezel + 14f,
            if (light) 0x3D000000 else 0xAA000000.toInt(), 0x00000000, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy + 7f, rBezel + 14f, p)

        if (!light) {
            p.shader = LinearGradient(cx, cy - rBezel, cx, cy + rBezel, 0xFF282B30.toInt(), 0xFF15171A.toInt(), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, rBezel, p)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4.5f
            p.shader = LinearGradient(cx, cy - rBezel, cx, cy + rBezel, 0xFF565B64.toInt(), 0xFF141618.toInt(), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, rBezel, p)
            p.style = Paint.Style.FILL
            p.shader = null
            p.color = 0xFF111215.toInt()
            c.drawCircle(cx, cy, rBtn + 7f, p)
        } else {
            p.shader = SweepGradient(cx, cy,
                intArrayOf(
                    0xFFFFFFFF.toInt(), 0xFFB5BCC7.toInt(), 0xFFE8ECF2.toInt(),
                    0xFF939BA8.toInt(), 0xFFFFFFFF.toInt(), 0xFFADB5C1.toInt(), 0xFFFFFFFF.toInt()
                ), null)
            c.drawCircle(cx, cy, rBezel, p)
            p.shader = null
            p.color = 0xFF6B727E.toInt()
            c.drawCircle(cx, cy, rBtn + 6.5f, p)
        }

        // Nút cam ánh kim phay tia đồng tâm (sunburst)
        p.shader = SweepGradient(cx, cy,
            intArrayOf(
                0xFFFF6E1A.toInt(), 0xFFE34100.toInt(), 0xFFFF9547.toInt(),
                0xFFD43800.toInt(), 0xFFFF7B29.toInt(), 0xFFC73000.toInt(),
                0xFFFF9345.toInt(), 0xFFE03E00.toInt(), 0xFFFF6E1A.toInt()
            ), null)
        c.drawCircle(cx, cy, rBtn, p)

        p.shader = RadialGradient(cx - 14f, cy - 18f, rBtn * 1.15f,
            intArrayOf(0x4CFFF0DC, 0x00FF5500, 0x446E1700),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rBtn, p)
        p.shader = null

        return out
    }

    /** Vẽ biểu tượng H hình học nghiêng đặc trưng của Hasselblad (khác hoàn toàn chữ H thường). */
    private fun drawHasselbladEmblem(c: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        val skew = r * 0.24f
        val stemW = r * 0.34f
        val halfW = r * 0.78f
        val halfH = r * 0.92f

        // Thân trái nghiêng (vát nhọn kiểu chữ H Hasselblad)
        val leftStem = Path().apply {
            moveTo(cx - halfW + skew, cy - halfH)
            lineTo(cx - halfW + stemW + skew, cy - halfH)
            lineTo(cx - halfW + stemW - skew, cy + halfH)
            lineTo(cx - halfW - skew, cy + halfH)
            close()
        }
        // Thân phải nghiêng
        val rightStem = Path().apply {
            moveTo(cx + halfW - stemW + skew, cy - halfH)
            lineTo(cx + halfW + skew, cy - halfH)
            lineTo(cx + halfW - skew, cy + halfH)
            lineTo(cx + halfW - stemW - skew, cy + halfH)
            close()
        }
        // Thanh ngang cắt chéo sắc nét đặc trưng của logo H Hasselblad
        val barH = r * 0.28f
        val crossBar = Path().apply {
            moveTo(cx - halfW + stemW * 0.65f, cy - barH * 0.52f)
            lineTo(cx + halfW - stemW * 0.35f, cy - barH * 0.52f)
            lineTo(cx + halfW - stemW * 0.65f, cy + barH * 0.52f)
            lineTo(cx - halfW + stemW * 0.35f, cy + barH * 0.52f)
            close()
        }
        c.drawPath(leftStem, p)
        c.drawPath(rightStem, p)
        c.drawPath(crossBar, p)
    }

    /** Vẽ logo chữ HASSELBLAD thật từ tài nguyên hb_wordmark.png được nhuộm màu chuẩn xác. */
    private fun drawHasselbladWordmark(ctx: Context, c: Canvas, cx: Float, cy: Float, targetW: Float, color: Int) {
        val wm = try {
            BitmapFactory.decodeResource(ctx.resources, R.drawable.hb_wordmark)
        } catch (_: Throwable) { null }
        if (wm != null && wm.width > 0 && wm.height > 0) {
            val th = targetW * wm.height / wm.width.toFloat()
            val dst = RectF(cx - targetW * 0.5f, cy - th * 0.5f, cx + targetW * 0.5f, cy + th * 0.5f)
            val wp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            }
            c.drawBitmap(wm, null, dst, wp)
            wm.recycle()
        } else {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                textAlign = Paint.Align.CENTER
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
                textSize = 15.5f
                letterSpacing = 0.18f
            }
            c.drawText("HASSELBLAD", cx, cy + 5f, p)
        }
    }

    private fun drawModeIcon(c: Canvas, iconType: Int, cx: Float, cy: Float, r: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        when (iconType) {
            0 -> { // XPAN 65:24 panoramic frame
                c.drawRoundRect(RectF(cx - r * 1.05f, cy - r * 0.62f, cx + r * 1.05f, cy + r * 0.62f), 4f, 4f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx - r * 0.65f, cy, 2.2f, p)
                c.drawCircle(cx + r * 0.65f, cy, 2.2f, p)
            }
            1 -> { // X2D II camera
                c.drawRoundRect(RectF(cx - r * 0.95f, cy - r * 0.58f, cx + r * 0.95f, cy + r * 0.68f), 4.5f, 4.5f, p)
                c.drawRect(cx - r * 0.35f, cy - r * 0.85f, cx + r * 0.35f, cy - r * 0.58f, p)
                c.drawCircle(cx, cy + r * 0.05f, r * 0.36f, p)
            }
            2 -> { // FAST lightning bolt
                p.style = Paint.Style.FILL
                val path = Path().apply {
                    moveTo(cx + r * 0.15f, cy - r * 0.95f)
                    lineTo(cx - r * 0.55f, cy + r * 0.08f)
                    lineTo(cx + r * 0.02f, cy + r * 0.08f)
                    lineTo(cx - r * 0.18f, cy + r * 0.95f)
                    lineTo(cx + r * 0.58f, cy - r * 0.12f)
                    lineTo(cx - r * 0.02f, cy - r * 0.12f)
                    close()
                }
                c.drawPath(path, p)
            }
            else -> { // HQ badge
                c.drawRoundRect(RectF(cx - r * 1.0f, cy - r * 0.68f, cx + r * 1.0f, cy + r * 0.68f), 5f, 5f, p)
                p.style = Paint.Style.FILL
                p.textAlign = Paint.Align.CENTER
                p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                p.textSize = r * 0.95f
                val fm = p.fontMetrics
                c.drawText("HQ", cx, cy - (fm.ascent + fm.descent) * 0.5f, p)
            }
        }
    }

    // ═════════════════════════════════════════════════════════════════════════
    // WIDGET #2 — XPAN FILM STRIP (4x2) · CHỈ ẢNH XPAN 65:24 · DARK & WHITE
    // ═════════════════════════════════════════════════════════════════════════

    fun updateFilmStrip(ctx: Context, mgr: AppWidgetManager, widgetId: Int, light: Boolean) {
        val live = loadLatestXpanPhotoLive(ctx)
        val exif = live.exif.ifBlank { "23mm · f/1.6 · ISO 400" }
        val bmp = renderFilmStrip(live.bitmap, exif, light)
        try { live.bitmap?.recycle() } catch (_: Throwable) {}

        val layoutId = if (light) R.layout.widget_film_strip_light else R.layout.widget_film_strip
        val rv = RemoteViews(ctx.packageName, layoutId)
        rv.setImageViewBitmap(R.id.ws_canvas, bmp)

        val openPi = launchIntent(ctx, ACTION_OPEN_LAST, -1, if (light) 251 else 201)
        val camPi = launchIntent(ctx, ACTION_XPAN, -1, if (light) 252 else 202)
        rv.setOnClickPendingIntent(R.id.ws_photo_hit, openPi)
        rv.setOnClickPendingIntent(R.id.ws_bar_hit, openPi)
        rv.setOnClickPendingIntent(R.id.ws_cam_hit, camPi)

        mgr.updateAppWidget(widgetId, rv)
    }

    /** Render khung Widget #2 (4x2) chuẩn hiệu ứng ánh sáng viền kim loại/crôm & thanh thông số giống hệt ảnh mẫu Đen & Trắng. */
    private fun renderFilmStrip(photo: Bitmap?, exif: String, light: Boolean): Bitmap {
        val w = 1120
        val h = 540
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        val pad = 10f
        val body = RectF(pad, pad, w - pad, h - pad)
        val rOuter = 54f

        if (!light) {
            // === BẢN ĐEN: chuẩn mẫu {8385597B}.png ===
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFF2E3035.toInt(), 0xFF1F2125.toInt(), 0xFF16181B.toInt()),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rOuter, rOuter, p)

            // Viền ngoài kim loại titan sáng góc trên
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4.5f
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFF666B75.toInt(), 0xFF393C44.toInt(), 0xFF1E2024.toInt()),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rOuter, rOuter, p)

            // Rãnh vát tinh tế bên trong khung
            val innerFrame = RectF(body.left + 12f, body.top + 12f, body.right - 12f, body.bottom - 12f)
            p.strokeWidth = 2.2f
            p.shader = LinearGradient(0f, innerFrame.top, 0f, innerFrame.bottom,
                intArrayOf(0x38FFFFFF, 0x14FFFFFF, 0x30FFFFFF), null, Shader.TileMode.CLAMP)
            c.drawRoundRect(innerFrame, rOuter - 10f, rOuter - 10f, p)
            p.shader = null
        } else {
            // === BẢN TRẮNG SỨ: chuẩn mẫu {D38B3918}.png ===
            // Vành crôm bạc dày ngoài cùng
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFFD5DAE2.toInt(), 0xFFFFFFFF.toInt(), 0xFFB8BFC9.toInt(), 0xFF98A0AC.toInt()),
                floatArrayOf(0f, 0.22f, 0.72f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rOuter, rOuter, p)

            // Rãnh bạc lõm giữa 2 lớp vành
            val mid = RectF(body.left + 8f, body.top + 8f, body.right - 8f, body.bottom - 8f)
            p.shader = LinearGradient(0f, mid.top, 0f, mid.bottom, 0xFF9CA4B0.toInt(), 0xFFE6EAF0.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(mid, rOuter - 8f, rOuter - 8f, p)

            // Thân sứ trắng ngọc trai bên trong
            val face = RectF(body.left + 14f, body.top + 14f, body.right - 14f, body.bottom - 14f)
            p.shader = LinearGradient(0f, face.top, 0f, face.bottom,
                intArrayOf(0xFFFCFDFE.toInt(), 0xFFF3F5F8.toInt(), 0xFFE4E8EF.toInt()),
                floatArrayOf(0f, 0.65f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(face, rOuter - 14f, rOuter - 14f, p)

            // Lóe sáng specular cắt gọn tuyệt đối BÊN TRONG vành crôm (không tràn thừa ra ngoài)
            val outerClip = Path().apply { addRoundRect(body, rOuter, rOuter, Path.Direction.CW) }
            c.save()
            c.clipPath(outerClip)
            p.shader = RadialGradient(250f, body.top + 6f, 145f,
                intArrayOf(0xEEFFFFFF.toInt(), 0x66FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.44f, 1f), Shader.TileMode.CLAMP)
            c.drawOval(RectF(105f, body.top - 10f, 395f, body.top + 24f), p)
            c.restore()
            p.shader = null
        }

        // Vùng hiển thị ảnh XPAN 65:24 bên trên & thanh thông số căn giữa dọc hoàn hảo bên dưới
        val inset = if (light) 26f else 24f
        val bottomBezel = if (light) 16f else 14f
        val barH = 96f
        val photoRect = RectF(pad + inset, pad + inset, w - pad - inset, h - pad - bottomBezel - barH)
        val photoR = 30f

        c.save()
        val photoPath = Path().apply {
            addRoundRect(
                photoRect,
                floatArrayOf(photoR, photoR, photoR, photoR, 10f, 10f, 10f, 10f),
                Path.Direction.CW
            )
        }
        c.clipPath(photoPath)
        if (photo != null && !photo.isRecycled) {
            drawCenterCrop(c, photo, photoRect)
        } else {
            drawXpanPlaceholder(c, photoRect, light)
        }
        c.restore()

        // Viền tối/bạc mảnh bao quanh khung ảnh tạo chiều sâu lõm
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2.5f
        p.color = if (light) 0x33000000 else 0x55000000
        c.drawPath(photoPath, p)

        // Thanh thông số dưới (căn giữa dọc chuẩn xác so với mép khung dưới)
        val barRect = RectF(photoRect.left, photoRect.bottom, photoRect.right, h - pad - bottomBezel)
        c.save()
        val barPath = Path().apply {
            addRoundRect(
                barRect,
                floatArrayOf(0f, 0f, 0f, 0f, 26f, 26f, 26f, 26f),
                Path.Direction.CW
            )
        }
        c.clipPath(barPath)
        p.style = Paint.Style.FILL
        if (!light) {
            // Nền thanh tối + ánh phản xạ mềm trung tâm giống hệt {8385597B}.png
            p.shader = LinearGradient(0f, barRect.top, 0f, barRect.bottom,
                intArrayOf(0xFF26282D.toInt(), 0xFF1A1C20.toInt(), 0xFF15171A.toInt()),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(barRect, p)
            p.shader = RadialGradient(barRect.centerX(), barRect.top - 10f, barRect.width() * 0.42f,
                intArrayOf(0x36FFFFFF, 0x12FFFFFF, 0x00000000),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(barRect, p)
        } else {
            // Nền thanh sứ trắng ngọc trai + ánh sáng bạc mềm
            p.shader = LinearGradient(0f, barRect.top, 0f, barRect.bottom,
                intArrayOf(0xFFF6F8FB.toInt(), 0xFFEBEFF5.toInt(), 0xFFE1E6EE.toInt()),
                floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(barRect, p)
        }
        p.shader = null
        // Đường highlight phân cách tinh tế giữa ảnh và thanh thông số
        p.color = if (light) 0xAAFFFFFF.toInt() else 0x38FFFFFF
        c.drawRect(barRect.left, barRect.top, barRect.right, barRect.top + 2f, p)
        c.restore()

        val barCy = barRect.centerY() + 3f
        // EXIF bên trái
        p.style = Paint.Style.FILL
        p.color = if (light) 0xFF6B727E.toInt() else 0xFFA0A6B0.toInt()
        p.textAlign = Paint.Align.LEFT
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = 26f
        val fmExif = p.fontMetrics
        c.drawText(exif, barRect.left + 26f, barCy - (fmExif.ascent + fmExif.descent) * 0.5f, p)

        // XPAN 65:24 ở chính giữa
        p.color = if (light) 0xFF1A1D22.toInt() else 0xFFF3F5F8.toInt()
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = 31f
        p.letterSpacing = 0.04f
        val fmMode = p.fontMetrics
        c.drawText("XPAN 65:24", barRect.centerX(), barCy - (fmMode.ascent + fmMode.descent) * 0.5f, p)
        p.letterSpacing = 0f

        // Biểu tượng máy ảnh cam góc phải
        drawOrangeCameraIcon(c, barRect.right - 46f, barCy, 25f, light)

        return out
    }

    private fun drawOrangeCameraIcon(c: Canvas, cx: Float, cy: Float, r: Float, light: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (light) {
            p.shader = RadialGradient(cx, cy + 3f, r * 1.6f, 0x44FF5500, 0x00FF5500, Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy + 3f, r * 1.6f, p)
            p.shader = null
        }
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(cx, cy - r, cx, cy + r, 0xFFFF7A26.toInt(), 0xFFE54500.toInt(), Shader.TileMode.CLAMP)
        val body = RectF(cx - r * 1.05f, cy - r * 0.60f, cx + r * 1.05f, cy + r * 0.72f)
        c.drawRoundRect(body, 7f, 7f, p)
        val top = RectF(cx - r * 0.45f, cy - r * 0.90f, cx + r * 0.45f, cy - r * 0.52f)
        c.drawRoundRect(top, 5f, 5f, p)
        p.shader = null
        // Ống kính khoét giữa
        p.color = if (light) 0xFFF3F5F8.toInt() else 0xFF1A1C20.toInt()
        c.drawCircle(cx, cy + r * 0.06f, r * 0.36f, p)
        p.color = 0xFFFF5E12.toInt()
        c.drawCircle(cx, cy + r * 0.06f, r * 0.17f, p)
    }

    private fun drawXpanPlaceholder(c: Canvas, rect: RectF, light: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom,
            if (light) 0xFF282B32.toInt() else 0xFF191B1F.toInt(),
            if (light) 0xFF17191E.toInt() else 0xFF0E1013.toInt(),
            Shader.TileMode.CLAMP)
        c.drawRect(rect, p)
        p.shader = null
        p.color = 0x55FFFFFF
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        p.textSize = 44f
        c.drawText("XPAN 65:24", rect.centerX(), rect.centerY() - 4f, p)
        p.color = 0x44FFFFFF
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = 22f
        c.drawText("Chạm để chụp ảnh XPAN đầu tiên", rect.centerX(), rect.centerY() + 34f, p)
    }

    // ═════════════════════════════════════════════════════════════════════════
    // WIDGET #3 — HASSELBLAD SHUTTER DIAL (2x2) · DARK & WHITE CERAMIC
    // ═════════════════════════════════════════════════════════════════════════

    fun updateShutterDial(ctx: Context, mgr: AppWidgetManager, widgetId: Int, light: Boolean) {
        val sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val notch = sp.getInt(KEY_DIAL_NOTCH, 0).coerceIn(0, 3)
        val slot = DIAL_SLOTS[notch]

        val layoutId = if (light) R.layout.widget_shutter_dial_light else R.layout.widget_shutter_dial
        val rv = RemoteViews(ctx.packageName, layoutId)
        rv.setImageViewBitmap(R.id.wd_canvas, renderShutterDial(slot, light))

        // 4 vùng chạm quanh vòng khía tương ứng 4 nấc màu: Trái / Trên / Phải / Dưới
        val cls = if (light) HassleShutterDialLightWidget::class.java else HassleShutterDialWidget::class.java
        val baseReq = if (light) 460 else 410
        rv.setOnClickPendingIntent(R.id.wd_left, dialSelectIntent(ctx, cls, 0, baseReq + 0))
        rv.setOnClickPendingIntent(R.id.wd_top, dialSelectIntent(ctx, cls, 1, baseReq + 1))
        rv.setOnClickPendingIntent(R.id.wd_right, dialSelectIntent(ctx, cls, 2, baseReq + 2))
        rv.setOnClickPendingIntent(R.id.wd_bottom, dialSelectIntent(ctx, cls, 3, baseReq + 3))

        // Nút cam chính giữa -> khởi động máy ảnh kèm đúng màu sắc đang chọn trên vòng xoay
        rv.setOnClickPendingIntent(R.id.wd_center, launchIntent(ctx, ACTION_FILTER, slot.filterIdx, baseReq + 10))

        mgr.updateAppWidget(widgetId, rv)
    }

    private fun dialSelectIntent(ctx: Context, cls: Class<*>, notch: Int, reqCode: Int): PendingIntent {
        val intent = Intent(ctx, cls).apply {
            action = ACTION_DIAL_SELECT
            putExtra(EXTRA_DIAL_NOTCH, notch)
        }
        return PendingIntent.getBroadcast(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Render vòng xoay Hasselblad Shutter (2x2) chuẩn mẫu {CD55A5D8}.png (Đen) & phiên bản Trắng Sứ viền crôm. */
    private fun renderShutterDial(slot: DialSlot, light: Boolean): Bitmap {
        val s = 640
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        val pad = 16f
        val body = RectF(pad, pad, s - pad, s - pad)
        val rad = 116f

        if (!light) {
            // Nền titan tối vát tròn
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(pad, pad, s - pad, s - pad,
                intArrayOf(0xFF303238.toInt(), 0xFF222429.toInt(), 0xFF17191C.toInt()),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rad, rad, p)

            p.style = Paint.Style.STROKE
            p.strokeWidth = 4.5f
            p.shader = LinearGradient(pad, pad, pad, s - pad,
                intArrayOf(0xFF666B75.toInt(), 0xFF3A3D45.toInt(), 0xFF1D1F23.toInt()),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rad, rad, p)
            p.shader = null
        } else {
            // Khung sứ trắng viền crôm kép + ánh sáng lóe góc trên-trái
            p.style = Paint.Style.FILL
            p.shader = LinearGradient(0f, body.top, 0f, body.bottom,
                intArrayOf(0xFFD5DAE2.toInt(), 0xFFFFFFFF.toInt(), 0xFFB8BFC9.toInt(), 0xFF98A0AC.toInt()),
                floatArrayOf(0f, 0.22f, 0.72f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(body, rad, rad, p)

            val mid = RectF(body.left + 8f, body.top + 8f, body.right - 8f, body.bottom - 8f)
            p.shader = LinearGradient(0f, mid.top, 0f, mid.bottom, 0xFF9EA6B2.toInt(), 0xFFE6EAF0.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(mid, rad - 8f, rad - 8f, p)

            val face = RectF(body.left + 14f, body.top + 14f, body.right - 14f, body.bottom - 14f)
            p.shader = LinearGradient(face.left, face.top, face.right, face.bottom,
                intArrayOf(0xFFFCFDFE.toInt(), 0xFFF3F5F8.toInt(), 0xFFE3E7EE.toInt()),
                floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(face, rad - 14f, rad - 14f, p)

            // Specular highlight cắt gọn tuyệt đối BÊN TRONG khung viền crôm (không tràn thừa ra ngoài)
            val dialClip = Path().apply { addRoundRect(body, rad, rad, Path.Direction.CW) }
            c.save()
            c.clipPath(dialClip)
            p.shader = RadialGradient(195f, body.top + 6f, 120f,
                intArrayOf(0xEEFFFFFF.toInt(), 0x66FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.44f, 1f), Shader.TileMode.CLAMP)
            c.drawOval(RectF(75f, body.top - 10f, 315f, body.top + 22f), p)
            c.restore()
            p.shader = null
        }

        val cx = s * 0.5f
        val cy = s * 0.465f

        // 1. 24 vạch chia độ xung quanh (4 nấc chính ở Trái 180°, Trên 270°, Phải 0°, Dưới 90°)
        val rTickIn = 196f
        p.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 24) {
            val deg = i * 15f
            val radA = Math.toRadians(deg.toDouble())
            val isCardinal = (i % 6 == 0)
            val isActive = abs(((deg - slot.angleDeg + 540f) % 360f) - 180f) < 1f
            val rTickOut = if (isCardinal) 224f else 211f
            val x1 = cx + (cos(radA) * rTickIn).toFloat()
            val y1 = cy + (sin(radA) * rTickIn).toFloat()
            val x2 = cx + (cos(radA) * rTickOut).toFloat()
            val y2 = cy + (sin(radA) * rTickOut).toFloat()

            if (isActive) {
                // Hào quang cam nhẹ cho nấc đang chọn
                p.style = Paint.Style.STROKE
                p.strokeWidth = 14f
                p.color = 0x55FF5500
                c.drawLine(x1, y1, x2, y2, p)
                p.strokeWidth = 7.5f
                p.color = 0xFFFF5E12.toInt()
                c.drawLine(x1, y1, x2, y2, p)
            } else {
                p.style = Paint.Style.STROKE
                p.strokeWidth = if (isCardinal) 6.5f else 3.2f
                p.color = when {
                    !light && isCardinal -> 0xFFBFC5CE.toInt()
                    !light -> 0xFF6B707A.toInt()
                    isCardinal -> 0xFF4B525E.toInt()
                    else -> 0xFF9AA1AD.toInt()
                }
                c.drawLine(x1, y1, x2, y2, p)
            }
        }

        // 2. Bóng đổ sâu dưới vòng xoay khía
        val rKnurlOut = 180f
        val rKnurlIn = 148f
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(cx, cy + 12f, rKnurlOut + 22f,
            intArrayOf(if (light) 0x44000000 else 0xAA000000.toInt(), 0x00000000),
            floatArrayOf(0.72f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy + 12f, rKnurlOut + 22f, p)
        p.shader = null

        // 3. Vòng khía kim loại 3D (72 răng khía có ánh sáng hướng trên-trái)
        p.color = if (light) 0xFF9DA5B1.toInt() else 0xFF15171A.toInt()
        c.drawCircle(cx, cy, rKnurlOut, p)

        val teeth = 72
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.BUTT
        p.strokeWidth = 4.6f
        for (t in 0 until teeth) {
            val deg = t * (360f / teeth)
            val radA = Math.toRadians(deg.toDouble())
            val lDir = 0.5 + 0.5 * cos(radA + Math.toRadians(135.0))
            val bright = if (!light) {
                (34 + 92 * lDir).roundToInt().coerceIn(0, 255)
            } else {
                (156 + 96 * lDir).roundToInt().coerceIn(0, 255)
            }
            p.color = (0xFF shl 24) or (bright shl 16) or ((bright + 1).coerceAtMost(255) shl 8) or (bright + 3).coerceAtMost(255)
            val x1 = cx + (cos(radA) * (rKnurlIn + 1f)).toFloat()
            val y1 = cy + (sin(radA) * (rKnurlIn + 1f)).toFloat()
            val x2 = cx + (cos(radA) * (rKnurlOut - 2f)).toFloat()
            val y2 = cy + (sin(radA) * (rKnurlOut - 2f)).toFloat()
            c.drawLine(x1, y1, x2, y2, p)
        }

        // Chấm chỉ thị cam nằm trực tiếp trên vòng khía (xoay theo đúng nấc 9h/12h/3h/6h)
        val actRad = Math.toRadians(slot.angleDeg.toDouble())
        val ix = cx + (cos(actRad) * 164f).toFloat()
        val iy = cy + (sin(actRad) * 164f).toFloat()
        p.style = Paint.Style.FILL
        p.color = 0xFFFF5E12.toInt()
        c.drawCircle(ix, iy, 8.5f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2.2f
        p.color = 0xFFFFCFA8.toInt()
        c.drawCircle(ix, iy, 8.5f, p)

        // 4. Vành trong phay xước đồng tâm (SweepGradient)
        val rBarrel = 146f
        p.style = Paint.Style.FILL
        p.shader = if (!light) {
            SweepGradient(cx, cy,
                intArrayOf(
                    0xFF2A2D33.toInt(), 0xFF42464F.toInt(), 0xFF202227.toInt(),
                    0xFF393D45.toInt(), 0xFF1D1F24.toInt(), 0xFF474B55.toInt(), 0xFF2A2D33.toInt()
                ), null)
        } else {
            SweepGradient(cx, cy,
                intArrayOf(
                    0xFFE4E8EF.toInt(), 0xFFFFFFFF.toInt(), 0xFFC5CCD7.toInt(),
                    0xFFF3F6FA.toInt(), 0xFFBDC5D1.toInt(), 0xFFFFFFFF.toInt(), 0xFFE4E8EF.toInt()
                ), null)
        }
        c.drawCircle(cx, cy, rBarrel, p)
        p.shader = null

        // Viền vát sắc nét của vành trong
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3f
        p.shader = LinearGradient(cx, cy - rBarrel, cx, cy + rBarrel,
            if (light) 0xFFFFFFFF.toInt() else 0xFF6A707A.toInt(),
            if (light) 0xFFAAB2BE.toInt() else 0xFF15171A.toInt(),
            Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rBarrel - 1.5f, p)
        p.shader = null

        // 5. Rãnh sâu + Nút màn trập Hasselblad Cam ở chính giữa
        val rBtn = 76f
        p.style = Paint.Style.FILL
        p.color = if (light) 0xFF8A929E.toInt() else 0xFF0E1013.toInt()
        c.drawCircle(cx, cy, rBtn + 6.5f, p)

        p.shader = RadialGradient(cx - 16f, cy - 22f, rBtn * 1.28f,
            intArrayOf(0xFFFF8638.toInt(), 0xFFFF590A.toInt(), 0xFFD43800.toInt()),
            floatArrayOf(0f, 0.56f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, rBtn, p)
        p.shader = null

        // 6. Nhãn màu sắc khắc ở đáy widget (HASSLE CINEMA / VIBRANT / REAL COLOR / ORIGINAL)
        p.style = Paint.Style.FILL
        p.color = if (light) 0xFF2C313A.toInt() else 0xFFD5DAE2.toInt()
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = 26f
        p.letterSpacing = 0.08f
        c.drawText(slot.label, cx, s - 48f, p)
        p.letterSpacing = 0f

        return out
    }

    // ═════════════════════════════════════════════════════════════════════════
    // ĐỒNG BỘ ẢNH XPAN 65:24 TRỰC TIẾP TỪ MEDIASTORE (BỎ QUA X2D II 4:3)
    // ═════════════════════════════════════════════════════════════════════════

    private data class LivePhoto(val bitmap: Bitmap?, val exif: String)

    private fun isXpanAspect(w: Int, h: Int): Boolean {
        if (w <= 0 || h <= 0) return false
        val ratio = max(w, h).toFloat() / max(1, min(w, h)).toFloat()
        return ratio >= 2.15f
    }

    private fun isXpanUri(ctx: Context, uri: Uri): Boolean {
        val b = decodeSampledFromUri(ctx, uri, 480) ?: return false
        return try {
            val clean = stripOuterWatermarkFrame(b)
            val ok = isXpanAspect(clean.width, clean.height)
            if (clean !== b) clean.recycle()
            b.recycle()
            ok
        } catch (_: Throwable) {
            try { b.recycle() } catch (_: Throwable) {}
            false
        }
    }

    /** Quét MediaStore lấy đúng ảnh XPAN 65:24 gần nhất còn tồn tại (tự bỏ qua X2D II 4:3 và _FULL.jpg). */
    private fun loadLatestXpanPhotoLive(ctx: Context): LivePhoto {
        val sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val cachedFile = File(ctx.filesDir, LATEST_FILE)
        val cachedUriStr = sp.getString(KEY_URI, null)
        val cachedExif = sp.getString(KEY_EXIF, "") ?: ""

        // Truy vấn danh sách ảnh XPAN_% mới nhất còn tồn tại trong MediaStore
        val candidates = queryRecentCandidateUris(ctx, 25)
        if (candidates.isEmpty()) {
            // Đã xóa hết ảnh -> xóa cache cũ để không bị kẹt ảnh đã xóa
            if (cachedFile.exists()) cachedFile.delete()
            sp.edit().remove(KEY_URI).apply()
            return LivePhoto(null, "23mm · f/1.6 · ISO 400")
        }

        // Nếu URI cache vẫn là ảnh XPAN mới nhất đầu danh sách -> dùng ngay bản cache tốc độ cao
        if (cachedUriStr != null && cachedUriStr == candidates[0].toString() && cachedFile.exists() && cachedFile.length() > 2048) {
            val b = BitmapFactory.decodeFile(cachedFile.absolutePath)
            if (b != null && isXpanAspect(b.width, b.height)) {
                return LivePhoto(b, cachedExif)
            }
            b?.recycle()
        }

        // Duyệt từ mới nhất trở xuống để tìm đúng ảnh XPAN 65:24 đầu tiên (loại trừ hoàn toàn X2D II 4:3)
        for (uri in candidates) {
            val raw = decodeSampledFromUri(ctx, uri, 1080) ?: continue
            val clean = stripOuterWatermarkFrame(raw)
            if (clean !== raw) raw.recycle()
            if (isXpanAspect(clean.width, clean.height)) {
                val exif = readExifLineFromUri(ctx, uri).ifBlank { cachedExif.ifBlank { "23mm · f/1.6 · ISO 400" } }
                try {
                    FileOutputStream(cachedFile).use { clean.compress(Bitmap.CompressFormat.JPEG, 92, it) }
                    sp.edit().putString(KEY_URI, uri.toString()).putString(KEY_EXIF, exif).apply()
                } catch (_: Throwable) {}
                return LivePhoto(clean, exif)
            }
            clean.recycle()
        }

        // Không còn ảnh XPAN 65:24 nào trong thư viện
        if (cachedFile.exists()) cachedFile.delete()
        sp.edit().remove(KEY_URI).apply()
        return LivePhoto(null, "23mm · f/1.6 · ISO 400")
    }

    private fun queryRecentCandidateUris(ctx: Context, limit: Int): List<Uri> {
        val list = ArrayList<Uri>()
        try {
            val proj = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
            val sel = "${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND ${MediaStore.Images.Media.DISPLAY_NAME} NOT LIKE ?"
            val args = arrayOf("XPAN_%", "%_FULL.jpg")
            ctx.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                proj,
                sel,
                args,
                "${MediaStore.Images.Media.DATE_ADDED} DESC, ${MediaStore.Images.Media._ID} DESC"
            )?.use { cur ->
                val idCol = cur.getColumnIndex(MediaStore.Images.Media._ID)
                while (cur.moveToNext() && list.size < limit) {
                    if (idCol >= 0) {
                        list.add(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cur.getLong(idCol)))
                    }
                }
            }
        } catch (_: Throwable) {}
        return list
    }

    private fun decodeSampledFromUri(ctx: Context, uri: Uri, maxW: Int): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxW) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val rot = try {
                ctx.contentResolver.openInputStream(uri)?.use {
                    when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                        ExifInterface.ORIENTATION_ROTATE_90 -> 90
                        ExifInterface.ORIENTATION_ROTATE_180 -> 180
                        ExifInterface.ORIENTATION_ROTATE_270 -> 270
                        else -> 0
                    }
                } ?: 0
            } catch (_: Throwable) { 0 }
            if (rot == 0) raw else {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                val rotated = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
                raw.recycle()
                rotated
            }
        } catch (_: Throwable) { null }
    }

    private fun readExifLineFromUri(ctx: Context, uri: Uri): String {
        return try {
            ctx.contentResolver.openInputStream(uri)?.use { ins ->
                val ex = ExifInterface(ins)
                val fl35 = ex.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
                val fl = if (fl35 > 0) "${fl35}mm" else "23mm"
                val apVal = ex.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
                val ap = if (apVal > 0.1) String.format(Locale.US, "f/%.1f", apVal) else "f/1.6"
                val iso = ex.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
                val isoStr = if (iso > 0) "ISO $iso" else "ISO 400"
                "$fl · $ap · $isoStr"
            } ?: ""
        } catch (_: Throwable) { "" }
    }

    /** Tự cắt bỏ khung watermark ngoài (cả khung trắng/đen 4 cạnh và dải trắng đáy có chữ HASSELBLAD), giữ nguyên ảnh nếu logo in trực tiếp trong ảnh. */
    private fun stripOuterWatermarkFrame(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 80 || h < 80) return src
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)

        // Kiểm tra màu nền khung từ góc dưới (vì mọi khung ngoài — kể cả kiểu dải trắng đáy — đều có viền đồng nhất ở cạnh dưới)
        val bg = px[(h - 1) * w + 4.coerceAtMost(w - 1)]
        val br = (bg shr 16) and 0xFF
        val bgG = (bg shr 8) and 0xFF
        val bb = bg and 0xFF
        val isNearBlack = br < 36 && bgG < 36 && bb < 36
        val isNearWhite = br > 220 && bgG > 220 && bb > 220
        if (!isNearBlack && !isNearWhite) return src

        fun matchesBg(c: Int): Boolean {
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            return abs(r - br) + abs(g - bgG) + abs(b - bb) < 48
        }

        fun rowMatchRatio(y: Int): Float {
            var hit = 0
            val step = max(1, w / 64)
            var total = 0
            var x = 0
            while (x < w) {
                if (matchesBg(px[y * w + x])) hit++
                total++
                x += step
            }
            return if (total > 0) hit.toFloat() / total else 0f
        }

        fun colMatchRatio(x: Int, y0: Int, y1: Int): Float {
            var hit = 0
            val step = max(1, (y1 - y0) / 40)
            var total = 0
            var y = y0
            while (y < y1) {
                if (matchesBg(px[y * w + x])) hit++
                total++
                y += step
            }
            return if (total > 0) hit.toFloat() / total else 0f
        }

        // Xác nhận cạnh dưới thực sự là viền khung đồng nhất (>= 88% khớp màu nền khung)
        if (rowMatchRatio(h - 1) < 0.88f) return src

        // Quét từ trên xuống (vượt qua cả chữ HASSELBLAD nếu ở viền trên)
        var top = 0
        if (rowMatchRatio(0) >= 0.88f) {
            while (top < h / 2 && rowMatchRatio(top) >= 0.56f) top++
        }

        // Quét từ đáy lên: ngưỡng 0.54f giúp xuyên qua cả dòng chữ/logo HASSELBLAD lẫn dải trắng ngăn cách ngay sát đáy ảnh
        var bot = h - 1
        while (bot > h / 3 && rowMatchRatio(bot) >= 0.54f) bot--
        if (bot - top < h * 0.30f) return src

        // Quét 2 cạnh trái/phải
        var left = 0
        if (colMatchRatio(0, top, bot) >= 0.88f) {
            while (left < w / 3 && colMatchRatio(left, top, bot) >= 0.85f) left++
        }
        var right = w - 1
        if (colMatchRatio(w - 1, top, bot) >= 0.88f) {
            while (right > (w * 2) / 3 && colMatchRatio(right, top, bot) >= 0.85f) right--
        }

        val trimBottom = (h - 1) - bot
        val hasOuterFrame = trimBottom >= h * 0.055f || (top >= h * 0.035f && trimBottom >= h * 0.04f)
        if (!hasOuterFrame) return src

        // Gọt thêm 3px an toàn ở các cạnh đã cắt để tuyệt đối không còn vệt viền trắng/đen 1-2px
        val safeTop = if (top > 0) (top + 3).coerceAtMost(bot - 16) else 0
        val safeBot = (bot - 3).coerceAtLeast(safeTop + 16)
        val safeLeft = if (left > 0) (left + 3).coerceAtMost(right - 16) else 0
        val safeRight = if (right < w - 1) (right - 3).coerceAtLeast(safeLeft + 16) else w - 1

        val nw = (safeRight - safeLeft + 1).coerceAtLeast(16)
        val nh = (safeBot - safeTop + 1).coerceAtLeast(16)
        return try {
            Bitmap.createBitmap(src, safeLeft, safeTop, nw, nh)
        } catch (_: Throwable) { src }
    }

    private fun drawCenterCrop(c: Canvas, src: Bitmap, dst: RectF) {
        val sw = src.width.toFloat()
        val sh = src.height.toFloat()
        val dw = dst.width()
        val dh = dst.height()
        val scale = max(dw / sw, dh / sh)
        val cw = (dw / scale).roundToInt().coerceIn(1, src.width)
        val ch = (dh / scale).roundToInt().coerceIn(1, src.height)
        val sx = ((src.width - cw) / 2).coerceAtLeast(0)
        val sy = ((src.height - ch) / 2).coerceAtLeast(0)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(src, Rect(sx, sy, sx + cw, sy + ch), dst, paint)
    }

    private fun buildExifLine(meta: CameraController.ShotMeta): String {
        val fl = if (meta.eq35 > 1f) "${meta.eq35.roundToInt()}mm" else "23mm"
        val ap = if (meta.aperture > 0.1f) String.format(Locale.US, "f/%.1f", meta.aperture) else "f/1.6"
        val iso = if (meta.iso > 0) "ISO ${meta.iso}" else "ISO 400"
        return "$fl · $ap · $iso"
    }

    private fun launchIntent(ctx: Context, action: String, filterIdx: Int, reqCode: Int): PendingIntent {
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_WIDGET_ACTION, action)
            if (filterIdx >= 0) putExtra(EXTRA_WIDGET_FILTER, filterIdx)
        }
        return PendingIntent.getActivity(
            ctx,
            reqCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

}
