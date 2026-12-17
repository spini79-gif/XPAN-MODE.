package com.xpanmode.app

import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraExtensionCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.util.Size
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

data class LensInfo(
    val id: String,
    val parentId: String?,      // camera logic chứa ống kính này (nếu là camera vật lý ẩn)
    val standalone: Boolean,    // có trong cameraIdList (mở trực tiếp được)
    val focalMm: Float,
    val eq35: Float,
    val aperture: Float,
    val sensorW: Float,
    val sensorH: Float,
    val megapixels: Float,
    val jpegSize: Size,
    val hasOis: Boolean,
    val minFocusDiopter: Float,
    val rawSize: Size?
) {
    var hidden: Boolean = false
    var note: String = ""
    /** true nếu mục zoom được tổng hợp từ dải zoom quang/logic của chính camera đa ống kính (vd Vivo/Samsung/Oppo 0.6x, 3x). */
    var logicalZoom: Boolean = false
}

data class ZoomEntry(
    val lens: LensInfo,
    val zoom: Float,
    val ratio: Float,
    val ratioLabel: String,
    val mmLabel: String
) {
    val key: String get() = "${lens.id}@${zoom}"
}

/**
 * Đọc đầy đủ ống kính:
 * - Gộp camera trong cameraIdList + camera vật lý trong camera logic + dò ID ẩn hợp lệ.
 * - Lọc bỏ ID ảo/camera trước bị HAL báo nhầm thông số (gây lỗi 8x bị lộn ngược).
 * - Chọn kích thước JPEG chuẩn (<= 16MP) để mở phiên ổn định trên mọi dòng máy (50MP/64MP vẫn dùng riêng cho HQ).
 * - Tự động đọc dải CONTROL_ZOOM_RATIO_RANGE của camera logic (đặc biệt trên Vivo, Oppo, Honor, Samsung)
 *   để mở đủ các mốc 0.6x (góc siêu rộng) và 2x/3x/5x (tele) khi hãng ẩn ID vật lý.
 */
class LensRepository(ctx: Context) {
    val manager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    val chars = HashMap<String, CameraCharacteristics>()
    val lenses = ArrayList<LensInfo>()
    var listedIds: List<String> = emptyList()
    var logicalIds: List<String> = emptyList()
    /** ID bị bỏ qua kèm lý do (hiện trong báo cáo ở Cài đặt để dễ tìm lỗi trên từng máy). */
    val skipped = ArrayList<String>()
    private var why = ""

    private fun tryChars(id: String): CameraCharacteristics? =
        try { manager.getCameraCharacteristics(id) } catch (e: Exception) { null }

