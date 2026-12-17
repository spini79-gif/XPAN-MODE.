package com.xpanmode.app

import android.graphics.ColorMatrix
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.pow

/**
 * Bộ lọc màu lấy cảm hứng từ phong cách "Natural Colour" của Hasselblad:
 * tương phản mềm, đen hơi nâng, bão hoà vừa phải, tông da trung thực.
 * Cùng một công thức được dùng cho ảnh xuất (LUT từng kênh) và xem trước (ColorMatrix xấp xỉ).
 */
data class XpanFilter(
    val name: String,
    val contrast: Float = 1f,   // 1 = giữ nguyên, >1 = đường cong chữ S mạnh hơn
    val lift: Float = 0f,       // nâng vùng tối (0..0.05)
    val sat: Float = 1f,
    val r: Float = 1f,          // cân bằng màu (gain từng kênh)
    val g: Float = 1f,
    val b: Float = 1f,
    val mono: Boolean = false,
    val temp: Float = 0f,       // -1 (lạnh) .. 1 (ấm)
    val tint: Float = 0f,       // -1 (lục lam) .. 1 (đỏ sậm)
    val sharp: Float = 0f,      // 0..1, làm nét sau khi chụp
    // nhuộm màu theo vùng sáng (đơn vị 0..255, âm = bớt): vùng tối (sh) và vùng sáng (hi) – tạo "chất" riêng cho từng bộ lọc
    val shR: Float = 0f, val shG: Float = 0f, val shB: Float = 0f,
    val hiR: Float = 0f, val hiG: Float = 0f, val hiB: Float = 0f,
    val palette: PaletteSel? = null,  // bảng màu (Tone / Color / Palette) áp sau bộ lọc
    // hiệu ứng phim (chỉ áp lên ảnh lưu, xem FilmFx): quầng sáng halation (0..1, màu haloR/G/B) và hạt phim (0..1)
    val halo: Float = 0f, val haloR: Float = 1f, val haloG: Float = 0.30f, val haloB: Float = 0.12f,
    val grain: Float = 0f,
    // LUT .cube nhập từ ngoài (thay thế phần chỉnh màu của bộ lọc), lutAmt = cường độ 0..1
    val lutId: String? = null, val lutAmt: Float = 1f,
    // LUNA.4I - AI Color (0 = tắt, 1 = Hassle Cinema, 2 = Vibrant, 3 = Real Color)
    val aiMode: Int = LunaAi.MODE_NONE, val aiAmt: Float = 1f
) {
    // gain hiệu dụng sau khi cộng lạnh/ấm và lục/đỏ sậm (internal để LutGpu dùng đúng 100% cùng công thức)
    internal val er: Float get() = r * (1f + 0.14f * temp) * (1f + 0.05f * tint)
    internal val eg: Float get() = g * (1f - 0.10f * tint)
    internal val eb: Float get() = b * (1f - 0.14f * temp) * (1f + 0.05f * tint)
    internal val sCurveA: Float get() = ((contrast - 1f) * 2.5f).coerceIn(-1f, 1f)

    /** true nếu phần xử lý màu không làm gì (độ nét xử lý riêng), kể cả bảng màu và AI Color. */
    val isIdentity: Boolean
        get() = baseIdentity && (palette?.isNeutral ?: true) && lutId == null && aiMode == LunaAi.MODE_NONE

    /** true nếu chỉ dùng bộ lọc LUNA.4I - AI Color mà không có chỉnh tay / bảng màu / LUT đi kèm. */
    val isPureAi: Boolean
        get() = aiMode != LunaAi.MODE_NONE && baseIdentity && (palette?.isNeutral ?: true)

    /** Phần chỉnh màu "gốc" (tương phản / bão hoà / lạnh-ấm / lục-đỏ...) không làm gì; LUT tính riêng. */
    internal val baseNeutral: Boolean
        get() = contrast == 1f && lift == 0f && sat == 1f && r == 1f && g == 1f && b == 1f && !mono &&
            temp == 0f && tint == 0f && !hasSplit

    private val baseIdentity: Boolean
        get() = lutId == null && baseNeutral

    private val hasSplit: Boolean
        get() = shR != 0f || shG != 0f || shB != 0f || hiR != 0f || hiG != 0f || hiB != 0f

    /** Áp thêm phần chỉnh tay (lệch so với bộ lọc này). */
    fun adjusted(a: Adjust): XpanFilter = if (a.isZero) this else copy(
        contrast = (contrast * (1f + a.contrast / 100f * 0.35f)).coerceIn(0.6f, 1.5f),
        sat = (sat * (1f + a.sat / 100f * 0.6f)).coerceIn(0f, 2f),
        temp = (temp + a.temp / 100f).coerceIn(-1.5f, 1.5f),
        tint = (tint + a.tint / 100f).coerceIn(-1.5f, 1.5f),
        sharp = (sharp + a.sharp / 100f).coerceIn(0f, 1f)
    )

    /**
     * Cường độ "chất" của bộ lọc: k = 1 giữ nguyên, k = 0 trả về ảnh gốc, k > 1 (tới 2) đẩy đậm hơn nữa, ở giữa thì nội suy
     * từng thông số (cân bằng màu, bão hoà, tương phản, nhuộm vùng sáng/tối...). Dùng cho thanh Palette và trục Color
     * của bảng chạm. Bộ lọc đen trắng khi k < 1 chuyển thành giảm bão hoà dần.
     */
    fun scaled(k: Float): XpanFilter {
        if (k > 0.999f && k < 1.001f) return this
        val t = k.coerceIn(0f, 2f)
        if (lutId != null) return copy(lutAmt = t.coerceIn(0f, 1f))
        if (aiMode != LunaAi.MODE_NONE) return copy(aiAmt = t.coerceIn(0f, 1.5f))
        fun mix(v: Float) = 1f + (v - 1f) * t
        val keepMono = mono && t >= 0.999f
        return copy(
            contrast = mix(contrast).coerceIn(0.6f, 1.6f), lift = (lift * t).coerceIn(0f, 0.09f),
            sat = if (mono) (if (keepMono) 1f else 1f - t) else mix(sat).coerceIn(0f, 2f), mono = keepMono,
            r = mix(r).coerceIn(0.7f, 1.3f), g = mix(g).coerceIn(0.7f, 1.3f), b = mix(b).coerceIn(0.7f, 1.3f),
            temp = (temp * t).coerceIn(-1.5f, 1.5f), tint = (tint * t).coerceIn(-1.5f, 1.5f), sharp = (sharp * t).coerceIn(0f, 1f),
            shR = (shR * t).coerceIn(-40f, 40f), shG = (shG * t).coerceIn(-40f, 40f), shB = (shB * t).coerceIn(-40f, 40f),
            hiR = (hiR * t).coerceIn(-40f, 40f), hiG = (hiG * t).coerceIn(-40f, 40f), hiB = (hiB * t).coerceIn(-40f, 40f)
        )
    }

    /** Gắn bảng màu; bảng màu Standard thì giữ nguyên bảng màu đã nằm sẵn trong bộ lọc (preset tự lưu). */
    fun withPalette(p: PaletteSel): XpanFilter = if (p.isNeutral) this else copy(palette = p)

    fun toJson(): JSONObject = JSONObject().put("n", name).put("c", contrast.toDouble()).put("l", lift.toDouble())
        .put("s", sat.toDouble()).put("r", r.toDouble()).put("g", g.toDouble()).put("b", b.toDouble())
        .put("m", mono).put("t", temp.toDouble()).put("i", tint.toDouble()).put("h", sharp.toDouble())
        .also { o ->
            if (hasSplit) o.put("sr", shR.toDouble()).put("sg", shG.toDouble()).put("sb", shB.toDouble())
                .put("hr", hiR.toDouble()).put("hg", hiG.toDouble()).put("hb", hiB.toDouble())
        }
        .also { o -> if (halo > 0f) o.put("ha", halo.toDouble()); if (grain > 0f) o.put("gr", grain.toDouble()) }
        .also { o -> lutId?.let { o.put("lu", it).put("la", lutAmt.toDouble()) } }
        .also { o -> if (aiMode != LunaAi.MODE_NONE) o.put("am", aiMode).put("aa", aiAmt.toDouble()) }
        .also { o -> palette?.takeIf { !it.isNeutral }?.let { o.put("p", it.toJson()) } }

    private fun lut(gain: Float): IntArray {
        val a = sCurveA
        return IntArray(256) { i ->
            var x = (i / 255f * gain).coerceIn(0f, 1f)
            val s = x * x * (3f - 2f * x)
            // Bảo toàn độ dốc tương phản vùng trắng (> 0.72) để các vật thể trắng không bị ép bệt vào nhau
            val hiKeep = if (a > 0f && x > 0.72f) {
                val u = ((x - 0.72f) / 0.28f).coerceIn(0f, 1f)
                1f - 0.55f * u * u
            } else 1f
            x = x + (s - x) * (a * hiKeep)
            x = lift + x * (1f - lift)
            (x * 255f + 0.5f).toInt().coerceIn(0, 255)
        }
    }

    /** Trả về hàm xử lý một mảng pixel ARGB (dùng cho từng dải ảnh). */
    fun processor(): (IntArray, Int, Int) -> Unit {
        val pal = palette?.processor()
        val lut = lutId?.let { LutStore.get(it) }
        if (lutId != null) {
            val amt = lutAmt.coerceIn(0f, 1f)
            if (lut == null) return pal ?: { _, _, _ -> }
            // phần chỉnh tay (tương phản, lạnh-ấm, lục-đỏ, bão hoà) áp SAU LUT, trước đây bị bỏ qua khi dùng LUT
            val adj: ((IntArray, Int, Int) -> Unit)? = if (baseNeutral) null else baseProcessor()
            val fn: (IntArray, Int, Int) -> Unit = { buf, from, to ->
                lut.apply(buf, from, to, amt)
                if (adj != null) adj(buf, from, to)
                if (pal != null) pal(buf, from, to)
            }
            return fn
        }
        if (baseIdentity) return pal ?: { _, _, _ -> }
        val base = baseProcessor()
        if (pal == null) return base
        return { buf, from, to -> base(buf, from, to); pal(buf, from, to) }
    }

    private fun baseProcessor(): (IntArray, Int, Int) -> Unit {
        val lr = lut(er)
        val lg = lut(eg)
        val lb = lut(eb)
        val satQ = (sat * 256f).toInt()
        val mono = this.mono
        val split = hasSplit
        val sr = Math.round(shR); val sg = Math.round(shG); val sb = Math.round(shB)
        val hr = Math.round(hiR); val hg = Math.round(hiG); val hb = Math.round(hiB)
        if (!mono && !split && satQ == 256) {
            return { buf, from, to ->
                for (i in from until to) {
                    val p = buf[i]
                    val rr = lr[(p shr 16) and 255]
                    val gg = lg[(p shr 8) and 255]
                    val bb = lb[p and 255]
                    buf[i] = (p and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        if (!mono && !split) {
            return { buf, from, to ->
                for (i in from until to) {
                    val p = buf[i]
                    var rr = lr[(p shr 16) and 255]
                    var gg = lg[(p shr 8) and 255]
                    var bb = lb[p and 255]
                    val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                    rr = (l + (((rr - l) * satQ) shr 8)).coerceIn(0, 255)
                    gg = (l + (((gg - l) * satQ) shr 8)).coerceIn(0, 255)
                    bb = (l + (((bb - l) * satQ) shr 8)).coerceIn(0, 255)
                    buf[i] = (p and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        return { buf, from, to ->
            for (i in from until to) {
                val p = buf[i]
                var rr = lr[(p shr 16) and 255]
                var gg = lg[(p shr 8) and 255]
                var bb = lb[p and 255]
                val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                if (mono) {
                    rr = l; gg = l; bb = l
                } else if (satQ != 256) {
                    rr = (l + (((rr - l) * satQ) shr 8)).coerceIn(0, 255)
                    gg = (l + (((gg - l) * satQ) shr 8)).coerceIn(0, 255)
                    bb = (l + (((bb - l) * satQ) shr 8)).coerceIn(0, 255)
                }
                if (split) {
                    // vùng tối nhận màu `sh`, vùng sáng nhận màu `hi` (trọng số bình phương theo độ sáng)
                    val ws = ((255 - l) * (255 - l)) shr 8
                    val wh = (l * l) shr 8
                    rr = (rr + ((ws * sr + wh * hr) shr 8)).coerceIn(0, 255)
                    gg = (gg + ((ws * sg + wh * hg) shr 8)).coerceIn(0, 255)
                    bb = (bb + ((ws * sb + wh * hb) shr 8)).coerceIn(0, 255)
                }
                buf[i] = (p and 0xFF000000.toInt()) or (rr shl 16) or (gg shl 8) or bb
            }
        }
    }

    /**
     * Bộ phủ màu sau cùng siêu nhanh (gộp 1 lượt duy nhất bằng bảng tra 256 phần tử + số nguyên điểm cố định Q8)
     * cho mọi bộ lọc KHÔNG phải AI Color:
     * - Áp đúng bộ lọc (hoặc LUT 3D) + chỉnh tay + toạ độ bảng màu 2D (Tone / Color) ở bước cuối cùng sau khi
     *   khử nhiễu / làm nét / siêu phân giải, để màu ra khớp 1:1 với Live View.
     * - Hiệu chỉnh thông minh theo EV thực tế lúc chụp (evStops) và vị trí điểm chọn bảng màu:
     *   + EV dương / Tone sáng: bo mềm vùng sáng (highlight roll-off), tiết chế nhuộm highlight và giữ bão hoà nhẹ.
     *   + EV âm / Tone tối: bảo vệ chân vùng tối (toe protection), tiết chế nhuộm shadow tránh bệt đen.
     *   + Nhánh RAW đa khung: đồng bộ vi-gamma nhẹ theo EV để ảnh RAW không bị kéo sáng/tối lệch khỏi Live View.
     */
    fun finalOverlayProcessor(
        evStops: Float = 0f,
        paletteFallback: PaletteSel? = null,
        isRaw: Boolean = false
    ): ((IntArray, Int, Int) -> Unit)? {
        val pal = (palette?.takeIf { !it.isNeutral }) ?: paletteFallback?.takeIf { !it.isNeutral }
        val evC = evStops.coerceIn(-3f, 3f)
        val hasEv = abs(evC) >= 0.05f
        if (lutId == null && baseNeutral && pal == null && !hasEv) return null

        val palTone = (pal?.tone ?: 0) / 100f
        val palColor = (pal?.color ?: 0) / 100f

        // Hiệu chỉnh theo EV + điểm chọn bảng màu 2D + đồng bộ độ sáng/độ đậm Still Capture khớp 1:1 Live View
        val evPos = evC.coerceIn(0f, 2.5f)
        val evNeg = (-evC).coerceIn(0f, 2.5f)
        val rawEvGamma = if (isRaw && abs(evC) >= 0.12f) 2f.pow(-0.18f * evC.coerceIn(-2f, 2f)) else 1f
        // Nới ngưỡng highlight roll-off lên > 0.86 (thay vì 0.74) để vùng sáng trung gian (màn hình, da) không bị tối hơn Live View khi EV > 0
        val hiPressure = (evPos * 0.16f + palTone.coerceAtLeast(0f) * 0.18f).coerceIn(0f, 0.75f)
        val shPressure = (evNeg * 0.36f + (-palTone).coerceAtLeast(0f) * 0.28f).coerceIn(0f, 1.0f)

        // Đồng bộ độ sáng & độ bão hòa trước khi tra LUT 3D / bộ lọc thường:
        // Camera2 TEMPLATE_STILL_CAPTURE (TONEMAP_MODE_HIGH_QUALITY / RAW1X / Burst) cho ảnh gốc tối trung gian hơn ~0.28 EV
        // và đậm màu hơn ~10-14% so với luồng TEMPLATE_PREVIEW trên Live View; khi đi qua LUT/bộ lọc sẽ bị cộng hưởng tối & gắt màu.
        val hasLut = lutId != null
        val lutWeight = if (hasLut) lutAmt.coerceIn(0f, 1f) else 0f
        val needPreviewSync = hasLut || !baseNeutral
        val preSyncGamma = when {
            hasLut -> 1f - 0.12f * lutWeight     // 0.88 ở cường độ LUT 100% — khớp độ sáng midtone/shadow Live View
            !baseNeutral -> 0.895f               // 0.895 cho các bộ lọc thường tích hợp
            else -> 1f
        }
        val preLut: IntArray? = if (needPreviewSync && preSyncGamma < 0.995f) {
            IntArray(256) { i ->
                val x = i / 255f
                if (x <= 0f) 0 else {
                    // Nâng sáng khu trú ở vùng tối-trung tính (0.10..0.66) để khớp Live View, đồng thời nhả mượt về tuyến tính
                    // ở vùng trắng (> 0.68) nhằm giữ nguyên độ dốc tương phản giữa các vật thể trắng (không làm bệt trắng)
                    val blk = ((x - 0.04f) / 0.16f).coerceIn(0f, 1f)
                    val smBlk = blk * blk * (3f - 2f * blk)
                    val hiT = ((x - 0.64f) / 0.30f).coerceIn(0f, 1f)
                    val smHi = 1f - hiT * hiT * (3f - 2f * hiT)
                    val gy = x.pow(preSyncGamma)
                    val y = x + (gy - x) * (0.20f + 0.80f * smBlk) * (0.22f + 0.78f * smHi)
                    (y * 255f + 0.5f).toInt().coerceIn(0, 255)
                }
            }
        } else null

        // Tiết chế độ đậm (saturation) nhẹ cho LUT ngoài & bộ lọc màu thường để không bị rực/đậm hơn Live View (không áp cho ảnh đơn sắc)
        val satSyncTrim = when {
            mono -> 0f
            hasLut -> 0.10f * lutWeight
            !baseNeutral -> 0.08f
            else -> 0f
        }

        // Bảng tra 256 phần tử cho tầng Palette 2D (Tone gamma neo điểm đen + hiệu chỉnh EV)
        val palGamma = 2f.pow(-0.42f * palTone)
        val hasPalCurve = palTone != 0f || hiPressure > 0.06f || shPressure > 0.06f || (isRaw && rawEvGamma != 1f)
        val palLut = IntArray(256) { i ->
            val x = i / 255f
            var y = if (rawEvGamma != 1f && x > 0f) x.pow(rawEvGamma) else x
            if (palTone != 0f && y > 0f) {
                var gy = y.pow(palGamma)
                if (palTone > 0f) {
                    val blk = (y / 0.14f).coerceIn(0f, 1f)
                    val s = blk * blk * (3f - 2f * blk)
                    gy = y + (gy - y) * (0.22f + 0.78f * s)
                }
                y = gy
            }
            // EV dương / Tone sáng: chỉ bo mềm nhẹ vùng cận cháy > 0.86 để bảo toàn chi tiết sáng mà không kéo tối mid-highlight
            if (hiPressure > 0.06f && y > 0.86f) {
                val u = (y - 0.86f) / 0.14f
                val comp = u / (1f + hiPressure * 0.28f * u * u)
                val norm = 1f / (1f + hiPressure * 0.28f)
                val soft = 0.86f + 0.14f * (comp / norm)
                y = y * (1f - 0.45f * hiPressure) + soft * (0.45f * hiPressure)
            }
            // EV âm / Tone tối: bảo vệ chân vùng tối (0.004..0.16) giữ độ tách lớp như Live View, không sụp đen
            if (shPressure > 0.06f && x > 0.004f && y < 0.16f) {
                val u = (y / 0.16f).coerceIn(0f, 1f)
                val liftToe = u + (1f - u) * u * (0.22f * shPressure)
                y = (liftToe * 0.16f).coerceAtLeast(y)
            }
            (y * 255f + 0.5f).toInt().coerceIn(0, 255)
        }

        // Bỏ cộng thêm evSatAdj (vốn làm ảnh EV+ đậm hơn Live View); áp satSyncTrim đồng bộ bão hòa với Live View
        val palSatF = palColor * 0.5f + (if (palTone > 0f) 0.08f * palTone else 0f) - satSyncTrim
        val palSatQ = Math.round(palSatF * 256f)

        fun buildFusedPost(): ((IntArray, Int, Int) -> Unit)? {
            val useBase = !baseNeutral
            val foldPre = !hasLut && preLut != null
            if (!useBase && !hasPalCurve && palSatQ == 0 && !foldPre) return null

            val baseR = if (useBase) lut(er) else IDENTITY_LUT
            val baseG = if (useBase) lut(eg) else IDENTITY_LUT
            val baseB = if (useBase) lut(eb) else IDENTITY_LUT
            // Với bộ lọc thường (không dùng LUT 3D): gộp thẳng preLut vào bảng tra base 1D -> 0 ms phụ trội
            val lr = if (foldPre) IntArray(256) { i -> baseR[preLut!![i]] } else baseR
            val lg = if (foldPre) IntArray(256) { i -> baseG[preLut!![i]] } else baseG
            val lb = if (foldPre) IntArray(256) { i -> baseB[preLut!![i]] } else baseB
            val satQ = if (useBase) (sat * 256f).toInt() else 256
            val isMono = useBase && mono
            val isSplit = useBase && hasSplit
            // Điều tiết split-toning theo EV để highlight EV+ không gắt màu và shadow EV- không bệt màu
            val shScale = (1f - 0.25f * evNeg.coerceAtMost(2f)).coerceIn(0.50f, 1f)
            val hiScale = (1f - 0.28f * evPos.coerceAtMost(2f)).coerceIn(0.45f, 1f)
            val sr = Math.round(shR * shScale); val sg = Math.round(shG * shScale); val sb = Math.round(shB * shScale)
            val hr = Math.round(hiR * hiScale); val hg = Math.round(hiG * hiScale); val hb = Math.round(hiB * hiScale)
            val inv = INV256_Q8

            // Đường siêu tốc A: chỉ bảng tra 1D (gộp base LUT + palLut thành đúng 3 lần tra mảng mỗi điểm ảnh!)
            if (!isMono && !isSplit && satQ == 256 && palSatQ == 0) {
                val fr = IntArray(256) { i -> palLut[lr[i]] }
                val fg = IntArray(256) { i -> palLut[lg[i]] }
                val fb = IntArray(256) { i -> palLut[lb[i]] }
                return { buf, from, to ->
                    for (i in from until to) {
                        val p = buf[i]
                        val rr = fr[(p ushr 16) and 255]
                        val gg = fg[(p ushr 8) and 255]
                        val bb = fb[p and 255]
                        buf[i] = (p and -16777216) or (rr shl 16) or (gg shl 8) or bb
                    }
                }
            }

            // Đường siêu tốc B: không mono, không split-toning, satQ == 256 -> gộp base+pal LUT rồi vibrance Q8 1 lượt
            if (!isMono && !isSplit && satQ == 256) {
                val fr = IntArray(256) { i -> palLut[lr[i]] }
                val fg = IntArray(256) { i -> palLut[lg[i]] }
                val fb = IntArray(256) { i -> palLut[lb[i]] }
                if (palSatQ > 0) {
                    return { buf, from, to ->
                        for (i in from until to) {
                            val p = buf[i]
                            var rr = fr[(p ushr 16) and 255]
                            var gg = fg[(p ushr 8) and 255]
                            var bb = fb[p and 255]
                            val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                            val mx = if (rr >= gg) (if (rr >= bb) rr else bb) else (if (gg >= bb) gg else bb)
                            val mn = if (rr <= gg) (if (rr <= bb) rr else bb) else (if (gg <= bb) gg else bb)
                            val sQ = if (mx > 1) ((mx - mn) * inv[mx]) shr 8 else 0
                            val fQ = 256 + ((palSatQ * (256 - (sQ shr 1))) shr 8)
                            rr = (l + (((rr - l) * fQ) shr 8)).coerceIn(0, 255)
                            gg = (l + (((gg - l) * fQ) shr 8)).coerceIn(0, 255)
                            bb = (l + (((bb - l) * fQ) shr 8)).coerceIn(0, 255)
                            buf[i] = (p and -16777216) or (rr shl 16) or (gg shl 8) or bb
                        }
                    }
                } else {
                    val fQ = (256 + palSatQ).coerceAtLeast(0)
                    return { buf, from, to ->
                        for (i in from until to) {
                            val p = buf[i]
                            var rr = fr[(p ushr 16) and 255]
                            var gg = fg[(p ushr 8) and 255]
                            var bb = fb[p and 255]
                            val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                            rr = (l + (((rr - l) * fQ) shr 8)).coerceIn(0, 255)
                            gg = (l + (((gg - l) * fQ) shr 8)).coerceIn(0, 255)
                            bb = (l + (((bb - l) * fQ) shr 8)).coerceIn(0, 255)
                            buf[i] = (p and -16777216) or (rr shl 16) or (gg shl 8) or bb
                        }
                    }
                }
            }

            // Đường đầy đủ gộp 1 lượt (mono / split-toning / satQ + palLut + palSatQ Q8) — 0 phép chia thực, 1 lượt đọc/ghi RAM
            return { buf, from, to ->
                for (i in from until to) {
                    val p = buf[i]
                    var rr = lr[(p ushr 16) and 255]
                    var gg = lg[(p ushr 8) and 255]
                    var bb = lb[p and 255]
                    if (isMono || satQ != 256 || isSplit) {
                        val l = (rr * 54 + gg * 183 + bb * 19) shr 8
                        if (isMono) {
                            rr = l; gg = l; bb = l
                        } else if (satQ != 256) {
                            rr = (l + (((rr - l) * satQ) shr 8)).coerceIn(0, 255)
                            gg = (l + (((gg - l) * satQ) shr 8)).coerceIn(0, 255)
                            bb = (l + (((bb - l) * satQ) shr 8)).coerceIn(0, 255)
                        }
                        if (isSplit) {
                            val ws = ((255 - l) * (255 - l)) shr 8
                            val wh = (l * l) shr 8
                            rr = (rr + ((ws * sr + wh * hr) shr 8)).coerceIn(0, 255)
                            gg = (gg + ((ws * sg + wh * hg) shr 8)).coerceIn(0, 255)
                            bb = (bb + ((ws * sb + wh * hb) shr 8)).coerceIn(0, 255)
                        }
                    }
                    if (hasPalCurve) {
                        rr = palLut[rr]
                        gg = palLut[gg]
                        bb = palLut[bb]
                    }
                    if (palSatQ != 0) {
                        val l2 = (rr * 54 + gg * 183 + bb * 19) shr 8
                        val fQ = if (palSatQ > 0) {
                            val mx = if (rr >= gg) (if (rr >= bb) rr else bb) else (if (gg >= bb) gg else bb)
                            val mn = if (rr <= gg) (if (rr <= bb) rr else bb) else (if (gg <= bb) gg else bb)
                            val sQ = if (mx > 1) ((mx - mn) * inv[mx]) shr 8 else 0
                            256 + ((palSatQ * (256 - (sQ shr 1))) shr 8)
                        } else {
                            (256 + palSatQ).coerceAtLeast(0)
                        }
                        rr = (l2 + (((rr - l2) * fQ) shr 8)).coerceIn(0, 255)
                        gg = (l2 + (((gg - l2) * fQ) shr 8)).coerceIn(0, 255)
                        bb = (l2 + (((bb - l2) * fQ) shr 8)).coerceIn(0, 255)
                    }
                    buf[i] = (p and -16777216) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }

        val post = buildFusedPost()
        val id = lutId
        if (id != null) {
            val lut3d = LutStore.get(id)
            val amt = lutAmt.coerceIn(0f, 1f)
            if (lut3d == null) return post
            val pre = preLut
            if (post == null) return { buf, from, to ->
                if (pre != null) {
                    for (i in from until to) {
                        val p = buf[i]
                        buf[i] = (p and -16777216) or
                            (pre[(p ushr 16) and 255] shl 16) or
                            (pre[(p ushr 8) and 255] shl 8) or
                            pre[p and 255]
                    }
                }
                lut3d.apply(buf, from, to, amt)
            }
            return { buf, from, to ->
                if (pre != null) {
                    for (i in from until to) {
                        val p = buf[i]
                        buf[i] = (p and -16777216) or
                            (pre[(p ushr 16) and 255] shl 16) or
                            (pre[(p ushr 8) and 255] shl 8) or
                            pre[p and 255]
                    }
                }
                lut3d.apply(buf, from, to, amt)
                post(buf, from, to)
            }
        }
        return post
    }

    /** Ma trận 4×5 của riêng bảng màu (không gồm LUT) — shader LUT trên GPU dùng sau khi áp LUT thật. */
    fun palettePreviewArray(): FloatArray? {
        // với LUT: phần chỉnh tay (nếu có) rồi tới bảng màu, gộp thành một ma trận áp sau LUT
        if (lutId == null || baseNeutral) return palette?.previewMatrix()?.array
        val cm = baseMatrix()
        palette?.previewMatrix()?.let { cm.postConcat(it) }
        return cm.array
    }

    /** Ma trận xấp xỉ để xem trước trực tiếp trên TextureView. */
    fun previewMatrix(): ColorMatrix {
        val cm = ColorMatrix()
        if (lutId != null) {
            // LUT: xấp xỉ bằng ma trận 4x5 khớp bình phương tối thiểu (ảnh lưu dùng LUT chính xác)
            val pv = LutStore.previewOf(lutId)   // chỉ đọc từ RAM, không đọc file trên luồng chính
            if (pv != null) {
                val m = pv.copyOf()
                val a = lutAmt.coerceIn(0f, 1f)
                if (a < 0.999f) for (i in 0 until 20) {
                    val idn = if (i % 6 == 0) 1f else 0f
                    m[i] = idn + (m[i] - idn) * a
                }
                cm.set(m)
            }
            if (!baseNeutral) cm.postConcat(baseMatrix())
            palette?.previewMatrix()?.let { cm.postConcat(it) }
            return cm
        }
        if (aiMode != LunaAi.MODE_NONE) {
            val a = aiAmt.coerceIn(0f, 1.4f)
            val aiPreview = when (aiMode) {
                LunaAi.MODE_CINEMA -> XpanFilter(
                    "_aiC", contrast = 1f + 0.16f * a, lift = 0.008f * a, sat = 1f - 0.14f * a,
                    r = 1f + 0.01f * a, g = 1f, b = 1f + 0.01f * a,
                    shR = -4f * a, shG = 1f * a, shB = 6f * a, hiR = 5f * a, hiG = 3f * a, hiB = -3f * a
                )
                LunaAi.MODE_VIBRANT -> XpanFilter(
                    "_aiV", contrast = 1f + 0.20f * a, lift = 0f, sat = 1f + 0.54f * a,
                    r = 1f + 0.025f * a, g = 1f + 0.018f * a, b = 1f + 0.032f * a
                )
                else -> XpanFilter(
                    "_aiR", contrast = 1f + 0.04f * a, sat = 1f + 0.05f * a
                )
            }
            cm.postConcat(aiPreview.baseMatrix())
            if (!baseNeutral) cm.postConcat(baseMatrix())
        } else {
            cm.postConcat(baseMatrix())
        }
        palette?.previewMatrix()?.let { cm.postConcat(it) }
        return cm
    }

    /** Ma trận xem trước dự phòng (Android 10-12 / bộ lọc AI): giữ ĐÚNG thứ tự baseProcessor() = gain+contrast+lift -> sat/mono -> split-toning. */
    private fun baseMatrix(): ColorMatrix {
        val scale = (1f - lift) * contrast
        val off = 255f * (lift + (1f - lift) * 0.5f * (1f - contrast))
        val cm = ColorMatrix(
            floatArrayOf(
                scale * er, 0f, 0f, 0f, off,
                0f, scale * eg, 0f, 0f, off,
                0f, 0f, scale * eb, 0f, off,
                0f, 0f, 0f, 1f, 0f
            )
        )
        if (mono || sat != 1f) {
            val sm = ColorMatrix()
            sm.setSaturation(if (mono) 0f else sat)
            cm.postConcat(sm)
        }
        if (hasSplit) {
            val lr = 0.2113f; val lg = 0.7148f; val lb = 0.0742f
            val dr = 0.5f * (hiR - shR) / 255f; val dg = 0.5f * (hiG - shG) / 255f; val db = 0.5f * (hiB - shB) / 255f
            cm.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        1f + dr * lr, dr * lg, dr * lb, 0f, 0.5f * shR,
                        dg * lr, 1f + dg * lg, dg * lb, 0f, 0.5f * shG,
                        db * lr, db * lg, 1f + db * lb, 0f, 0.5f * shB,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        return cm
    }

    companion object {
        private val IDENTITY_LUT = IntArray(256) { it }
        private val INV256_Q8 = IntArray(256) { if (it <= 1) 0 else (65536 / it) }
        fun fromJson(o: JSONObject, name: String): XpanFilter = XpanFilter(
            name,
            o.optDouble("c", 1.0).toFloat(), o.optDouble("l", 0.0).toFloat(), o.optDouble("s", 1.0).toFloat(),
            o.optDouble("r", 1.0).toFloat(), o.optDouble("g", 1.0).toFloat(), o.optDouble("b", 1.0).toFloat(),
            o.optBoolean("m", false),
            o.optDouble("t", 0.0).toFloat(), o.optDouble("i", 0.0).toFloat(), o.optDouble("h", 0.0).toFloat(),
            shR = o.optDouble("sr", 0.0).toFloat(), shG = o.optDouble("sg", 0.0).toFloat(), shB = o.optDouble("sb", 0.0).toFloat(),
            hiR = o.optDouble("hr", 0.0).toFloat(), hiG = o.optDouble("hg", 0.0).toFloat(), hiB = o.optDouble("hb", 0.0).toFloat(),
            palette = o.optJSONObject("p")?.let { PaletteSel.fromJson(it) },
            halo = o.optDouble("ha", 0.0).toFloat(), grain = o.optDouble("gr", 0.0).toFloat(),
            lutId = if (o.has("lu")) o.optString("lu") else null, lutAmt = o.optDouble("la", 1.0).toFloat(),
            aiMode = o.optInt("am", LunaAi.MODE_NONE), aiAmt = o.optDouble("aa", 1.0).toFloat()
        )

        // Mỗi bộ lọc có "chất" riêng RÕ RỆT (cân bằng màu, bão hoà, tương phản và nhuộm vùng tối/sáng khác hẳn nhau),
        // để cùng một toạ độ trên bảng chạm vẫn cho ra các ảnh khác nhau.
        val all: List<XpanFilter> = listOf(
            XpanFilter("Original"),
            // ---- LUNA.4I - AI Color (mạng nơ-ron + kiểm soát phơi sáng thích ứng môi trường) ----
            XpanFilter("Hassle Cinema", aiMode = LunaAi.MODE_CINEMA),
            XpanFilter("Vibrant", aiMode = LunaAi.MODE_VIBRANT),
            XpanFilter("Real Color", aiMode = LunaAi.MODE_REAL),
            // Natural: trung thực, tương phản sạch, đen trong không phủ sương, da đúng màu
            XpanFilter("Natural", contrast = 1.08f, lift = 0.005f, sat = 0.94f, r = 1.01f, b = 0.985f),
            // Portrait: mềm, da ấm hơi hồng, vùng sáng sạch không phủ sương
            XpanFilter("Portrait", contrast = 1.03f, lift = 0.004f, sat = 0.92f, r = 1.05f, g = 1.0f, b = 0.96f,
                hiR = 5f, hiG = 2f, hiB = 0f, shR = 2f, shG = 0f, shB = -1f),
            // Landscape: tương phản + bão hoà cao, xanh lá / xanh trời nổi, hơi lạnh
            XpanFilter("Landscape", contrast = 1.18f, lift = 0.002f, sat = 1.34f, r = 0.985f, g = 1.04f, b = 1.06f),
            // XPan Chrome: phim chrome – bão hoà thấp, tương phản chắc, bóng đổ xanh lam lạnh, đen sạch
            XpanFilter("XPan Chrome", contrast = 1.24f, lift = 0.005f, sat = 0.70f, r = 0.98f, g = 1.0f, b = 1.05f,
                shR = -4f, shG = 2f, shB = 7f, hiR = 4f, hiG = 3f, hiB = -3f),
            // Golden Hour: nắng chiều – ấm rất rõ, vùng sáng vàng cam, bóng đổ nâu ấm
            XpanFilter("Golden Hour", contrast = 1.08f, lift = 0.003f, sat = 1.14f, r = 1.10f, g = 1.02f, b = 0.81f,
                hiR = 11f, hiG = 5f, hiB = -10f, shR = 5f, shG = 1f, shB = -5f),
            // Mono: đen trắng tương phản cao, tách khối rõ
            XpanFilter("Mono", contrast = 1.26f, lift = 0.004f, mono = true),
            // Fuji Film: phim Fujicolor trong trẻo – đen sâu sạch không phủ sương, xanh lá nổi, vùng sáng tách lớp
            XpanFilter("Fuji Film", contrast = 1.12f, lift = 0.004f, sat = 1.14f, r = 0.96f, g = 1.06f, b = 1.01f,
                sharp = 0.10f, shR = -3f, shG = 4f, shB = 4f, hiR = 4f, hiG = 3f, hiB = -3f),
            // Leica M9: màu đậm, bão hoà cao, tương phản sâu, đỏ/cam rực, đen chắc, hơi ấm như cảm biến CCD, nét sắc
            XpanFilter("Leica M9", contrast = 1.28f, lift = 0.0f, sat = 1.36f, r = 1.06f, g = 1.0f, b = 0.91f,
                sharp = 0.25f, shR = 4f, shG = 0f, shB = -4f),
            // Vivo Zeiss: trong trẻo, sáng, lạnh rõ, da sạch, cây cỏ tươi, vùng sáng ngả xanh nhạt
            XpanFilter("Vivo Zeiss", contrast = 1.09f, lift = 0.003f, sat = 1.14f, r = 0.94f, g = 1.01f, b = 1.10f,
                sharp = 0.15f, shR = -2f, shG = 1f, shB = 4f, hiR = -2f, hiG = 1f, hiB = 6f),
            // ---- Phim: màu + hạt + (vài loại) quầng halation đỏ quanh nguồn đèn (chỉ hiện ở ảnh lưu) ----
            // Portra 400: da đào ấm, bão hoà vừa, tương phản sạch trong trẻo, bóng đổ hơi lục
            XpanFilter("Portra 400", contrast = 1.04f, lift = 0.005f, sat = 0.96f, r = 1.04f, g = 1.01f, b = 0.96f,
                shR = 0f, shG = 2f, shB = 1f, hiR = 5f, hiG = 2f, hiB = -2f, halo = 0.22f, grain = 0.28f),
            // Ektar 100: bão hoà rất cao, tương phản mạnh, đỏ rực, hạt mịn
            XpanFilter("Ektar 100", contrast = 1.20f, lift = 0.002f, sat = 1.38f, r = 1.05f, g = 1.0f, b = 0.97f,
                shR = 2f, shG = 0f, shB = 3f, hiR = 3f, hiG = 2f, hiB = -3f, halo = 0.12f, grain = 0.12f),
            // Velvia 50: slide cực đậm, xanh lục/lam sâu, đỏ cam rực, tương phản gắt
            XpanFilter("Velvia 50", contrast = 1.30f, lift = 0.0f, sat = 1.55f, r = 1.02f, g = 1.04f, b = 1.04f,
                shR = -3f, shG = 2f, shB = 6f, hiR = 3f, hiG = 2f, hiB = -3f, halo = 0.08f, grain = 0.10f),
            // Tri-X 400: đen trắng tương phản cao, hạt dày
            XpanFilter("Tri-X 400", contrast = 1.34f, lift = 0.003f, mono = true, halo = 0.10f, haloR = 1f, haloG = 0.85f, haloB = 0.7f, grain = 0.62f),
            // CineStill 800T: cân bằng đèn tungsten (lạnh/lam), bóng đổ lam-lục sâu không mờ sương, quầng đỏ rõ quanh đèn
            XpanFilter("CineStill 800T", contrast = 1.11f, lift = 0.004f, sat = 1.05f, r = 0.96f, g = 1.0f, b = 1.08f,
                temp = -0.25f, shR = -3f, shG = 3f, shB = 7f, hiR = 2f, hiG = 0f, hiB = 2f,
                halo = 0.85f, haloR = 1f, haloG = 0.18f, haloB = 0.08f, grain = 0.38f)
        )

        /** Ma trận đảo âm bản dùng cho hiệu ứng màn trập. */
        fun invertMatrix(): ColorMatrix = ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    }
}
