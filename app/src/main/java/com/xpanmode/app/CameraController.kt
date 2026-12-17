package com.xpanmode.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraExtensionSession
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.ExtensionSessionConfiguration
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import android.view.Surface
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Camera2 thuần: mở đúng ống kính (kể cả camera vật lý ẩn trong camera logic),
 * chụp JPEG độ phân giải tối đa, chất lượng 100, bật khử nhiễu/nét ở chế độ HIGH_QUALITY.
 * Zoom số được thực hiện bằng cách CẮT ảnh gốc ở bước xử lý (không nội suy phóng to).
 */
class CameraController(
    private val ctx: Context,
    private val repo: LensRepository,
    private val cb: Callback
) {
    interface Callback {
        fun onReady(info: OpenInfo)
        fun onError(msg: String)
        fun onShot(shot: ShotResult)
        fun onFocus(ok: Boolean)
        /** Máy từ chối cấu hình HQ: đã tự mở lại ở chế độ thường. */
        fun onHqFailed() {}
        /** Khung thứ n/total của lượt chụp HQ ghép khung đã nhận xong. */
        fun onBurstFrame(n: Int, total: Int) {}
        /** LUNA Night bắt đầu phơi sáng (sau khi lấy nét xong): totalFrames là số khung dự kiến. */
        fun onNightStart(totalFrames: Int) {}
    }

    class OpenInfo(
        val lens: LensInfo, val preview: Size, val direct: Boolean, val sensorOrientation: Int,
        val evMin: Int, val evMax: Int, val evStep: Float, val maxZoom: Float, val raw: Boolean,
        val viaZoom: Boolean, val caps: Caps
    )

    /** Khả năng chỉnh tay của camera đang mở. */
    class Caps(
        val manualSensor: Boolean, val shutterMin: Long, val shutterMax: Long,
        val isoMin: Int, val isoMax: Int, val minFocus: Float, val awbModes: IntArray
    )

    class ShotMeta(
        val exposureNs: Long, val iso: Int, val aperture: Float, val focalMm: Float,
        val eq35: Float, val zoom: Float, val rotation: Int
    )

    class ShotResult(val jpeg: File, val dng: File?, val meta: ShotMeta, val extra: List<File> = emptyList(), val wantFuse: Boolean = false, val trail: Boolean = false, val night: LunaNight.Session? = null, val rawIn: RawHq.Input? = null, val longExp: LongExp.Session? = null) {
        /** Ảnh này chụp ở chế độ UP (Ultra pixel): MainActivity gán khi nhận ảnh, PhotoProcessor đọc. */
        @Volatile var up = false
        /** Live Art: đoạn clip ~3s quanh khoảnh khắc chụp (nếu bật); PhotoProcessor nhúng vào JPEG đã lưu. */
        @Volatile var live: LiveArt.Clip? = null
        /** Ảnh từ chế độ đêm của máy (nhánh Thiếu sáng của Night ART): in logo LUNA. Night Art khi bật logo. */
        @Volatile var nightArt = false
        /** UP đã chụp các khung qua xử lí của máy (không phải khung thô): PhotoProcessor làm nét nhẹ hơn để khỏi làm nét hai lần. */
        @Volatile var upDeviceIsp = false
        /** LUNA. 4: ảnh thường chụp nhiều khung ngắn, ghép 1× bằng Burst (không phóng 2× như HQ). */
        @Volatile var burst = false
        /** Phơi sáng kép: 0 = không, 1 = ảnh thứ nhất (chỉ lưu tệp tạm, không vào album), 2 = ảnh thứ hai (trộn với ảnh thứ nhất rồi lưu). */
        @Volatile var deRole = 0
        @Volatile var deSlot: DeSlot? = null
        /** Mức môi trường ánh sáng tự nhận diện lúc chụp (LowLight.TIER_*): -1 = không áp dụng (chế độ thủ công/ghép). */
        @Volatile var sceneTier = -1
        /** Phương án 1 (ảnh thường): chụp trực tiếp qua Camera2 Extensions (AUTO / HDR) của máy. */
        @Volatile var extUsed = false
        /** Phương án 2 (ảnh thường): ghép 4–5 khung RAW ở đúng độ phân giải 1× (LUNA.4I RAW 1× HDR+). */
        @Volatile var normalRaw1x = false
        /** Chế độ chụp nhanh: chụp 1 khung ZSL qua ISP phần cứng của máy, bỏ qua hậu kỳ nặng của app. */
        @Volatile var fastMode = false
        /** Mức bù sáng EV hiệu dụng (đơn vị stop = (ev + tapEvOffset) * evStep) tại đúng lúc chụp. */
        @Volatile var evStops = 0f
        /** X2D II: mức giả lập chùm tia khẩu (0 = tắt f/1.48, 1 = f/1.8, 2 = f/2.8, 3 = f/4). */
        @Volatile var starStop = 0
        /** Ảnh chụp toạ độ bảng màu 2D (Tone / Color) tại đúng lúc chụp để phủ màu sau cùng chuẩn xác. */
        @Volatile var paletteSel: PaletteSel? = null
        /** LUNA. AI HDR: chụp đa phơi sáng phần cứng (0 EV / -Mid EV / -Short EV) và ghép kim tự tháp Laplacian 6 tầng. */
        @Volatile var hdrBracket = false
        @Volatile var hdrEvs: FloatArray? = null
        @Volatile var hdrToneStrength = 0.80f
    }

    /** Yêu cầu chụp thiếu sáng: thời gian phơi (giây), hệ số cần thêm sáng so với khung xem trước, máy có đang vững (chân máy) không. */
    private class NightPlan(val secs: Int, val boost: Float, val steady: Boolean, val longExp: Boolean = false)

    private class Pending(val rawWanted: Boolean, val zoom: Float, val rotation: Int, val frames: Int = 1, val trail: Boolean = false, val night: NightPlan? = null, val rawHq: Boolean = false) {
        // --- chỉ dùng cho HQ RAW
        val rawFiles = ArrayList<File>()
        var rawW = 0
        var rawH = 0
        var rawFail = false
        // --- chỉ dùng cho LUNA Night
        var session: LunaNight.Session? = null
        var leSession: LongExp.Session? = null
        var scheduled = 0
        var got = 0
        var failed = 0
        var closed = false
        var stop = false
        var nightDone = false
        var t0 = 0L
        var estTotal = 0
        var burst = false
        var sceneTier = -1
        var extUsed = false
        var normalRaw1x = false
        var hdrBracket = false
        var hdrEvs: FloatArray? = null
        var hdrToneStrength = 0.80f
        var fastMode = false
        var evStops = 0f
        var jpeg: File? = null
        val extra = ArrayList<File>()
        var completed = 0
        var result: TotalCaptureResult? = null
        var physRes: CaptureResult? = null
        var raw: Image? = null
    }

    private val thread = HandlerThread("xpan-camera").also { it.start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { handler.post(it) }

    private var gen = 0
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var chars: CameraCharacteristics? = null
    private var lens: LensInfo? = null
    private var physicalId: String? = null
    private var wantRaw = false
    private var previewBuilder: CaptureRequest.Builder? = null
    private var ev = 0
    private var tapEvOffset = 0
    private var aeRegions: Array<MeteringRectangle>? = null
    @Volatile private var params = CamParams()
    @Volatile var lastExposureNs = 10_000_000L
        private set
    @Volatile var lastIso = 100
        private set
    /** Mức ánh sáng hiện tại đang hiển thị trên HUD (có hysteresis), dùng đồng bộ lúc bấm chụp. */
    @Volatile var activeSceneTier = -1
    private var zoom = 1f
    private var afRegions: Array<MeteringRectangle>? = null
    private var busy = false
    /** Các lệnh chụp bấm khi đang bận (chụp liên tiếp ở chế độ màn chập): chạy lần lượt ngay khi xong tấm trước. */
    private val queued = java.util.ArrayDeque<Int>()

    private fun idle() {
        busy = false
        val n = queued.pollFirst()
        if (n != null) handler.post { capture(n) }
        else if (flashPulse) handler.post { flashPulse = false; updatePreview() }     // chụp xong: tắt đèn (flash "bật")
    }
    private var pending: Pending? = null
    private var afterClose: Runnable? = null
    private var texture: SurfaceTexture? = null
    private var previewSize = Size(1280, 720)
    private var basePreview = Size(1280, 720)
    private var curJpeg = Size(4000, 3000)
    private var baseRatio = 1f
    private var focusPending = false
    private var focusT0 = 0L
    private var hwBase = 0f   // >0: đang dùng zoom phần cứng của camera chính để tới ống kính ẩn (tele/ultra)

    private companion object {
        const val MF_FRAMES = 5
        /** LUNA.4I (khi bật App xử lí ảnh thường): 3 khung khi ISO vừa, 4 khung khi thiếu sáng, 5 khung khi rất tối (ISO >= 800). */
        const val BURST_FRAMES = 3
        const val BURST_FRAMES_DARK = 3
        const val BURST_FRAMES_VERY_DARK = 4
        const val BURST_ISO = 150
        const val BURST_EXP_NS = 16_000_000L
        /** Số khung của chế độ UP (Ultra pixel): nhiều khung hơn để lấy thêm chi tiết thật từ các độ lệch dưới điểm ảnh (tốn thêm bộ nhớ + thời gian ghép). */
        const val UP_FRAMES = 9
        /** Khổ 4:3 (X2D II): mỗi khung 12,6 MP (gấp ~2 khung cắt 65:24) nên giảm số khung để thời gian ghép / bộ nhớ không gấp đôi. Tăng lên nếu máy dư RAM. */
        const val X2D_MF_FRAMES = 4
        const val X2D_UP_FRAMES = 5
        /** Vệt sáng: số khung chụp liên tiếp rồi căn chỉnh + xếp chồng thành ảnh phơi sáng dài. */
        const val TRAIL_FRAMES = 12
        /** LUNA Night: bộ đệm ảnh của ImageReader, trần số khung đặt lệnh, JPEG nén nhẹ hơn vì nhiễu che mất khác biệt. */
        const val NIGHT_READER = 6
        const val NIGHT_MAX_FRAMES = 240
        const val NIGHT_JPEG_Q: Byte = 95
        /** Chuỗi chụp ghép khung: xin camera giảm làm nét cạnh + khử nhiễu (EDGE OFF, NR MINIMAL) vì app tự ghép/khử nhiễu/làm nét sau.
         *  ISP làm nét từng khung tạo hiệu ứng "chuỗi hạt" trên sợi mảnh (tóc, lông mi). Máy nào bỏ qua yêu cầu này thì không đổi gì. Đặt false để tắt. */
        const val MF_LIGHT_ISP = true
    }

    // ---------------------------------------------------------------- mở / đóng

    /** Đang dùng chế độ HQ (độ phân giải tối đa) cho phiên hiện tại. */
    /** LUNA. AI HDR tự động trên X2D 4:3 (do MainActivity cập nhật từ HdrDiagNet thời gian thực). */
    @Volatile var autoHdrEnabled: Boolean = false
    @Volatile var autoHdrPlan: LunaHdrEngine.HdrPlan = LunaHdrEngine.HdrPlan.OFF

    /** Thuật toán LUNA.4I cho ảnh thường: 0=Auto, 1=Extensions AUTO/HDR, 2=RAW 1× HDR+, 3=Burst 4–5 khung tắt ANR. */
    @Volatile var normalAlgo = 0
    @Volatile var appIsp = false
    @Volatile var hqActive = false
        private set
    /** HQ ghép nhiều khung (khi máy không chụp được độ phân giải tối đa): số khung chụp liên tiếp mỗi lần bấm. */
    @Volatile var multiFrame = false
    /** Chế độ ảnh thường đang mở: cho phép chạy 1 trong 3 đường ống LUNA.4I (Extensions / RAW 1× / Burst). */
    @Volatile var burstMode = false
    /** Chế độ chụp nhanh: dùng trực tiếp ISP phần cứng + ZSL của máy, ưu tiên tốc độ chụp siêu nhanh. */
    @Volatile var fastMode = false
    @Volatile var panoMode = false
    @Volatile private var panoLock = false
    @Volatile private var lastFocusDist = -1f
    @Volatile private var panoLockedFocus = -1f

    fun setPanoLock(lock: Boolean) {
        panoLock = lock
        panoLockedFocus = if (lock && lastFocusDist >= 0f) lastFocusDist else -1f
        handler.post { try { updatePreview() } catch (_: Exception) {} }
    }
    /** Phiên Camera2 Extensions đang chạy trực tiếp cho ảnh thường (Android 12+). */
    private var extSession: CameraExtensionSession? = null
    private var extModeActive: Int = -1
    private var extReqKeys: Set<CaptureRequest.Key<*>>? = null
    /** Danh sách ID ống kính mà Extensions AUTO/HDR hoặc RAW 1× từng báo lỗi trong phiên chạy này -> tự động lùi phương án dự phòng. */
    private val extBrokenIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private val rawNormalBrokenIds = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Đánh dấu ZSL template từng treo/lỗi trên thiết bị hiện tại -> tự động chuyển sang STILL_CAPTURE an toàn. */
    @Volatile private var zslBroken = false
    /** Bộ hẹn giờ chống treo 13%: nếu HAL không trả đủ khung hoặc nuốt lệnh chụp, tự động ép lưu hoặc thoát sạch. */
    private var captureWatchdog: Runnable? = null
    /** Đang mở luồng RAW phục vụ ghép 4–5 khung RAW 1× HDR+ ở chế độ thường. */
    private var rawNormalActive = false
    /** Chế độ UP: chụp UP_FRAMES khung thay vì MF_FRAMES. Đặt trước khi mở camera (bộ đệm ảnh tính theo số khung). */
    @Volatile var upMode = false
    /** Live Art: thêm luồng YUV nhỏ vào phiên xem trước để ghi vòng khung hình thật (đặt trước khi mở camera). */
    @Volatile var liveMode = false
    /** Nơi nhận khung YUV của Live Art (do MainActivity gán). */
    @Volatile var liveSink: LiveArt.Recorder? = null
    private var liveReader: ImageReader? = null
    private var liveThread: HandlerThread? = null
    private val liveHandler: Handler by lazy {
        Handler(HandlerThread("xpan-live").also { it.start(); liveThread = it }.looper)
    }
    /** Flash: 0 = tắt, 1 = bật (đèn chớp sáng khi chụp), 2 = luôn bật (đèn sáng liên tục lúc ngắm + chụp). */
    @Volatile var flashMode = 0
    /** Đang bật đèn tạm thời cho một lần chụp ở chế độ flash "bật" (tắt lại khi chụp xong). */
    @Volatile private var flashPulse = false
    /** Ống kính đang mở có đèn flash không (chưa mở camera thì coi là có). */
    fun hasFlash(): Boolean = chars?.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) != false
    fun applyFlashMode(m: Int) {
        handler.post {
            flashMode = m
            if (m != 1) flashPulse = false
            if (extSession != null && m != 0) { reopen(0, wantRaw); return@post }
            updatePreview()
        }
    }
    /** UP + "máy xử lí ảnh": không ép tắt khử nhiễu/làm nét của máy khi chụp các khung (giữ mặc định của máy). */
    @Volatile var upDeviceIsp = false
    /** Số khung mỗi lần bấm chụp ghép khung. */
    val mfFrames: Int get() = if (Body.x2d) (if (upMode) X2D_UP_FRAMES else X2D_MF_FRAMES) else if (upMode) UP_FRAMES else MF_FRAMES
    /** HQ RAW: ghép từ khung RAW (chỉ có hiệu lực khi multiFrame, máy có RAW và không có luồng 50MP). */
    @Volatile var rawHq = false
    private var rawHqActive = false
    /** Vệt sáng (Thợ săn ánh sáng): chụp liên tiếp TRAIL_FRAMES khung để xếp chồng. Chỉ ở chế độ thường. */
    @Volatile var trailMode = false
    /** LUNA Night (thiếu sáng): chụp liên tục trong N giây, ghép streaming. Chỉ ở chế độ thường (không đi cùng HQ / vệt sáng / RAW). */
    @Volatile var nightMode = false
    @Volatile private var nightReq: NightPlan? = null
    private var wantHq = false
    private var hqSize: Size? = null
    private var hqMaxRes = false
    /** Hạ cấp luồng tự động khi HAL từ chối phiên nhiều bộ đệm / YUV phụ: 0 = đầy đủ, 1 = tắt luồng Live YUV, 2 = giảm bộ đệm JPEG về 2. */
    private var sessionDowngrade = 0

    fun open(l: LensInfo, st: SurfaceTexture, preview: Size, raw: Boolean, lensRatio: Float, hq: Boolean = false) {
        handler.post {
            closeNow(Runnable {
                val g = gen
                lens = l
                texture = st
                basePreview = preview
                previewSize = preview
                baseRatio = lensRatio
                chars = repo.chars[l.id]
                curJpeg = l.jpegSize
                hwBase = 0f
                sessionDowngrade = 0
                wantHq = hq
                val pick = if (hq) repo.hqPick(l) else null
                hqSize = pick?.first
                hqMaxRes = pick?.second == true
                // HQ dùng khi mở trực tiếp hoặc qua camera logic (luồng vật lý); không dùng khi phải zoom camera chính. RAW không đi cùng HQ
                wantRaw = raw && l.rawSize != null && hqSize == null && !multiFrame && !trailMode && !nightMode
                rawHqActive = rawHq && multiFrame && l.rawSize != null && hqSize == null
                val normalClean = !fastMode && !panoMode && !multiFrame && !hq && !trailMode && !nightMode && !wantRaw && !liveMode
                val extAvail = OemCameraProfile.allowNormalExtensions && normalClean && (normalAlgo == 0 || normalAlgo == 1) && flashMode == 0 && !manualAe() && !manualFocus() && !extBrokenIds.contains(l.id) && repo.normalExtMode(l) != null
                rawNormalActive = OemCameraProfile.allowNormalRaw1x && normalClean && !extAvail && l.rawSize != null && !rawNormalBrokenIds.contains(l.id) && (normalAlgo == 2 || normalAlgo == 0 || normalAlgo == 1)
                ev = 0
                afRegions = null
                attemptOpen(g, 0)
            })
        }
    }

    fun close() {
        handler.post { closeNow(null) }
    }

    fun release() {
        handler.post {
            closeNow(null)
            try { liveThread?.quitSafely() } catch (_: Throwable) {}
            liveThread = null
            thread.quitSafely()
        }
    }

    private fun closeNow(after: Runnable?) {
        gen++
        cancelCaptureWatchdog()
        busy = false
        queued.clear()
        try { session?.close() } catch (_: Exception) {}
        session = null
        try { extSession?.close() } catch (_: Exception) {}
        extSession = null
        extModeActive = -1
        extReqKeys = null
        try { pending?.raw?.close() } catch (_: Exception) {}
        try { pending?.session?.abort() } catch (_: Exception) {}
        try { pending?.leSession?.abort() } catch (_: Exception) {}
        pending = null
        try { jpegReader?.close() } catch (_: Exception) {}
        jpegReader = null
        try { rawReader?.close() } catch (_: Exception) {}
        rawReader = null
        try { liveReader?.close() } catch (_: Exception) {}
        liveReader = null
        previewBuilder = null
        val d = device
        device = null
        if (d == null) {
            previewSurface?.release()
            previewSurface = null
            after?.run()
            return
        }
        afterClose = Runnable {
            previewSurface?.release()
            previewSurface = null
            after?.run()
        }
        try { d.close() } catch (_: Exception) { runAfterClose() }
        handler.postDelayed({ runAfterClose() }, 700)
    }

    private fun runAfterClose() {
        val a = afterClose
        afterClose = null
        a?.run()
    }

    private fun fail(msg: String) {
        main.post { cb.onError(msg) }
    }

    private fun cancelCaptureWatchdog() {
        captureWatchdog?.let { handler.removeCallbacks(it) }
        captureWatchdog = null
    }

    private fun armCaptureWatchdog(p: Pending, timeoutMs: Long) {
        cancelCaptureWatchdog()
        val g = gen
        val r = Runnable {
            captureWatchdog = null
            if (g != gen || pending !== p) return@Runnable
            if (p.jpeg != null) {
                if (p.normalRaw1x && p.rawFiles.size < p.frames) {
                    lens?.let { rawNormalBrokenIds.add(it.id) }
                }
                try { resumePreview() } catch (_: Throwable) {}
                tryFinish(force = true)
                return@Runnable
            }
            if (p.extUsed) lens?.let { extBrokenIds.add(it.id) }
            if (p.fastMode) zslBroken = true
            if (p.normalRaw1x) lens?.let { rawNormalBrokenIds.add(it.id) }
            try { p.raw?.close() } catch (_: Exception) {}
            p.rawFiles.forEach { try { it.delete() } catch (_: Throwable) {} }
            pending = null
            idle()
            if (p.extUsed) {
                reopen(0, false)
            } else {
                try { resumePreview() } catch (_: Throwable) {}
            }
            fail(tr("Máy phản hồi chậm khi chụp — vui lòng bấm chụp lại"))
        }
        captureWatchdog = r
        handler.postDelayed(r, timeoutMs)
    }

    private var openBusyRetries = 0

    private fun nextAttempt(@Suppress("UNUSED_PARAMETER") l: LensInfo, a: Int): Int? = when (a) {
        0 -> if (OemCameraProfile.allowPhysicalStream) 1 else 2
        1 -> 2
        else -> null
    }

    /**
     * Thứ tự thử: 0 = mở trực tiếp ID ống kính; 1 = mở camera logic + physical stream;
     * 2 = mở camera sau chính rồi zoom phần cứng (CONTROL_ZOOM_RATIO) để hệ thống chuyển sang ống kính ẩn.
     */
    @SuppressLint("MissingPermission")
    private fun attemptOpen(g: Int, attempt: Int) {
        val l = lens ?: return
        val camId: String
        val phys: String?
        val parent = l.parentId
        if (attempt == 0) {
            camId = l.id; phys = null
        } else if (attempt == 1) {
            val pid = parent ?: repo.fallbackBackId()
            if (pid == null || pid == l.id) { attemptOpen(g, 2); return }
            camId = pid; phys = l.id
        } else {
            val fb = repo.fallbackBackId()
            if (fb == null) { fail(tr("Không mở được ống kính {0}", l.id)); return }
            camId = fb; phys = null
        }
        physicalId = phys
        hqActive = attempt <= 1 && wantHq && hqSize != null
        if (attempt >= 2) {
            val fc = repo.chars[camId]
            chars = fc
            curJpeg = repo.maxJpeg(fc) ?: l.jpegSize
            previewSize = repo.previewSizeFor(fc, curJpeg)
            wantRaw = false
            rawHqActive = false   // zoom camera chính: không có luồng RAW của ống kính ẩn
            rawNormalActive = false
            var r = baseRatio
            if (Build.VERSION.SDK_INT >= 30) {
                val rg = fc?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                if (rg != null) r = r.coerceIn(rg.lower, rg.upper)
            }
            hwBase = r
        } else {
            chars = repo.chars[l.id]
            curJpeg = l.jpegSize
            previewSize = basePreview
            hwBase = 0f
        }
        try {
            repo.manager.openCamera(camId, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (g != gen) { d.close(); return }
                    openBusyRetries = 0
                    device = d
                    createSession(g, d, attempt)
                }

                override fun onDisconnected(d: CameraDevice) {
                    d.close()
                    if (g == gen) device = null
                }

                override fun onClosed(d: CameraDevice) {
                    runAfterClose()
                }

                override fun onError(d: CameraDevice, error: Int) {
                    d.close()
                    if (g != gen) return
                    device = null
                    if ((error == CameraDevice.StateCallback.ERROR_CAMERA_IN_USE ||
                         error == CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE) &&
                        openBusyRetries < 2
                    ) {
                        openBusyRetries++
                        handler.postDelayed({ if (g == gen) attemptOpen(g, attempt) }, 160L)
                        return
                    }
                    val n = nextAttempt(l, attempt)
                    if (n != null) attemptOpen(g, n)
                    else fail(tr("Không mở được camera {0} (lỗi {1})", l.id, error))
                }
            }, handler)
        } catch (e: Exception) {
            val n = nextAttempt(l, attempt)
            if (n != null) attemptOpen(g, n)
            else fail(tr("Không mở được camera {0}: {1}", l.id, e.message))
        }
    }

    private fun outCfg(s: Surface): OutputConfiguration {
        val c = OutputConfiguration(s)
        physicalId?.let { c.setPhysicalCameraId(it) }
        return c
    }

    /** Kiểm tra xem phiên hiện tại có nên mở trực tiếp bằng Camera2 Extensions (AUTO / HDR) không. */
    private fun wantNormalExt(l: LensInfo, attempt: Int): Int? {
        if (!OemCameraProfile.allowNormalExtensions) return null
        if (Build.VERSION.SDK_INT < 31 || attempt != 0 || physicalId != null) return null
        if (fastMode || panoMode || multiFrame || wantHq || hqActive || trailMode || nightMode || wantRaw || liveMode) return null
        if (flashMode != 0 || manualAe() || manualFocus()) return null
        // Chế độ X2D 4:3 ở Auto luôn dùng phiên Camera2 đầy đủ để LUNA. AI HDR chụp đa phơi sáng phần cứng tức thì
        if (Body.x2d && !Body.x2d169 && normalAlgo == 0) return null
        if (normalAlgo != 0 && normalAlgo != 1) return null
        if (extBrokenIds.contains(l.id)) return null
        return repo.normalExtMode(l)
    }

    @SuppressLint("NewApi")
    private fun createExtSession(g: Int, d: CameraDevice, l: LensInfo, extType: Int, st: SurfaceTexture): Boolean {
        return try {
            val ec = repo.manager.getCameraExtensionCharacteristics(l.id)
            val jSizes = ec.getExtensionSupportedSizes(extType, ImageFormat.JPEG)
            val pSizes = ec.getExtensionSupportedSizes(extType, SurfaceTexture::class.java)
            val jSize = jSizes.maxByOrNull { it.width.toLong() * it.height } ?: return false
            val targetAspect = jSize.width.toFloat() / jSize.height
            val pSize = pSizes
                .filter { it.width <= 1920 && it.height <= 1440 }
                .minByOrNull { abs(it.width.toFloat() / it.height - targetAspect) * 10f - (it.width * it.height) / 1e7f }
                ?: pSizes.maxByOrNull { it.width.toLong() * it.height }
                ?: return false
            curJpeg = jSize
            previewSize = pSize
            st.setDefaultBufferSize(pSize.width, pSize.height)
            val ps = Surface(st)
            previewSurface = ps
            val jr = ImageReader.newInstance(jSize.width, jSize.height, ImageFormat.JPEG, 2)
            jr.setOnImageAvailableListener({ r -> onJpeg(r) }, handler)
            jpegReader = jr
            extReqKeys = if (Build.VERSION.SDK_INT >= 33) {
                try { ec.getAvailableCaptureRequestKeys(extType) } catch (_: Throwable) { null }
            } else null
            val outs = listOf(OutputConfiguration(ps), OutputConfiguration(jr.surface))
            val cfg = ExtensionSessionConfiguration(extType, outs, executor, object : CameraExtensionSession.StateCallback() {
                override fun onConfigured(s: CameraExtensionSession) {
                    if (g != gen) { try { s.close() } catch (_: Throwable) {} ; return }
                    extSession = s
                    extModeActive = extType
                    startExtPreview()
                    val inf = info()
                    main.post { cb.onReady(inf) }
                }
                override fun onConfigureFailed(s: CameraExtensionSession) {
                    if (g != gen) return
                    extBrokenIds.add(l.id)
                    rawNormalActive = OemCameraProfile.allowNormalRaw1x && l.rawSize != null && !rawNormalBrokenIds.contains(l.id)
                    reopen(0, false)
                }
                override fun onClosed(s: CameraExtensionSession) {}
            })
            d.createExtensionSession(cfg)
            true
        } catch (_: Throwable) {
            extBrokenIds.add(l.id)
            false
        }
    }

    private fun createSession(g: Int, d: CameraDevice, attempt: Int) {
        val l = lens ?: return
        val st = texture ?: return
        val extType = wantNormalExt(l, attempt)
        if (extType != null) {
            if (createExtSession(g, d, l, extType, st)) return
            rawNormalActive = OemCameraProfile.allowNormalRaw1x && l.rawSize != null && !rawNormalBrokenIds.contains(l.id) && (normalAlgo == 2 || normalAlgo == 0 || normalAlgo == 1)
        }
        try {
            if (sessionDowngrade >= 3) {
                val map = chars?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val pSizes = map?.getOutputSizes(SurfaceTexture::class.java)
                val jSizes = map?.getOutputSizes(ImageFormat.JPEG)
                val safeJ = jSizes?.filter { it.width.toLong() * it.height in 2_000_000L..12_600_000L }
                    ?.minByOrNull { abs(it.width.toFloat() / it.height - 4f / 3f) * 10f - (it.width * it.height) / 1e7f }
                    ?: jSizes?.filter { it.width.toLong() * it.height <= 12_600_000L }?.maxByOrNull { it.width.toLong() * it.height }
                if (safeJ != null) curJpeg = safeJ
                val safeP = pSizes?.filter { it.width <= 1280 && it.height <= 960 }
                    ?.maxByOrNull { it.width.toLong() * it.height }
                    ?: pSizes?.minByOrNull { it.width.toLong() * it.height }
                if (safeP != null) previewSize = safeP
            }
            st.setDefaultBufferSize(previewSize.width, previewSize.height)
            val ps = Surface(st)
            previewSurface = ps
            val hqSz = if (hqActive) hqSize else null
            val wantBufs = if (multiFrame) mfFrames + 1 else if (trailMode) TRAIL_FRAMES + 1 else if (nightMode) NIGHT_READER else if (burstMode || rawNormalActive) BURST_FRAMES_VERY_DARK + 1 else if (fastMode) 4 else 2
            val baseBufs = if (sessionDowngrade >= 2) 2 else wantBufs
            val jpegBufs = if (sessionDowngrade >= 3) 2 else if (!multiFrame && !trailMode && !nightMode) baseBufs.coerceAtMost(OemCameraProfile.maxStandardJpegBufs) else baseBufs
            val jr = if (hqSz != null) ImageReader.newInstance(hqSz.width, hqSz.height, ImageFormat.JPEG, 1)
            else ImageReader.newInstance(curJpeg.width, curJpeg.height, ImageFormat.JPEG, jpegBufs)
            jr.setOnImageAvailableListener({ r -> onJpeg(r) }, handler)
            jpegReader = jr
            val outs = ArrayList<OutputConfiguration>()
            outs.add(outCfg(ps))
            val jcfg = outCfg(jr.surface)
            if (hqSz != null && hqMaxRes && Build.VERSION.SDK_INT >= 31) {
                jcfg.addSensorPixelModeUsed(CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
            }
            outs.add(jcfg)
            val rs = l.rawSize
            val needRawBurst = rawHqActive || rawNormalActive
            if (sessionDowngrade < 3 && (wantRaw || needRawBurst) && rs != null) {
                val rBufs = if (rawHqActive) mfFrames + 1 else if (rawNormalActive) BURST_FRAMES_VERY_DARK + 1 else 2
                val rr = ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, rBufs)
                rr.setOnImageAvailableListener({ r -> onRaw(r) }, handler)
                rawReader = rr
                outs.add(outCfg(rr.surface))
            }
            // Live Art: luồng YUV nhỏ (cùng tỉ lệ ảnh) để ghi vòng khung hình thật; trên Oppo/Samsung LIMITED/LEGACY không gắn thêm luồng thứ 3
            val hwLv = chars?.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
            val compatYuvOk = !OemCameraProfile.isCompatOem ||
                hwLv == CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL ||
                hwLv == CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3
            if (compatYuvOk && sessionDowngrade < 1 && liveMode && !hqActive && !rawHqActive && !rawNormalActive && !multiFrame && !nightMode && !trailMode && !wantRaw) {
                try {
                    val ls = repo.liveSizeFor(chars, curJpeg)
                    val lr = ImageReader.newInstance(ls.width, ls.height, ImageFormat.YUV_420_888, 4)
                    lr.setOnImageAvailableListener({ r -> onLiveImage(r) }, liveHandler)
                    liveReader = lr
                    outs.add(outCfg(lr.surface))
                } catch (_: Throwable) {
                    liveReader = null
                }
            }
            val cfg = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, outs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (g != gen) { s.close(); return }
                        session = s
                        startPreview()
                        val inf = info()
                        main.post { cb.onReady(inf) }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        if (g != gen) return
                        val n = nextAttempt(l, attempt)
                        if (hqActive) {
                            // máy không cho ghép luồng độ phân giải tối đa với xem trước: về chế độ thường
                            wantHq = false; hqSize = null; hqMaxRes = false; hqActive = false
                            main.post { cb.onHqFailed() }
                            reopen(attempt, false)
                        }
                        else if (rawHqActive) { rawHqActive = false; reopen(attempt, false) }
                        else if (rawNormalActive) { rawNormalBrokenIds.add(l.id); rawNormalActive = false; reopen(attempt, false) }
                        else if (wantRaw) reopen(attempt, false)
                        else if (sessionDowngrade == 0 && liveMode) { sessionDowngrade = 1; reopen(attempt, false) }
                        else if (sessionDowngrade < 2 && (multiFrame || burstMode || trailMode || nightMode)) { sessionDowngrade = 2; reopen(attempt, false) }
                        else if (sessionDowngrade < 3) { sessionDowngrade = 3; reopen(attempt, false) }
                        else if (n != null) { sessionDowngrade = 0; reopen(n, false) }
                        else fail(tr("Không tạo được phiên camera cho ống kính {0}", l.id))
                    }
                })
            d.createCaptureSession(cfg)
        } catch (e: Exception) {
            val n = nextAttempt(l, attempt)
            if (n != null) reopen(n, false) else fail(tr("Lỗi tạo phiên camera: {0}", e.message))
        }
    }

    private fun reopen(attempt: Int, raw: Boolean) {
        closeNow(Runnable {
            val g = gen
            wantRaw = raw
            attemptOpen(g, attempt)
        })
    }

    private fun info(): OpenInfo {
        val c = chars!!
        val l = lens!!
        val evr = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)
        val maxZoom = min(5f, sqrt(l.megapixels / 3f)).coerceAtLeast(1f)
        return OpenInfo(
            l, previewSize, physicalId == null && hwBase == 0f,
            c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90,
            evr?.lower ?: 0, evr?.upper ?: 0, step?.toFloat() ?: 0f, maxZoom, wantRaw,
            hwBase > 0f && !l.logicalZoom, caps()
        )
    }

    private fun caps(): Caps {
        val c = chars!!
        val cap = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val et = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoR = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        return Caps(
            cap.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) && et != null && isoR != null,
            et?.lower ?: 0L, et?.upper ?: 0L, isoR?.lower ?: 0, isoR?.upper ?: 0,
            c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f,
            c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf(CameraMetadata.CONTROL_AWB_MODE_AUTO)
        )
    }

    /** Đọc mức bù sáng EV hiệu dụng hiện tại theo đơn vị stop (gồm cả vòng xoay EV và kéo sáng chạm lấy nét). */
    private fun currentEvStops(): Float {
        val c = chars ?: return 0f
        val step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
        if (step <= 0f) return 0f
        val er = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        val effEv = if (er != null) (ev + tapEvOffset).coerceIn(er.lower, er.upper) else (ev + tapEvOffset)
        return effEv * step
    }

    /** Đang chỉnh tay tốc độ/ISO (AE tắt). */
    private fun manualAe(): Boolean {
        val p = params
        return (p.shutterNs > 0L || p.iso > 0) && chars?.let { caps().manualSensor } == true
    }

    /** Đang lấy nét tay (AF tắt). */
    private fun manualFocus(): Boolean = params.focus >= 0f && (chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f) > 0f

    // ---------------------------------------------------------------- preview

    private fun activeArray(): Rect = chars?.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: Rect(0, 0, 4000, 3000)

    private fun crop(z: Float): Rect {
        val a = activeArray()
        val zz = z.coerceAtLeast(1f)
        val w = (a.width() / zz).toInt()
        val h = (a.height() / zz).toInt()
        val l = a.centerX() - w / 2
        val t = a.centerY() - h / 2
        return Rect(l, t, l + w, t + h)
    }

    private fun hwRatio(z: Float): Float {
        val v = (if (hwBase > 0f) hwBase else 1f) * z
        if (Build.VERSION.SDK_INT >= 30) {
            val r = chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
            if (r != null) return v.coerceIn(r.lower, r.upper)
        }
        return v
    }

    private fun useHwZoomRatio(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val zr = chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: return false
        return hwBase > 0f || lens?.logicalZoom == true || (zoom < 0.999f && zr.lower < 1f)
    }

    private fun applyZoom(b: CaptureRequest.Builder) {
        if (useHwZoomRatio() && Build.VERSION.SDK_INT >= 30) {
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, hwRatio(zoom))
            if (!OemCameraProfile.isCompatOem) {
                b.set(CaptureRequest.SCALER_CROP_REGION, activeArray())
            }
        } else {
            b.set(CaptureRequest.SCALER_CROP_REGION, crop(if (hwBase > 0f) max(1f, hwBase * zoom) else zoom))
        }
    }

    private fun applyCommon(b: CaptureRequest.Builder) {
        val c = chars ?: return
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        val p = params
        if (panoLock) {
            b.set(CaptureRequest.CONTROL_AE_LOCK, true)
            b.set(CaptureRequest.CONTROL_AWB_LOCK, true)
        }
        val afm = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (p.focus >= 0f && minFocus > 0f) {
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, p.focus.coerceIn(0f, minFocus))
        } else if (panoLock && panoLockedFocus >= 0f && minFocus > 0f) {
            // Khóa cố định khoảng lấy nét trong suốt quá trình lia Panorama để tránh lấy nét lại gây mờ và focus breathing
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.set(CaptureRequest.LENS_FOCUS_DISTANCE, panoLockedFocus.coerceIn(0f, minFocus))
        } else if (tapFocusAuto && afm.contains(CameraMetadata.CONTROL_AF_MODE_AUTO))
            // Vừa chạm lấy nét: dùng AF "một lần" (AUTO). Với AF liên tục, lệnh khoá được xử lí ngay cùng khung đổi vùng nét nên
            // máy báo "đã nét" ở vị trí ống kính CŨ rồi mới thật sự lấy nét vào vùng mới khi nhả khoá (~3s sau).
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        else if (afm.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE))
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        else if (afm.contains(CameraMetadata.CONTROL_AF_MODE_AUTO))
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        if (manualAe()) {
            val cp = caps()
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            val exp = if (p.shutterNs > 0L) p.shutterNs else lastExposureNs
            val iso = if (p.iso > 0) p.iso else lastIso
            b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp.coerceIn(cp.shutterMin, cp.shutterMax))
            b.set(CaptureRequest.SENSOR_SENSITIVITY, iso.coerceIn(cp.isoMin, cp.isoMax))
        } else {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            val er = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
            val effEv = if (er != null) (ev + tapEvOffset).coerceIn(er.lower, er.upper) else (ev + tapEvOffset)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, effEv)
        }
        val awbOk = c.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.contains(p.wb) == true
        b.set(CaptureRequest.CONTROL_AWB_MODE, if (awbOk) p.wb else CameraMetadata.CONTROL_AWB_MODE_AUTO)
        val maxAfReg = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        val maxAeReg = c.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        if (maxAfReg > 0) afRegions?.let { b.set(CaptureRequest.CONTROL_AF_REGIONS, it) }
        if (maxAeReg > 0) (aeRegions ?: afRegions)?.let { b.set(CaptureRequest.CONTROL_AE_REGIONS, it) }
        // Bật chống rung quang học (OIS) nếu ống kính hỗ trợ để ảnh cầm tay (thường + HQ) nét hơn
        if (c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
                ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        ) {
            try { b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) } catch (_: Exception) {}
        }
        // đèn flash: dùng chế độ TORCH (sáng liên tục) cho cả "luôn bật" lẫn "bật" (chỉ sáng trong lúc chụp) -> mọi khung của ghép HQ / UP / thiếu sáng đều được chiếu sáng như nhau
        val flashOn = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && (flashMode == 2 || (flashMode == 1 && flashPulse))
        b.set(CaptureRequest.FLASH_MODE, if (flashOn) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
    }

    /** Trạng thái AF/AE gần nhất của luồng xem trước: nếu đã nét + đủ sáng thì chụp ngay, không chờ lại. */
    @Volatile private var lastAfState: Int? = null
    @Volatile private var focusSawScan = false
    /** true từ lúc chạm lấy nét tới lúc nhả khoá nét: preview/chụp dùng AF_MODE_AUTO. */
    @Volatile private var tapFocusAuto = false
    @Volatile private var lastAeState: Int? = null

    private val repeatCb = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
            lastAfState = result.get(CaptureResult.CONTROL_AF_STATE)
            lastAeState = result.get(CaptureResult.CONTROL_AE_STATE)
            // ghi nhớ giá trị AE tự động gần nhất để làm điểm bắt đầu khi chuyển sang chỉnh tay
            if (result.get(CaptureResult.CONTROL_AE_MODE) != CameraMetadata.CONTROL_AE_MODE_OFF) {
                result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { if (it > 0L) lastExposureNs = it }
                result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { if (it > 0) lastIso = it }
                result.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { if (it >= 0f) lastFocusDist = it }
            }
            if (!focusPending || SystemClock.elapsedRealtime() - focusT0 < 150) return
            val af = result.get(CaptureResult.CONTROL_AF_STATE) ?: return
            if (af == CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN) focusSawScan = true
            // Trạng thái "đã khoá" còn sót lại từ lần chạm trước không được tính là nét: phải thấy AF quét thật rồi mới chốt
            // (hoặc chờ >1,2s mà không thấy quét thì coi như ống kính vốn đã nét sẵn).
            val settled = focusSawScan || SystemClock.elapsedRealtime() - focusT0 > 1200
            if (!settled) return
            if (af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED) {
                focusPending = false
                main.post { cb.onFocus(true) }
            } else if (af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
                focusPending = false
                main.post { cb.onFocus(false) }
            }
        }
    }

    private fun onLiveImage(r: ImageReader) {
        val img = try { r.acquireLatestImage() } catch (_: Throwable) { null }
        if (img == null) return
        try { liveSink?.onFrame(img, zoom) } catch (_: Throwable) {} finally { try { img.close() } catch (_: Throwable) {} }
    }

    private fun extKeyOk(key: CaptureRequest.Key<*>): Boolean {
        val ks = extReqKeys ?: return true
        return ks.contains(key)
    }

    private fun applyExtParams(b: CaptureRequest.Builder) {
        try {
            if (extKeyOk(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)) {
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ev)
            }
        } catch (_: Exception) {}
        try {
            if (extKeyOk(CaptureRequest.CONTROL_AWB_MODE)) {
                val c = chars
                val awbOk = c?.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.contains(params.wb) == true
                b.set(CaptureRequest.CONTROL_AWB_MODE, if (awbOk) params.wb else CameraMetadata.CONTROL_AWB_MODE_AUTO)
            }
        } catch (_: Exception) {}
        try {
            if (Build.VERSION.SDK_INT >= 30 && extKeyOk(CaptureRequest.CONTROL_ZOOM_RATIO)) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, hwRatio(zoom))
            } else if (extKeyOk(CaptureRequest.SCALER_CROP_REGION)) {
                b.set(CaptureRequest.SCALER_CROP_REGION, crop(zoom))
            }
        } catch (_: Exception) {}
        afRegions?.let { rs ->
            try {
                if (extKeyOk(CaptureRequest.CONTROL_AF_REGIONS)) b.set(CaptureRequest.CONTROL_AF_REGIONS, rs)
                if (extKeyOk(CaptureRequest.CONTROL_AE_REGIONS)) b.set(CaptureRequest.CONTROL_AE_REGIONS, rs)
            } catch (_: Exception) {}
        }
    }

    @SuppressLint("NewApi")
    private val extRepeatCb = object : CameraExtensionSession.ExtensionCaptureCallback() {
        override fun onCaptureResultAvailable(session: CameraExtensionSession, request: CaptureRequest, result: TotalCaptureResult) {
            lastAfState = result.get(CaptureResult.CONTROL_AF_STATE)
            lastAeState = result.get(CaptureResult.CONTROL_AE_STATE)
            result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { if (it > 0L) lastExposureNs = it }
            result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { if (it > 0) lastIso = it }
            result.get(CaptureResult.LENS_FOCUS_DISTANCE)?.let { if (it >= 0f) lastFocusDist = it }
            if (focusPending && SystemClock.elapsedRealtime() - focusT0 >= 150) {
                val af = result.get(CaptureResult.CONTROL_AF_STATE)
                if (af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED || af == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED) {
                    focusPending = false
                    main.post { cb.onFocus(true) }
                }
            }
        }
    }

    @SuppressLint("NewApi")
    private fun startExtPreview() {
        val d = device ?: return
        val es = extSession ?: return
        val ps = previewSurface ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps)
            applyExtParams(b)
            previewBuilder = b
            es.setRepeatingRequest(b.build(), executor, extRepeatCb)
        } catch (e: Exception) {
            lens?.let { extBrokenIds.add(it.id) }
            reopen(0, false)
        }
    }

    /** Tối ưu tiết kiệm pin cho riêng luồng xem trước (giữ nguyên chất lượng cao nhất khi chụp ảnh thật). */
    private fun applyPreviewPowerHints(b: CaptureRequest.Builder) {
        val c = chars ?: return
        if (!manualAe()) {
            try {
                // Chọn dải FPS thích ứng <= 30fps (ưu tiên cận dưới thấp như 10..30 hoặc 15..30) để ISP không chạy 60fps gây nóng máy/hao pin
                val ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                val eco = ranges?.filter { it.upper in 24..30 && it.lower <= 20 }
                    ?.minWithOrNull(compareBy({ it.lower }, { -it.upper }))
                    ?: ranges?.filter { it.upper <= 30 }?.maxByOrNull { it.upper }
                if (eco != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, eco)
            } catch (_: Exception) {}
        }
        try {
            if (c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.contains(CameraMetadata.NOISE_REDUCTION_MODE_FAST) == true) {
                b.set(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
            }
        } catch (_: Exception) {}
        try {
            if (c.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)?.contains(CameraMetadata.EDGE_MODE_FAST) == true) {
                b.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_FAST)
            }
        } catch (_: Exception) {}
        try {
            if (c.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES)?.contains(CameraMetadata.HOT_PIXEL_MODE_FAST) == true) {
                b.set(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_FAST)
            }
        } catch (_: Exception) {}
    }

    private fun startPreview() {
        val d = device ?: return
        val s = session ?: return
        val ps = previewSurface ?: return
        try {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps)
            liveReader?.let { b.addTarget(it.surface) }
            applyCommon(b)
            applyPreviewPowerHints(b)
            applyZoom(b)
            previewBuilder = b
            s.setRepeatingRequest(b.build(), repeatCb, handler)
        } catch (e: Exception) {
            fail(tr("Lỗi xem trước: {0}", e.message))
        }
    }

    @SuppressLint("NewApi")
    private fun updatePreview() {
        val b = previewBuilder ?: return
        val es = extSession
        if (es != null && Build.VERSION.SDK_INT >= 31) {
            try {
                applyExtParams(b)
                es.setRepeatingRequest(b.build(), executor, extRepeatCb)
            } catch (_: Exception) {}
            return
        }
        val s = session ?: return
        try {
            applyCommon(b)
            applyPreviewPowerHints(b)
            applyZoom(b)
            s.setRepeatingRequest(b.build(), repeatCb, handler)
        } catch (_: Exception) {}
    }

    fun setEv(index: Int) {
        handler.post { ev = index; tapEvOffset = 0; aeRegions = null; updatePreview() }
    }

    /** Đặt toàn bộ thông số camera (EV, tốc độ, ISO, WB, lấy nét). */
    fun setParams(p: CamParams) {
        handler.post {
            params = p
            ev = p.ev
            if (extSession != null && (manualAe() || manualFocus())) {
                reopen(0, wantRaw)
                return@post
            }
            updatePreview()
        }
    }

    fun setZoom(z: Float) {
        handler.post {
            val minZ = if (Build.VERSION.SDK_INT >= 30) {
                chars?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.lower?.coerceAtMost(1f) ?: 1f
            } else 1f
            zoom = z.coerceAtLeast(minZ)
            updatePreview()
        }
    }

    /** nx, ny: toạ độ chạm chuẩn hoá trong khung ngắm; bandFrac: phần chiều cao buffer hiển thị trong khung 65:24. */
    fun focusAt(nx: Float, ny: Float, bandFrac: Float, rot180: Boolean, tapEvDelta: Float = 0f) {
        handler.post {
            val d = device ?: return@post
            val s = session
            val es = extSession
            if (s == null && es == null) return@post
            val ps = previewSurface ?: return@post
            val a = activeArray()
            val cr = if (useHwZoomRatio()) a else if (hwBase > 0f) crop(max(1f, hwBase * zoom)) else crop(zoom)
            var bx = nx
            var by = 0.5f + (ny - 0.5f) * bandFrac
            if (rot180) { bx = 1f - bx; by = 1f - by }
            val cx = cr.left + bx * cr.width()
            val cy = cr.top + by * cr.height()
            val half = (min(a.width(), a.height()) * 0.09f).toInt()   // vùng AF rộng vừa -> bắt nét nhanh
            val l = (cx - half).toInt().coerceIn(a.left, a.right - 3)
            val t = (cy - half).toInt().coerceIn(a.top, a.bottom - 3)
            val r = (cx + half).toInt().coerceIn(l + 1, a.right - 1)
            val bt = (cy + half).toInt().coerceIn(t + 1, a.bottom - 1)
            afRegions = arrayOf(MeteringRectangle(Rect(l, t, r, bt), MeteringRectangle.METERING_WEIGHT_MAX))

            // Vùng đo sáng điểm (Spot AE) hẹp hơn (~5,5%) quanh đúng tọa độ chạm để chạm vùng sáng/tối tinh chỉnh EV chuẩn như camera gốc
            val halfAe = (min(a.width(), a.height()) * 0.055f).toInt().coerceAtLeast(8)
            val la = (cx - halfAe).toInt().coerceIn(a.left, a.right - 3)
            val ta = (cy - halfAe).toInt().coerceIn(a.top, a.bottom - 3)
            val ra = (cx + halfAe).toInt().coerceIn(la + 1, a.right - 1)
            val bta = (cy + halfAe).toInt().coerceIn(ta + 1, a.bottom - 1)
            aeRegions = arrayOf(MeteringRectangle(Rect(la, ta, ra, bta), MeteringRectangle.METERING_WEIGHT_MAX))

            // Quy đổi mức bù EV tự động theo độ sáng điểm chạm (chạm đèn sáng -> giảm EV, chạm vùng tối -> nâng EV)
            if (!manualAe()) {
                val c0 = chars
                val step = c0?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()?.takeIf { it > 0.01f } ?: (1f / 3f)
                val er = c0?.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                val steps = kotlin.math.round(tapEvDelta / step).toInt()
                tapEvOffset = if (er != null) (ev + steps).coerceIn(er.lower, er.upper) - ev else steps
            } else {
                tapEvOffset = 0
            }

            tapFocusAuto = true
            focusPending = true
            focusSawScan = false
            focusT0 = SystemClock.elapsedRealtime()
            val my = ++focusToken
            handler.postDelayed({ if (my == focusToken) focusPending = false }, 3000)
            // sau ~3,5s thả khoá nét để camera tự lấy nét liên tục trở lại
            handler.postDelayed({ if (my == focusToken) releaseAfLock() }, 3500)
            // giữ đo sáng điểm & mức EV chạm trong 8s để người dùng kịp bố cục & bấm chụp, rồi tự trả về đo sáng cân bằng
            handler.postDelayed({
                if (my == focusToken && !busy) {
                    aeRegions = null
                    if (tapEvOffset != 0) { tapEvOffset = 0; updatePreview() }
                }
            }, 8000)
            try {
                // Đặt vùng nét mới vào luồng xem trước rồi kích hoạt AF NGAY. Không còn gửi AF_TRIGGER_CANCEL trước đó:
                // CANCEL khiến AF liên tục bỏ vị trí ống kính đang gần nét và quét lại từ đầu -> bắt nét chậm, thấy mờ nhiều giây.
                // (AF_TRIGGER_START tự bắt đầu lượt quét mới kể cả khi đang khoá ở lần chạm trước.)
                // Chỉ khi đang KHOÁ nét từ lần chạm trước mới cần huỷ để buộc quét lại (không thì giữ nguyên, quét nhanh hơn)
                // AF_MODE_AUTO + AF_TRIGGER_START luôn quét lại từ vị trí hiện tại, kể cả khi đang khoá ở lần chạm trước
                updatePreview()
                if (es != null && Build.VERSION.SDK_INT >= 31) {
                    if (extKeyOk(CaptureRequest.CONTROL_AF_TRIGGER)) {
                        val tb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                        tb.addTarget(ps)
                        applyExtParams(tb)
                        tb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                        es.capture(tb.build(), executor, extRepeatCb)
                    } else {
                        handler.postDelayed({ if (my == focusToken && focusPending) { focusPending = false; main.post { cb.onFocus(true) } } }, 350)
                    }
                } else if (s != null) {
                    val tb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    tb.addTarget(ps)
                    applyCommon(tb)
                    applyZoom(tb)
                    tb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                    if (!manualAe()) tb.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                    s.capture(tb.build(), repeatCb, handler)
                }
            } catch (_: Exception) {}
        }
    }

    private var focusToken = 0

    private fun releaseAfLock() {
        tapFocusAuto = false
        val d = device ?: return
        val s = session ?: return
        val ps = previewSurface ?: return
        if (busy) return
        try {
            val tb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            tb.addTarget(ps)
            applyCommon(tb)
            applyZoom(tb)
            tb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            s.capture(tb.build(), null, handler)
            updatePreview()
        } catch (_: Exception) {}
    }

    // ---------------------------------------------------------------- chụp

    fun capture(rotation: Int) {
        handler.post {
            val d = device
            val s = session
            val es = extSession
            val ps = previewSurface
            val c = chars
            if (d == null || (s == null && es == null) || ps == null || c == null) return@post
            if (busy) {
                if (queued.size < 3) queued.addLast(rotation)
                return@post
            }
            busy = true
            val g = gen
            val nr = nightReq
            nightReq = null
            // Chế độ Panorama XPAN: chụp ngay 1 khung 4:3 toàn cảm biến (bỏ qua multi-frame/Extensions để tốc độ lia mượt mà)
            if (panoMode && s != null) {
                val postZoom = if (hwBase > 0f || useHwZoomRatio()) 1f else zoom
                val p = Pending(false, postZoom, rotation, 1, false, null, false)
                p.fastMode = false
                p.evStops = currentEvStops()
                pending = p
                doCapture()
                return@post
            }
            // Phương án 1 (ảnh thường): đang mở phiên Camera2 Extensions (AUTO / HDR) -> chụp trực tiếp qua ExtensionSession
            if (es != null && Build.VERSION.SDK_INT >= 31 && nr == null) {
                val postZoom = if (hwBase > 0f || useHwZoomRatio()) 1f else zoom
                val p = Pending(false, postZoom, rotation, 1, false, null, false)
                p.extUsed = true
                p.evStops = currentEvStops()
                pending = p
                doCaptureExt()
                return@post
            }
            if (s == null) { idle(); return@post }
            val nightNow = nr != null && nightMode && !multiFrame && !hqActive && !wantRaw && !trailMode
            val trailNow = trailMode && !multiFrame && !hqActive && !wantRaw && !nightNow
            val fastNow = fastMode && !multiFrame && !hqActive && !wantRaw && !trailNow && !nightNow
            val isNormalMode = burstMode && !fastNow && !multiFrame && !hqActive && !wantRaw && !trailNow && !nightNow
            val hdrPlanNow = if (autoHdrPlan.needHdr) autoHdrPlan else LunaHdrEngine.HdrPlan.MANUAL_DEFAULT
            val hdrBracketNow = autoHdrEnabled &&
                !fastNow && !multiFrame && !hqActive && !wantRaw && !trailNow && !nightNow &&
                flashMode == 0 && !manualAe() && sessionDowngrade < 2
            val hdrEvList: FloatArray? = if (hdrBracketNow) {
                val wantLift = hdrPlanNow.liftEv >= 0.65f && lastExposureNs in 1L..25_000_000L
                if (wantLift) floatArrayOf(0f, hdrPlanNow.midEv, hdrPlanNow.shortEv, hdrPlanNow.liftEv)
                else floatArrayOf(0f, hdrPlanNow.midEv, hdrPlanNow.shortEv)
            } else null
            // Phương án 2 (ảnh thường): LUNA.4I RAW 1× HDR+ (ghép 4–5 khung RAW ở độ phân giải gốc 1×)
            val normalRawNow = !hdrBracketNow && OemCameraProfile.allowNormalRaw1x && isNormalMode && rawNormalActive && flashMode == 0 && rawReader != null
            // Phương án 3 (ảnh thường): LUNA.4I Burst 4–5 khung tắt ANR (luôn ghép đa khung ở mọi mức sáng khi không dùng Extensions / RAW 1×)
            val burstNow = !hdrBracketNow && isNormalMode && !normalRawNow && flashMode == 0 && sessionDowngrade < 2 && OemCameraProfile.normalBurstFramesCap > 1
            val normalN = if (Body.x2d) {
                3
            } else when {
                lastIso >= 1000 -> BURST_FRAMES_VERY_DARK
                lastIso >= 300 -> BURST_FRAMES_DARK
                else -> BURST_FRAMES
            }
            val nFrames = if (hdrEvList != null) hdrEvList.size
                else if (multiFrame && !hqActive && !wantRaw) mfFrames
                else if (trailNow) TRAIL_FRAMES
                else if (normalRawNow || burstNow) normalN
                else 1
            val rawHqNow = !hdrBracketNow && ((rawHqActive && multiFrame && !hqActive && !wantRaw && nFrames == mfFrames && rawReader != null) || normalRawNow)
            val postZoom = if (hwBase > 0f || useHwZoomRatio()) 1f else zoom
            val p = Pending(wantRaw, postZoom, rotation, nFrames, trailNow, if (nightNow) nr else null, rawHqNow)
            p.burst = burstNow
            p.normalRaw1x = normalRawNow
            p.fastMode = fastNow
            p.hdrBracket = hdrBracketNow
            p.hdrEvs = hdrEvList
            p.hdrToneStrength = hdrPlanNow.toneStrength
            p.evStops = currentEvStops()
            pending = p
            val afm = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            val hasAf = afm.any { it != CameraMetadata.CONTROL_AF_MODE_OFF } && !manualFocus()
            val aeManual = manualAe()
            var fired = false
            val t0 = SystemClock.elapsedRealtime()
            val fire = Runnable {
                if (!fired && g == gen) { fired = true; if (p.night != null) doCaptureNight() else doCapture() }
            }
            val waitCb = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
                ) {
                    val af = result.get(CaptureResult.CONTROL_AF_STATE)
                    val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                    val afOk = !hasAf || af == null ||
                        af == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                        af == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                    val aeOk = aeManual || ae == null ||
                        ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                        ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED ||
                        ae == CaptureResult.CONTROL_AE_STATE_LOCKED
                    if (afOk && aeOk && SystemClock.elapsedRealtime() - t0 > 40) fire.run()
                }
            }
            // Flash "bật": bật đèn trước ~0,45s để AE/AF làm quen với ánh sáng, rồi chụp (đèn tắt lại ở idle())
            if (flashMode == 1 && c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true) {
                flashPulse = true
                try { updatePreview() } catch (_: Exception) {}
                handler.postDelayed(fire, 450)
                return@post
            }
            // Chế độ chụp nhanh: bắn lệnh chụp NGAY LẬP TỨC (0ms chờ AF/AE) để tối đa tốc độ phản hồi màn trập
            if (fastNow) {
                fire.run()
                return@post
            }
            // Đã nét (khoá hoặc AF liên tục đang nét) và phơi sáng ổn định -> chụp NGAY khoảnh khắc bấm,
            // không chạy lại AF/AE (trước đây chờ tới ~1,4 giây nên di chuyển máy là ảnh lệch so với lúc bấm).
            val af0 = lastAfState
            val ae0 = lastAeState
            // Chụp NGAY khoảnh khắc bấm. Chỉ chờ (tối đa 0,7s) khi AF đang quét do vừa chạm lấy nét,
            // hoặc AE đang chạy precapture. Trước đây còn chờ cả khi AF liên tục đang "quét nhẹ" lúc di chuyển máy
            // -> ảnh chụp trễ hàng trăm ms so với khung đóng băng.
            val afReady = !hasAf || af0 != CaptureResult.CONTROL_AF_STATE_ACTIVE_SCAN
            val aeReady = aeManual || ae0 != CaptureResult.CONTROL_AE_STATE_PRECAPTURE
            if (afReady && aeReady) {
                fire.run()
                return@post
            }
            try {
                val tb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                tb.addTarget(ps)
                applyCommon(tb)
                applyZoom(tb)
                if (hasAf) tb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                if (!aeManual) tb.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
                s.capture(tb.build(), waitCb, handler)
                previewBuilder?.let { s.setRepeatingRequest(it.build(), waitCb, handler) }
                handler.postDelayed(fire, 350)
            } catch (e: Exception) {
                idle()
                pending = null
                fail(tr("Không thể chụp: {0}", e.message))
            }
        }
    }

    @SuppressLint("NewApi")
    private fun doCaptureExt() {
        val d = device
        val es = extSession
        val jr = jpegReader
        val p = pending
        if (d == null || es == null || jr == null || p == null) { idle(); return }
        try {
            val sb = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            sb.addTarget(jr.surface)
            sb.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            sb.set(CaptureRequest.JPEG_ORIENTATION, 0)
            applyExtParams(sb)
            es.capture(sb.build(), executor, object : CameraExtensionSession.ExtensionCaptureCallback() {
                override fun onCaptureResultAvailable(session: CameraExtensionSession, request: CaptureRequest, result: TotalCaptureResult) {
                    if (p.result == null) p.result = result
                }
                override fun onCaptureSequenceCompleted(session: CameraExtensionSession, sequenceId: Int) {
                    handler.post {
                        p.completed = 1
                        tryFinish()
                    }
                }
                override fun onCaptureFailed(session: CameraExtensionSession, request: CaptureRequest) {
                    handler.post {
                        cancelCaptureWatchdog()
                        lens?.let { extBrokenIds.add(it.id) }
                        idle()
                        pending = null
                        reopen(0, false)
                        fail(tr("Extensions không chụp được trên ống kính này — đã chuyển về LUNA.4I"))
                    }
                }
            })
            armCaptureWatchdog(p, 9000L)
        } catch (e: Exception) {
            cancelCaptureWatchdog()
            lens?.let { extBrokenIds.add(it.id) }
            idle()
            pending = null
            reopen(0, false)
            fail(tr("Không thể chụp Extensions: {0}", e.message))
        }
    }

    private fun doCapture() {
        val d = device
        val s = session
        val jr = jpegReader
        val c = chars
        val p = pending
        if (d == null || s == null || jr == null || c == null || p == null) { idle(); return }
        try {
            val capsArr = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            val hasReproc = capsArr != null && (
                capsArr.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_PRIVATE_REPROCESSING) ||
                capsArr.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_YUV_REPROCESSING)
            )
            val canZsl = p.fastMode && OemCameraProfile.allowZslTemplate && !zslBroken && hasReproc
            val b = if (canZsl) {
                try { d.createCaptureRequest(CameraDevice.TEMPLATE_ZERO_SHUTTER_LAG) }
                catch (_: Throwable) { d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE) }
            } else {
                d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            }
            b.addTarget(jr.surface)
            if (p.rawWanted) rawReader?.let { b.addTarget(it.surface) }
            if (p.rawHq) {
                // HQ RAW: mỗi khung chụp kèm RAW; xin thêm bản đồ bù tối góc để bù vignette khi tự dựng ảnh từ RAW
                rawReader?.let { b.addTarget(it.surface) }
                try {
                    if (c.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)?.contains(CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON) == true)
                        b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)
                } catch (_: Exception) {}
            }
            applyCommon(b)
            // Chụp toàn khung cảm biến; việc cắt 65:24 / zoom số làm ở bước xử lý để giữ nguyên điểm ảnh thật
            b.set(CaptureRequest.SCALER_CROP_REGION, activeArray())
            if (useHwZoomRatio() && Build.VERSION.SDK_INT >= 30) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, hwRatio(zoom))
            } else if (hwBase > 0f) {
                b.set(CaptureRequest.SCALER_CROP_REGION, crop(max(1f, hwBase * zoom)))
            }
            val hwJq = when {
                p.normalRaw1x -> 92
                p.fastMode || p.burst -> 95
                else -> OemCameraProfile.maxJpegQuality
            }
            b.set(CaptureRequest.JPEG_QUALITY, hwJq.toByte())
            b.set(CaptureRequest.JPEG_ORIENTATION, 0)
            if (hqActive && hqMaxRes && Build.VERSION.SDK_INT >= 31) {
                // HQ: chụp ở độ phân giải tối đa của cảm biến (vd. 50MP); việc cắt 65:24 làm ở bước xử lý như thường
                val big = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION)
                b.set(CaptureRequest.SENSOR_PIXEL_MODE, CameraMetadata.SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION)
                if (big != null) {
                    b.set(CaptureRequest.SCALER_CROP_REGION, big)
                    val a = activeArray()
                    val k = big.width().toFloat() / a.width()
                    afRegions?.let { rs ->
                        val sc = rs.map {
                            val r = it.rect
                            MeteringRectangle(
                                Rect((r.left * k).toInt(), (r.top * k).toInt(), (r.right * k).toInt(), (r.bottom * k).toInt())
                                    .also { q -> q.intersect(big) }, it.meteringWeight
                            )
                        }.toTypedArray()
                        b.set(CaptureRequest.CONTROL_AF_REGIONS, sc)
                        b.set(CaptureRequest.CONTROL_AE_REGIONS, sc)
                    }
                }
            }
            // Ảnh thường: KHÔNG bật ZSL (khung lấy từ luồng xem trước bị ISP xử lý nhẹ -> mềm, dính nét chữ nhỏ).
            // Để máy dùng đường xử lý ảnh tĩnh đầy đủ.

            fun hq(key: CameraCharacteristics.Key<IntArray>, req: CaptureRequest.Key<Int>, mode: Int) {
                if (c.get(key)?.contains(mode) == true) b.set(req, mode)
            }
            /** Như hq nhưng ưu tiên `want`, không có thì dùng `fallback`. */
            fun hq2(key: CameraCharacteristics.Key<IntArray>, req: CaptureRequest.Key<Int>, want: Int, fallback: Int) {
                val av = c.get(key) ?: return
                if (av.contains(want)) b.set(req, want) else if (av.contains(fallback)) b.set(req, fallback)
            }
            /** Ưu tiên theo thứ tự 3 mức. */
            fun hq3(key: CameraCharacteristics.Key<IntArray>, req: CaptureRequest.Key<Int>, w1: Int, w2: Int, w3: Int) {
                val av = c.get(key) ?: return
                when {
                    av.contains(w1) -> b.set(req, w1)
                    av.contains(w2) -> b.set(req, w2)
                    av.contains(w3) -> b.set(req, w3)
                }
            }
            val deviceIspFrames = p.frames > 1 && upMode && upDeviceIsp
            val lightIsp = if (p.frames > 1) MF_LIGHT_ISP else appIsp
            if (p.fastMode) {
                // Chế độ chụp nhanh: chỉ bật ZSL khi hồ sơ máy & phần cứng hỗ trợ an toàn; nếu không dùng FAST ISP + STILL_CAPTURE để không bị treo 13%
                try { b.set(CaptureRequest.CONTROL_ENABLE_ZSL, canZsl) } catch (_: Exception) {}
                if (canZsl) {
                    hq3(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                        CaptureRequest.NOISE_REDUCTION_MODE,
                        CameraMetadata.NOISE_REDUCTION_MODE_ZERO_SHUTTER_LAG,
                        CameraMetadata.NOISE_REDUCTION_MODE_FAST,
                        CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    hq3(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                        CaptureRequest.EDGE_MODE,
                        CameraMetadata.EDGE_MODE_ZERO_SHUTTER_LAG,
                        CameraMetadata.EDGE_MODE_FAST,
                        CameraMetadata.EDGE_MODE_HIGH_QUALITY)
                } else {
                    hq2(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                        CaptureRequest.NOISE_REDUCTION_MODE,
                        CameraMetadata.NOISE_REDUCTION_MODE_FAST,
                        CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    hq2(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                        CaptureRequest.EDGE_MODE,
                        CameraMetadata.EDGE_MODE_FAST,
                        CameraMetadata.EDGE_MODE_HIGH_QUALITY)
                }
            } else if (p.burst) {
                // Phương án 3 (LUNA.4I Burst 4–5 khung): tắt ZSL và ép tắt ANR đơn khung (NR_OFF -> MINIMAL -> FAST, EDGE_OFF)
                // để triệt tiêu hoàn toàn đốm mảng 6–12px của ISP; nhiễu hạt sẽ được xóa sạch khi ghép trung bình thời gian 1×.
                try { b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false) } catch (_: Exception) {}
                hq3(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    CameraMetadata.NOISE_REDUCTION_MODE_OFF,
                    CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL,
                    CameraMetadata.NOISE_REDUCTION_MODE_FAST)
                hq2(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                    CaptureRequest.EDGE_MODE,
                    CameraMetadata.EDGE_MODE_OFF,
                    CameraMetadata.EDGE_MODE_FAST)
            } else if ((p.frames > 1 && !deviceIspFrames) || (p.frames <= 1 && appIsp)) {
                // HQ (LUNA) / UP / HQ RAW: giữ nguyên logic đã kiểm chứng (NR_FAST + EDGE_OFF)
                val nrWant = if (p.frames > 1) CameraMetadata.NOISE_REDUCTION_MODE_FAST
                    else if (lightIsp) CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL else CameraMetadata.NOISE_REDUCTION_MODE_FAST
                hq2(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                    CaptureRequest.NOISE_REDUCTION_MODE,
                    nrWant,
                    CameraMetadata.NOISE_REDUCTION_MODE_FAST)
                hq2(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                    CaptureRequest.EDGE_MODE,
                    if (lightIsp) CameraMetadata.EDGE_MODE_OFF else CameraMetadata.EDGE_MODE_FAST,
                    CameraMetadata.EDGE_MODE_FAST)
            }
            if (p.frames > 1) {
                // Khoá AE + AWB xuyên suốt chuỗi ghép khung (HQ, UP, HQ RAW, LUNA. 4, vệt sáng) để độ sáng/màu mọi khung đồng nhất -> chống ghost chính xác, không loang sáng
                if (!manualAe()) {
                    try { b.set(CaptureRequest.CONTROL_AE_LOCK, true) } catch (_: Exception) {}
                }
                try { b.set(CaptureRequest.CONTROL_AWB_LOCK, true) } catch (_: Exception) {}
            }
            if (p.trail) {
                // Vệt sáng: cho AE được dùng thời gian phơi dài (dải FPS thấp nhất ≥ 8) -> mỗi khung đã nhoè theo chuyển động, vệt liền mạch hơn.
                try {
                    val rs = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    val pr = rs?.filter { it.upper >= 8 }?.minWithOrNull(compareBy({ it.upper }, { it.lower }))
                    if (pr != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, pr)
                } catch (_: Exception) {}
            }
            // Điểm chết, bù tối góc và đường cong tông chất lượng cao (chỉ ép trên DEFAULT; Oppo/Samsung dùng mặc định HAL để tránh onCaptureFailed)
            if (OemCameraProfile.allowStrictIspOverrides) {
                hq(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES,
                    CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_HIGH_QUALITY)
                hq(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES,
                    CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY)
                hq(CameraCharacteristics.SHADING_AVAILABLE_MODES,
                    CaptureRequest.SHADING_MODE, CameraMetadata.SHADING_MODE_HIGH_QUALITY)
            }
            if (p.frames <= 1 && !p.trail && !appIsp && !p.fastMode) {
                if (OemCameraProfile.allowForceZslOff) {
                    try { b.set(CaptureRequest.CONTROL_ENABLE_ZSL, false) } catch (_: Exception) {}
                }
                val estExp = if (manualAe()) (b.get(CaptureRequest.SENSOR_EXPOSURE_TIME) ?: lastExposureNs) else lastExposureNs
                val estIso = if (manualAe()) (b.get(CaptureRequest.SENSOR_SENSITIVITY) ?: lastIso) else lastIso
                val estAp = lens?.aperture?.takeIf { it > 0.5f } ?: 2.0f
                val tier = LowLight.sceneTierStable(activeSceneTier, estExp, estIso, estAp)
                p.sceneTier = tier
                if (OemCameraProfile.allowStrictIspOverrides) {
                    hq(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                        CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)
                    hq(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                        CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
                }
            }
            if (OemCameraProfile.allowStrictIspOverrides) {
                hq(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
                    CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY)
            }

            val cbk = object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult
                ) {
                    if (p.result == null) {
                        p.result = result
                        val pid = physicalId
                        if (pid != null && Build.VERSION.SDK_INT >= 29) {
                            p.physRes = try { result.physicalCameraResults[pid] } catch (_: Throwable) { null }
                        }
                    }
                    p.completed++
                    if (p.completed >= p.frames) {
                        resumePreview()
                        tryFinish()
                    }
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession, request: CaptureRequest,
                    failure: android.hardware.camera2.CaptureFailure
                ) {
                    cancelCaptureWatchdog()
                    if (p.fastMode) zslBroken = true
                    if (p.normalRaw1x) lens?.let { rawNormalBrokenIds.add(it.id) }
                    idle()
                    try { pending?.raw?.close() } catch (_: Exception) {}
                    p.rawFiles.forEach { try { it.delete() } catch (_: Throwable) {} }
                    pending = null
                    resumePreview()
                    fail(tr("Chụp thất bại"))
                }
            }
            if (p.frames > 1) {
                if (p.hdrBracket && p.hdrEvs != null) {
                    // LUNA. AI HDR: chụp chuỗi đa phơi sáng phần cứng thực thụ (Base 0 EV + Mid -2 EV + Short -4.3 EV [+ Lift +EV])
                    val evArr = p.hdrEvs!!
                    val burstList = ArrayList<CaptureRequest>(evArr.size)
                    // Khung 0: phơi sáng chuẩn (0 EV) giữ nguyên bàn học / tiền cảnh sạch sáng
                    burstList.add(b.build())

                    val aeModes = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)
                    val canManualExp = aeModes?.contains(CameraMetadata.CONTROL_AE_MODE_OFF) == true &&
                        lastExposureNs > 0L && lastIso > 0
                    val expRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
                    val isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
                    val evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                    val evStepF = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat()?.takeIf { it > 0.01f } ?: (1f / 3f)

                    for (k in 1 until evArr.size) {
                        val evDelta = evArr[k]
                        val bk = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                        bk.addTarget(jr.surface)
                        applyCommon(bk)
                        bk.set(CaptureRequest.SCALER_CROP_REGION, activeArray())
                        if (useHwZoomRatio() && Build.VERSION.SDK_INT >= 30) {
                            bk.set(CaptureRequest.CONTROL_ZOOM_RATIO, hwRatio(zoom))
                        } else if (hwBase > 0f) {
                            bk.set(CaptureRequest.SCALER_CROP_REGION, crop(max(1f, hwBase * zoom)))
                        }
                        bk.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                        bk.set(CaptureRequest.JPEG_ORIENTATION, 0)
                        try { bk.set(CaptureRequest.CONTROL_AWB_LOCK, true) } catch (_: Exception) {}
                        try { bk.set(CaptureRequest.CONTROL_ENABLE_ZSL, false) } catch (_: Exception) {}

                        if (canManualExp && expRange != null && isoRange != null) {
                            // Tính tốc độ màn trập + ISO chính xác cho đúng mức EV (ví dụ -4.3 EV giảm tốc độ 20×; nếu chạm sàn tốc độ thì hạ tiếp ISO!)
                            val scale = Math.pow(2.0, evDelta.toDouble())
                            val desiredNs = (lastExposureNs * scale).toLong()
                            val clampedNs = desiredNs.coerceIn(expRange.lower, expRange.upper)
                            var targetIso = lastIso
                            if (desiredNs > 0L && clampedNs > desiredNs) {
                                // Chạm ngưỡng màn trập nhanh nhất -> chia tiếp ISO để đạt đủ mức giảm sáng
                                val remRatio = desiredNs.toDouble() / clampedNs.toDouble()
                                targetIso = (lastIso * remRatio).toInt().coerceIn(isoRange.lower, isoRange.upper)
                            } else if (desiredNs > clampedNs) {
                                val remRatio = desiredNs.toDouble() / clampedNs.toDouble()
                                targetIso = (lastIso * remRatio).toInt().coerceIn(isoRange.lower, isoRange.upper)
                            }
                            bk.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                            bk.set(CaptureRequest.SENSOR_EXPOSURE_TIME, clampedNs)
                            bk.set(CaptureRequest.SENSOR_SENSITIVITY, targetIso)
                        } else if (evRange != null) {
                            val steps = kotlin.math.round(evDelta / evStepF).toInt()
                            bk.set(CaptureRequest.CONTROL_AE_LOCK, false)
                            bk.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (ev + tapEvOffset + steps).coerceIn(evRange.lower, evRange.upper))
                        }
                        burstList.add(bk.build())
                    }
                    s.captureBurst(burstList, cbk, handler)
                } else if (p.normalRaw1x && rawReader != null) {
                    val req0 = b.build()
                    b.removeTarget(jr.surface)
                    val reqRawOnly = b.build()
                    val burstList = ArrayList<CaptureRequest>(p.frames)
                    burstList.add(req0)
                    for (k in 1 until p.frames) burstList.add(reqRawOnly)
                    s.captureBurst(burstList, cbk, handler)
                } else {
                    val req = b.build()
                    s.captureBurst(List(p.frames) { req }, cbk, handler)
                }
            } else s.capture(b.build(), cbk, handler)
            val manualExtraMs = if (manualAe() && params.shutterNs > 0L) (params.shutterNs / 1_000_000L) * p.frames.coerceAtLeast(1) else 0L
            val baseTimeoutMs = when {
                p.fastMode -> 4500L
                p.trail -> 25000L
                p.frames > 1 -> 12000L
                else -> 7000L
            }
            armCaptureWatchdog(p, baseTimeoutMs + manualExtraMs)
        } catch (e: Exception) {
            cancelCaptureWatchdog()
            idle()
            pending = null
            fail(tr("Không thể chụp: {0}", e.message))
        }
    }

    // ---------------------------------------------------------------- LUNA Night (thiếu sáng)

    /** Chụp thiếu sáng `secs` giây: lấy nét/đo sáng như thường, rồi chụp liên tục tới hết giờ. */
    fun captureNight(rotation: Int, secs: Int, boost: Float, steady: Boolean) {
        nightReq = NightPlan(secs, boost, steady)
        capture(rotation)
    }

    /** Phơi sáng lâu (vệt sáng): chụp liên tục tối đa `secs` giây, cộng dồn streaming; dừng sớm bằng stopNight(). */
    fun captureLongExp(rotation: Int, secs: Int) {
        nightReq = NightPlan(secs, 1f, true, true)
        capture(rotation)
    }

    /** Ảnh xem trước cộng dồn của lượt phơi sáng lâu đang chạy (null nếu chưa có). */
    fun longExpPreview(maxEdge: Int): Bitmap? = try { pending?.leSession?.preview(maxEdge) } catch (_: Throwable) { null }

    /** Dừng sớm: không đặt thêm khung, ghép những khung đã có. */
    fun stopNight() {
        handler.post { pending?.let { if (it.night != null) it.stop = true } }
    }

    private fun pickMode(c: CameraCharacteristics, key: CameraCharacteristics.Key<IntArray>, want: Int, fallback: Int): Int? {
        val av = c.get(key) ?: return null
        return if (av.contains(want)) want else if (av.contains(fallback)) fallback else null
    }

    // ---------- LUNA Night bằng CHẾ ĐỘ ĐÊM CỦA MÁY (Camera2 Extensions, Android 12+; hãng máy phải mở cho app ngoài)
    /** Đặt true khi chế độ đêm của máy báo lỗi: các lần sau trong phiên chạy này bỏ qua, dùng LUNA Night của app. */
    @Volatile var nightExtBroken = false

    /** Ống kính đang mở có chế độ đêm riêng của hãng mà app được phép dùng không. */
    fun nightExtSupported(): Boolean {
        if (!OemCameraProfile.allowNightExtension || Build.VERSION.SDK_INT < 31 || nightExtBroken) return false
        val l = lens ?: return false
        if (!l.standalone) return false
        return try {
            val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            mgr.getCameraExtensionCharacteristics(l.id).supportedExtensions.contains(CameraExtensionCharacteristics.EXTENSION_NIGHT)
        } catch (_: Throwable) { false }
    }

    /** Chụp một ảnh bằng chế độ đêm của máy: đóng camera thường -> mở phiên Extensions -> chụp -> mở lại camera thường -> onShot. */
    fun captureNightExt(rotation: Int) {
        handler.post {
            val l = lens
            val st = texture
            if (Build.VERSION.SDK_INT < 31 || l == null || st == null) { fail(tr("Máy không hỗ trợ chế độ đêm riêng")); return@post }
            val z = zoom
            val ratio = baseRatio
            val prev = basePreview
            val hq = wantHq
            val reopen = Runnable { open(l, st, prev, false, ratio, hq) }
            closeNow(Runnable {
                try {
                    startNightExt(l, z, rotation, reopen)
                } catch (t: Throwable) {
                    nightExtBroken = true
                    reopen.run()
                    fail(tr("Chế độ đêm của máy lỗi ({0}): đã chuyển về LUNA Night của app, hãy chụp lại", t.javaClass.simpleName))
                }
            })
        }
    }

    @SuppressLint("MissingPermission", "NewApi")
    private fun startNightExt(l: LensInfo, z: Float, rotation: Int, reopen: Runnable) {
        val mgr = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val ec = mgr.getCameraExtensionCharacteristics(l.id)
        val ext = CameraExtensionCharacteristics.EXTENSION_NIGHT
        val jSize = ec.getExtensionSupportedSizes(ext, ImageFormat.JPEG).maxByOrNull { it.width.toLong() * it.height }
            ?: throw IllegalStateException(tr("không có kích thước JPEG"))
        val pAll = ec.getExtensionSupportedSizes(ext, SurfaceTexture::class.java)
        val pSize = pAll.filter { it.width * it.height >= 640 * 360 }.minByOrNull { it.width.toLong() * it.height }
            ?: pAll.maxByOrNull { it.width.toLong() * it.height } ?: throw IllegalStateException(tr("không có kích thước xem trước"))
        val dummy = SurfaceTexture(true)             // bề mặt xem trước "ảo" (một bộ đệm): phiên Extensions cần luồng xem trước để chạy 3A + ghép đêm
        dummy.setDefaultBufferSize(pSize.width, pSize.height)
        val prevSurf = Surface(dummy)
        val jr = ImageReader.newInstance(jSize.width, jSize.height, ImageFormat.JPEG, 2)
        var finished = false
        var dev: CameraDevice? = null
        var extSession: CameraExtensionSession? = null
        fun end(file: File?, err: String?) {
            if (finished) return
            finished = true
            try { extSession?.close() } catch (_: Throwable) {}
            try { dev?.close() } catch (_: Throwable) {}
            try { jr.close() } catch (_: Throwable) {}
            try { prevSurf.release() } catch (_: Throwable) {}
            try { dummy.release() } catch (_: Throwable) {}
            // chờ camera đóng hẳn rồi mở lại camera thường
            handler.postDelayed({
                reopen.run()
                if (file != null) {
                    val meta = ShotMeta(
                        exposureNs = lastExposureNs, iso = lastIso, aperture = l.aperture, focalMm = l.focalMm,
                        eq35 = l.eq35, zoom = z, rotation = rotation
                    )
                    val shot = ShotResult(file, null, meta)
                    shot.nightArt = true
                    shot.evStops = currentEvStops()
                    main.post { cb.onShot(shot) }
                } else {
                    nightExtBroken = true
                    fail((err ?: tr("Chế độ đêm của máy không chụp được")) + tr(" — lần sau sẽ dùng LUNA Night của app"))
                }
            }, 600)
        }
        jr.setOnImageAvailableListener({ r ->
            val img = try { r.acquireNextImage() } catch (_: Throwable) { null }
            if (img != null) {
                var f: File? = null
                try {
                    val buf = img.planes[0].buffer
                    val bytes = ByteArray(buf.remaining())
                    buf.get(bytes)
                    f = File(ctx.cacheDir, "ext_${System.nanoTime()}.jpg")
                    f.writeBytes(bytes)
                } catch (_: Throwable) {
                    f = null
                }
                try { img.close() } catch (_: Throwable) {}
                end(f, if (f == null) tr("Không đọc được ảnh từ chế độ đêm của máy") else null)
            }
        }, handler)
        handler.postDelayed({ end(null, tr("Chế độ đêm của máy không trả ảnh (quá giờ)")) }, 25000)
        mgr.openCamera(l.id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                dev = d
                try {
                    val outs = listOf(OutputConfiguration(prevSurf), OutputConfiguration(jr.surface))
                    val cfg = ExtensionSessionConfiguration(ext, outs, executor, object : CameraExtensionSession.StateCallback() {
                        override fun onConfigured(s: CameraExtensionSession) {
                            extSession = s
                            try {
                                val pb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                                pb.addTarget(prevSurf)
                                s.setRepeatingRequest(pb.build(), executor, object : CameraExtensionSession.ExtensionCaptureCallback() {})
                                // chờ ~0,9s cho 3A / bộ xử lí đêm của máy ổn định rồi mới chụp
                                handler.postDelayed({
                                    if (finished) return@postDelayed
                                    try {
                                        val sb = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                                        sb.addTarget(jr.surface)
                                        sb.set(CaptureRequest.JPEG_ORIENTATION, 0)
                                        sb.set(CaptureRequest.JPEG_QUALITY, NIGHT_JPEG_Q)
                                        s.capture(sb.build(), executor, object : CameraExtensionSession.ExtensionCaptureCallback() {
                                            override fun onCaptureFailed(session: CameraExtensionSession, request: CaptureRequest) {
                                                end(null, tr("Máy không chụp được ở chế độ đêm riêng"))
                                            }
                                        })
                                    } catch (t: Throwable) { end(null, tr("Lỗi chụp ({0})", t.javaClass.simpleName)) }
                                }, 900)
                            } catch (t: Throwable) { end(null, tr("Lỗi xem trước ({0})", t.javaClass.simpleName)) }
                        }
                        override fun onConfigureFailed(s: CameraExtensionSession) { end(null, tr("Máy không cho app mở chế độ đêm riêng")) }
                        override fun onClosed(s: CameraExtensionSession) {}
                    })
                    d.createExtensionSession(cfg)
                } catch (t: Throwable) { end(null, tr("Lỗi mở phiên đêm ({0})", t.javaClass.simpleName)) }
            }
            override fun onDisconnected(d: CameraDevice) { end(null, tr("Camera bị ngắt")) }
            override fun onError(d: CameraDevice, e: Int) { end(null, tr("Lỗi camera ({0})", e)) }
        })
    }

    private fun doCaptureNight() {
        val d = device
        val s = session
        val jr = jpegReader
        val c = chars
        val p = pending
        val plan = p?.night
        if (d == null || s == null || jr == null || c == null || p == null || plan == null) { idle(); return }
        val g = gen
        try {
            if (plan.longExp) p.leSession = LongExp.Session(p.zoom, p.rotation) else p.session = LunaNight.Session(p.zoom, p.rotation)
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(jr.surface)
            applyCommon(b)
            b.set(CaptureRequest.SCALER_CROP_REGION, activeArray())
            if (useHwZoomRatio() && Build.VERSION.SDK_INT >= 30) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, hwRatio(zoom))
            } else if (hwBase > 0f) {
                b.set(CaptureRequest.SCALER_CROP_REGION, crop(max(1f, hwBase * zoom)))
            }
            b.set(CaptureRequest.JPEG_QUALITY, NIGHT_JPEG_Q)
            b.set(CaptureRequest.JPEG_ORIENTATION, 0)
            // giữ nguyên điểm nét suốt lượt chụp (AF liên tục trong tối hay "săn" làm các khung lệch nét nhau)
            val afm = c.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
            if (!manualFocus() && afm.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)) b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            // khung thô vừa phải: khử nhiễu nhanh của máy (cắt đốm màu nặng), không làm nét; app tự ghép / khử nhiễu / làm nét
            pickMode(c, CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES,
                CameraMetadata.NOISE_REDUCTION_MODE_FAST, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
            pickMode(c, CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES,
                CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST)?.let { b.set(CaptureRequest.EDGE_MODE, it) }
            pickMode(c, CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES,
                CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_HIGH_QUALITY, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST)?.let { b.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, it) }
            try { b.set(CaptureRequest.CONTROL_AWB_LOCK, true) } catch (_: Exception) {}

            // --- kế hoạch phơi sáng mỗi khung
            val cp = caps()
            var tfNs: Long
            if (manualAe()) {
                // người dùng đã chỉnh tay tốc độ/ISO: giữ nguyên
                tfNs = b.get(CaptureRequest.SENSOR_EXPOSURE_TIME) ?: lastExposureNs
            } else if (cp.manualSensor && plan.longExp) {
                // Phơi sáng lâu: giữ ĐÚNG độ sáng AE đo (tích thời gian x ISO), kéo dài mỗi khung (hạ ISO) tới tối đa 0,5s
                // để các khung nối liền nhau -> vệt sáng liền mạch, ít khoảng hở giữa các khung.
                val prod = lastExposureNs.toDouble() * lastIso
                val isoFloor = max(max(cp.isoMin, 50), 1)
                val longest = min(500_000_000L, cp.shutterMax)
                tfNs = max(lastExposureNs, min((prod / isoFloor).toLong(), longest)).coerceIn(cp.shutterMin, cp.shutterMax)
                val iso = (prod / tfNs).toInt().coerceIn(min(cp.isoMin, cp.isoMax), max(cp.isoMin, cp.isoMax))
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, tfNs)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                val maxFd = c.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: Long.MAX_VALUE
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, min(max(tfNs, 33_000_000L), maxFd))
            } else if (cp.manualSensor) {
                // tích (thời gian x ISO) mà AE xem trước đang dùng, nhân hệ số cần thêm sáng. Nhoè trong từng khung KHÔNG sửa được
                // bằng ghép nhiều khung, nên: cầm tay -> khung rất ngắn (<= 1/30s), bù sáng bằng ISO + nhiều khung; máy vững
                // (chân máy) -> khung dài hơn (<= 0,3s), ISO thấp. Cảnh đã đủ sáng thì giữ khung ngắn như AE chọn (chỉ kéo dài ~3x).
                val prod = lastExposureNs.toDouble() * lastIso * plan.boost
                val cap = if (plan.steady) 300_000_000L else 33_000_000L
                val tfCap = min(cap, cp.shutterMax)
                val tfMin = max(cp.shutterMin, 5_000_000L)
                val wish = (lastExposureNs.toDouble() * plan.boost * 3.0).toLong()
                tfNs = max(tfMin, min(tfCap, wish))
                tfNs = min(tfNs, cp.shutterMax)
                val iso = (prod / tfNs).toInt().coerceIn(min(cp.isoMin, cp.isoMax), max(cp.isoMin, cp.isoMax))
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, tfNs)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                val maxFd = c.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: Long.MAX_VALUE
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, min(max(tfNs, 40_000_000L), maxFd))
            } else {
                // máy không cho app chỉnh tay: AE tự động nhưng khoá, dải FPS thấp nhất (cho phép phơi dài) + bù sáng
                try { b.set(CaptureRequest.CONTROL_AE_LOCK, true) } catch (_: Exception) {}
                var pr: android.util.Range<Int>? = null
                try {
                    pr = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                        ?.filter { it.upper >= 5 }?.minWithOrNull(compareBy({ it.upper }, { it.lower }))
                    if (pr != null) b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, pr)
                } catch (_: Exception) {}
                tfNs = if (pr != null) 1_000_000_000L / pr.upper else 66_000_000L
                try {
                    val step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 0f
                    val rg = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                    if (step > 0f && rg != null) {
                        val stops = Math.log(plan.boost.toDouble()) / Math.log(2.0)
                        val idx = Math.round(stops / step).toInt()
                        b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, (ev + idx).coerceIn(rg.lower, rg.upper))
                    }
                } catch (_: Exception) {}
            }
            val perChunk = (500_000_000L / max(tfNs, 1L)).toInt().coerceIn(2, 8)
            p.estTotal = ((plan.secs * 1_000_000_000L) / max(tfNs, 40_000_000L)).toInt().coerceIn(2, NIGHT_MAX_FRAMES)
            val est = p.estTotal
            val req = b.build()
            // chốt an toàn: nếu HAL kẹt thì vẫn kết thúc bằng những khung đã nhận
            handler.postDelayed({
                if (pending === p && g == gen && !p.nightDone) {
                    p.closed = true
                    p.scheduled = p.completed
                    p.failed = max(0, p.scheduled - p.got)
                    nightTryFinish(p)
                }
            }, plan.secs * 1000L + 8000L)
            // cầm tay: chờ 0,3s cho tay hết rung sau cú bấm rồi mới phơi (khung đầu là khung gốc dùng để căn chỉnh nên phải nét)
            val go = Runnable {
                if (pending === p && g == gen && !p.closed) {
                    p.t0 = SystemClock.elapsedRealtime()
                    main.post { cb.onNightStart(est) }
                    nightChunk(p, req, perChunk, g)
                }
            }
            if (plan.steady) go.run() else handler.postDelayed(go, 300)
        } catch (e: Exception) {
            try { p.session?.abort() } catch (_: Exception) {}
            try { p.leSession?.abort() } catch (_: Exception) {}
            idle()
            pending = null
            fail(tr("Không thể chụp thiếu sáng: {0}", e.message))
        }
    }

    /** Đặt một nhóm khung nữa (hoặc đóng lịch chụp nếu hết giờ / bị dừng). Nhóm sau được đặt khi nhóm trước sắp xong để cảm biến không nghỉ. */
    private fun nightChunk(p: Pending, req: CaptureRequest, chunk: Int, g: Int) {
        val s = session
        val plan = p.night
        if (s == null || plan == null || g != gen || pending !== p || p.closed) return
        val elapsed = SystemClock.elapsedRealtime() - p.t0
        if (p.stop || elapsed >= plan.secs * 1000L || p.scheduled >= NIGHT_MAX_FRAMES) {
            p.closed = true
            nightTryFinish(p)
            return
        }
        p.scheduled += chunk
        val cbk = object : CameraCaptureSession.CaptureCallback() {
            var doneInChunk = 0
            var nextQueued = false
            private fun step() {
                doneInChunk++
                if (!nextQueued && doneInChunk >= chunk - 1) { nextQueued = true; nightChunk(p, req, chunk, g) }
                nightTryFinish(p)
            }
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                if (p.result == null) p.result = result
                p.completed++
                step()
            }
            override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: android.hardware.camera2.CaptureFailure) {
                p.completed++
                p.failed++
                step()
            }
        }
        try {
            s.captureBurst(List(chunk) { req }, cbk, handler)
        } catch (e: Exception) {
            p.scheduled -= chunk
            p.closed = true
            nightTryFinish(p)
        }
    }

    private fun nightTryFinish(p: Pending) {
        if (!p.closed || pending !== p || p.nightDone) return
        if (p.completed < p.scheduled) return
        if (p.got + p.failed < p.scheduled) return
        p.nightDone = true
        val res = p.result
        val jf = p.jpeg
        val ses = p.session
        val les = p.leSession
        if (res == null || jf == null || (ses == null && les == null) || p.got == 0) {
            try { ses?.abort() } catch (_: Exception) {}
            try { les?.abort() } catch (_: Exception) {}
            idle()
            pending = null
            resumePreview()
            fail(tr("Không nhận được khung nào khi chụp thiếu sáng"))
            return
        }
        pending = null
        idle()
        val l = lens!!
        val direct = physicalId == null && hwBase == 0f
        val meta = ShotMeta(
            exposureNs = res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
            iso = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
            aperture = (if (direct) res.get(CaptureResult.LENS_APERTURE) else null) ?: l.aperture,
            focalMm = (if (direct) res.get(CaptureResult.LENS_FOCAL_LENGTH) else null) ?: l.focalMm,
            eq35 = l.eq35, zoom = p.zoom, rotation = p.rotation
        )
        resumePreview()
        val shot = ShotResult(jf, null, meta, emptyList(), false, false, ses, null, les)
        shot.evStops = p.evStops
        main.post { cb.onShot(shot) }
    }

    private fun resumePreview() {
        val d = device ?: return
        val s = session ?: return
        val ps = previewSurface ?: return
        try {
            val tb = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            tb.addTarget(ps)
            applyCommon(tb)
            applyZoom(tb)
            tb.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_CANCEL)
            tb.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_CANCEL)
            s.capture(tb.build(), null, handler)
            updatePreview()
        } catch (_: Exception) {}
    }

    private fun onJpeg(r: ImageReader) {
        val img = r.acquireNextImage() ?: return
        val p = pending
        try {
            if (p == null) return
            val buf = img.planes[0].buffer
            val f = File(ctx.cacheDir, "shot_${System.nanoTime()}.jpg")
            FileOutputStream(f).use { out ->
                val ch = out.channel
                while (buf.hasRemaining()) ch.write(buf)
            }
            if (p.night != null) {
                // LUNA Night: khung đi thẳng vào bộ ghép streaming (giải mã + căn chỉnh + cộng dồn ngay trong lúc còn phơi sáng)
                p.got++
                if (p.jpeg == null) p.jpeg = f
                p.session?.add(f)
                p.leSession?.add(f)
                val gotNow = p.got
                val est = p.estTotal
                main.post { cb.onBurstFrame(gotNow, est) }
                nightTryFinish(p)
                return
            }
            val n = if (p.jpeg == null) { p.jpeg = f; 1 } else { p.extra.add(f); p.extra.size + 1 }
            if (p.frames > 1) main.post { cb.onBurstFrame(n, p.frames) }
        } finally {
            img.close()
        }
        tryFinish()
    }

    private fun onRaw(r: ImageReader) {
        val img = r.acquireNextImage() ?: return
        val p = pending
        if (p == null) { img.close(); return }
        if (p.rawHq) {
            // HQ RAW: ghi ngay khung RAW 16-bit ra tệp tạm (giải phóng bộ đệm ảnh), xử lý sau ở PhotoProcessor
            try {
                val f = File(ctx.cacheDir, "raw_${System.nanoTime()}.r16")
                writeRaw16(img, f)
                p.rawW = img.width
                p.rawH = img.height
                p.rawFiles.add(f)
            } catch (_: Throwable) {
                p.rawFail = true
            } finally {
                img.close()
            }
            tryFinish()
            return
        }
        p.raw = img
        tryFinish()
    }

    private fun writeRaw16(img: Image, f: File) {
        val pl = img.planes[0]
        val buf = pl.buffer
        val rs = pl.rowStride
        val w = img.width
        val h = img.height
        val rowBytes = w * 2
        if (rs == rowBytes) {
            val dup = buf.duplicate()
            dup.position(0)
            dup.limit(rowBytes * h)
            FileOutputStream(f).use { fo ->
                val ch = fo.channel
                while (dup.hasRemaining()) ch.write(dup)
            }
            return
        }
        val row = ByteArray(rowBytes)
        FileOutputStream(f).use { fo ->
            val bo = java.io.BufferedOutputStream(fo, 1 shl 20)
            for (y in 0 until h) {
                buf.position(y * rs)
                buf.get(row, 0, rowBytes)
                bo.write(row)
            }
            bo.flush()
        }
    }

    private fun exifInt(rot: Int) = when (rot) { 90 -> 6; 180 -> 3; 270 -> 8; else -> 1 }

    private fun tryFinish(force: Boolean = false) {
        val p = pending ?: return
        if (p.night != null) { nightTryFinish(p); return }
        val res = p.result
        val jf = p.jpeg ?: return
        if (!force) {
            if (!p.extUsed && res == null) return
            if (p.completed < p.frames || (!p.normalRaw1x && p.extra.size < p.frames - 1)) return
            if (p.rawWanted && p.raw == null) return
            if (p.rawHq && !p.rawFail && p.rawFiles.size < p.frames) return
        }
        cancelCaptureWatchdog()
        pending = null
        var rawIn: RawHq.Input? = null
        val ch = chars
        if (p.rawHq && res != null && ch != null) {
            if (!p.rawFail && p.rawFiles.size >= 3 && p.rawW > 0) {
                var rm = try { p.physRes?.let { RawHq.metaFrom(ch, it) } } catch (_: Throwable) { null }
                if (rm == null) rm = try { RawHq.metaFrom(ch, res) } catch (_: Throwable) { null }
                if (rm != null) rawIn = RawHq.Input(p.rawFiles.toList(), p.rawW, p.rawH, rm)
            }
            if (rawIn == null) p.rawFiles.forEach { try { it.delete() } catch (_: Throwable) {} }
        } else if (p.rawFiles.isNotEmpty()) {
            p.rawFiles.forEach { try { it.delete() } catch (_: Throwable) {} }
        }
        var dng: File? = null
        if (p.rawWanted && res != null && p.raw != null && ch != null) {
            try {
                val f = File(ctx.cacheDir, "shot_${System.nanoTime()}.dng")
                val dc = DngCreator(ch, res)
                dc.setOrientation(exifInt(p.rotation))
                FileOutputStream(f).use { out -> dc.writeImage(out, p.raw!!) }
                dc.close()
                dng = f
            } catch (_: Exception) {
                dng = null
            } finally {
                try { p.raw?.close() } catch (_: Exception) {}
            }
        } else if (p.raw != null) {
            try { p.raw?.close() } catch (_: Exception) {}
        }
        idle()
        val l = lens ?: return
        val direct = physicalId == null && hwBase == 0f
        var expNs = res?.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
        var isoVal = res?.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
        var apVal = (if (direct) res?.get(CaptureResult.LENS_APERTURE) else null) ?: l.aperture
        var flVal = (if (direct) res?.get(CaptureResult.LENS_FOCAL_LENGTH) else null) ?: l.focalMm
        if ((p.extUsed || res == null) && (expNs <= 0L || isoVal <= 0)) {
            try {
                val ex = ExifInterface(jf)
                val et = ex.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0)
                if (et > 0.0) expNs = (et * 1e9).toLong()
                val iv = ex.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)
                if (iv > 0) isoVal = iv
                val av = ex.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).toFloat()
                if (av > 0.5f) apVal = av
            } catch (_: Throwable) {}
            if (expNs <= 0L) expNs = lastExposureNs
            if (isoVal <= 0) isoVal = lastIso
        }
        val meta = ShotMeta(
            exposureNs = expNs,
            iso = isoVal,
            aperture = apVal,
            focalMm = flVal,
            eq35 = l.eq35, zoom = p.zoom, rotation = p.rotation
        )
        val effMulti = p.frames > 1 && (!force || p.extra.isNotEmpty() || rawIn != null)
        val shot = ShotResult(jf, dng, meta, p.extra.toList(), effMulti, p.trail, null, rawIn)
        shot.upDeviceIsp = upMode && upDeviceIsp
        shot.burst = p.burst && effMulti && p.extra.isNotEmpty()
        shot.extUsed = p.extUsed
        shot.normalRaw1x = p.normalRaw1x && rawIn != null
        shot.fastMode = p.fastMode
        shot.sceneTier = p.sceneTier
        shot.evStops = p.evStops
        shot.hdrBracket = p.hdrBracket
        shot.hdrEvs = p.hdrEvs
        shot.hdrToneStrength = p.hdrToneStrength
        main.post { cb.onShot(shot) }
    }
}