    private fun isLogical(c: CameraCharacteristics): Boolean =
        c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA) == true

    fun scan() {
        lenses.clear()
        chars.clear()
        skipped.clear()
        when (OemCameraProfile.kind) {
            OemCameraProfile.Kind.OPPO -> { scanOppo(); return }
            OemCameraProfile.Kind.SAMSUNG -> { scanSamsung(); return }
            OemCameraProfile.Kind.DEFAULT -> scanDefault()
        }
    }

    /** Bộ đọc riêng cho Oppo / OnePlus / Realme / Oplus (ColorOS): chỉ dùng cameraIdList công khai an toàn + CONTROL_ZOOM_RATIO. */
    private fun scanOppo() {
        val listed = try { manager.cameraIdList.toList() } catch (_: Throwable) { emptyList() }
        listedIds = listed
        val logical = ArrayList<String>()
        for (id in listed) {
            val c = tryChars(id) ?: continue
            chars[id] = c
            val physCnt = try { c.physicalCameraIds.size } catch (_: Throwable) { 0 }
            if (isLogical(c) && physCnt >= 2) logical.add(id)
        }
        logicalIds = logical
        for (id in listed) {
            val numId = id.toIntOrNull()
            if (numId != null && numId >= 20) {
                skipped.add("ID $id (Oppo): " + tr("ID hệ thống hạn chế"))
                continue
            }
            val c = chars[id] ?: continue
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            if (caps != null && caps.isNotEmpty() && !caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) {
                skipped.add("ID $id (Oppo): " + tr("không hỗ trợ chụp thường"))
                continue
            }
            why = ""
            val lens = build(id, c, null, standalone = true, lax = false, probed = false)
            if (lens != null) lenses.add(lens) else skipped.add("ID $id (Oppo): $why")
        }
        if (lenses.isEmpty()) {
            for (id in listed) {
                val c = chars[id] ?: continue
                why = ""
                build(id, c, null, standalone = true, lax = true, probed = false)?.let { lenses.add(it) }
                if (lenses.isNotEmpty()) break
            }
        }
        markHidden()
    }

    /** Bộ đọc riêng cho Samsung (OneUI): chỉ quét cameraIdList công khai an toàn, lọc bỏ ID hệ thống bị khóa (20/21/50/52/54...). */
    private fun scanSamsung() {
        val listed = try { manager.cameraIdList.toList() } catch (_: Throwable) { emptyList() }
        listedIds = listed
        val logical = ArrayList<String>()
        for (id in listed) {
            val c = tryChars(id) ?: continue
            chars[id] = c
            val physCnt = try { c.physicalCameraIds.size } catch (_: Throwable) { 0 }
            if (isLogical(c) && physCnt >= 2) logical.add(id)
        }
        logicalIds = logical
        for (id in listed) {
            val numId = id.toIntOrNull()
            if (numId != null && numId >= 20) {
                skipped.add("ID $id (Samsung): " + tr("ID hệ thống hạn chế"))
                continue
            }
            val c = chars[id] ?: continue
            val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            if (caps != null && caps.isNotEmpty() && !caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)) {
                skipped.add("ID $id (Samsung): " + tr("không hỗ trợ chụp thường"))
                continue
            }
            why = ""
            val lens = build(id, c, null, standalone = true, lax = false, probed = false)
            if (lens != null) lenses.add(lens) else skipped.add("ID $id (Samsung): $why")
        }
        if (lenses.isEmpty()) {
            for (id in listed) {
                val c = chars[id] ?: continue
                why = ""
                build(id, c, null, standalone = true, lax = true, probed = false)?.let { lenses.add(it) }
                if (lenses.isNotEmpty()) break
            }
        }
        markHidden()
    }

    /** Bộ đọc mặc định (Xiaomi, Vivo, Pixel, Honor, ...): giữ nguyên 100% logic gốc. */
    private fun scanDefault() {
        val listed = try { manager.cameraIdList.toList() } catch (e: Exception) { emptyList() }
        listedIds = listed
        val parentOf = HashMap<String, String>()
        val logical = ArrayList<String>()
        val physicalAll = LinkedHashSet<String>()
        val ids = LinkedHashSet<String>()

        for (id in listed) {
            val c = tryChars(id) ?: continue
            chars[id] = c
            ids.add(id)
            if (isLogical(c) && c.physicalCameraIds.size >= 2) {
                logical.add(id)
                for (p in c.physicalCameraIds) {
                    ids.add(p)
                    physicalAll.add(p)
                    if (!parentOf.containsKey(p)) parentOf[p] = id
                }
            }
        }
        // Dò thêm các ID ẩn mà hãng không liệt kê (lọc chặt ID ảo/cảm biến phụ ở build())
        for (n in 0..99) {
            val id = n.toString()
            if (ids.contains(id)) continue
            val c = tryChars(id) ?: continue
            chars[id] = c
            ids.add(id)
        }
        logicalIds = logical

        for (id in ids) {
            if (logical.contains(id)) continue
            val c = chars[id] ?: tryChars(id)?.also { chars[id] = it }
            if (c == null) { skipped.add("ID $id: " + tr("máy không cho đọc thông số")); continue }
            val inListed = listed.contains(id)
            val inPhys = physicalAll.contains(id)
            why = ""
            val lens = build(id, c, parentOf[id], inListed, lax = false, probed = !inListed && !inPhys)
            if (lens != null) lenses.add(lens) else skipped.add("ID $id: $why")
        }

        // Camera logic: thêm chính camera logic làm ống kính chuẩn khi chưa có ống vật lý tương đương bên trong
        for (id in logical) {
            val c = chars[id] ?: continue
            why = ""
            val lg = build(id, c, null, listed.contains(id), lax = false, probed = false)
            if (lg == null) { skipped.add("ID $id (logic): $why"); continue }
            val covered = lenses.any { it.parentId == id && abs(it.eq35 - lg.eq35) / lg.eq35 < 0.15f }
            if (!covered) lenses.add(lg)
        }

        // Fallback cuối: nếu vẫn trống thì lấy bất kỳ camera sau mở được trong cameraIdList
        if (lenses.isEmpty()) {
            for (id in listed) {
                val c = chars[id] ?: continue
                why = ""
                build(id, c, null, true, lax = true, probed = false)?.let { lenses.add(it) }
                if (lenses.isNotEmpty()) break
            }
        }
        markHidden()
    }

    /**
     * Chọn kích thước JPEG chuẩn để mở phiên ổn định trên mọi dòng máy:
     * Nhiều máy 50MP/64MP/200MP đưa cả độ phân giải gốc 8192×6144 vào danh sách JPEG chuẩn;
     * nếu mở 6 bộ đệm 50MP cùng lúc HAL sẽ từ chối tạo phiên. Ưu tiên cỡ binned chuẩn (5MP..16MP) cho phiên thường,
     * còn cỡ 50MP+ để hqPick() lấy riêng cho chế độ HQ.
     */
    private fun pickStandardJpeg(sizes: Array<Size>): Size? {
        if (sizes.isEmpty()) return null
        if (OemCameraProfile.isCompatOem) {
            val safe12 = sizes.filter { it.width.toLong() * it.height in 4_500_000L..12_800_000L }
            if (safe12.isNotEmpty()) return safe12.maxByOrNull { it.width.toLong() * it.height }
        }
        val normal = sizes.filter { it.width.toLong() * it.height in 4_500_000L..16_500_000L }
        if (normal.isNotEmpty()) return normal.maxByOrNull { it.width.toLong() * it.height }
        val under24 = sizes.filter { it.width.toLong() * it.height <= 24_500_000L }
        if (under24.isNotEmpty()) return under24.maxByOrNull { it.width.toLong() * it.height }
        return sizes.maxByOrNull { it.width.toLong() * it.height }
    }

    private fun build(
        id: String,
        c: CameraCharacteristics,
        parent: String?,
        standalone: Boolean,
        lax: Boolean = false,
        probed: Boolean = false
    ): LensInfo? {
        val facing = c.get(CameraCharacteristics.LENS_FACING) ?: parent?.let { chars[it]?.get(CameraCharacteristics.LENS_FACING) }
        if (facing == CameraCharacteristics.LENS_FACING_FRONT || (facing == null && parent == null && !lax)) {
            why = tr("camera trước / không rõ hướng"); return null
        }
        if (facing == CameraCharacteristics.LENS_FACING_EXTERNAL && !lax) {
            why = tr("camera ngoài"); return null
        }
        val orient = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        // Các ID dò mò ngoài danh sách hệ thống có góc cảm biến 270° thường là cảm biến phụ mặt trước bị HAL gắn nhầm hướng
        if (probed && !lax && orient == 270) {
            why = tr("ID ẩn hướng 270° (nghi camera trước/phụ)"); return null
        }
        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val hasBackward = caps.isEmpty() || caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE)
        if (probed && !lax && !hasBackward) {
            why = tr("ID ẩn không hỗ trợ chụp thường"); return null
        }
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: run {
            why = tr("không có bảng luồng ảnh"); return null
        }
        val allJpeg = map.getOutputSizes(ImageFormat.JPEG) ?: run {
            why = tr("không có kích thước JPEG"); return null
        }
        val jpeg = pickStandardJpeg(allJpeg) ?: run {
            why = tr("không có kích thước JPEG"); return null
        }
        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: run {
            why = tr("không có tiêu cự"); return null
        }
        val ss = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val diag = if (ss != null) hypot(ss.width, ss.height) else 0f
        // ID dò mò có kích thước cảm biến ảo quá nhỏ (< 2.2mm) sẽ tính sai tiêu cự quy đổi thành ~190mm (8x giả)
        if (probed && !lax && diag > 0f && diag < 2.2f) {
            why = tr("ID ẩn kích thước cảm biến ảo quá nhỏ"); return null
        }
        val eq = if (diag > 0f) focal * 43.267f / diag else focal * 6f
        if (probed && !lax && (eq < 10f || eq > 155f)) {
            why = tr("ID ẩn tiêu cự bất thường ({0}mm)", eq.roundToInt()); return null
        }
        val ap = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f
        val ois = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
            ?.contains(CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) == true
        val minFocus = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        val raw = if (caps.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW))
            map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height } else null
        return LensInfo(
            id = id, parentId = parent, standalone = standalone,
            focalMm = focal, eq35 = eq, aperture = ap,
            sensorW = ss?.width ?: 0f, sensorH = ss?.height ?: 0f,
            megapixels = jpeg.width.toLong() * jpeg.height / 1_000_000f,
            jpegSize = jpeg, hasOis = ois, minFocusDiopter = minFocus, rawSize = raw
        )
    }

    private fun markHidden() {
        // Ống tele (>= 40mm) giữ từ 1.8MP; góc rộng/chính giữ từ 3.5MP (nhiều máy ultrawide/tele báo ~4MP)
        for (l in lenses) if (l.megapixels < (if (l.eq35 >= 40f) 1.8f else 3.5f)) {
            l.hidden = true
            l.note = tr("ẩn: độ phân giải thấp (mono/macro/depth)")
        }
        val vis = lenses.filter { !it.hidden }.sortedBy { it.eq35 }
        for (i in vis.indices) for (j in i + 1 until vis.size) {
            val a = vis[i]
            val b = vis[j]
            if (!a.hidden && !b.hidden && abs(a.eq35 - b.eq35) / maxOf(a.eq35, b.eq35) < 0.08f) {
                // Ưu tiên giữ ống kính có trong cameraIdList (standalone) hoặc có parentId chính thức thay vì ID dò mò
                val drop = when {
                    OemCameraProfile.isCompatOem && (a.id == "0") != (b.id == "0") -> if (a.id == "0") b else a
                    a.standalone != b.standalone -> if (a.standalone) b else a
                    (a.parentId != null) != (b.parentId != null) -> if (a.parentId != null) b else a
                    a.megapixels >= b.megapixels -> b
                    else -> a
                }
                drop.hidden = true
                drop.note = tr("ẩn: trùng tiêu cự")
            }
        }
    }

    fun entries(): List<ZoomEntry> {
        val vis = lenses.filter { !it.hidden }.sortedBy { it.eq35 }
        if (vis.isEmpty()) return emptyList()
        val main = vis.minByOrNull { abs(it.eq35 - 24f) }!!
        val out = ArrayList<ZoomEntry>()
        for (l in vis) out.add(entry(l, 1f, main))

        // Đọc dải CONTROL_ZOOM_RATIO_RANGE trên camera chính (API 30+):
        // Trên các máy như Vivo, Oppo, Honor, Samsung ẩn ID vật lý của góc siêu rộng (0.6x) và tele (3x/5x),
        // camera logic chính hỗ trợ chuyển ống kính quang học trực tiếp qua CONTROL_ZOOM_RATIO.
        val zoomRange = if (Build.VERSION.SDK_INT >= 30) {
            chars[main.id]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                ?: fallbackBackId()?.let { chars[it]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) }
        } else null

        val hasUltra = out.any { it.ratio < 0.85f }
        val hasTele = out.any { it.ratio >= 2.4f }
        val hasTwo = out.any { it.ratio in 1.7f..2.4f }
        if (zoomRange != null) {
            // Chỉ tổng hợp mốc góc rộng 0.6x khi máy chưa đọc được ống kính siêu rộng vật lý
            if (!hasUltra && zoomRange.lower <= 0.85f) {
                val uwRatio = zoomRange.lower.coerceIn(0.5f, 0.8f)
                out.add(logicalEntry(main, uwRatio, main))
            }
            // Chỉ tổng hợp mốc tele quang/logic (2x/3x/5x) khi máy KHÔNG đọc được ống kính tele vật lý nào (vd Vivo chỉ lộ ID 0)
            if (!hasTele) {
                if (!hasTwo && zoomRange.upper >= 2.0f) out.add(logicalEntry(main, 2f, main))
                if (zoomRange.upper >= 3.2f) out.add(logicalEntry(main, 3f, main))
                if (zoomRange.upper >= 10.0f) out.add(logicalEntry(main, 5f, main))
            } else if (!hasTwo && main.megapixels >= 24f) {
                out.add(entry(main, 2f, main))
            }
        } else {
            if (!hasTwo && main.megapixels >= 24f) out.add(entry(main, 2f, main))
        }
        return out.sortedBy { it.ratio }
    }

    /**
     * Kiểm tra máy có thực sự sở hữu ống kính tele phần cứng hay không.
     * Máy chỉ có 1× hoặc 0.6× + 1× (dù 1× có zoom số 8×–10×) sẽ trả về false
     * để LUNA.FR KHÔNG tự động zoom số quá xa gây mờ/vỡ ảnh.
     */
    fun hasTelephotoLens(): Boolean {
        val vis = lenses.filter { !it.hidden }
        val main = vis.minByOrNull { abs(it.eq35 - 24f) } ?: return false
        val mainEq = main.eq35.coerceAtLeast(18f)
        // 1. Có ống kính tele vật lý riêng (eq35 >= 1.85× camera chính, vd 50mm/60mm/70mm/85mm/120mm)
        if (vis.any { !it.logicalZoom && (it.eq35 / mainEq) >= 1.85f }) return true
        // 2. Camera logic đa ống kính (Oppo/Samsung/Vivo ẩn ID vật lý) -> kiểm tra tiêu cự thật của physicalCameraIds
        for (lid in logicalIds) {
            val lc = chars[lid] ?: continue
            val physIds = try { lc.physicalCameraIds } catch (_: Throwable) { emptySet() }
            for (pid in physIds) {
                val pc = chars[pid] ?: tryChars(pid) ?: continue
                val fl = pc.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                val sz = pc.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: continue
                val diag = hypot(sz.width.toDouble(), sz.height.toDouble()).toFloat()
                if (diag <= 0.5f) continue
                val eq = fl * (43.2666f / diag)
                if (eq / mainEq >= 1.85f) return true
            }
        }
        // 3. Fallback cho máy flagship ẩn hoàn toàn physicalCameraIds nhưng có dải zoom quang/periscope >= 20×
        if (Build.VERSION.SDK_INT >= 30) {
            val zr = chars[main.id]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)
                ?: fallbackBackId()?.let { chars[it]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) }
            if (zr != null && zr.upper >= 20.0f) return true
        }
        return false
    }

    /** Trả về tiêu cự quy đổi 35mm của ống kính tele phần cứng gần nhất (vd 60mm), hoặc 0f nếu máy không có cam tele. */
    fun primaryTeleEq35(entriesList: List<ZoomEntry>): Float {
        if (!hasTelephotoLens()) return 0f
        val physTele = entriesList.firstOrNull { !it.lens.logicalZoom && it.zoom <= 1.05f && it.ratio >= 1.85f }
        if (physTele != null) return physTele.lens.eq35
        val logTele = entriesList.firstOrNull { it.ratio >= 2.4f }
        return logTele?.let { it.lens.eq35 * it.zoom } ?: 0f
    }

    private fun logicalEntry(main: LensInfo, ratio: Float, refMain: LensInfo): ZoomEntry {
        val copy = main.copy().apply { logicalZoom = true }
        return ZoomEntry(copy, ratio, ratio, fmtRatio(ratio), (refMain.eq35 * ratio).roundToInt().toString())
    }

    private fun entry(l: LensInfo, zoom: Float, main: LensInfo): ZoomEntry {
        val ratio = l.eq35 * zoom / main.eq35
        return ZoomEntry(l, zoom, ratio, fmtRatio(ratio), (l.eq35 * zoom).roundToInt().toString())
    }

    fun fmtRatio(r: Float): String {
        if (r >= 0.95f) {
            val n = r.roundToInt()
            if (abs(r - n) <= 0.35f) return n.toString()
        }
        return String.format(Locale.US, "%.1f", r).replace('.', ',')
    }

    fun previewSize(lens: LensInfo): Size = previewSizeFor(chars[lens.id], lens.jpegSize)

    /** Kích thước luồng YUV cho Live Art: cùng tỉ lệ ảnh JPEG, rộng ≤ 1280, lớn nhất có thể. */
    fun liveSizeFor(c: CameraCharacteristics?, jpeg: Size): Size {
        val map = c?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1280, 960)
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888) ?: return Size(1280, 960)
        val target = jpeg.width.toFloat() / jpeg.height
        return sizes.filter { it.width <= 1280 && it.width >= 640 && abs(it.width.toFloat() / it.height - target) < 0.02f }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= 1280 }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.first()
    }

    fun previewSizeFor(c: CameraCharacteristics?, jpeg: Size): Size {
        val map = c?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return Size(1280, 720)
        val sizes = map.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1280, 720)
        val target = jpeg.width.toFloat() / jpeg.height
        val ok = sizes.filter {
            it.width <= 1440 && it.height <= 1080 && abs(it.width.toFloat() / it.height - target) < 0.02f
        }
        return ok.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= 1440 }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= 1920 }.maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.first()
    }

    /**
     * Kích thước JPEG tối đa để chụp HQ (vd. 50MP; mặc định máy gộp điểm ảnh xuống ~12,5MP). Trả về (kích thước, cần chế độ cảm biến
     * "độ phân giải tối đa"?). Tìm theo thứ tự:
     *  1) danh sách "độ phân giải cao" của bản đồ luồng thường (getHighResolutionOutputSizes) — nhiều máy giấu 50MP ở đây, chụp bình thường;
     *  2) bản đồ độ phân giải tối đa (Android 12+, cần SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION);
     *  3) cỡ lớn nhất trong getOutputSizes(JPEG) nếu hãng đặt 50MP/64MP ngay trong danh sách thường.
     */
    fun hqPick(lens: LensInfo): Pair<Size, Boolean>? {
        val c = chars[lens.id] ?: return null
        val base = lens.jpegSize.width.toLong() * lens.jpegSize.height * 3L / 2L
        return try {
            val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val hi = map?.getHighResolutionOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            if (hi != null && hi.width.toLong() * hi.height >= base) return hi to false
            if (Build.VERSION.SDK_INT >= 31) {
                val big = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                    ?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
                if (big != null && c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE_MAXIMUM_RESOLUTION) != null &&
                    big.width.toLong() * big.height >= base
                ) return big to true
            }
            val stdMax = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height }
            if (stdMax != null && stdMax.width.toLong() * stdMax.height >= base) return stdMax to false
            null
        } catch (_: Throwable) { null }
    }

    fun hqSize(lens: LensInfo): Size? = hqPick(lens)?.first

    fun hqSupported(): Boolean = lenses.any { !it.hidden && hqSize(it) != null }

    fun maxJpeg(c: CameraCharacteristics?): Size? {
        val sizes = c?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG) ?: return null
        return pickStandardJpeg(sizes)
    }

    /** Camera sau "chính" có thể mở được (thường là camera logic) – dùng để zoom tới tele/ultra-wide bị ẩn. */
    fun fallbackBackId(): String? {
        val cands = listedIds.filter { id ->
            val c = chars[id]
            c != null && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK &&
                c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                    ?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE) == true
        }
        if (OemCameraProfile.isCompatOem && cands.contains("0")) return "0"
        return cands.maxByOrNull { id ->
            if (Build.VERSION.SDK_INT >= 30)
                chars[id]?.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.upper ?: 1f
            else 1f
        } ?: cands.firstOrNull()
    }

    private fun f1(v: Float) = String.format(Locale.US, "%.1f", v)

    /** Danh sách mã Camera2 Extensions mà ống kính `id` hỗ trợ (Android 12+). */
    fun extensionsOf(id: String): List<Int> {
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        return try {
            manager.getCameraExtensionCharacteristics(id).supportedExtensions.toList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    /** Chế độ Extension phù hợp cho chụp thường: ưu tiên AUTO, dự phòng HDR; null nếu ống kính không mở cho app ngoài. */
    fun normalExtMode(l: LensInfo): Int? {
        if (Build.VERSION.SDK_INT < 31 || !l.standalone || l.logicalZoom) return null
        val exts = extensionsOf(l.id)
        return when {
            exts.contains(CameraExtensionCharacteristics.EXTENSION_AUTOMATIC) -> CameraExtensionCharacteristics.EXTENSION_AUTOMATIC
            exts.contains(CameraExtensionCharacteristics.EXTENSION_HDR) -> CameraExtensionCharacteristics.EXTENSION_HDR
            else -> null
        }
    }

    fun extensionNames(id: String): String {
        if (Build.VERSION.SDK_INT < 31) return tr("cần Android 12+")
        val exts = extensionsOf(id)
        if (exts.isEmpty()) return tr("không có")
        return exts.map {
            when (it) {
                CameraExtensionCharacteristics.EXTENSION_AUTOMATIC -> "AUTO"
                CameraExtensionCharacteristics.EXTENSION_HDR -> "HDR"
                CameraExtensionCharacteristics.EXTENSION_NIGHT -> "NIGHT"
                CameraExtensionCharacteristics.EXTENSION_BOKEH -> "BOKEH"
                CameraExtensionCharacteristics.EXTENSION_FACE_RETOUCH -> "RETOUCH"
                else -> "#$it"
            }
        }.joinToString(", ")
    }

    private fun roleOf(eq: Float) = when {
        eq < 19f -> "Ultra-wide"
        eq < 40f -> "Wide / Main"
        eq < 90f -> "Tele"
        else -> "Periscope tele"
    }

    fun report(): String {
        val sb = StringBuilder()
        sb.append("OEM Profile: ").append(OemCameraProfile.kind.name).append('\n')
        sb.append(tr("Camera ID hệ thống: ")).append(listedIds.joinToString()).append('\n')
        sb.append("Camera logic (multi-cam): ")
            .append(if (logicalIds.isEmpty()) tr("không có") else logicalIds.joinToString()).append('\n')
        sb.append(tr("Ống kính đọc được: ")).append(lenses.size).append('\n')
        sb.append(tr("Mức phần cứng Camera2: "))
        sb.append(listedIds.joinToString { id ->
            val lv = when (chars[id]?.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
                CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
                else -> "?"
            }
            "$id=$lv"
        }).append('\n')
        if (skipped.isNotEmpty()) sb.append(tr("Bỏ qua: ")).append(skipped.joinToString("; ")).append('\n')
        sb.append('\n')
        for (l in lenses.sortedBy { it.eq35 }) {
            sb.append("• ID ").append(l.id).append("  ").append(roleOf(l.eq35))
            if (l.hidden) sb.append("  [").append(l.note).append(']')
            sb.append('\n')
            sb.append("   f=").append(f1(l.focalMm)).append("mm (≈").append(l.eq35.roundToInt())
                .append("mm) f/").append(f1(l.aperture)).append('\n')
            sb.append(tr("   Cảm biến ")).append(f1(l.sensorW)).append('×').append(f1(l.sensorH)).append("mm · ")
                .append(f1(l.megapixels)).append("MP (").append(l.jpegSize.width).append('×')
                .append(l.jpegSize.height).append(")\n")
            sb.append("   OIS: ").append(if (l.hasOis) tr("có") else tr("không"))
                .append(" · RAW: ").append(if (l.rawSize != null) tr("có") else tr("không"))
                .append(tr(" · Mở: ")).append(if (l.standalone) tr("trực tiếp") else if (l.parentId != null) "qua camera logic ${l.parentId}" else "qua zoom camera ${fallbackBackId()}")
                .append("\n")
            val hz = hqSize(l)
            sb.append(tr("   HQ (độ phân giải tối đa): "))
                .append(if (hz != null) "${hz.width}×${hz.height}" + (if (hqPick(l)?.second == true) tr(" (chế độ tối đa)") else tr(" (danh sách độ phân giải cao)")) else tr("máy không mở cho app"))
                .append("\n")
            sb.append("   Camera2 Extensions: ").append(extensionNames(l.id)).append("\n\n")
        }
        return sb.toString()
    }
}
