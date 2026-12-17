package com.xpanmode.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class Saved(val uri: Uri, val base: String, val thumb: Bitmap?, val big: Bitmap?, val framed: Boolean = false) {
    /** Kết quả ghép nhiều khung (HQ) để báo người dùng; null nếu không dùng HQ ghép khung. */
    var fuseMsg: String? = null
}

data class Caption(val device: String, val fl: Int, val aperture: String, val shutter: String, val iso: Int)

object PhotoProcessor {
    private const val DIR = "Pictures/Xpan-Mode"

    /** Bật để mỗi lần ghép khung xong hiện thông báo thời gian từng công đoạn (để tìm chỗ chậm). Mặc định tắt: thời gian xử lí đã hiện bằng bộ đếm giây ở vị trí nút XPAN. */
    private const val SHOW_TIMING = false
    /** Lực làm nét hai lượt cho ảnh HQ RAW (HQ thường: 1.0 và 0.7). Tăng nếu còn mềm, giảm nếu viền bị quầng. */
    /** Số tác vụ song song cho bộ ghép HQ (JPEG). Đặt 8 để dùng hết lõi, 4 để về như cũ. */
    private const val HQ_CORES = 6
    /**
     * Hệ số phóng cuối CHỈ cho chế độ UP (Ultra pixel; HQ / HQ RAW thường giữ nguyên 2×). Bộ ghép cho ra lưới 2× (≈ 8192×3024);
     * 1.5 đưa lên 3× (≈ 12288×4536, 55,8 MP). Phần phóng thêm là nội suy Lanczos + làm nét nhẹ (không thêm chi tiết thật).
     */
    private const val UP_OUT_SCALE = 1.5f
    /** Trần số điểm ảnh của ảnh UP sau khi phóng (≈ ảnh XPAN 3×: 55,8 MP). Khổ 4:3 đã 50 MP ở lưới 2× nên bỏ bước phóng 1,5× (113 MP -> hết bộ nhớ, chậm, không thêm chi tiết). */
    private const val UP_MAX_PIXELS = 58_000_000L
    /** Trần độ phân giải cho X2D II 4:3 LUNA. UP (100MP nội suy: ≈ 11546×8660, tối ưu hoá bộ phóng Q10 đa luồng). */
    private const val UP_MAX_PIXELS_X2D = 100_000_000L
    /** Lực làm nét hai lượt của UP (JPEG): lượt 1 bán kính vừa, lượt 2 bán kính nhỏ. Tăng nếu zoom còn mềm, giảm nếu viền quầng/nát hạt. */
    /** Hệ số phóng cuối cho ảnh LUNA Night (2× như HQ). Đặt 1.0f để giữ kích thước ghép gốc. */
    private const val NIGHT_OUT_SCALE = 1.0f   // 1.0: không phóng. Phóng 2x không thêm chi tiết thật mà làm hạt nhiễu to gấp đôi, ảnh 32MP và xử lí chậm gấp ~4 lần
    private const val UP_SHARP1 = 1.55f
    private const val UP_SHARP2 = 0.65f
    private const val RAW_SHARP1 = 1.45f
    private const val RAW_SHARP2 = 0.95f

    /** Hiện thông báo chẩn đoán sau mỗi ảnh thiếu sáng: số khung ghép/bỏ, phơi sáng mỗi khung, ISO. Đặt false khi không cần. */
    private const val NIGHT_DEBUG = false
    /** Chữ logo cho ảnh phơi sáng lâu / thiếu sáng (gộp trong nút Night ART). */
    private const val NIGHT_ART_LOGO = "LUNA. Night Art"

    private fun sec(ms: Long) = String.format(Locale.US, "%.1f", ms / 1000.0)

    private fun timingText(tStart: Long, tMerged: Long, tRefined: Long, tCompressed: Long, raw: Boolean = false): String {
        fun ms(a: Long, b: Long) = (b - a) / 1_000_000L
        val msg = tr("{0} {1}k: căn {2} ghép {3} nét {4} nén {5} = {6}s", if (raw) "RAW" else "JPG", MultiFrame.lastUsed, sec(MultiFrame.lastAlignMs), sec(MultiFrame.lastFuseMs), sec(ms(tMerged, tRefined)), sec(ms(tRefined, tCompressed)), sec(ms(tStart, tCompressed)))
        android.util.Log.i("XpanTiming", msg)
        return msg
    }

    private fun orientTag(rot: Int) = when (rot) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    fun defaultDeviceName(): String {
        val man = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: ""
        return if (model.startsWith(man, ignoreCase = true)) model else "${man.uppercase(Locale.US)} ${model}"
    }

    /**
     * Cắt khung 65:24 từ ảnh gốc độ phân giải tối đa (chỉ giải mã đúng vùng cần), áp bộ lọc,
     * lưu JPEG chất lượng 100 kèm EXIF đầy đủ vào Pictures/Xpan-Mode.
     */
    fun errText(t: Throwable): String {
        val top = t.stackTrace.firstOrNull()
        return "${t.javaClass.simpleName}: ${t.message ?: "(không có mô tả)"}" +
            (if (top != null) " @${top.fileName}:${top.lineNumber}" else "")
    }

    /** Lưu bitmap đã xử lý hoàn chỉnh (dùng cho Panorama XPAN LUNA. 4I): gắn logo, dựng khung watermark, ghi EXIF và lưu MediaStore. */
    fun savePreparedBitmap(
        ctx: Context,
        bmpIn: Bitmap,
        meta: CameraController.ShotMeta,
        prefs: Prefs,
        baseName: String,
        engineTag: String,
        lunaLogoText: String,
        progress: ((Int) -> Unit)? = null
    ): Saved {
        var bmp = bmpIn
        progress?.invoke(10)
        if (prefs.hqLogo) {
            try {
                val tb = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
                drawLunaLogo(tb, 0, lunaLogoText)
                if (tb !== bmp) { bmp.recycle(); bmp = tb }
            } catch (_: Throwable) {}
        }
        val big = try { scaledUpright(bmp, 1800, 0) } catch (_: Throwable) { null }
        try { HassleWidgets.recordLatestShot(ctx, big, meta, Body.x2d) } catch (_: Throwable) {}
        val thumb = try { if (big != null) scaledUpright(big, 256, 0) else null } catch (_: Throwable) { null }
        progress?.invoke(35)

        if (prefs.autoFrame) {
            val dev = prefs.deviceName.ifBlank { defaultDeviceName() }
            val cap = captionFromMeta(meta, dev)
            val ff = File(ctx.cacheDir, "${baseName}_frame.jpg")
            try {
                val fb = try { composeInMemory(ctx, bmp, 0, cap, prefs.watermark) } catch (_: OutOfMemoryError) { System.gc(); null }
                if (fb != null) {
                    if (!bmp.isRecycled) bmp.recycle()
                    val fw = fb.width; val fh = fb.height
                    progress?.invoke(65)
                    try { FileOutputStream(ff).use { fb.compress(Bitmap.CompressFormat.JPEG, 96, it) } } finally { fb.recycle() }
                    try { writeExif(ff, CameraController.ShotMeta(meta.exposureNs, meta.iso, meta.aperture, meta.focalMm, meta.eq35, 1f, 0), fw, fh, engineTag) } catch (_: Throwable) {}
                    progress?.invoke(90)
                    val furi = saveFile(ctx, ff, "${baseName}_FRAME.jpg", "image/jpeg")
                    progress?.invoke(100)
                    return Saved(furi, baseName, thumb, big, true)
                }
            } finally {
                ff.delete()
            }
        }
        val out = File(ctx.cacheDir, "${baseName}.jpg")
        try {
            val outW = bmp.width; val outH = bmp.height
            progress?.invoke(65)
            FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, 96, it) }
            if (!bmp.isRecycled) bmp.recycle()
            try { writeExif(out, meta, outW, outH, engineTag) } catch (_: Throwable) {}
            progress?.invoke(90)
            val uri = saveFile(ctx, out, "${baseName}.jpg", "image/jpeg")
            progress?.invoke(100)
            return Saved(uri, baseName, thumb, big, false)
        } finally {
            out.delete()
        }
    }

    fun process(ctx: Context, shot: CameraController.ShotResult, filter: XpanFilter, prefs: Prefs, progress: ((Int) -> Unit)? = null): Saved {
        liveTL.remove()
        val saved = processCore(ctx, shot, filter, prefs, progress)
        // Live Art: nhúng clip vào JPEG vừa lưu (Motion Photo); lỗi thì ảnh tĩnh vẫn nguyên vẹn
        shot.live?.let { clip ->
            val hint = liveTL.get()
            val cap = hint?.cap
            val style = hint?.style ?: 0
            val framer: ((Bitmap) -> Bitmap)? =
                if (saved.framed && cap != null) { photo -> frameBitmap(ctx, photo, cap, style) } else null
            try { LiveArt.embed(ctx, saved.uri, clip, hint?.ref, framer) } catch (t: Throwable) { LiveArt.lastError = errText(t); try { hint?.ref?.recycle() } catch (_: Throwable) {} }
        }
        liveTL.remove()
        return saved
    }

    /** Dữ liệu cho Live Art, lưu theo luồng xử lí: chú thích ảnh (watermark), kiểu khung, ảnh tĩnh chưa khung (thu nhỏ) để khớp màu. */
    private class LiveHint(val cap: Caption?, val style: Int, val ref: Bitmap?)
    private val liveTL = ThreadLocal<LiveHint?>()

    /** Dựng khung + watermark quanh một ảnh (cùng hàm với ảnh tĩnh), dùng cho từng khung video của Live Art. Hàm này tự giải phóng [photo]. */
    fun frameBitmap(ctx: Context, photo: Bitmap, cap: Caption, style: Int): Bitmap = when (style) {
        1 -> composeGallery(ctx, photo, cap)
        2 -> composeStrip(ctx, photo, cap)
        3 -> composeInImage(ctx, photo, cap)
        4 -> composeLogoOnly(ctx, photo)
        5 -> composeAmbient(ctx, photo, cap)
        6 -> composeLunaClassic(ctx, photo, cap)
        7 -> composeLunaStrip(ctx, photo, cap)
        8 -> composeLunaInImage(ctx, photo, cap)
        9 -> composeLunaLogoOnly(ctx, photo)
        10 -> composeLunaAmbient(ctx, photo, cap)
        11 -> composeNoelClassic(ctx, photo, cap)
        12 -> composeNoelCrimson(ctx, photo, cap)
        13 -> composeNoelPine(ctx, photo, cap)
        14 -> composeNoelSnow(ctx, photo, cap)
        15 -> composeNoelFestiveFrame(ctx, photo, cap)
        else -> composeClassic(photo, cap)
    }

    /** Ghép khung; hết bộ nhớ thì thử lại với 2/3 số khung (tối thiểu 3) thay vì bỏ cả mẻ và chỉ lưu 1 khung. */
    private fun mergeWithRetry(paths: List<String>, region: Rect, iso: Int, progress: ((Int) -> Unit)?, proc: (IntArray, Int, Int) -> Unit): Bitmap {
        var list = paths
        while (true) {
            try {
                return MultiFrame.merge(list, region, progress, iso, proc)
            } catch (t: OutOfMemoryError) {
                System.gc()
                val next = maxOf(3, list.size * 2 / 3)
                if (next >= list.size) throw t
                list = list.take(next)
            }
        }
    }

    private fun processCore(ctx: Context, shot: CameraController.ShotResult, filter: XpanFilter, prefs: Prefs, progress: ((Int) -> Unit)? = null): Saved {
        if (shot.night != null) return processNight(ctx, shot, filter, prefs, progress)
        if (shot.longExp != null) return processLongExp(ctx, shot, filter, prefs, progress)
        val m = shot.meta
        val tStart = System.nanoTime()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val stampName = "XPAN_${stamp}"

        @Suppress("DEPRECATION")
        val dec = BitmapRegionDecoder.newInstance(shot.jpeg.absolutePath, false)
            ?: throw IllegalStateException(tr("Không đọc được ảnh gốc"))
        val bw = dec.width
        val bh = dec.height
        val reportCompact = !shot.trail && (shot.fastMode || !shot.wantFuse || shot.burst || shot.normalRaw1x || shot.hdrBracket)
        if (reportCompact) progress?.invoke(5)
        val z = m.zoom.coerceAtLeast(1f)
        // dải 65:24 luôn nằm theo cạnh dài cảm biến (đúng khung ngắm); ảnh dọc chỉ khác góc xoay EXIF
        val aspect = Body.ratio
        var cw = bw / z
        var ch = cw / aspect
        if (ch > bh / z) { ch = bh / z; cw = ch * aspect }
        val cwi = (cw.toInt() / 2) * 2
        val chi = (ch.toInt() / 2) * 2
        val left = (bw - cwi) / 2
        val top = (bh - chi) / 2
        val region = Rect(left, top, left + cwi, top + chi)

        // số tác vụ song song của bộ ghép/làm nét: HQ RAW dùng tối đa 8 (Xiaomi 14 có 8 lõi), HQ thường 6 (trước đây 4)
        MultiFrame.coreCap = if (shot.rawIn != null || shot.burst || shot.normalRaw1x || Body.x2d) 8 else HQ_CORES
        var sample = 1
        var fused: Bitmap? = null
        // Mọi bộ lọc khác ngoài AI Color: KHÔNG phủ màu sớm trước khử nhiễu/làm nét; xử lý ảnh sạch trước rồi phủ màu + bảng màu 2D + hiệu chỉnh EV ở bước cuối để khớp Live View nhất
        val deferColor = filter.aiMode == LunaAi.MODE_NONE && !filter.isIdentity
        val proc: (IntArray, Int, Int) -> Unit = if (deferColor) { _, _, _ -> } else filter.processor()
        // HQ ghép nhiều khung: căn chỉnh + shift-and-add lên lưới 2×; lỗi/hết bộ nhớ thì quay về một khung
        var rawFailed = false
        var rawUsed = false   // ghép thành công từ khung RAW (dùng đặt hậu tố tên tệp để so sánh HQ và HQ RAW)
        var normalRaw1xOk = false
        var normalBurstOk = false
        var hdrFusedOk = false
        if (shot.hdrBracket && shot.extra.isNotEmpty() && shot.hdrEvs != null) {
            // LUNA. AI HDR: giải mã khung gốc 0 EV rồi ghép đa phơi sáng theo dải siêu tiết kiệm RAM với các khung -Mid/-Short EV
            var baseDec: Bitmap? = null
            try {
                val baseOpts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inMutable = true
                }
                baseDec = dec.decodeRegion(region, baseOpts)
                if (baseDec != null) {
                    val hdrOut = LunaHdrEngine.fuseBracket(
                        baseDec, shot.extra, region, shot.hdrEvs!!, shot.hdrToneStrength
                    ) { pct -> progress?.invoke(5 + pct * 62 / 100) }
                    if (hdrOut !== baseDec) baseDec.recycle()
                    baseDec = null
                    fused = hdrOut
                    hdrFusedOk = true
                }
            } catch (_: Throwable) {
                try { baseDec?.recycle() } catch (_: Throwable) {}
                baseDec = null
                fused = null
                hdrFusedOk = false
                System.gc()
            }
        } else if (shot.normalRaw1x && shot.rawIn != null) {
            // Phương án 2 (ảnh thường): LUNA.4I RAW 1× HDR+ — dựng khung RAW chuẩn màu/HDR trong RAM rồi ghép 1× Catmull-Rom 4×4
            val rawIn = shot.rawIn
            try {
                val rc = RawHq.renderCompacts(rawIn, shot.jpeg, bw, bh, region) { pct -> progress?.invoke(5 + pct * 25 / 100) }
                fused = MultiFrame.mergeCompacts1x(
                    rc.frames, rc.w, rc.h, m.iso.coerceAtLeast(50),
                    rawMode = true,
                    hdrGain = rc.hdrGain, hdrW = rc.hdrW, hdrH = rc.hdrH,
                    progress = { pct -> progress?.invoke(30 + pct * 35 / 100) }
                ) { b, f, t -> proc(b, f, t) }
                normalRaw1xOk = true
            } catch (_: Throwable) {
                fused = null
                if (shot.extra.isNotEmpty()) {
                    try {
                        val allPaths = listOf(shot.jpeg.absolutePath) + shot.extra.map { it.absolutePath }
                        fused = MultiFrame.mergeBurst1x(allPaths, region, m.iso.coerceAtLeast(50), { pct -> progress?.invoke(5 + pct * 60 / 100) }) { b, f, t -> proc(b, f, t) }
                        normalBurstOk = true
                    } catch (_: Throwable) { fused = null }
                }
            }
        } else if (shot.burst && shot.extra.isNotEmpty()) {
            // Phương án 3 (ảnh thường): LUNA.4I Burst 4–5 khung tắt ANR — ghép 1× Catmull-Rom 4×4 + tách ngưỡng nhiễu vùng tối/sáng
            try {
                val allPaths = listOf(shot.jpeg.absolutePath) + shot.extra.map { it.absolutePath }
                fused = MultiFrame.mergeBurst1x(allPaths, region, m.iso.coerceAtLeast(50), { pct -> progress?.invoke(5 + pct * 60 / 100) }) { b, f, t -> proc(b, f, t) }
                normalBurstOk = true
            } catch (_: Throwable) {
                fused = null
            }
        } else if (shot.extra.isNotEmpty()) {
            // HQ / HQ RAW / UP: GIỮ NGUYÊN 100% đường ống ghép 2×
            val allPaths = listOf(shot.jpeg.absolutePath) + shot.extra.map { it.absolutePath }
            var renderedC: RawHq.RenderedCompacts? = null
            val rawIn = shot.rawIn
            if (rawIn != null) {
                try {
                    renderedC = RawHq.renderCompacts(rawIn, shot.jpeg, bw, bh, region) { pct -> progress?.invoke(pct * 40 / 100) }
                } catch (t: Throwable) {
                    renderedC = null
                    rawFailed = true
                }
            }
            try {
                val rc = renderedC
                if (rc != null) {
                    try {
                        fused = MultiFrame.mergeCompacts(
                            rc.frames, rc.w, rc.h, m.iso.coerceAtLeast(50),
                            progress = { pct -> progress?.invoke(40 + pct * 60 / 100) },
                            rawMode = true,
                            hdrGain = rc.hdrGain, hdrW = rc.hdrW, hdrH = rc.hdrH
                        ) { b, f, t -> proc(b, f, t) }
                        rawUsed = true
                    } catch (t: Throwable) {
                        rawFailed = true
                        fused = null
                    }
                }
                if (fused == null) {
                    fused = if (shot.trail) MultiFrame.trail(allPaths, region, progress) { b, f, t -> proc(b, f, t) }
                    else mergeWithRetry(allPaths, region, m.iso.coerceAtLeast(50), progress) { b, f, t -> proc(b, f, t) }
                }
            } catch (t: Throwable) {
                fused = null
            }
        }
        val burstOk = fused != null && (normalBurstOk || normalRaw1xOk || hdrFusedOk)
        val merged = fused != null && !shot.trail && !shot.burst && !shot.normalRaw1x && !hdrFusedOk
        val trailed = fused != null && shot.trail
        // Ghi nhãn phương án vào EXIF Software + gắn hậu tố tên tệp khi người dùng chọn thủ công (1/2/3) để dễ so sánh
                val baseEngineTag = when {
            shot.fastMode -> "FAST"
            hdrFusedOk -> "HDR"
            rawUsed -> "HQRAW"
            merged -> if (shot.up) "UP" else "HQ"
            shot.extUsed -> "EXT"
            normalRaw1xOk -> "RAW1X"
            normalBurstOk -> "BURST"
            else -> "1F"
        }
        var engineTag = baseEngineTag
        val testSuffix = if (prefs.normalAlgo != 0 && !merged && !trailed && !shot.nightArt && !shot.fastMode) "_$baseEngineTag" else ""
        var base = if (rawUsed) "${stampName}_HQRAW"
            else if (merged) "${stampName}_${if (shot.up) (if (shot.upDeviceIsp) "UPDEV" else "UP") else "HQ"}"
            else "${stampName}$testSuffix"
        val tMerged = System.nanoTime()
        var tRefined = tMerged
        var tCompressed = tMerged
        val fuseMsg0: String? = when {
            !shot.wantFuse -> null
            burstOk -> null
            shot.burst || shot.normalRaw1x -> tr("Ghép LUNA.4I không thành công — đã lưu ảnh 1 khung")
            trailed -> null
            shot.trail -> if (shot.extra.isEmpty()) tr("Vệt sáng không thành công: chỉ nhận được 1 khung — đã lưu ảnh thường") else tr("Vệt sáng không thành công (lỗi căn chỉnh hoặc thiếu bộ nhớ) — đã lưu ảnh 1 khung")
            merged && rawFailed -> tr("HQ RAW không dùng được (máy chưa cho đủ dữ liệu RAW) — đã ghép bằng ảnh JPEG")
            merged -> null   // ghép thành công thì không báo (trừ thông báo thời gian bên dưới nếu SHOW_TIMING)
            shot.extra.isEmpty() -> tr("Ghép không thành công: chỉ nhận được 1 khung — đã lưu ảnh thường")
            else -> tr("Ghép không thành công (lỗi căn chỉnh hoặc thiếu bộ nhớ) — đã lưu ảnh 1 khung")
        }
        var bmp: Bitmap
        val fz = fused
        var decodedDirect = false
        val canDirectDecode = fz == null && (filter.isIdentity || filter.isPureAi || deferColor || cwi.toLong() * chi <= 20_000_000L)
        if (fz != null) {
            bmp = fz
        } else if (canDirectDecode) {
            // Giải mã cắt trực tiếp 1 lượt native (tránh giải mã lại đầu tệp JPEG 3 lần).
            // Bộ lọc gốc / AI thuần: bỏ qua hoàn toàn vòng lặp pixel thừa; bộ lọc thường / LUT: áp song song tại chỗ ngay sau decode.
            if (reportCompact) progress?.invoke(14)
            var direct: Bitmap? = null
            while (direct == null) {
                try {
                    val dOpts = BitmapFactory.Options().apply {
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                        inMutable = true
                        inSampleSize = sample
                    }
                    direct = dec.decodeRegion(region, dOpts)
                        ?: throw IllegalStateException(tr("decodeRegion trả về null"))
                } catch (e: OutOfMemoryError) {
                    sample *= 2
                    if (sample > 8) throw e
                }
            }
            bmp = direct
            if (!filter.isIdentity && !filter.isPureAi && !deferColor) {
                if (!bmp.isMutable) {
                    val mBmp = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    bmp.recycle()
                    bmp = mBmp
                }
                val dw = bmp.width
                val dh = bmp.height
                val coresDirect = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
                val stripH = (2_000_000 / dw.coerceAtLeast(1)).coerceIn(128, dh)
                val sBuf = IntArray(dw * stripH)
                var sy = 0
                while (sy < dh) {
                    val sh = minOf(stripH, dh - sy)
                    bmp.getPixels(sBuf, 0, dw, 0, sy, dw, sh)
                    val tot = dw * sh
                    val chunk = (tot + coresDirect - 1) / coresDirect
                    java.util.stream.IntStream.range(0, coresDirect).parallel().forEach { k ->
                        val from = k * chunk
                        val to = minOf(tot, from + chunk)
                        if (from < to) proc(sBuf, from, to)
                    }
                    bmp.setPixels(sBuf, 0, dw, 0, sy, dw, sh)
                    sy += sh
                }
            }
            decodedDirect = true
            if (reportCompact) progress?.invoke(46)
        } else {
            while (true) {
                try {
                    bmp = Bitmap.createBitmap(cwi / sample, chi / sample, Bitmap.Config.ARGB_8888)
                    break
                } catch (e: OutOfMemoryError) {
                    sample *= 2
                    if (sample > 8) throw e
                }
            }
        }
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sample
        }
        // Ít dải lớn (~3) thay vì nhiều dải nhỏ: mỗi lần giải mã vùng JPEG phải đọc lại phần đầu tệp
        val rowsSrc = maxOf(512, ((chi / 3 + 255) / 256) * 256)
        var buf = if (fused == null && !decodedDirect) IntArray(bmp.width * (rowsSrc / sample + 2)) else IntArray(0)
        var y = 0
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        while (fused == null && !decodedDirect && y < chi) {
            val n = minOf(rowsSrc, chi - y)
            val strip = dec.decodeRegion(Rect(left, top + y, left + cwi, top + y + n), opts)
                ?: throw IllegalStateException(tr("decodeRegion trả về null"))
            val sw = strip.width
            val sh = strip.height
            if (buf.size < sw * sh) buf = IntArray(sw * sh)
            strip.getPixels(buf, 0, sw, 0, 0, sw, sh)
            strip.recycle()
            // lọc màu song song trên nhiều lõi CPU (bỏ qua nếu đã dời phủ màu xuống bước cuối)
            if (!deferColor) {
                val total = sw * sh
                val chunk = (total + cores - 1) / cores
                val b = buf
                java.util.stream.IntStream.range(0, cores).parallel().forEach { k ->
                    val from = k * chunk
                    val to = minOf(total, from + chunk)
                    if (from < to) proc(b, from, to)
                }
            }
            val dy = y / sample
            val w2 = minOf(sw, bmp.width)
            val h2 = minOf(sh, bmp.height - dy)
            if (h2 > 0) bmp.setPixels(buf, 0, sw, 0, dy, w2, h2)
            y += n
            if (reportCompact) progress?.invoke(10 + (y * 36 / chi.coerceAtLeast(1)))
        }
        dec.recycle()
        var colorAppliedEarly = false
        if (merged) {
            // HQ / HQ RAW / UP: KHÔNG chạy LowLight.clean hay denoiseShadows trên lưới 2× (gây bệt chi tiết và treo GC 20–30s trên 50MP).
            // Bản thân việc ghép 4–9 khung đã giảm nhiễu ~2× mà giữ nguyên vi chi tiết; chỉ khử nhiễu màu nhẹ khi thiếu sáng (ISO >= 600).
            val iso = m.iso.coerceAtLeast(50)
            val ll = ((iso - 200f) / 800f).coerceIn(0f, 1.5f)
            val pxCount = bmp.width.toLong() * bmp.height
            MultiFrame.coreCap = 8
            if (rawUsed) {
                // HQ RAW: cảm biến thô chưa qua khử nhiễu phần cứng -> dọn sạch nhiễu màu + giảm nhẹ nhiễu độ sáng chỉ riêng vùng tối (giữ 100% nét vùng sáng/trung tính)
                if (pxCount <= 54_000_000L) {
                    try { MultiFrame.denoiseChroma(bmp, 1.0f) } catch (t: Throwable) {}
                    try { MultiFrame.denoiseLuma(bmp, (0.95f + 0.35f * ll).coerceAtMost(1.55f), shadowOnly = true) } catch (t: Throwable) {}
                }
            } else if (pxCount <= 54_000_000L) {
                if (iso >= 150) try { MultiFrame.denoiseChroma(bmp, if (iso >= 400) 1.0f else 0.85f) } catch (t: Throwable) {}
                if (iso >= 800) try { MultiFrame.denoiseLuma(bmp, (0.55f + 0.25f * ll).coerceAtMost(0.95f), shadowOnly = true) } catch (t: Throwable) {}
            }
            // MỘT lượt làm nét sắc nét (K_FINE) có cổng nhiễu + chặn quầng 5×5 (riêng HQ RAW giảm lực & nâng cổng chống nhiễu để không khuếch đại hạt)
            try {
                val sharpAtten = (1f - 0.18f * ll).coerceAtLeast(0.68f)
                val thrShift = (if (rawUsed) 6f else 5f) * ll
                val filterBoost = filter.sharp * (if (rawUsed) 0.45f else 0.35f)
                val baseS = (if (shot.up) (if (shot.upDeviceIsp) 1.05f else 1.75f) else if (rawUsed) 1.10f else 1.25f) + filterBoost
                val thr = (if (rawUsed) 12f else if (shot.up) 10f else 8f) + thrShift
                val r = MultiFrame.refine(bmp, baseS * sharpAtten, thr, MultiFrame.K_FINE)
                if (r !== bmp) { bmp.recycle(); bmp = r }
            } catch (t: Throwable) {}
            // Áp AI Color & phủ màu TRƯỚC bước phóng UP (xử lí trên lưới 50MP nhanh gấp đôi so với 100MP mà màu sắc y hệt)
            if (filter.aiMode != LunaAi.MODE_NONE) {
                try {
                    val aiOut = LunaAi.applyColorMode(bmp, iso, filter.aiMode, filter.aiAmt)
                    if (aiOut != null && aiOut !== bmp) { bmp.recycle(); bmp = aiOut }
                } catch (_: Throwable) {}
            }
            val upMaxPx = if (bmp.height.toLong() * 5L > bmp.width.toLong() * 3L) UP_MAX_PIXELS_X2D else UP_MAX_PIXELS
            val upScale = minOf(UP_OUT_SCALE, Math.sqrt(upMaxPx.toDouble() / (bmp.width.toLong() * bmp.height).toDouble()).toFloat())
            if (shot.up && upScale > 1.1f) {
                if (deferColor && !colorAppliedEarly) {
                    try {
                        bmp = applyFinalColorOverlay(bmp, filter, shot.evStops, shot.paletteSel ?: prefs.palette, rawUsed || normalRaw1xOk)
                        colorAppliedEarly = true
                    } catch (_: Throwable) {}
                }
                try {
                    val tw = ((bmp.width * upScale).roundToInt() and -2).coerceAtLeast(bmp.width)
                    val th = ((bmp.height * upScale).roundToInt() and -2).coerceAtLeast(bmp.height)
                    val up = MultiFrame.upscale(bmp, tw, th)
                    if (up !== bmp) { bmp.recycle(); bmp = up }
                } catch (t: Throwable) {}
            }
        } else if (bmp.width.toLong() * bmp.height > 32_000_000L) {
            // HQ 50MP cảm biến gốc (MAXIMUM_RESOLUTION): giữ nguyên 100% chi tiết quang học của cảm biến, xử lí siêu nhanh (~1.5s)
            val iso = m.iso.coerceAtLeast(50)
            MultiFrame.coreCap = 8
            try {
                if (iso >= 150) MultiFrame.denoiseChroma(bmp, if (iso >= 400) 1.0f else 0.85f)
                if (iso >= 800) MultiFrame.denoiseLuma(bmp, Math.sqrt(iso / 400.0).toFloat().coerceIn(0.8f, 1.8f))
                if (filter.sharp > 0f) {
                    val r = MultiFrame.refine(bmp, filter.sharp * 0.6f, 10f, MultiFrame.K_FINE)
                    if (r !== bmp) { bmp.recycle(); bmp = r }
                }
                if (filter.aiMode != LunaAi.MODE_NONE) {
                    val aiOut = LunaAi.applyColorMode(bmp, iso, filter.aiMode, filter.aiAmt)
                    if (aiOut != null && aiOut !== bmp) { bmp.recycle(); bmp = aiOut }
                }
            } catch (t: Throwable) {}
        } else if (shot.fastMode) {
            // Chế độ chụp nhanh: nếu bật bộ lọc AI Color thì ưu tiên tốc độ tối đa (chỉ khử nhẹ nhiễu màu + phủ màu AI trong 1 lượt ~28 ms)
            progress?.invoke(54)
            try {
                MultiFrame.coreCap = 8
                val iso = m.iso.coerceAtLeast(50)
                if (filter.aiMode != LunaAi.MODE_NONE) {
                    val aiOut = LunaAi.applyColorMode(bmp, iso, filter.aiMode, filter.aiAmt, fastChromaDenoise = true)
                    if (aiOut != null && aiOut !== bmp) { bmp.recycle(); bmp = aiOut }
                } else {
                    val fastOut = Luna4I.finishFast(bmp, iso, filter.sharp)
                    if (fastOut != null && fastOut !== bmp) { bmp.recycle(); bmp = fastOut }
                }
            } catch (_: Throwable) {}
        } else {
            // Chế độ ảnh thường — kiến trúc LUNA.4I mới (3 phương án độc lập):
            // 1) shot.extUsed (Camera2 Extensions AUTO/HDR): giữ nguyên 100% chất lượng MFNR/HDR chính hãng, KHÔNG khử nhiễu hay làm nét chồng.
            // 2) normalRaw1xOk / normalBurstOk (RAW 1× HDR+ hoặc Burst 4–5 khung tắt ANR): đã triệt tiêu đốm ANR nhờ ghép đa khung 1× -> hoàn thiện sắc cạnh 1px + dọn nhẹ hạt tối dư.
            // 3) Dự phòng 1 khung (khi bật flash / chỉnh tay / lỗi ghép): dùng LowLight(MODE_ISP) cân bằng theo ISO.
            val iso = m.iso.coerceAtLeast(50)
            val nk = Math.sqrt(iso / 200.0).toFloat().coerceIn(1f, 2.8f)
            val noisy = iso >= 500
            val sharpMul = 1f + filter.sharp * 2f
            var usedLowLight = false
            var lutApplied = false
            MultiFrame.coreCap = 8
            if (reportCompact) progress?.invoke(if (normalRaw1xOk || normalBurstOk || hdrFusedOk) 68 else 52)
            if (shot.extUsed) {
                // Phương án 1: Camera2 Extensions (AUTO / HDR) của hãng
                // Khi ISO >= 250 (trong nhà / thiếu sáng): khử nhiễu vùng phẳng & tối sạch sẽ mà vẫn giữ nguyên độ nét ISP
                if (iso >= 250) {
                    try {
                        val fin = Luna4I.finishExt(bmp, iso, filter.sharp, aiMode = filter.aiMode, aiAmt = filter.aiAmt)
                        if (fin != null) { if (fin !== bmp) bmp.recycle(); bmp = fin; lutApplied = filter.aiMode != LunaAi.MODE_NONE }
                    } catch (_: Throwable) {}
                } else if (filter.sharp > 0f) {
                    try {
                        val r = MultiFrame.refine(bmp, filter.sharp * 0.45f, 10f, MultiFrame.K_FINE)
                        if (r !== bmp) { bmp.recycle(); bmp = r }
                    } catch (_: Throwable) {}
                }
                usedLowLight = true
            } else if (hdrFusedOk) {
                // Ảnh đã qua ghép đa phơi sáng LUNA. AI HDR: hoàn thiện nhẹ độ nét 1px & áp AI Color nếu bật
                try {
                    val fin = Luna4I.finishMerged1x(bmp, iso, isRaw = false, filterSharp = filter.sharp, aiMode = filter.aiMode, aiAmt = filter.aiAmt)
                    if (fin != null) { if (fin !== bmp) bmp.recycle(); bmp = fin; usedLowLight = true; lutApplied = filter.aiMode != LunaAi.MODE_NONE }
                } catch (_: Throwable) {}
            } else if (normalRaw1xOk || normalBurstOk) {
                // Phương án 2 & 3: Đã ghép đa khung 1× (Catmull-Rom 4×4) -> hoàn thiện sắc cạnh 1px chống đốm + giữ sạch vùng tối
                try {
                    val fin = Luna4I.finishMerged1x(bmp, iso, isRaw = normalRaw1xOk, filterSharp = filter.sharp, aiMode = filter.aiMode, aiAmt = filter.aiAmt)
                    if (fin != null) { if (fin !== bmp) bmp.recycle(); bmp = fin; usedLowLight = true; lutApplied = filter.aiMode != LunaAi.MODE_NONE }
                    // RAW 1× hoặc khi dùng bộ lọc thường/LUT: không kéo sáng lần 2 để giữ đúng màu/tông như khung ngắm xem trước và tăng tốc lưu
                    val keepExactLook = filter.lutId != null || filter.aiMode == LunaAi.MODE_NONE
                    if (usedLowLight && !normalRaw1xOk && !keepExactLook) {
                        val tier = if (shot.sceneTier >= 0) shot.sceneTier else LowLight.sceneTier(m.exposureNs, iso, m.aperture)
                        if (tier == LowLight.TIER_DARK) {
                            val lit = Luna4I.brightenDark(bmp)
                            if (lit != null) { bmp.recycle(); bmp = lit }
                        }
                    }
                } catch (_: Throwable) {}
            } else {
                // Dự phòng 1 khung (bật flash / chỉnh tay / thiết bị chỉ trả 1 khung)
                try {
                    val tier = if (shot.sceneTier >= 0) shot.sceneTier else LowLight.sceneTier(m.exposureNs, iso, m.aperture)
                    if (tier == LowLight.TIER_DAYLIGHT || tier == LowLight.TIER_INDOOR) {
                        val detailed = Luna4I.processBright(bmp, indoor = (tier == LowLight.TIER_INDOOR), iso = iso, filterSharp = filter.sharp, aiMode = filter.aiMode, aiAmt = filter.aiAmt)
                        if (detailed != null) { if (detailed !== bmp) bmp.recycle(); bmp = detailed; usedLowLight = true; lutApplied = filter.aiMode != LunaAi.MODE_NONE }
                    } else {
                        val hi = ((iso - 350f) / 1200f).coerceIn(0f, 1.2f)
                        val cleaned = LowLight.clean(
                            bmp, iso,
                            sharp = (0.86f - 0.12f * hi).coerceAtLeast(0.70f) * sharpMul,
                            detail = (0.82f - 0.10f * hi).coerceAtLeast(0.68f),
                            strength = (0.56f + 0.24f * hi).coerceAtMost(0.86f),
                            cstr = (0.95f + 0.35f * hi).coerceAtMost(1.35f),
                            mode = LowLight.MODE_ISP
                        )
                        if (cleaned != null) { bmp.recycle(); bmp = cleaned; usedLowLight = true }
                        val keepExactLook = filter.lutId != null || filter.aiMode == LunaAi.MODE_NONE
                        if (usedLowLight && tier == LowLight.TIER_DARK && !keepExactLook) {
                            val lit = Luna4I.brightenDark(bmp)
                            if (lit != null) { bmp.recycle(); bmp = lit }
                        }
                    }
                } catch (_: Throwable) {}
            }
            if (!usedLowLight) {
                try {
                    if (prefs.appIsp) {
                        // Ảnh thường do app xử lí (máy đã tắt khử nhiễu/làm nét): khử nhiễu màu + độ sáng giữ chi tiết, rồi làm nét có chọn lọc
                        MultiFrame.denoiseChroma(bmp)
                        if (iso >= 400) MultiFrame.denoiseChroma(bmp)
                        MultiFrame.denoiseLuma(bmp, nk)
                        var r = MultiFrame.refine(bmp, 0.5f, 10f + 4f * (nk - 1f))
                        if (r !== bmp) { bmp.recycle(); bmp = r }
                        r = MultiFrame.refine(bmp, 0.8f / nk, 10f, MultiFrame.K_FINE)
                        if (r !== bmp) { bmp.recycle(); bmp = r }
                    } else {
                        // Máy đã khử nhiễu/làm nét ở chế độ chất lượng cao: app chỉ dọn phần còn sót (đốm màu, hạt thô ở ISO cao),
                        // ở ISO thấp không đụng gì để khỏi làm mịn chi tiết.
                        if (noisy) MultiFrame.denoiseChroma(bmp)
                        if (iso >= 800) MultiFrame.denoiseLuma(bmp, (nk * 0.7f).coerceAtLeast(1f))
                    }
                } catch (t: Throwable) {}
                // Làm nét thêm của bộ lọc: giảm khi ảnh nhiễu (làm nét sẽ khuếch đại hạt) và khi máy đã làm nét rồi
                if (filter.sharp > 0f) sharpen(bmp, filter.sharp * (if (prefs.appIsp) 0.9f else 0.45f) / nk)
            }
            // Chỉ khử nhiễu màu bổ sung khi nhánh trên CHƯA khử màu (tránh chạy trùng lặp sau Luna4I / LowLight)
            val alreadyChromaCleaned = normalRaw1xOk || normalBurstOk || (usedLowLight && (!shot.extUsed || iso >= 250))
            if (iso >= 120 && !alreadyChromaCleaned) {
                try { MultiFrame.denoiseChroma(bmp, if (iso >= 250) 1.0f else 0.85f) } catch (_: Throwable) {}
            }
            if (reportCompact) progress?.invoke(78)
            // LUNA.4I - AI Color: Nếu nhánh hiện tại chưa qua Starlet (ví dụ Extensions đủ sáng / fallback), áp nhanh 3D-LUT AI Color + phơi sáng thích ứng
            if (filter.aiMode != LunaAi.MODE_NONE && !lutApplied && !merged && !trailed && !shot.fastMode && !shot.nightArt) {
                try {
                    val aiOut = LunaAi.applyColorMode(bmp, iso, filter.aiMode, filter.aiAmt)
                    if (aiOut != null && aiOut !== bmp) { bmp.recycle(); bmp = aiOut }
                } catch (_: Throwable) {}
            }
        }
        // LUNA. 4I — Smart Shadow-Selective AI Denoise: tự động nhận diện vùng tối bị nhiễu, chỉ khử nhiễu + vẽ lại vi chi tiết chân thật ở vùng tối, bỏ qua vùng sáng
        if (!trailed && !shot.fastMode && bmp.width.toLong() * bmp.height.toLong() <= 54_000_000L) {
            try {
                if (!bmp.isMutable) {
                    val mb = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    bmp.recycle()
                    bmp = mb
                }
                LunaDenoiseAi.processShadowNoise(bmp, m.iso.coerceAtLeast(50), m.exposureNs)
            } catch (_: Throwable) {}
        }
        // LUNA. 4I — Neural Zoom Super-Resolution: tự động tái tạo chi tiết và khử vỡ hạt khi zoom số >= 1.45x
        if (m.zoom >= 1.45f && !trailed && !shot.nightArt && bmp.width.toLong() * bmp.height.toLong() <= 60_000_000L) {
            try {
                if (!bmp.isMutable) {
                    val mb = bmp.copy(Bitmap.Config.ARGB_8888, true)
                    bmp.recycle()
                    bmp = mb
                }
                LunaZoomSr.enhanceIfZoomed(bmp, m.zoom, m.iso.coerceAtLeast(50))
            } catch (_: Throwable) {}
        }
        // Phủ màu sau cùng (bộ lọc thường / LUT + bảng màu 2D Tone/Color + hiệu chỉnh theo EV thực tế) — gộp 1 lượt đa luồng siêu nhanh
        if (deferColor && !colorAppliedEarly) {
            try {
                bmp = applyFinalColorOverlay(bmp, filter, shot.evStops, shot.paletteSel ?: prefs.palette, rawUsed || normalRaw1xOk)
            } catch (_: Throwable) {}
        }
        tRefined = System.nanoTime()
        if (reportCompact) progress?.invoke(84)

        // Logo LUNA (chỉ ảnh HQ đã ghép thật): in SAU mọi bước làm nét/khử nhiễu và TRƯỚC lần nén JPEG duy nhất, ở độ phân giải gốc,
        // nên chỉ đổi điểm ảnh ngay chỗ chữ ở góc, phần còn lại của ảnh giữ nguyên từng điểm; khung dựng sau đó nhận ảnh đã có chữ nên chữ luôn nằm trong ảnh.
        bmp = FilmFx.apply(bmp, filter)   // halation + hạt phim (sau mọi bước làm nét, trước logo)
        if (shot.starStop > 0) try { bmp = StarburstEngine.applyToBitmap(bmp, shot.starStop, m.iso, m.exposureNs) } catch (_: Throwable) {}
        var deNote: String? = null
        if (shot.deRole == 1) {
            // Phơi sáng kép, ảnh 1: chỉ cất tệp tạm (còn nguyên hướng cảm biến) và ảnh xem trước làm lớp phủ; KHÔNG lưu vào album
            val sl = shot.deSlot
            val f = File(ctx.cacheDir, "de_${System.nanoTime()}.jpg")
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
            val dbig = try { scaledUpright(bmp, 1800, m.rotation) } catch (t: Throwable) { null }
            bmp.recycle()
            sl?.rotation = m.rotation
            sl?.file = f
            return Saved(Uri.EMPTY, stampName, null, dbig)
        }
        if (shot.deRole == 2) {
            val sl = shot.deSlot
            val f = sl?.file
            if (sl != null && f != null && f.exists()) {
                try {
                    bmp = DoubleExp.blend(bmp, f, sl.rotation, m.rotation)
                    deNote = tr("Đã trộn hai lần phơi sáng")
                } catch (t: Throwable) {
                    deNote = tr("Trộn phơi sáng kép không thành công — đã lưu ảnh thứ hai")
                }
                try { f.delete() } catch (_: Throwable) {}
                sl.file = null
            } else deNote = tr("Không có ảnh thứ nhất — đã lưu ảnh thứ hai")
        }
        if ((merged || shot.nightArt) && prefs.hqLogo) {
            try {
                val tb = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
                drawLunaLogo(tb, m.rotation, if (shot.nightArt) NIGHT_ART_LOGO else if (shot.up) "LUNA. UP" else if (rawUsed) "LUNA. RAW" else "LUNA.")
                if (tb !== bmp) { bmp.recycle(); bmp = tb }
            } catch (t: Throwable) {}
        }

        // ảnh xem trước nhỏ (đã xoay đúng chiều) lấy thẳng từ bitmap đang có, không phải giải mã lại
        val big = try { scaledUpright(bmp, 1800, m.rotation) } catch (t: Throwable) { null }
        try { HassleWidgets.recordLatestShot(ctx, big, m, Body.x2d) } catch (_: Throwable) {}
        val thumb = try { if (big != null) scaledUpright(big, 256, 0) else null } catch (t: Throwable) { null }

        // Live Art: ảnh tĩnh chưa khung (nhỏ) làm chuẩn khớp màu cho video
        val liveRef: Bitmap? = if (shot.live != null && big != null) try { scaledUpright(big, 480, 0) } catch (_: Throwable) { null } else null

        if (reportCompact) progress?.invoke(88)
        if (prefs.autoFrame) {
            // Chế độ "ảnh có khung": dựng khung trực tiếp từ bitmap trong RAM (bỏ 1 lượt nén + 1 lượt giải mã JPEG -> nhanh hơn & giữ trọn độ nét).
            // Nếu thiếu bộ nhớ trên ảnh quá lớn -> rơi về đường đọc tệp tạm có thu nhỏ dần như cũ (bmp gốc luôn còn nguyên khi OOM).
            val dev = prefs.deviceName.ifBlank { defaultDeviceName() }
            val cap = captionFromMeta(m, dev)
            if (shot.live != null) liveTL.set(LiveHint(cap, prefs.watermark, liveRef))
            val ff = File(ctx.cacheDir, "${base}_frame.jpg")
            var fb: Bitmap? = null
            try {
                fb = try { composeInMemory(ctx, bmp, m.rotation, cap, prefs.watermark) } catch (_: OutOfMemoryError) { System.gc(); null }
                if (fb != null) {
                    if (!bmp.isRecycled) bmp.recycle()
                    val fjq = if (shot.fastMode || !merged || fb.width.toLong() * fb.height > 30_000_000L) 95 else 98
                    val fw = fb.width; val fh = fb.height
                    try { FileOutputStream(ff).use { fb.compress(Bitmap.CompressFormat.JPEG, fjq, it) } } finally { fb.recycle() }
                    tCompressed = System.nanoTime()
                    val fuseMsg: String? = deNote ?: if (merged && SHOW_TIMING) timingText(tStart, tMerged, tRefined, tCompressed, rawUsed) else fuseMsg0
                    try { writeExif(ff, CameraController.ShotMeta(m.exposureNs, m.iso, m.aperture, m.focalMm, m.eq35, m.zoom, 0), fw, fh, engineTag) } catch (_: Throwable) {}
                    if (reportCompact) progress?.invoke(96)
                    val furi = saveFile(ctx, ff, "${base}_FRAME.jpg", "image/jpeg")
                    return Saved(furi, base, thumb, big, true).also { it.fuseMsg = fuseMsg }
                }
            } finally {
                ff.delete()
            }
            // Fallback khi hết RAM lúc dựng khung trực tiếp: lưu tệp tạm rồi dựng khung giảm cỡ dần
            val outTmp = File(ctx.cacheDir, "${base}.jpg")
            try {
                val outW = bmp.width; val outH = bmp.height
                FileOutputStream(outTmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, if (outW.toLong() * outH > 30_000_000L) 95 else 100, it) }
                bmp.recycle()
                writeExif(outTmp, m, outW, outH, engineTag)
                val fb2 = composeFull(ctx, Uri.fromFile(outTmp), dev, prefs.watermark)
                    ?: throw IllegalStateException(tr("Không tạo được ảnh khung"))
                try { FileOutputStream(ff).use { fb2.compress(Bitmap.CompressFormat.JPEG, if (fb2.width.toLong() * fb2.height > 30_000_000L) 95 else 98, it) } } finally { fb2.recycle() }
                tCompressed = System.nanoTime()
                val fuseMsg: String? = deNote ?: if (merged && SHOW_TIMING) timingText(tStart, tMerged, tRefined, tCompressed, rawUsed) else fuseMsg0
                if (reportCompact) progress?.invoke(96)
                val furi = saveFile(ctx, ff, "${base}_FRAME.jpg", "image/jpeg")
                return Saved(furi, base, thumb, big, true).also { it.fuseMsg = fuseMsg }
            } finally {
                ff.delete()
                outTmp.delete()
            }
        }
        val out = File(ctx.cacheDir, "${base}.jpg")
        // ảnh rất lớn (>30 MP, vd 4:3 HQ/UP): nén 95 nhanh hơn rõ rệt và nhẹ tệp, khác biệt thị giác không đáng kể
        val outPx = bmp.width.toLong() * bmp.height
        val jq = when { outPx > 75_000_000L -> 93; shot.fastMode || !merged || outPx > 30_000_000L -> 95; else -> 98 }
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, jq, it) }
        tCompressed = System.nanoTime()
        val fuseMsg: String? = deNote ?: if (merged && SHOW_TIMING) timingText(tStart, tMerged, tRefined, tCompressed, rawUsed) else fuseMsg0
        val outW = bmp.width
        val outH = bmp.height
        bmp.recycle()

        writeExif(out, m, outW, outH, engineTag)
        if (shot.live != null) liveTL.set(LiveHint(null, 0, liveRef))
        if (reportCompact) progress?.invoke(96)
        val uri = saveFile(ctx, out, "${base}.jpg", "image/jpeg")
        out.delete()
        return Saved(uri, base, thumb, big).also { it.fuseMsg = fuseMsg }
    }

    /**
     * Phơi sáng lâu: các khung đã được cộng dồn streaming trong lúc chụp (LongExp.Session); ở đây chỉ hoàn thiện nhẹ:
     * ảnh trung bình đã sạch nhiễu nên chỉ khử nhiễu màu nhẹ + làm nét có cổng, giữ nguyên vệt sáng.
     */
    private fun processLongExp(ctx: Context, shot: CameraController.ShotResult, filter: XpanFilter, prefs: Prefs, progress: ((Int) -> Unit)?): Saved {
        val ses = shot.longExp ?: throw IllegalStateException(tr("Thiếu phiên phơi sáng lâu"))
        val m0 = shot.meta
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val base = "XPAN_${stamp}_LE"
        val deferColor = filter.aiMode == LunaAi.MODE_NONE && !filter.isIdentity
        val proc: (IntArray, Int, Int) -> Unit = if (deferColor) { _, _, _ -> } else filter.processor()
        var bmp = ses.finish({ pct -> progress?.invoke(pct * 80 / 100) }) { b, f, t -> proc(b, f, t) }
        val m = CameraController.ShotMeta(
            exposureNs = m0.exposureNs * maxOf(ses.used, 1), iso = m0.iso, aperture = m0.aperture,
            focalMm = m0.focalMm, eq35 = m0.eq35, zoom = m0.zoom, rotation = m0.rotation
        )
        try {
            MultiFrame.denoiseChroma(bmp)
            progress?.invoke(88)
            var r = MultiFrame.refine(bmp, 0.6f, 14f)
            if (r !== bmp) { bmp.recycle(); bmp = r }
        } catch (t: Throwable) {}
        if (filter.sharp > 0f) sharpen(bmp, filter.sharp * 0.4f)
        if (deferColor) {
            try {
                bmp = applyFinalColorOverlay(bmp, filter, shot.evStops, shot.paletteSel ?: prefs.palette, false)
            } catch (_: Throwable) {}
        }
        progress?.invoke(96)
        // Logo LUNA. Night Art (phơi sáng lâu / thiếu sáng): in SAU mọi bước làm nét, TRƯỚC lần nén JPEG, như logo ảnh HQ
        bmp = FilmFx.apply(bmp, filter)
        if (shot.starStop > 0) try { bmp = StarburstEngine.applyToBitmap(bmp, shot.starStop, m.iso, m.exposureNs) } catch (_: Throwable) {}
        if (prefs.hqLogo) {
            try {
                val tb = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
                drawLunaLogo(tb, m.rotation, NIGHT_ART_LOGO)
                if (tb !== bmp) { bmp.recycle(); bmp = tb }
            } catch (t: Throwable) {}
        }
        val big = try { scaledUpright(bmp, 1800, m.rotation) } catch (t: Throwable) { null }
        try { HassleWidgets.recordLatestShot(ctx, big, m, Body.x2d) } catch (_: Throwable) {}
        val thumb = try { if (big != null) scaledUpright(big, 256, 0) else null } catch (t: Throwable) { null }
        val out = File(ctx.cacheDir, "${base}.jpg")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, if (prefs.autoFrame) 100 else 98, it) }
        val outW = bmp.width
        val outH = bmp.height
        bmp.recycle()
        writeExif(out, m, outW, outH)
        if (prefs.autoFrame) {
            val dev = prefs.deviceName.ifBlank { defaultDeviceName() }
            val ff = File(ctx.cacheDir, "${base}_frame.jpg")
            try {
                val fb = composeFull(ctx, Uri.fromFile(out), dev, prefs.watermark)
                    ?: throw IllegalStateException(tr("Không tạo được ảnh khung"))
                try { FileOutputStream(ff).use { fb.compress(Bitmap.CompressFormat.JPEG, 98, it) } } finally { fb.recycle() }
                val furi = saveFile(ctx, ff, "${base}_FRAME.jpg", "image/jpeg")
                return Saved(furi, base, thumb, big, true)
            } finally {
                ff.delete()
                out.delete()
            }
        }
        val uri = saveFile(ctx, out, "${base}.jpg", "image/jpeg")
        out.delete()
        return Saved(uri, base, thumb, big)
    }

    /**
     * LUNA Night: các khung đã được ghép streaming trong lúc chụp (LunaNight.Session); ở đây hoàn thiện ảnh:
     * tone mapping thiếu sáng (trong finish) -> khử nhiễu màu (2 lượt) -> khử nhiễu độ sáng mạnh hơn mức thường
     * (ảnh nâng sáng nên hạt thô hơn) -> làm nét có cổng với ngưỡng cao hơn (không khuếch đại nhiễu còn sót).
     */
    private fun processNight(ctx: Context, shot: CameraController.ShotResult, filter: XpanFilter, prefs: Prefs, progress: ((Int) -> Unit)?): Saved {
        val tP0 = SystemClock.elapsedRealtime()
        val ses = shot.night ?: throw IllegalStateException(tr("Thiếu phiên LUNA Night"))
        val m0 = shot.meta
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val base = "XPAN_${stamp}"
        val deferColor = filter.aiMode == LunaAi.MODE_NONE && !filter.isIdentity
        val proc: (IntArray, Int, Int) -> Unit = if (deferColor) { _, _, _ -> } else filter.processor()
        var bmp = ses.finish({ pct -> progress?.invoke(pct * 72 / 100) }) { b, f, t -> proc(b, f, t) }
        // EXIF: thời gian phơi sáng hiệu dụng = tổng các khung đã ghép
        val m = CameraController.ShotMeta(
            exposureNs = m0.exposureNs * maxOf(ses.used, 1), iso = m0.iso, aperture = m0.aperture,
            focalMm = m0.focalMm, eq35 = m0.eq35, zoom = m0.zoom, rotation = m0.rotation
        )
        progress?.invoke(74)
        val tN0 = SystemClock.elapsedRealtime()
        try {
            MultiFrame.denoiseChroma(bmp)
            MultiFrame.denoiseChroma(bmp)
            progress?.invoke(80)
            MultiFrame.denoiseLuma(bmp, 1.35f)
            progress?.invoke(86)
            // vùng tối bị nâng sáng nhiều nên hạt thô hơn: thêm một lượt khử nhiễu mạnh, chỉ trộn vào vùng tối (vùng sáng giữ nguyên chi tiết)
            denoiseShadows(bmp, 2.6f)
        } catch (t: Throwable) {}
        val tN1 = SystemClock.elapsedRealtime()
        try {
            progress?.invoke(91)
            // làm nét có cổng (ngưỡng cao): chỉ khuếch đại cạnh thật, không khuếch đại nhiễu còn sót
            var r = MultiFrame.refine(bmp, 0.9f, 14f)
            if (r !== bmp) { bmp.recycle(); bmp = r }
            r = MultiFrame.refine(bmp, 0.7f, 16f, MultiFrame.K_FINE)
            if (r !== bmp) { bmp.recycle(); bmp = r }
        } catch (t: Throwable) {}
        val tN2 = SystemClock.elapsedRealtime()
        val dbgOf: () -> String? = {
            if (NIGHT_DEBUG) {
                val ms = m0.exposureNs / 1_000_000.0
                val fl = if (ms >= 1.0) "1/${Math.round(1000.0 / ms)}s" else "${String.format(Locale.US, "%.1f", ms)}ms"
                val tot = (SystemClock.elapsedRealtime() - tP0) / 1000.0
                tr("LUNA Night: ghép {0} khung, bỏ {1} · mỗi khung {2} · ISO {3}\n", ses.used, ses.dropped, fl, m0.iso) +
                    tr("chờ {0}s · tone {1}s · khử nhiễu {2}s · làm nét {3}s · xử lí+lưu {4}s", ses.waitMs / 100 / 10.0, ses.toneMs / 100 / 10.0, (tN1 - tN0) / 100 / 10.0, (tN2 - tN1) / 100 / 10.0, String.format(Locale.US, "%.1f", tot))
            } else null
        }
        // đưa lên 2× số điểm ảnh như ảnh HQ: Lanczos-3 rồi làm nét có cổng ngưỡng cao (đã khử nhiễu ở 1× nên không khuếch đại nhiễu)
        if (NIGHT_OUT_SCALE > 1.001f) {
            try {
                val up = MultiFrame.upscale(bmp, (bmp.width * NIGHT_OUT_SCALE).roundToInt(), (bmp.height * NIGHT_OUT_SCALE).roundToInt())
                if (up !== bmp) {
                    bmp.recycle(); bmp = up
                    val r2 = MultiFrame.refine(bmp, 1.0f, 16f)
                    if (r2 !== bmp) { bmp.recycle(); bmp = r2 }
                }
            } catch (t: Throwable) {}
        }
        if (filter.sharp > 0f) sharpen(bmp, filter.sharp * 0.4f)
        if (deferColor) {
            try {
                bmp = applyFinalColorOverlay(bmp, filter, shot.evStops, shot.paletteSel ?: prefs.palette, false)
            } catch (_: Throwable) {}
        }
        progress?.invoke(96)

        // Logo LUNA. Night Art (phơi sáng lâu / thiếu sáng): in SAU mọi bước làm nét, TRƯỚC lần nén JPEG, như logo ảnh HQ
        bmp = FilmFx.apply(bmp, filter)
        if (shot.starStop > 0) try { bmp = StarburstEngine.applyToBitmap(bmp, shot.starStop, m.iso, m.exposureNs) } catch (_: Throwable) {}
        if (prefs.hqLogo) {
            try {
                val tb = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true)
                drawLunaLogo(tb, m.rotation, NIGHT_ART_LOGO)
                if (tb !== bmp) { bmp.recycle(); bmp = tb }
            } catch (t: Throwable) {}
        }

        val big = try { scaledUpright(bmp, 1800, m.rotation) } catch (t: Throwable) { null }
        try { HassleWidgets.recordLatestShot(ctx, big, m, Body.x2d) } catch (_: Throwable) {}
        val thumb = try { if (big != null) scaledUpright(big, 256, 0) else null } catch (t: Throwable) { null }
        val out = File(ctx.cacheDir, "${base}.jpg")
        FileOutputStream(out).use { bmp.compress(Bitmap.CompressFormat.JPEG, if (prefs.autoFrame) 100 else 98, it) }
        val outW = bmp.width
        val outH = bmp.height
        bmp.recycle()
        writeExif(out, m, outW, outH)
        if (prefs.autoFrame) {
            val dev = prefs.deviceName.ifBlank { defaultDeviceName() }
            val ff = File(ctx.cacheDir, "${base}_frame.jpg")
            try {
                val fb = composeFull(ctx, Uri.fromFile(out), dev, prefs.watermark)
                    ?: throw IllegalStateException(tr("Không tạo được ảnh khung"))
                try { FileOutputStream(ff).use { fb.compress(Bitmap.CompressFormat.JPEG, 98, it) } } finally { fb.recycle() }
                val furi = saveFile(ctx, ff, "${base}_FRAME.jpg", "image/jpeg")
                return Saved(furi, base, thumb, big, true).also { it.fuseMsg = dbgOf() }
            } finally {
                ff.delete()
                out.delete()
            }
        }
        val uri = saveFile(ctx, out, "${base}.jpg", "image/jpeg")
        out.delete()
        return Saved(uri, base, thumb, big).also { it.fuseMsg = dbgOf() }
    }

    /**
     * Phủ màu sau cùng cho mọi bộ lọc ngoài AI Color (chạy sau toàn bộ bước ghép khung, khử nhiễu, làm nét, SR):
     * gộp bộ lọc + chỉnh tay + toạ độ bảng màu 2D (Tone/Color) + hiệu chỉnh EV thành 1 lượt xử lý đa luồng
     * tại chỗ theo từng dải bộ nhớ đệm (~8 MB RAM), vừa khớp 1:1 với Live View vừa đạt tốc độ tối đa.
     */
    private fun applyFinalColorOverlay(
        src: Bitmap,
        filter: XpanFilter,
        evStops: Float,
        palFallback: PaletteSel?,
        isRaw: Boolean
    ): Bitmap {
        if (filter.aiMode != LunaAi.MODE_NONE) return src
        val fn = filter.finalOverlayProcessor(evStops, palFallback, isRaw) ?: return src
        var bmp = src
        if (!bmp.isMutable) {
            val mb = bmp.copy(Bitmap.Config.ARGB_8888, true)
            bmp.recycle()
            bmp = mb
        }
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return bmp
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val maxSh = minOf(512, h); val stripH = (2_000_000 / w.coerceAtLeast(1)).coerceIn(minOf(64, maxSh), maxSh)
        val sBuf = IntArray(w * stripH)
        var sy = 0
        while (sy < h) {
            val sh = minOf(stripH, h - sy)
            bmp.getPixels(sBuf, 0, w, 0, sy, w, sh)
            val tot = w * sh
            val chunk = (tot + cores - 1) / cores
            java.util.stream.IntStream.range(0, cores).parallel().forEach { k ->
                val from = k * chunk
                val to = minOf(tot, from + chunk)
                if (from < to) fn(sBuf, from, to)
            }
            bmp.setPixels(sBuf, 0, w, 0, sy, w, sh)
            sy += sh
        }
        // Khử sương trắng mỏng (milky veil) & phục hồi vi-tương phản vùng trắng cho bộ lọc thường / LUT ngoài
        if (filter.lutId != null || !filter.baseNeutral) {
            try { restoreWhiteClarityAndDehaze(bmp, cores, filter.lutId != null) } catch (_: Throwable) {}
        }
        return bmp
    }

    /**
     * Khử hiện tượng bệt trắng / phủ sương trắng mỏng sau khi áp LUT ngoài hoặc bộ lọc thường:
     * 1) Đo phân vị độ sáng (p01, p95) trên bản thu nhỏ <= 320px: nếu LUT/bộ lọc đẩy đáy đen quá đục (p01 > 7)
     *    và ép trần trắng quá thấp (p95 < 232), tự động neo nhẹ đáy đen và nới nhẹ tương phản vùng sáng mà vẫn giữ nguyên màu sắc LUT.
     * 2) Tăng vi-tương phản cục bộ (local clarity không quầng) ưu tiên vùng sáng/trắng (Y > 125) giúp các vật thể trắng
     *    (giấy trắng, khẩu trang trắng, áo trắng) tách lớp và giữ độ sắc nét rõ rệt.
     */
    private fun restoreWhiteClarityAndDehaze(bmp: Bitmap, cores: Int, isLut: Boolean) {
        val w = bmp.width
        val h = bmp.height
        if (w < 64 || h < 64) return
        val maxDim = maxOf(w, h)
        val div = maxOf(1, maxDim / 320)
        val sw = maxOf(16, w / div)
        val sh = maxOf(16, h / div)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true)
        val spx = IntArray(sw * sh)
        small.getPixels(spx, 0, sw, 0, 0, sw, sh)
        if (small !== bmp) small.recycle()

        val n = sw * sh
        val luma = FloatArray(n)
        val hist = IntArray(256)
        for (i in 0 until n) {
            val p = spx[i]
            val yv = (54 * ((p ushr 16) and 255) + 183 * ((p ushr 8) and 255) + 19 * (p and 255)) ushr 8
            luma[i] = yv.toFloat()
            hist[yv.coerceIn(0, 255)]++
        }
        fun pct(q: Float): Float {
            val tgt = (n * q).toInt()
            var acc = 0
            for (i in 0 until 256) {
                acc += hist[i]
                if (acc >= tgt) return i.toFloat()
            }
            return 255f
        }
        val p01 = pct(0.01f)
        val p95 = pct(0.95f)

        // Tự động hiệu chỉnh lớp sương mờ (chỉ kích hoạt khi đáy đen bị nâng đục rõ rệt)
        val veilSub = if (p01 > 7f && p95 < 232f) ((p01 - 6f) * 0.55f).coerceIn(0f, 14f) else 0f
        val hiExpand = if (p95 in 95f..205f) ((205f - p95) / 145f).coerceIn(0f, 0.14f) else 0f

        // Dựng bao sáng cục bộ mượt (2 lượt box blur trên lưới <= 320px, ~0.3 ms)
        val env = luma.copyOf()
        val tmp = FloatArray(n)
        val rad = maxOf(3, sw / 44)
        val invK = 1f / (2 * rad + 1)
        repeat(2) {
            for (y in 0 until sh) {
                val ro = y * sw
                var s = 0f
                for (k in -rad..rad) s += env[ro + k.coerceIn(0, sw - 1)]
                for (x in 0 until sw) {
                    tmp[ro + x] = s * invK
                    s += env[ro + (x + rad + 1).coerceIn(0, sw - 1)] - env[ro + (x - rad).coerceIn(0, sw - 1)]
                }
            }
            for (x in 0 until sw) {
                var s = 0f
                for (k in -rad..rad) s += tmp[k.coerceIn(0, sh - 1) * sw + x]
                for (y in 0 until sh) {
                    env[y * sw + x] = s * invK
                    s += tmp[(y + rad + 1).coerceIn(0, sh - 1) * sw + x] - tmp[(y - rad).coerceIn(0, sh - 1) * sw + x]
                }
            }
        }

        // Bảng tra nội suy ngang + bảng tra hiệu chỉnh độ sáng chống sương 256 mức
        val gx0 = IntArray(w); val gx1 = IntArray(w); val gxf = FloatArray(w)
        val sxScale = sw.toFloat() / w
        for (x in 0 until w) {
            val fx = ((x + 0.5f) * sxScale - 0.5f).coerceIn(0f, sw - 1f)
            val i0 = fx.toInt()
            gx0[x] = i0; gx1[x] = minOf(i0 + 1, sw - 1); gxf[x] = fx - i0
        }
        val dehazeScale = FloatArray(256) { i ->
            if (i <= 0) 1f else {
                val yn = i / 255f
                var yOut = i.toFloat()
                if (veilSub > 0.1f) {
                    val t = ((yn - 0.14f) / 0.58f).coerceIn(0f, 1f)
                    val wVeil = 1f - t * t * (3f - 2f * t)
                    yOut -= veilSub * wVeil
                }
                if (hiExpand > 0.005f && yn > 0.50f) {
                    val t = ((yn - 0.50f) / 0.44f).coerceIn(0f, 1f)
                    val wHi = t * t * (3f - 2f * t) * (1f - ((yn - 0.90f) / 0.10f).coerceIn(0f, 1f))
                    yOut += (yOut - 128f).coerceAtLeast(0f) * hiExpand * wHi
                }
                (yOut.coerceIn(0f, 255f) / i.toFloat()).coerceIn(0.65f, 1.18f)
            }
        }

        val baseClarity = if (isLut) 0.18f else 0.13f
        val whiteBoost = if (isLut) 0.16f else 0.12f
        val maxSh = minOf(512, h)
        val stripH = (2_000_000 / w.coerceAtLeast(1)).coerceIn(minOf(64, maxSh), maxSh)
        val sBuf = IntArray(w * stripH)
        var sy = 0
        while (sy < h) {
            val rows = minOf(stripH, h - sy)
            bmp.getPixels(sBuf, 0, w, 0, sy, w, rows)
            val yStart = sy
            java.util.stream.IntStream.range(0, cores).parallel().forEach { tid ->
                val r0 = (rows * tid) / cores
                val r1 = (rows * (tid + 1)) / cores
                for (ry in r0 until r1) {
                    val yAbs = yStart + ry
                    val fy = ((yAbs + 0.5f) * sh / h - 0.5f).coerceIn(0f, sh - 1f)
                    val gy0 = fy.toInt()
                    val gy1 = minOf(gy0 + 1, sh - 1)
                    val gyf = fy - gy0
                    val eRow0 = gy0 * sw
                    val eRow1 = gy1 * sw
                    val pRow = ry * w
                    for (x in 0 until w) {
                        val idx = pRow + x
                        val p = sBuf[idx]
                        val rr = (p ushr 16) and 255
                        val gg = (p ushr 8) and 255
                        val bb = p and 255
                        val yv = (54 * rr + 183 * gg + 19 * bb) ushr 8
                        if (yv <= 2) continue

                        val ix0 = gx0[x]; val ix1 = gx1[x]; val fx = gxf[x]
                        val e0 = env[eRow0 + ix0] + (env[eRow0 + ix1] - env[eRow0 + ix0]) * fx
                        val e1 = env[eRow1 + ix0] + (env[eRow1 + ix1] - env[eRow1 + ix0]) * fx
                        val ye = e0 + (e1 - e0) * gyf

                        val detail = yv - ye
                        // Tăng rõ vi-tương phản ở vùng trắng (120..242), giảm dần ở cực sáng > 242 để không cháy đỉnh
                        val wt = ((yv - 115f) / 70f).coerceIn(0f, 1f)
                        val hiFade = 1f - ((yv - 238f) / 17f).coerceIn(0f, 1f)
                        val shFade = ((yv - 14f) / 28f).coerceIn(0f, 1f)
                        val cAmt = (baseClarity + whiteBoost * wt * wt * (3f - 2f * wt)) * hiFade * shFade
                        // Soft-clamp độ lệch chi tiết ở ±18 mức để tuyệt đối không tạo viền quầng halo
                        val rawD = detail * cAmt
                        val softD = rawD / (1f + kotlin.math.abs(rawD) * 0.055f)
                        val targetY = (yv * dehazeScale[yv] + softD).coerceIn(0f, 255f)
                        val sc = (targetY / yv.toFloat()).coerceIn(0.74f, 1.24f)

                        val nr = (rr * sc + 0.5f).toInt().coerceIn(0, 255)
                        val ng = (gg * sc + 0.5f).toInt().coerceIn(0, 255)
                        val nb = (bb * sc + 0.5f).toInt().coerceIn(0, 255)
                        sBuf[idx] = (p and -16777216) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
            bmp.setPixels(sBuf, 0, w, 0, sy, w, rows)
            sy += rows
        }
    }

    /**
     * Khử nhiễu mạnh cho vùng tối: chạy một lượt khử nhiễu độ sáng mạnh trên bản sao, rồi trộn vào ảnh gốc theo độ sáng điểm ảnh
     * (tối -> dùng bản mạnh, sáng -> giữ nguyên). Vùng sáng không bị mất chi tiết; vùng tối (bị nâng sáng nhiều) hết hạt.
     */
    private fun denoiseShadows(bmp: Bitmap, strength: Float) {
        val w = bmp.width
        val h = bmp.height
        val strong = bmp.copy(Bitmap.Config.ARGB_8888, true) ?: return
        try {
            MultiFrame.denoiseLuma(strong, strength)
            val sh = 32
            val strips = (h + sh - 1) / sh
            java.util.stream.IntStream.range(0, strips).parallel().forEach { si ->
                val y0 = si * sh
                val rows = minOf(sh, h - y0)
                val a = IntArray(w * rows)
                val b = IntArray(w * rows)
                synchronized(bmp) { bmp.getPixels(a, 0, w, 0, y0, w, rows) }
                strong.getPixels(b, 0, w, 0, y0, w, rows)
                for (i in a.indices) {
                    val pa = a[i]
                    val l = (299 * ((pa shr 16) and 255) + 587 * ((pa shr 8) and 255) + 114 * (pa and 255)) / 1000
                    if (l >= 150) continue
                    // 1 khi l <= 70, giảm mượt về 0 ở l = 150
                    val t = if (l <= 70) 1f else ((150 - l) / 80f)
                    val k = (t * t * (3f - 2f * t) * 256f).toInt()
                    if (k <= 0) continue
                    val pb = b[i]
                    val r = (((pa shr 16) and 255) * (256 - k) + ((pb shr 16) and 255) * k) shr 8
                    val g = (((pa shr 8) and 255) * (256 - k) + ((pb shr 8) and 255) * k) shr 8
                    val bl = ((pa and 255) * (256 - k) + (pb and 255) * k) shr 8
                    a[i] = (pa and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or bl
                }
                synchronized(bmp) { bmp.setPixels(a, 0, w, 0, y0, w, rows) }
            }
        } finally {
            strong.recycle()
        }
    }

    /** Các file phụ (ảnh gốc full-frame, DNG) – chạy sau khi ảnh chính đã xong. */
    fun extras(ctx: Context, shot: CameraController.ShotResult, saved: Saved, prefs: Prefs): String? {
        val warns = ArrayList<String>()
        if (prefs.keepOriginal && shot.night == null && shot.jpeg.exists()) {
            try { saveFile(ctx, shot.jpeg, "${saved.base}_FULL.jpg", "image/jpeg") }
            catch (t: Throwable) { warns.add(tr("ảnh gốc: ") + errText(t)) }
        }
        shot.dng?.let {
            try { saveFile(ctx, it, "${saved.base}.dng", "image/x-adobe-dng") }
            catch (t: Throwable) { warns.add("DNG: " + errText(t)) }
        }
        return if (warns.isEmpty()) null else tr("Đã lưu ảnh chính, nhưng lỗi ") + warns.joinToString("; ")
    }

    /** Làm nét cạnh đa luồng trên độ sáng có cổng nhiễu nhẹ (thay cho Laplace 1 lõi cũ: nhanh hơn nhiều và không làm nổ hạt). */
    private fun sharpen(bmp: Bitmap, amount: Float) {
        val w = bmp.width
        val h = bmp.height
        if (w < 3 || h < 3 || amount <= 0f) return
        val sh = 64
        val strips = (h + sh - 1) / sh
        val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, MultiFrame.coreCap)
        val nextStrip = java.util.concurrent.atomic.AtomicInteger(0)
        val out = try { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) } catch (_: OutOfMemoryError) { null }
        if (out == null) return
        java.util.stream.IntStream.range(0, cores).parallel().forEach { _ ->
            val inp = IntArray(w * (sh + 2))
            val lum = IntArray(w * (sh + 2))
            val res = IntArray(w * sh)
            while (true) {
                val si = nextStrip.getAndIncrement()
                if (si >= strips) break
                val y0 = si * sh
                val y1 = minOf(h, y0 + sh)
                val bh = y1 - y0
                val r0 = maxOf(0, y0 - 1)
                val r1 = minOf(h, y1 + 1)
                val nr = r1 - r0
                synchronized(bmp) { bmp.getPixels(inp, 0, w, 0, r0, w, nr) }
                for (i in 0 until nr * w) lum[i] = MultiFrame.luma(inp[i])
                for (j in 0 until bh) {
                    val ry = y0 + j - r0
                    val ru = maxOf(0, ry - 1) * w
                    val rc = ry * w
                    val rd = minOf(nr - 1, ry + 1) * w
                    val ro = j * w
                    for (x in 0 until w) {
                        val xl = if (x > 0) x - 1 else 0
                        val xr = if (x < w - 1) x + 1 else x
                        val cur = lum[rc + x]
                        val dl = (4 * cur - (lum[ru + x] + lum[rd + x] + lum[rc + xl] + lum[rc + xr])) * 0.25f
                        val ad = if (dl < 0f) -dl else dl
                        val add = amount * dl * (ad / (ad + 6f))
                        val c = inp[rc + x]
                        val rr = (((c shr 16) and 255) + add).toInt().coerceIn(0, 255)
                        val gg = (((c shr 8) and 255) + add).toInt().coerceIn(0, 255)
                        val bb = ((c and 255) + add).toInt().coerceIn(0, 255)
                        res[ro + x] = (c and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
                    }
                }
                synchronized(out) { out.setPixels(res, 0, w, 0, y0, w, bh) }
            }
        }
        val cv = Canvas(bmp)
        cv.drawBitmap(out, 0f, 0f, null)
        out.recycle()
    }

    private fun captionFromMeta(m: CameraController.ShotMeta, device: String): Caption {
        val exp = m.exposureNs / 1e9
        val sh = if (exp > 0 && exp < 1) "1/${(1.0 / exp).roundToInt()}" else String.format(Locale.US, "%.1fs", exp)
        val apS = if (m.aperture > 0f) String.format(Locale.US, "f/%.1f", m.aperture) else "—"
        val fl = (m.eq35 * m.zoom).roundToInt()
        return Caption(device, fl, apS, sh, m.iso)
    }

    /** Dựng khung trực tiếp từ bitmap đang nằm trong RAM (an toàn OOM: không giải phóng src trước khi tạo khung thành công). */
    private fun composeInMemory(ctx: Context, src: Bitmap, rotation: Int, cap: Caption, style: Int): Bitmap {
        val upright = if (rotation != 0) {
            val mat = Matrix().apply { postRotate(rotation.toFloat()) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, mat, true)
        } else {
            src
        }
        return try {
            frameBitmap(ctx, upright, cap, style)
        } catch (t: Throwable) {
            if (upright !== src && !upright.isRecycled) upright.recycle()
            throw t
        }
    }

    /** In chữ LUNA ở góc trên-trái của ảnh THEO CHIỀU HIỂN THỊ (bù xoay EXIF để chữ không bị lệch góc/ngược chiều). */
    private fun drawLunaLogo(bmp: Bitmap, rotation: Int, text: String) {
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        val uw = if (rotation == 90 || rotation == 270) h else w
        val cv = Canvas(bmp)
        cv.save()
        when (rotation) {
            90 -> { cv.translate(0f, h); cv.rotate(-90f) }
            180 -> { cv.translate(w, h); cv.rotate(180f) }
            270 -> { cv.translate(w, 0f); cv.rotate(90f) }
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = uw * 0.017f
        p.letterSpacing = 0.28f
        p.color = Color.WHITE
        p.setShadowLayer(uw * 0.0016f, 0f, uw * 0.0008f, 0x66000000)
        val margin = uw * 0.022f
        cv.drawText(text, margin, margin - p.fontMetrics.ascent, p)
        cv.restore()
    }

    private fun scaledUpright(src: Bitmap, maxW: Int, rot: Int): Bitmap {
        val sw = if (src.width > maxW) maxW else src.width
        val sh = (src.height * sw.toFloat() / src.width).roundToInt().coerceAtLeast(1)
        var b = if (sw == src.width) src else Bitmap.createScaledBitmap(src, sw, sh, true)
        if (rot != 0) {
            val mat = Matrix().apply { postRotate(rot.toFloat()) }
            val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, mat, true)
            if (r !== b && b !== src) b.recycle()
            b = r
        }
        return b
    }

    private fun writeExif(f: File, m: CameraController.ShotMeta, w: Int, h: Int, tag: String = "") {
        val ex = ExifInterface(f)
        ex.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        ex.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        if (m.aperture > 0f) ex.setAttribute(ExifInterface.TAG_F_NUMBER, String.format(Locale.US, "%.1f", m.aperture))
        if (m.exposureNs > 0) ex.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, String.format(Locale.US, "%.6f", m.exposureNs / 1e9))
        if (m.iso > 0) ex.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, m.iso.toString())
        ex.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(m.focalMm * 1000).toInt()}/1000")
        ex.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, (m.eq35 * m.zoom).roundToInt().toString())
        ex.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date()))
        ex.setAttribute(ExifInterface.TAG_ORIENTATION, orientTag(m.rotation).toString())
        ex.setAttribute(ExifInterface.TAG_SOFTWARE, if (tag.isNotEmpty()) "Xpan-Mode ($tag)" else "Xpan-Mode")
        ex.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, w.toString())
        ex.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, h.toString())
        ex.saveAttributes()
    }

    fun saveFile(ctx: Context, file: File, name: String, mime: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, DIR)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val cr = ctx.contentResolver
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException(tr("Không tạo được file trong thư viện"))
        val os = cr.openOutputStream(uri, "w")
            ?: cr.openFileDescriptor(uri, "w")?.let { ParcelFileDescriptor.AutoCloseOutputStream(it) }
        if (os == null) {
            cr.delete(uri, null, null)
            throw IOException(tr("MediaStore không mở được luồng ghi cho {0}", name))
        }
        try {
            os.use { o -> FileInputStream(file).use { it.copyTo(o) } }
        } catch (t: Throwable) {
            cr.delete(uri, null, null)
            throw t
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        cr.update(uri, values, null, null)
        if (mime == "image/jpeg" && !name.endsWith("_FULL.jpg")) HassleWidgets.recordLatestUri(ctx, uri)
        return uri
    }

    /** Giải mã ảnh đã xoay đúng chiều theo EXIF, rộng tối đa maxW. */
    fun decodeUpright(ctx: Context, uri: Uri, maxW: Int): Bitmap? {
        val cr = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxW) sample *= 2
        val o = BitmapFactory.Options().apply { inSampleSize = sample }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) } ?: return null
        val ori = cr.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val deg = when (ori) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (deg != 0f) {
            val mat = Matrix().apply { postRotate(deg) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, mat, true)
        }
        if (bmp.width > maxW) {
            val nh = (bmp.height * maxW.toFloat() / bmp.width).roundToInt()
            bmp = Bitmap.createScaledBitmap(bmp, maxW, nh, true)
        }
        return bmp
    }

    fun readCaption(ctx: Context, uri: Uri, device: String): Caption {
        var ap = 0.0
        var exp = 0.0
        var iso = 0
        var fl = 0
        ctx.contentResolver.openInputStream(uri)?.use {
            val ex = ExifInterface(it)
            ap = ex.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0)
            exp = ex.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
            iso = ex.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
            fl = ex.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        }
        val sh = if (exp > 0 && exp < 1) "1/${(1.0 / exp).roundToInt()}" else String.format(Locale.US, "%.1fs", exp)
        val apS = if (ap > 0) String.format(Locale.US, "f/%.1f", ap) else "—"
        return Caption(device, fl, apS, sh, iso)
    }

    /** Ảnh có khung trắng + chữ HASSELBLAD + thông số, giống màn hình xem lại trong video mẫu. */
    /**
     * Ghép khung/dấu chìm ở ĐỘ PHÂN GIẢI GỐC của ảnh (không thu nhỏ). Trước đây ảnh bị ép về rộng tối đa 4096px: ảnh HQ 2× (~8192px)
     * bị thu nhỏ một nửa -> mất hết phần độ phân giải vừa ghép được. Thiếu bộ nhớ thì hạ dần 9216 -> 6144 -> 4096 (ảnh HQ 3× rộng ~12288px).
     */
    fun composeFull(ctx: Context, uri: Uri, device: String, style: Int = 0): Bitmap? {
        for (mw in intArrayOf(Int.MAX_VALUE, 9216, 6144, 4096)) {
            try { return compose(ctx, uri, mw, device, style) } catch (e: OutOfMemoryError) { System.gc() }
        }
        return null
    }

    fun compose(ctx: Context, uri: Uri, maxW: Int, device: String, style: Int = 0): Bitmap? {
        val photo = decodeUpright(ctx, uri, maxW) ?: return null
        val cap = readCaption(ctx, uri, device)
        return frameBitmap(ctx, photo, cap, style)
    }

    /** Kiểu 1 "Gallery": viền trắng rộng, logo XPAN góc trên trái, tên máy dưới trái, HASSELBLAD dưới phải. */
    private fun composeGallery(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val m = (pw * 0.064f).toInt()
        val top = (pw * 0.125f).toInt()
        val bottom = (pw * 0.131f).toInt()
        val out = Bitmap.createBitmap(pw + 2 * m, ph + top + bottom, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.WHITE)
        cv.drawBitmap(photo, m.toFloat(), top.toFloat(), null)
        photo.recycle()
        val tw = out.width.toFloat()
        val pad = tw * 0.027f
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val logo = try { BitmapFactory.decodeResource(ctx.resources, R.drawable.xpan_logo_dark) } catch (t: Throwable) { null }
        if (logo != null) {
            val lw = tw * 0.105f
            val lh = lw * logo.height / logo.width
            val cy = top * 0.34f
            cv.drawBitmap(logo, null, android.graphics.RectF(pad, cy - lh / 2f, pad + lw, cy + lh / 2f), p)
            logo.recycle()
        } else {
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD_ITALIC)
            p.textSize = tw * 0.03f
            p.color = 0xFF111111.toInt()
            cv.drawText(Body.name, pad, top * 0.5f, p)
        }

        val base = top + ph + bottom * 0.70f
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = tw * 0.0195f
        p.color = 0xFF111111.toInt()
        p.textAlign = Paint.Align.LEFT
        cv.drawText(cap.device, pad, base, p)

        p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        p.textSize = tw * 0.0215f
        p.letterSpacing = 0.3f
        p.textAlign = Paint.Align.RIGHT
        cv.drawText("HASSELBLAD", tw - pad, base, p)
        return out
    }

    /** Thu nhỏ dần (mỗi lần giảm một nửa để trung bình đúng) rồi về lưới nhỏ: dùng làm màu nền mờ theo ảnh. */
    private fun ambientSeed(photo: Bitmap): Bitmap {
        var cur = photo
        while (cur.width > 256) {
            val next = Bitmap.createScaledBitmap(cur, (cur.width / 2).coerceAtLeast(1), (cur.height / 2).coerceAtLeast(1), true)
            if (cur !== photo) cur.recycle()
            cur = next
        }
        val small = Bitmap.createScaledBitmap(cur, 16, 6, true)
        if (cur !== photo) cur.recycle()
        return small
    }

    /**
     * Kiểu 5 "Nền màu ảnh": nền mờ lấy màu từ chính tấm ảnh (tối nhẹ, sáng hơn ở trên), ảnh gần tràn ngang;
     * logo HASSELBLAD giữa phía trên, tên máy đậm + dòng thông số giữa phía dưới.
     */
    private fun composeAmbient(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val m = (pw * 0.009f).toInt().coerceAtLeast(2)
        val top = (pw * 0.082f).toInt()
        val bottom = (pw * 0.088f).toInt()
        val ow = pw + 2 * m
        val oh = ph + top + bottom
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)

        // nền: lưới màu nhỏ phóng lên hai bậc bằng lọc song tuyến -> chuyển màu mượt như ánh sáng toả
        val seed = ambientSeed(photo)
        val mid = Bitmap.createScaledBitmap(seed, 64, 24, true)
        seed.recycle()
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val cm = android.graphics.ColorMatrix().apply { setSaturation(1.15f) }
        cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
            0.62f, 0f, 0f, 0f, 6f,
            0f, 0.62f, 0f, 0f, 6f,
            0f, 0f, 0.62f, 0f, 6f,
            0f, 0f, 0f, 1f, 0f)))
        bgP.colorFilter = android.graphics.ColorMatrixColorFilter(cm)
        cv.drawBitmap(mid, null, android.graphics.RectF(0f, 0f, ow.toFloat(), oh.toFloat()), bgP)
        mid.recycle()
        val ov = Paint()
        ov.shader = android.graphics.LinearGradient(0f, 0f, 0f, oh.toFloat(),
            intArrayOf(0x40FFFFFF, 0x00000000, 0x30000000), floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, ow.toFloat(), oh.toFloat(), ov)

        cv.drawBitmap(photo, m.toFloat(), top.toFloat(), null)
        photo.recycle()

        val tw = ow.toFloat()
        val logo = loadLogo(ctx, R.drawable.hb_wordmark, (tw * 0.16f).toInt())
        if (logo != null) {
            drawLogoWithShadow(cv, logo, (tw - logo.width) / 2f, (top - logo.height) / 2f, tw * 0.004f)
            logo.recycle()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.textAlign = Paint.Align.CENTER
        p.color = Color.WHITE
        p.setShadowLayer(tw * 0.003f, 0f, tw * 0.0012f, 0x66000000)
        p.typeface = mechTypeface(ctx)
        p.letterSpacing = 0.03f
        p.textSize = tw * 0.0135f
        val by = top + ph
        cv.drawText(cap.device, tw / 2f, by + bottom * 0.46f, p)
        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.letterSpacing = 0f
        p.textSize = tw * 0.0082f
        p.color = 0xCCFFFFFF.toInt()
        cv.drawText(spec, tw / 2f, by + bottom * 0.72f, p)
        return out
    }

    /** Kiểu 2 "Dải thông số": ảnh tràn viền, dải trắng mỏng bên dưới: tên máy trái; HASSELBLAD + thông số phải. */
    private fun composeStrip(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val strip = (pw * 0.068f).toInt()
        val out = Bitmap.createBitmap(pw, ph + strip, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.WHITE)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val pad = w * 0.022f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.typeface = mechTypeface(ctx)
        p.letterSpacing = 0.03f
        p.textSize = w * 0.0155f
        p.color = 0xFF111111.toInt()
        p.textAlign = Paint.Align.LEFT
        cv.drawText(cap.device, pad, ph + strip / 2f + p.textSize * 0.35f, p)

        p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        p.textSize = w * 0.0105f
        p.letterSpacing = 0.25f
        p.textAlign = Paint.Align.RIGHT
        cv.drawText("HASSELBLAD", w - pad, ph + strip * 0.42f, p)

        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.letterSpacing = 0f
        p.textSize = w * 0.0075f
        p.letterSpacing = 0f
        p.color = 0xFF444444.toInt()
        val by = ph + strip * 0.76f
        cv.drawText(spec, w - pad, by, p)
        val tx = w - pad - p.measureText(spec)
        p.color = 0xFFF47B20.toInt()
        cv.drawCircle(tx - w * 0.0085f, by - p.textSize * 0.36f, w * 0.0042f, p)
        return out
    }

    /** Nạp logo Hasselblad (trắng, nền trong suốt) rồi co về đúng chiều rộng [targetW] px. */
    private fun loadLogo(ctx: Context, resId: Int, targetW: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inScaled = false }
        val src = try { BitmapFactory.decodeResource(ctx.resources, resId, o) } catch (t: Throwable) { null } ?: return null
        val tw = targetW.coerceAtLeast(8)
        val th = (src.height * tw.toFloat() / src.width).roundToInt().coerceAtLeast(2)
        val out = Bitmap.createScaledBitmap(src, tw, th, true)
        if (out !== src) src.recycle()
        return out
    }

    /** Vẽ logo trắng kèm bóng mềm phía dưới để vẫn đọc được trên cả nền sáng lẫn tối. */
    private fun drawLogoWithShadow(cv: Canvas, logo: Bitmap, x: Float, y: Float, shadowR: Float) {
        val blur = Paint().apply { maskFilter = BlurMaskFilter(shadowR.coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL) }
        val off = IntArray(2)
        val sh = logo.extractAlpha(blur, off)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB0000000.toInt() }
        cv.drawBitmap(sh, x + off[0], y + off[1] + shadowR * 0.35f, sp)
        sh.recycle()
        cv.drawBitmap(logo, x, y, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    /** Kiểu 3 "Logo + tên máy": không khung/dải nền; tên máy | logo HASSELBLAD (chữ logo thật) in ngay trong ảnh, căn giữa sát đáy. */
    private fun composeInImage(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val logo = loadLogo(ctx, R.drawable.hb_wordmark, (w * 0.17f).toInt())
        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
        tp.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        tp.textSize = w * 0.0165f
        tp.letterSpacing = 0.1f
        tp.color = 0xF2FFFFFF.toInt()
        tp.textAlign = Paint.Align.LEFT
        tp.setShadowLayer(w * 0.004f, 0f, w * 0.0012f, 0xB0000000.toInt())
        val txt = cap.device
        val tW = tp.measureText(txt)
        val gap = w * 0.014f
        val divW = (w * 0.0016f).coerceAtLeast(2f)
        val lw = logo?.width?.toFloat() ?: 0f
        val total = tW + gap + divW + gap + lw
        val x0 = (w - total) / 2f
        val baseY = ph - w * 0.024f                 // đường đáy chữ
        val capH = tp.textSize * 0.72f              // chiều cao chữ hoa
        cv.drawText(txt, x0, baseY, tp)
        tp.clearShadowLayer()
        // vạch ngăn mảnh giữa tên máy và logo
        val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); setShadowLayer(w * 0.003f, 0f, w * 0.001f, 0xB0000000.toInt()) }
        val dx = x0 + tW + gap
        cv.drawRect(dx, baseY - capH * 1.12f, dx + divW, baseY + capH * 0.12f, dp)
        if (logo != null) {
            val ly = baseY + (capH * 0.0f) - logo.height
            drawLogoWithShadow(cv, logo, dx + divW + gap, ly, w * 0.0035f)
            logo.recycle()
        }
        return out
    }

    /** Kiểu 4 "Logo": chỉ có logo HASSELBLAD + dòng CREATE TO INSPIRE ngay trong ảnh, không mã máy, không nền. */
    private fun composeLogoOnly(ctx: Context, photo: Bitmap): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val logo = loadLogo(ctx, R.drawable.hb_wordmark_tag, (w * 0.20f).toInt())
        if (logo != null) {
            val x = (w - logo.width) / 2f
            val y = ph - w * 0.022f - logo.height
            drawLogoWithShadow(cv, logo, x, y, w * 0.0038f)
            logo.recycle()
        }
        return out
    }

    /** Kiểu 0 cổ điển: HASSELBLAD giữa trên, tên máy + dòng thông số giữa dưới. */
    private fun composeClassic(photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val m = (pw * 0.012f).toInt()
        val top = (pw * 0.075f).toInt()
        val bottom = (pw * 0.115f).toInt()
        val out = Bitmap.createBitmap(pw + 2 * m, ph + top + bottom, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.WHITE)
        cv.drawBitmap(photo, m.toFloat(), top.toFloat(), null)
        photo.recycle()
        val cx = out.width / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD_ITALIC)
        p.textSize = pw * 0.017f
        p.letterSpacing = 0.4f
        p.color = 0xFF111111.toInt()
        p.textAlign = Paint.Align.CENTER
        cv.drawText("HASSELBLAD", cx, top * 0.62f, p)

        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.letterSpacing = 0f
        p.textSize = pw * 0.0175f
        cv.drawText(cap.device, cx, top + ph + bottom * 0.38f, p)

        val items = listOf(
            "FL" to "${cap.fl}mm", "Aperture" to cap.aperture, "Shutter" to cap.shutter, "ISO" to cap.iso.toString()
        )
        val small = pw * 0.0095f
        p.textSize = small
        p.textAlign = Paint.Align.LEFT
        val gapIn = pw * 0.008f
        val gapOut = pw * 0.022f
        var total = 0f
        for ((a, b) in items) total += p.measureText(a) + gapIn + p.measureText(b)
        total += gapOut * (items.size - 1)
        var x = cx - total / 2f
        val y = top + ph + bottom * 0.64f
        for ((a, b) in items) {
            p.color = 0xFF8A8A8A.toInt()
            cv.drawText(a, x, y, p)
            x += p.measureText(a) + gapIn
            p.color = 0xFF222222.toInt()
            cv.drawText(b, x, y, p)
            x += p.measureText(b) + gapOut
        }
        return out
    }


    // ---- Nhóm khung Luna (6..10): dùng nguyên bản logo luna. (chữ uốn mảnh + chấm đỏ), bỏ khung Gallery có logo XPAN ----

    /** Kiểu 6 "Luna · Cổ điển": khung trắng, logo luna. căn giữa trên, tên máy + thông số giữa dưới. */
    private fun composeLunaClassic(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val m = (pw * 0.012f).toInt()
        val top = (pw * 0.075f).toInt()
        val bottom = (pw * 0.115f).toInt()
        val out = Bitmap.createBitmap(pw + 2 * m, ph + top + bottom, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.WHITE)
        cv.drawBitmap(photo, m.toFloat(), top.toFloat(), null)
        photo.recycle()
        val cx = out.width / 2f
        val logo = loadLogo(ctx, R.drawable.luna_wordmark_dark, (pw * 0.115f).toInt())
        if (logo != null) {
            val lp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            cv.drawBitmap(logo, cx - logo.width / 2f, (top - logo.height) / 2f, lp)
            logo.recycle()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        p.typeface = mechTypeface(ctx)
        p.letterSpacing = 0.03f
        p.textSize = pw * 0.0175f
        p.color = 0xFF111111.toInt()
        p.textAlign = Paint.Align.CENTER
        cv.drawText(cap.device, cx, top + ph + bottom * 0.38f, p)

        val items = listOf(
            "FL" to "${cap.fl}mm", "Aperture" to cap.aperture, "Shutter" to cap.shutter, "ISO" to cap.iso.toString()
        )
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.letterSpacing = 0f
        p.textSize = pw * 0.0095f
        p.textAlign = Paint.Align.LEFT
        val gapIn = pw * 0.008f
        val gapOut = pw * 0.022f
        var total = 0f
        for ((a, b) in items) total += p.measureText(a) + gapIn + p.measureText(b)
        total += gapOut * (items.size - 1)
        var x = cx - total / 2f
        val y = top + ph + bottom * 0.64f
        for ((a, b) in items) {
            p.color = 0xFF8A8A8A.toInt()
            cv.drawText(a, x, y, p)
            x += p.measureText(a) + gapIn
            p.color = 0xFF222222.toInt()
            cv.drawText(b, x, y, p)
            x += p.measureText(b) + gapOut
        }
        return out
    }

    /** Kiểu 7 "Luna · Dải thông số": ảnh tràn viền, dải trắng mỏng bên dưới: tên máy trái; logo luna. + thông số phải. */
    private fun composeLunaStrip(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val strip = (pw * 0.068f).toInt()
        val out = Bitmap.createBitmap(pw, ph + strip, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(Color.WHITE)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val pad = w * 0.022f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = w * 0.0155f
        p.color = 0xFF111111.toInt()
        p.textAlign = Paint.Align.LEFT
        cv.drawText(cap.device, pad, ph + strip / 2f + p.textSize * 0.35f, p)

        val logo = loadLogo(ctx, R.drawable.luna_wordmark_dark, (w * 0.072f).toInt())
        if (logo != null) {
            val lp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            cv.drawBitmap(logo, w - pad - logo.width, ph + strip * 0.14f, lp)
            logo.recycle()
        }

        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = w * 0.0075f
        p.textAlign = Paint.Align.RIGHT
        p.color = 0xFF444444.toInt()
        val by = ph + strip * 0.80f
        cv.drawText(spec, w - pad, by, p)
        val tx = w - pad - p.measureText(spec)
        p.color = 0xFFE82828.toInt()
        cv.drawCircle(tx - w * 0.0085f, by - p.textSize * 0.36f, w * 0.0040f, p)
        return out
    }

    /** Kiểu 8 "Luna · Logo + tên máy": không khung/dải nền; tên máy | logo luna. in ngay trong ảnh, căn giữa sát đáy. */
    private fun composeLunaInImage(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val logo = loadLogo(ctx, R.drawable.luna_wordmark_white, (w * 0.115f).toInt())
        val tp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        tp.typeface = mechTypeface(ctx)
        tp.textSize = w * 0.0165f
        tp.letterSpacing = 0.06f
        tp.color = 0xF2FFFFFF.toInt()
        tp.textAlign = Paint.Align.LEFT
        tp.setShadowLayer(w * 0.004f, 0f, w * 0.0012f, 0xB0000000.toInt())
        val txt = cap.device
        val tW = tp.measureText(txt)
        val gap = w * 0.014f
        val divW = (w * 0.0016f).coerceAtLeast(2f)
        val lw = logo?.width?.toFloat() ?: 0f
        val total = tW + gap + divW + gap + lw
        val x0 = (w - total) / 2f
        val baseY = ph - w * 0.026f
        val capH = tp.textSize * 0.72f
        cv.drawText(txt, x0, baseY, tp)
        tp.clearShadowLayer()
        val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); setShadowLayer(w * 0.003f, 0f, w * 0.001f, 0xB0000000.toInt()) }
        val dx = x0 + tW + gap
        cv.drawRect(dx, baseY - capH * 1.12f, dx + divW, baseY + capH * 0.12f, dp)
        if (logo != null) {
            val midY = baseY - capH * 0.48f
            val ly = midY - logo.height * 0.56f
            drawLogoWithShadow(cv, logo, dx + divW + gap, ly, w * 0.0035f)
            logo.recycle()
        }
        return out
    }

    /** Kiểu 9 "Luna · Chỉ logo": in logo luna. kèm dòng "Create your moment" ngay trong ảnh, không tên máy, không nền. */
    private fun composeLunaLogoOnly(ctx: Context, photo: Bitmap): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val tp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            textSize = w * 0.0115f
            letterSpacing = 0.20f
            color = 0xF2FFFFFF.toInt()
            textAlign = Paint.Align.CENTER
            setShadowLayer(w * 0.0032f, 0f, w * 0.0010f, 0xB8000000.toInt())
        }
        val fm = tp.fontMetrics
        val tagH = fm.descent - fm.ascent
        val bottomPad = w * 0.022f
        val tagBaseY = ph - bottomPad - fm.descent
        val gap = w * 0.006f
        val logo = loadLogo(ctx, R.drawable.luna_wordmark_white, (w * 0.145f).toInt())
        if (logo != null) {
            val x = (w - logo.width) / 2f
            val y = ph - bottomPad - tagH - gap - logo.height
            drawLogoWithShadow(cv, logo, x, y, w * 0.0038f)
            logo.recycle()
        }
        cv.drawText("Create your moment", w / 2f, tagBaseY, tp)
        return out
    }

    /** Kiểu 10 "Luna · Nền màu ảnh": nền mờ theo màu ảnh, logo luna. trên, tên máy + thông số dưới. */
    private fun composeLunaAmbient(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val m = (pw * 0.009f).toInt().coerceAtLeast(2)
        val top = (pw * 0.082f).toInt()
        val bottom = (pw * 0.088f).toInt()
        val ow = pw + 2 * m
        val oh = ph + top + bottom
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)

        val seed = ambientSeed(photo)
        val mid = Bitmap.createScaledBitmap(seed, 64, 24, true)
        seed.recycle()
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val cm = android.graphics.ColorMatrix().apply { setSaturation(1.15f) }
        cm.postConcat(android.graphics.ColorMatrix(floatArrayOf(
            0.62f, 0f, 0f, 0f, 6f,
            0f, 0.62f, 0f, 0f, 6f,
            0f, 0f, 0.62f, 0f, 6f,
            0f, 0f, 0f, 1f, 0f)))
        bgP.colorFilter = android.graphics.ColorMatrixColorFilter(cm)
        cv.drawBitmap(mid, null, android.graphics.RectF(0f, 0f, ow.toFloat(), oh.toFloat()), bgP)
        mid.recycle()
        val ov = Paint()
        ov.shader = android.graphics.LinearGradient(0f, 0f, 0f, oh.toFloat(),
            intArrayOf(0x40FFFFFF, 0x00000000, 0x30000000), floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, ow.toFloat(), oh.toFloat(), ov)

        cv.drawBitmap(photo, m.toFloat(), top.toFloat(), null)
        photo.recycle()

        val tw = ow.toFloat()
        val logo = loadLogo(ctx, R.drawable.luna_wordmark_white, (tw * 0.125f).toInt())
        if (logo != null) {
            drawLogoWithShadow(cv, logo, (tw - logo.width) / 2f, (top - logo.height) / 2f, tw * 0.004f)
            logo.recycle()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.textAlign = Paint.Align.CENTER
        p.color = Color.WHITE
        p.setShadowLayer(tw * 0.003f, 0f, tw * 0.0012f, 0x66000000)
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = tw * 0.0135f
        val by = top + ph
        cv.drawText(cap.device, tw / 2f, by + bottom * 0.46f, p)
        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        p.textSize = tw * 0.0082f
        p.color = 0xCCFFFFFF.toInt()
        cv.drawText(spec, tw / 2f, by + bottom * 0.72f, p)
        return out
    }

    // ---- Nhóm khung Ngày lễ · Noel (11..15): phông chữ cơ học cổ điển riêng (xpan_mech.ttf), cây thông chìm & khung sắc màu ----

    @Volatile private var cachedMechTypeface: Typeface? = null

    /** Phông chữ cơ học cổ điển nét đậm vừa (xpan_mech.ttf) dùng riêng cho tên thiết bị & dấu ấn khung Noel. */
    private fun mechTypeface(ctx: Context): Typeface {
        cachedMechTypeface?.let { return it }
        val tf = try {
            Typeface.createFromAsset(ctx.assets, "fonts/xpan_mech.ttf")
        } catch (_: Throwable) {
            Typeface.create("sans-serif-medium", Typeface.BOLD)
        }
        cachedMechTypeface = tf
        return tf
    }

    /** Tính đường cơ sở (baseline) căn giữa dọc chuẩn xác theo FontMetrics, tránh lệch trên/dưới. */
    private fun centeredBaselineY(centerY: Float, p: Paint): Float {
        val fm = p.fontMetrics
        return centerY - (fm.ascent + fm.descent) * 0.5f
    }

    /** Vẽ bông tuyết 6 cánh nét mảnh sắc nét ở mọi độ phân giải. */
    private fun drawSnowflake(cv: Canvas, cx: Float, cy: Float, r: Float, color: Int, strokeW: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            this.color = color
            strokeWidth = strokeW.coerceAtLeast(1f)
            strokeCap = Paint.Cap.ROUND
        }
        for (k in 0 until 6) {
            val ang = k * Math.PI / 3.0
            val cosA = Math.cos(ang).toFloat()
            val sinA = Math.sin(ang).toFloat()
            cv.drawLine(cx, cy, cx + cosA * r, cy + sinA * r, p)
            val bx = cx + cosA * (r * 0.58f)
            val by = cy + sinA * (r * 0.58f)
            val br = r * 0.30f
            val a1 = ang + 0.65
            val a2 = ang - 0.65
            cv.drawLine(bx, by, bx + Math.cos(a1).toFloat() * br, by + Math.sin(a1).toFloat() * br, p)
            cv.drawLine(bx, by, bx + Math.cos(a2).toFloat() * br, by + Math.sin(a2).toFloat() * br, p)
        }
    }

    /** Vẽ bóng cây thông Noel 3 tầng chìm tinh tế (cây thông Bắc Âu) làm nền trang trí sang trọng. */
    private fun drawPineTreeSilhouette(cv: Canvas, cx: Float, baseY: Float, treeW: Float, treeH: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        val trunkH = treeH * 0.14f
        val trunkW = treeW * 0.14f
        cv.drawRect(cx - trunkW * 0.5f, baseY - trunkH, cx + trunkW * 0.5f, baseY, p)

        val foliageBot = baseY - trunkH * 0.72f
        val foliageH = treeH - trunkH * 0.72f
        val path = android.graphics.Path()

        // Tầng dưới
        path.moveTo(cx, foliageBot - foliageH * 0.52f)
        path.lineTo(cx + treeW * 0.50f, foliageBot)
        path.lineTo(cx - treeW * 0.50f, foliageBot)
        path.close()
        // Tầng giữa
        val midBot = foliageBot - foliageH * 0.28f
        path.moveTo(cx, foliageBot - foliageH * 0.78f)
        path.lineTo(cx + treeW * 0.39f, midBot)
        path.lineTo(cx - treeW * 0.39f, midBot)
        path.close()
        // Tầng ngọn
        val topBot = foliageBot - foliageH * 0.56f
        path.moveTo(cx, foliageBot - foliageH)
        path.lineTo(cx + treeW * 0.27f, topBot)
        path.lineTo(cx - treeW * 0.27f, topBot)
        path.close()
        cv.drawPath(path, p)
    }

    /** Vẽ ngôi sao 4 cánh ánh vàng tối giản. */
    private fun drawStar4(cv: Canvas, cx: Float, cy: Float, r: Float, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color }
        val ir = r * 0.24f
        val path = android.graphics.Path().apply {
            moveTo(cx, cy - r)
            lineTo(cx + ir, cy - ir)
            lineTo(cx + r, cy)
            lineTo(cx + ir, cy + ir)
            lineTo(cx, cy + r)
            lineTo(cx - ir, cy + ir)
            lineTo(cx - r, cy)
            lineTo(cx - ir, cy - ir)
            close()
        }
        cv.drawPath(path, p)
    }

    /** Kiểu 11 "Noel Cổ điển": nền trắng sứ, cây thông chìm mờ tinh tế + bông tuyết đỏ-vàng, tên máy phông cơ học căn giữa chuẩn, MERRY CHRISTMAS + EXIF phải. */
    private fun composeNoelClassic(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val strip = (pw * 0.088f).toInt()
        val out = Bitmap.createBitmap(pw, ph + strip, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawColor(0xFFFAFBFD.toInt())
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()

        val w = pw.toFloat()
        val sh = strip.toFloat()
        val topY = ph.toFloat()
        val midY = topY + sh * 0.50f

        // Đường chỉ mảnh ngăn cách ảnh và dải trắng
        val divH = (w * 0.0012f).coerceAtLeast(1f)
        cv.drawRect(0f, topY, w, topY + divH, Paint().apply { color = 0x16141820 })

        // Cây thông chìm 2 lớp mờ tinh tế ở 2 góc + bông tuyết đỏ và hạt sáng vàng champagne
        cv.save()
        cv.clipRect(0f, topY, w, topY + sh)
        drawPineTreeSilhouette(cv, w * 0.024f, topY + sh * 1.04f, sh * 0.62f, sh * 0.90f, 0x1D1E5A3E)
        drawPineTreeSilhouette(cv, w * 0.058f, topY + sh * 1.04f, sh * 0.44f, sh * 0.64f, 0x131E5A3E)
        drawPineTreeSilhouette(cv, w * 0.976f, topY + sh * 1.04f, sh * 0.62f, sh * 0.90f, 0x1D1E5A3E)
        drawPineTreeSilhouette(cv, w * 0.942f, topY + sh * 1.04f, sh * 0.44f, sh * 0.64f, 0x131E5A3E)
        cv.restore()

        val sw = (w * 0.0013f).coerceAtLeast(1.1f)
        drawSnowflake(cv, w * 0.030f, topY + sh * 0.34f, sh * 0.145f, 0xFFC62828.toInt(), sw * 0.95f)
        drawSnowflake(cv, w * 0.970f, topY + sh * 0.34f, sh * 0.145f, 0xFFC62828.toInt(), sw * 0.95f)
        drawStar4(cv, w * 0.056f, topY + sh * 0.25f, sh * 0.07f, 0xFFC89B4B.toInt())
        drawStar4(cv, w * 0.944f, topY + sh * 0.25f, sh * 0.07f, 0xFFC89B4B.toInt())

        val pad = w * 0.078f
        val mech = mechTypeface(ctx)

        // Tên thiết bị phông cơ học đậm vừa, to đầy đặn & căn giữa dọc chính xác
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = mech
            textSize = w * 0.0218f
            letterSpacing = 0.045f
            color = 0xFF15171C.toInt()
            textAlign = Paint.Align.LEFT
        }
        val dotR = (sh * 0.048f).coerceAtLeast(2.2f)
        cv.drawCircle(pad - dotR * 2.5f, midY, dotR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD0262A.toInt() })
        cv.drawText(cap.device, pad, centeredBaselineY(midY, p), p)

        // Khối chữ bên phải căn giữa cân đối 2 dòng
        p.typeface = mech
        p.textSize = w * 0.0118f
        p.letterSpacing = 0.17f
        p.color = 0xFFB07E32.toInt()
        p.textAlign = Paint.Align.RIGHT
        cv.drawText("MERRY CHRISTMAS", w - pad, centeredBaselineY(topY + sh * 0.37f, p), p)

        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        p.textSize = w * 0.0086f
        p.letterSpacing = 0.03f
        p.color = 0xFF565A64.toInt()
        cv.drawText(spec, w - pad, centeredBaselineY(topY + sh * 0.67f, p), p)
        return out
    }

    /** Kiểu 12 "Noel Đỏ lễ hội": dải đỏ nhung Giáng sinh, giữ bông tuyết trắng sắc nét + cây thông chìm sâu, tên máy phông cơ học căn giữa chuẩn. */
    private fun composeNoelCrimson(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val strip = (pw * 0.088f).toInt()
        val out = Bitmap.createBitmap(pw, ph + strip, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()

        val w = pw.toFloat()
        val sh = strip.toFloat()
        val topY = ph.toFloat()
        val midY = topY + sh * 0.50f

        val bg = Paint().apply {
            shader = android.graphics.LinearGradient(
                0f, topY, w, topY + sh,
                intArrayOf(0xFF660E15.toInt(), 0xFF8E1A22.toInt(), 0xFF660E15.toInt()),
                floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP
            )
        }
        cv.drawRect(0f, topY, w, topY + sh, bg)
        val lineH = (w * 0.0016f).coerceAtLeast(1.5f)
        cv.drawRect(0f, topY, w, topY + lineH, Paint().apply { color = 0x80E2C17A.toInt() })

        // Cây thông chìm nhẹ tạo chiều sâu sang trọng dưới nền đỏ nhung
        cv.save()
        cv.clipRect(0f, topY, w, topY + sh)
        drawPineTreeSilhouette(cv, w * 0.44f, topY + sh * 1.05f, sh * 0.56f, sh * 0.80f, 0x16000000)
        drawPineTreeSilhouette(cv, w * 0.50f, topY + sh * 1.05f, sh * 0.72f, sh * 0.98f, 0x1A000000)
        drawPineTreeSilhouette(cv, w * 0.56f, topY + sh * 1.05f, sh * 0.52f, sh * 0.74f, 0x14000000)
        cv.restore()

        val sw = (w * 0.0013f).coerceAtLeast(1.1f)
        drawSnowflake(cv, w * 0.025f, topY + sh * 0.52f, sh * 0.27f, 0xDCFFFFFF.toInt(), sw)
        drawSnowflake(cv, w * 0.049f, topY + sh * 0.28f, sh * 0.125f, 0x88FFFFFF.toInt(), sw * 0.8f)
        drawSnowflake(cv, w * 0.975f, topY + sh * 0.46f, sh * 0.27f, 0xDCFFFFFF.toInt(), sw)
        drawSnowflake(cv, w * 0.951f, topY + sh * 0.74f, sh * 0.125f, 0x88FFFFFF.toInt(), sw * 0.8f)

        val pad = w * 0.072f
        val mech = mechTypeface(ctx)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = mech
            textSize = w * 0.0218f
            letterSpacing = 0.045f
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
        }
        cv.drawText(cap.device, pad, centeredBaselineY(midY, p), p)

        p.typeface = mech
        p.textSize = w * 0.0118f
        p.letterSpacing = 0.17f
        p.color = 0xF5FFF6E6.toInt()
        p.textAlign = Paint.Align.RIGHT
        cv.drawText("HOLIDAY EDITION", w - pad, centeredBaselineY(topY + sh * 0.37f, p), p)

        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        p.textSize = w * 0.0086f
        p.letterSpacing = 0.03f
        p.color = 0xD2FFFFFF.toInt()
        cv.drawText(spec, w - pad, centeredBaselineY(topY + sh * 0.67f, p), p)
        return out
    }

    /** Kiểu 13 "Noel Thông & Vàng": nền xanh thông Bắc Âu, rừng cây thông chìm ánh vàng champagne + ánh sao mịn, tên máy phông cơ học căn giữa chuẩn. */
    private fun composeNoelPine(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val strip = (pw * 0.088f).toInt()
        val out = Bitmap.createBitmap(pw, ph + strip, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()

        val w = pw.toFloat()
        val sh = strip.toFloat()
        val topY = ph.toFloat()
        val midY = topY + sh * 0.50f
        val bg = Paint().apply {
            shader = android.graphics.LinearGradient(
                0f, topY, w, topY + sh,
                intArrayOf(0xFF0C261B.toInt(), 0xFF17402E.toInt(), 0xFF0C261B.toInt()),
                floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP
            )
        }
        cv.drawRect(0f, topY, w, topY + sh, bg)
        val gold = 0xFFDFBE7E.toInt()
        val lineH = (w * 0.0020f).coerceAtLeast(2f)
        cv.drawRect(0f, topY, w, topY + lineH, Paint().apply { color = gold })

        // Rừng cây thông Noel chìm tinh tế (cả 2 bên và cụm chìm giữa nền) thay cho cành thông đơn giản
        cv.save()
        cv.clipRect(0f, topY + lineH, w, topY + sh)
        drawPineTreeSilhouette(cv, w * 0.028f, topY + sh * 1.04f, sh * 0.64f, sh * 0.92f, 0x36DFBE7E)
        drawPineTreeSilhouette(cv, w * 0.060f, topY + sh * 1.04f, sh * 0.44f, sh * 0.66f, 0x22DFBE7E)
        drawPineTreeSilhouette(cv, w * 0.972f, topY + sh * 1.04f, sh * 0.64f, sh * 0.92f, 0x36DFBE7E)
        drawPineTreeSilhouette(cv, w * 0.940f, topY + sh * 1.04f, sh * 0.44f, sh * 0.66f, 0x22DFBE7E)
        // Cụm cây thông chìm siêu mờ ở trung tâm dải tạo chiều sâu
        drawPineTreeSilhouette(cv, w * 0.47f, topY + sh * 1.05f, sh * 0.50f, sh * 0.72f, 0x16FFFFFF)
        drawPineTreeSilhouette(cv, w * 0.51f, topY + sh * 1.05f, sh * 0.64f, sh * 0.92f, 0x1CFFFFFF)
        drawPineTreeSilhouette(cv, w * 0.55f, topY + sh * 1.05f, sh * 0.44f, sh * 0.64f, 0x14FFFFFF)
        cv.restore()

        val sw = (w * 0.0012f).coerceAtLeast(1.0f)
        drawSnowflake(cv, w * 0.056f, topY + sh * 0.28f, sh * 0.115f, 0xBBDFBE7E.toInt(), sw)
        drawSnowflake(cv, w * 0.944f, topY + sh * 0.28f, sh * 0.115f, 0xBBDFBE7E.toInt(), sw)
        drawStar4(cv, w * 0.028f, topY + sh * 0.15f, sh * 0.065f, gold)
        drawStar4(cv, w * 0.972f, topY + sh * 0.15f, sh * 0.065f, gold)

        val pad = w * 0.082f
        val mech = mechTypeface(ctx)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = mech
            textSize = w * 0.0218f
            letterSpacing = 0.045f
            color = Color.WHITE
            textAlign = Paint.Align.LEFT
        }
        cv.drawText(cap.device, pad, centeredBaselineY(midY, p), p)

        p.typeface = mech
        p.textSize = w * 0.0118f
        p.letterSpacing = 0.17f
        p.color = gold
        p.textAlign = Paint.Align.RIGHT
        cv.drawText("NOEL EDITION", w - pad, centeredBaselineY(topY + sh * 0.37f, p), p)

        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        p.textSize = w * 0.0086f
        p.letterSpacing = 0.03f
        p.color = 0xD2E4EFE8.toInt()
        cv.drawText(spec, w - pad, centeredBaselineY(topY + sh * 0.67f, p), p)
        return out
    }

    /** Kiểu 14 "Noel Tuyết phủ": ảnh tràn viền, giữ bông tuyết & bụi sao vàng ở đáy, nâng cấp tên máy | Merry Christmas bằng phông cơ học đầy đặn. */
    private fun composeNoelSnow(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val out = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)
        cv.drawBitmap(photo, 0f, 0f, null)
        photo.recycle()
        val w = pw.toFloat()
        val h = ph.toFloat()
        val bandH = h * 0.22f
        val vig = Paint().apply {
            shader = android.graphics.LinearGradient(
                0f, h - bandH, 0f, h,
                intArrayOf(0x00000000, 0x55161820, 0x9C12151C.toInt()),
                floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP
            )
        }
        cv.drawRect(0f, h - bandH, w, h, vig)

        val sw = (w * 0.0014f).coerceAtLeast(1.2f)
        drawSnowflake(cv, w * 0.045f, h - bandH * 0.34f, w * 0.022f, 0xC4FFFFFF.toInt(), sw)
        drawSnowflake(cv, w * 0.095f, h - bandH * 0.62f, w * 0.011f, 0x82FFFFFF.toInt(), sw * 0.8f)
        drawSnowflake(cv, w * 0.955f, h - bandH * 0.36f, w * 0.022f, 0xC4FFFFFF.toInt(), sw)
        drawSnowflake(cv, w * 0.905f, h - bandH * 0.64f, w * 0.011f, 0x82FFFFFF.toInt(), sw * 0.8f)

        val starP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCE8C87A.toInt() }
        val dots = floatArrayOf(
            0.14f, 0.28f, 0.0022f,  0.19f, 0.45f, 0.0015f,  0.24f, 0.22f, 0.0018f,
            0.86f, 0.30f, 0.0022f,  0.81f, 0.46f, 0.0015f,  0.76f, 0.24f, 0.0018f
        )
        var di = 0
        while (di < dots.size) {
            cv.drawCircle(w * dots[di], h - bandH * dots[di + 1], (w * dots[di + 2]).coerceAtLeast(1.5f), starP)
            di += 3
        }

        val cx = w / 2f
        val mech = mechTypeface(ctx)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
            setShadowLayer(w * 0.0045f, 0f, w * 0.0014f, 0xB8000000.toInt())
            typeface = mech
            textSize = w * 0.0195f
            letterSpacing = 0.055f
        }
        cv.drawText("${cap.device}  ·  MERRY CHRISTMAS", cx, h - w * 0.038f, p)

        val spec = "${cap.fl}mm  ${cap.aperture}  ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}  ISO${cap.iso}"
        p.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        p.textSize = w * 0.0092f
        p.letterSpacing = 0.035f
        p.color = 0xE2FFFFFF.toInt()
        cv.drawText(spec, cx, h - w * 0.018f, p)
        return out
    }

    /**
     * Kiểu 15 "Noel Khung Sắc Màu": khung đầy đặn (2 mép bên mỏng, trên-dưới dày), ảnh ở giữa.
     * Nền trắng tinh hòa màu đỏ lan rộng mờ từ góc trái dưới và xanh thông lan rộng mờ từ góc phải trên.
     * Trên ghi thông điệp Giáng sinh, dưới ghi tên máy phông cơ học + thông số chụp phong cách Hasselblad.
     */
    private fun composeNoelFestiveFrame(ctx: Context, photo: Bitmap, cap: Caption): Bitmap {
        val pw = photo.width
        val ph = photo.height
        val side = (pw * 0.024f).toInt().coerceAtLeast(8)
        val top = (pw * 0.072f).toInt().coerceAtLeast(36)
        val bottom = (pw * 0.098f).toInt().coerceAtLeast(48)
        val ow = pw + side * 2
        val oh = ph + top + bottom
        val out = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888)
        val cv = Canvas(out)

        val w = ow.toFloat()
        val h = oh.toFloat()
        val maxDim = maxOf(w, h)

        // 1. Nền trắng tinh khôi
        cv.drawColor(Color.WHITE)

        // 2. Loang màu đỏ Giáng sinh mờ hòa lan rộng từ góc trái bên dưới
        val redGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                0f, h, maxDim * 0.64f,
                intArrayOf(0x48D8222C, 0x26E43A44, 0x0DE43A44, 0x00FFFFFF),
                floatArrayOf(0f, 0.34f, 0.66f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        cv.drawRect(0f, 0f, w, h, redGlow)

        // 3. Loang màu xanh thông Noel mờ hòa lan rộng từ góc phải bên trên
        val greenGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                w, 0f, maxDim * 0.64f,
                intArrayOf(0x44127A43, 0x241D8E52, 0x0C1D8E52, 0x00FFFFFF),
                floatArrayOf(0f, 0.34f, 0.66f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        cv.drawRect(0f, 0f, w, h, greenGlow)

        // Họa tiết cây thông chìm siêu nhẹ ở 2 góc đối xứng trên nền khung
        cv.save()
        cv.clipRect(0f, 0f, w, top.toFloat())
        drawPineTreeSilhouette(cv, w * 0.945f, top * 1.06f, top * 0.56f, top * 0.82f, 0x16127A43)
        drawPineTreeSilhouette(cv, w * 0.912f, top * 1.06f, top * 0.40f, top * 0.58f, 0x0E127A43)
        cv.restore()

        cv.save()
        cv.clipRect(0f, (top + ph).toFloat(), w, h)
        drawPineTreeSilhouette(cv, w * 0.055f, h + bottom * 0.04f, bottom * 0.58f, bottom * 0.84f, 0x16C8222C)
        drawPineTreeSilhouette(cv, w * 0.090f, h + bottom * 0.04f, bottom * 0.42f, bottom * 0.60f, 0x0EC8222C)
        cv.restore()

        // 4. Đặt ảnh chính giữa khung kèm viền mảnh tinh tế
        cv.drawBitmap(photo, side.toFloat(), top.toFloat(), null)
        photo.recycle()
        val borderP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = (w * 0.0012f).coerceAtLeast(1f)
            color = 0x18000000
        }
        cv.drawRect(side.toFloat(), top.toFloat(), (side + pw).toFloat(), (top + ph).toFloat(), borderP)

        val cx = w * 0.5f
        val mech = mechTypeface(ctx)

        // 5. Dải trên: Thông điệp Giáng sinh tinh tế căn giữa + 2 ngôi sao nhỏ hai bên
        val topMidY = top * 0.50f
        val msgP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = mech
            textSize = w * 0.0138f
            letterSpacing = 0.24f
            color = 0xFF1A1D22.toInt()
            textAlign = Paint.Align.CENTER
        }
        val msg = "MERRY CHRISTMAS"
        cv.drawText(msg, cx, centeredBaselineY(topMidY, msgP), msgP)
        val halfMsgW = msgP.measureText(msg) * 0.5f
        val starR = (top * 0.095f).coerceAtLeast(3.5f)
        drawStar4(cv, cx - halfMsgW - w * 0.022f, topMidY, starR, 0xFFC8282E.toInt())
        drawStar4(cv, cx + halfMsgW + w * 0.022f, topMidY, starR, 0xFF1A7A46.toInt())

        // 6. Dải dưới (phong cách Hasselblad): Tên thiết bị phông cơ học to rõ + chấm đỏ đặc trưng, thông số EXIF căn giữa bên dưới
        val botTop = (top + ph).toFloat()
        val devP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = mech
            textSize = w * 0.0225f
            letterSpacing = 0.055f
            color = 0xFF14161A.toInt()
            textAlign = Paint.Align.CENTER
        }
        val devY = botTop + bottom * 0.39f
        cv.drawText(cap.device, cx, centeredBaselineY(devY, devP), devP)
        val devHalfW = devP.measureText(cap.device) * 0.5f
        val dotR = (bottom * 0.036f).coerceAtLeast(2.4f)
        cv.drawCircle(cx + devHalfW + dotR * 2.4f, devY, dotR, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFD6282E.toInt() })

        val spec = "${cap.fl}mm   ${cap.aperture}   ${cap.shutter}${if (cap.shutter.endsWith("s")) "" else "s"}   ISO${cap.iso}"
        val specP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            textSize = w * 0.0094f
            letterSpacing = 0.06f
            color = 0xFF525762.toInt()
            textAlign = Paint.Align.CENTER
        }
        cv.drawText(spec, cx, centeredBaselineY(botTop + bottom * 0.72f, specP), specP)
        return out
    }

    fun saveFramed(ctx: Context, uri: Uri, device: String, style: Int = 0): Uri? {
        val bmp = composeFull(ctx, uri, device, style) ?: return null
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val f = File(ctx.cacheDir, "frame_${stamp}.jpg")
        FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.JPEG, 98, it) }
        bmp.recycle()
        val res = saveFile(ctx, f, "XPAN_${stamp}_FRAME.jpg", "image/jpeg")
        f.delete()
        return res
    }
}
