package com.xpanmode.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

data class LunaFrameProposal(
    val normCx: Float,
    val normCy: Float,
    val cropScale: Float,
    val zoomMul: Float,
    val caption: String,
    val isCloud: Boolean,
    val suggestedFilterName: String,
    val envLabel: String,
    val rollMode: Int = LunaFrameEngine.ROLL_OK,
    val targetRollDeg: Float = 0f,
    val elevMode: Int = LunaFrameEngine.ELEV_OK,
    val poseHint: String = "",
    val alreadyOptimal: Boolean = false,
    val needsZoomOut: Boolean = false,
    val reconMode: Int = LunaFrameEngine.RECON_OK
)

data class LunaOrientAdvice(
    val recommendPortrait: Boolean,
    val confidence: Float,
    val reason: String
)

/**
 * Bộ phân tích bố cục, tiêu cự đa ống kính & môi trường màu LUNA. FRAME (Hybrid):
 * - Offline Neural AI (mạng 16→32→24→15 huấn luyện trên 30 kịch bản nhiếp ảnh mô phỏng:
 *   kiến trúc/tòa nhà, chân dung lớp học/ngoại cảnh, nắng vàng, phong cảnh, thiên nhiên,
 *   đêm ánh đèn, thiếu sáng điện ảnh, tường/trời âm u, đường phố tương phản, tối giản, màu rực rỡ...):
 *   + Tách 3 lớp Tiền cảnh / Chủ thể / Hậu cảnh và đo kích thước lõi chủ thể (top 12% peak).
 *   + Dự đoán tiêu cự mục tiêu quy đổi (eq35mm) xuyên nhiều cụm ống kính (từ góc rộng 14mm nhảy thẳng
 *     sang cam tele 60mm+ khi gặp tòa nhà/chủ thể xa hoặc nền rối, không còn kẹt ở 1 nấc zoom).
 *   + Phân loại chính xác môi trường ánh sáng & tự động đề xuất bộ lọc màu phù hợp trong XpanFilter.all.
 * - Cloud Vision AI (tùy chọn): Khi có Gemini API Key + mạng, phân tích ngữ nghĩa sâu 3 lớp kèm tiêu cự
 *   đa ống kính lên tới 6.5×; tự động lùi về Offline Neural AI nếu mất mạng.
 */
object LunaFrameEngine {

    private val FILTER_NAMES = arrayOf(
        "CineStill 800T", // 0
        "Hassle Cinema",  // 1
        "Golden Hour",    // 2
        "XPan Chrome",    // 3
        "Portra 400",     // 4
        "Portrait",       // 5
        "Landscape",      // 6
        "Fuji Film",      // 7
        "Vibrant",        // 8
        "Leica M9",       // 9
        "Vivo Zeiss",     // 10
        "Ektar 100",      // 11
        "Velvia 50",      // 12
        "Mono",           // 13
        "Tri-X 400",      // 14
        "Natural",        // 15
        "Real Color"      // 16
    )

    private val ALLOWED_FILTERS = setOf(
        "Hassle Cinema", "Vibrant", "Real Color", "Natural", "Portrait",
        "Landscape", "XPan Chrome", "Golden Hour", "Mono", "Fuji Film",
        "Leica M9", "Vivo Zeiss", "Portra 400", "Ektar 100", "Velvia 50",
        "Tri-X 400", "CineStill 800T"
    )

    // Trọng số mạng nơ-ron 20→40→28→10 đã huấn luyện trên 70 kịch bản nhiếp ảnh đa dạng (Comp 99.84%, MAE 3.08mm, Optimal 99.78%)

    const val ROLL_OK = 0
    const val ROLL_FIX_LEVEL = 1
    const val ROLL_CREATIVE_RIGHT = 2
    const val ROLL_CREATIVE_LEFT = 3

    const val ELEV_OK = 0
    const val ELEV_LOWER = 1
    const val ELEV_RAISE = 2
    const val ELEV_EYE_LEVEL = 3

    const val RECON_OK = 0
    const val RECON_STEP_TO_1X = 1
    const val RECON_STEP_TO_WIDE = 2

    // Mạng nơ-ron ReconNet 16→32→20→3 huấn luyện trên 30 kịch bản nhận diện ảnh thiếu chi tiết/bị chật để chủ động lùi 1× hoặc mở góc rộng 0.6× đọc bối cảnh rồi gợi ý lại (Acc 100%)

    private fun inferRecon(feats: FloatArray): Pair<Int, Float> {
        val h1 = FloatArray(32)
        for (j in 0 until 32) {
            var z = ReconNetWeights.B1[j]
            for (i in 0 until 16) z += feats[i] * ReconNetWeights.W1[i * 32 + j]
            h1[j] = if (z > 0f) z else 0f
        }
        val h2 = FloatArray(20)
        for (j in 0 until 20) {
            var z = ReconNetWeights.B2[j]
            for (i in 0 until 32) {
                val hi = h1[i]
                if (hi > 0f) z += hi * ReconNetWeights.W2[i * 20 + j]
            }
            h2[j] = if (z > 0f) z else 0f
        }
        val out = FloatArray(3)
        var mx = -1e9f
        for (j in 0 until 3) {
            var z = ReconNetWeights.B3[j]
            for (i in 0 until 20) {
                val hi = h2[i]
                if (hi > 0f) z += hi * ReconNetWeights.W3[i * 3 + j]
            }
            out[j] = z
            if (z > mx) mx = z
        }
        var sumExp = 0f
        var bestIdx = 0
        var bestExp = -1f
        for (j in 0 until 3) {
            val e = exp((out[j] - mx).toDouble()).toFloat()
            sumExp += e
            if (e > bestExp) { bestExp = e; bestIdx = j }
        }
        return Pair(bestIdx, bestExp / sumExp.coerceAtLeast(1e-6f))
    }

    // Mạng nơ-ron PoseNet 18→36→24→9 huấn luyện trên 38 kịch bản góc nghiêng (thẳng / nghiêng sáng tạo) & cao độ máy (Roll 99.9%, Elev 99.6%, MAE 0.49°)

    private data class PosePrediction(
        val rollMode: Int,
        val targetRollDeg: Float,
        val elevMode: Int,
        val poseHint: String
    )

    private fun inferPose(feats: FloatArray, rollDeg: Float, pitchDeg: Float): PosePrediction {
        val h1 = FloatArray(36)
        for (j in 0 until 36) {
            var z = PoseNetWeights.B1[j]
            for (i in 0 until 18) z += feats[i] * PoseNetWeights.W1[i * 36 + j]
            h1[j] = if (z > 0f) z else 0f
        }
        val h2 = FloatArray(24)
        for (j in 0 until 24) {
            var z = PoseNetWeights.B2[j]
            for (i in 0 until 36) {
                val hi = h1[i]
                if (hi > 0f) z += hi * PoseNetWeights.W2[i * 24 + j]
            }
            h2[j] = if (z > 0f) z else 0f
        }
        val out = FloatArray(9)
        for (j in 0 until 9) {
            var z = PoseNetWeights.B3[j]
            for (i in 0 until 24) {
                val hi = h2[i]
                if (hi > 0f) z += hi * PoseNetWeights.W3[i * 9 + j]
            }
            out[j] = z
        }
        var rMode = 0; var rBest = out[0]
        for (i in 1 until 4) if (out[i] > rBest) { rBest = out[i]; rMode = i }
        var eMode = 0; var eBest = out[4]
        for (i in 1 until 4) if (out[4 + i] > eBest) { eBest = out[4 + i]; eMode = i }
        var tRoll = (out[8] * 15f).coerceIn(-14f, 14f)

        // Khóa vật lý thông minh: tránh nhắc thừa khi máy đã thẳng hoặc đã nghiêng sáng tạo đúng góc
        when (rMode) {
            ROLL_FIX_LEVEL -> {
                tRoll = 0f
                if (abs(rollDeg) < 2.8f) rMode = ROLL_OK
            }
            ROLL_CREATIVE_RIGHT -> {
                tRoll = tRoll.coerceIn(9f, 13f)
                if (abs(rollDeg - tRoll) < 3.0f) rMode = ROLL_OK
            }
            ROLL_CREATIVE_LEFT -> {
                tRoll = (-abs(tRoll)).coerceIn(-13f, -9f)
                if (abs(rollDeg - tRoll) < 3.0f) rMode = ROLL_OK
            }
            else -> tRoll = 0f
        }
        if (eMode == ELEV_EYE_LEVEL && abs(pitchDeg) < 7.5f) eMode = ELEV_OK

        val parts = ArrayList<String>(2)
        when (rMode) {
            ROLL_FIX_LEVEL -> {
                val deg = abs(rollDeg).toInt().coerceAtLeast(3)
                parts.add(if (rollDeg > 0f) tr("Xoay phải {0}° cho thẳng", deg) else tr("Xoay trái {0}° cho thẳng", deg))
            }
            ROLL_CREATIVE_RIGHT -> parts.add(tr("Nghiêng +{0}° góc nghệ thuật", abs(tRoll).toInt()))
            ROLL_CREATIVE_LEFT -> parts.add(tr("Nghiêng -{0}° góc nghệ thuật", abs(tRoll).toInt()))
        }
        when (eMode) {
            ELEV_LOWER -> parts.add(tr("Hạ thấp máy, hướng lên nhẹ"))
            ELEV_RAISE -> parts.add(tr("Nâng cao máy, góc 45°"))
            ELEV_EYE_LEVEL -> parts.add(tr("Giữ máy ngang tầm mắt"))
        }
        return PosePrediction(rMode, tRoll, eMode, parts.joinToString(" · "))
    }

    private data class ScenePrediction(
        val filterName: String,
        val envLabel: String,
        val compStrategy: Int, // 0=1/3, 1=Tele, 2=FG Depth, 3=Symmetry, 4=Zoom-Out, 5=Corner Lock, 6=Minimal Negative Space, 7=Diagonal
        val targetEqMm: Float,
        val optimalProb: Float
    )

    // Mạng nơ-ron ColorNet v3 22→48→32→17 huấn luyện trên 52 kịch bản (ưu tiên Vivo Zeiss/điện ảnh chân dung, hạn chế Leica M9, độ chính xác 99.1%)

    private fun envLabelForFilter(idx: Int, isPortrait: Boolean = false): String = when (idx) {
        0 -> tr("Đêm & Ánh đèn")
        1 -> if (isPortrait) tr("Chân dung điện ảnh") else tr("Thiếu sáng điện ảnh")
        2 -> tr("Nắng vàng")
        3 -> tr("Sáng lạnh / Tuyết")
        4 -> tr("Chân dung ấm")
        5 -> tr("Chân dung cận cảnh")
        6 -> tr("Phong cảnh")
        7 -> tr("Thiên nhiên")
        8 -> tr("Màu sắc rực rỡ")
        9 -> tr("Kiến trúc & Đường phố")
        10 -> if (isPortrait) tr("Chân dung trong trẻo") else tr("Đô thị hiện đại")
        11 -> tr("Tông ấm rực film")
        12 -> tr("Cảnh sắc đậm đà")
        13 -> tr("Đơn sắc tối giản")
        14 -> tr("Tương phản kịch tính")
        15 -> tr("Ánh sáng dịu nhẹ")
        else -> tr("Ánh sáng tự nhiên")
    }

    private fun inferColorFilter(feats: FloatArray, candidateOffset: Int): Pair<String, String> {
        val h1 = FloatArray(48)
        for (j in 0 until 48) {
            var z = ColorNetWeights.B1[j]
            for (i in 0 until 22) z += feats[i] * ColorNetWeights.W1[i * 48 + j]
            h1[j] = if (z > 0f) z else 0f
        }
        val h2 = FloatArray(32)
        for (j in 0 until 32) {
            var z = ColorNetWeights.B2[j]
            for (i in 0 until 48) {
                val hi = h1[i]
                if (hi > 0f) z += hi * ColorNetWeights.W2[i * 32 + j]
            }
            h2[j] = if (z > 0f) z else 0f
        }
        val logits = FloatArray(17)
        var maxLogit = -1e9f
        for (j in 0 until 17) {
            var z = ColorNetWeights.B3[j]
            for (i in 0 until 32) {
                val hi = h2[i]
                if (hi > 0f) z += hi * ColorNetWeights.W3[i * 17 + j]
            }
            // Hạn chế Leica M9: cấm chọn khi chụp người/chân dung; chỉ chọn cho kiến trúc đường phố tương phản cao rõ rệt
            val isPortCheck = feats[17] >= 0.045f
            val adjZ = when {
                j == 9 && isPortCheck -> z - 3.60f
                j == 9 -> z - 0.85f
                (j == 10 || j == 4 || j == 5) && isPortCheck -> z + 0.35f
                else -> z
            }
            logits[j] = adjZ
            if (adjZ > maxLogit) maxLogit = adjZ
        }
        val probs = FloatArray(17)
        var sumExp = 0f
        for (j in 0 until 17) {
            val e = exp((logits[j] - maxLogit).toDouble()).toFloat()
            probs[j] = e
            sumExp += e
        }
        var top1 = 16; var p1 = -1f
        var top2 = 15; var p2 = -1f
        val inv = 1f / sumExp.coerceAtLeast(1e-6f)
        for (j in 0 until 17) {
            val p = probs[j] * inv
            if (p > p1) {
                top2 = top1; p2 = p1
                top1 = j; p1 = p
            } else if (p > p2) {
                top2 = j; p2 = p
            }
        }
        val isPortrait = feats[17] >= 0.048f
        val chosen = if (isPortrait && candidateOffset > 0 && (candidateOffset % 2 == 1)) {
            // Khi chụp người và bấm Tái cấu trúc: luân phiên linh hoạt giữa Vivo Zeiss trong trẻo và màu điện ảnh nghệ thuật hợp ánh sáng nhất
            if (top1 == 10) {
                val cinemaIds = intArrayOf(1, 0, 2, 4, 14)
                var bestCin = 1
                var bestLogit = -1e9f
                for (cid in cinemaIds) {
                    if (logits[cid] > bestLogit) { bestLogit = logits[cid]; bestCin = cid }
                }
                bestCin
            } else {
                10 // Chuyển sang Vivo Zeiss trong trẻo nếu lần đầu là màu điện ảnh
            }
        } else if (candidateOffset > 0 && (candidateOffset % 2 == 1) && p2 >= 0.14f) {
            top2
        } else {
            top1
        }
        return Pair(FILTER_NAMES[chosen], envLabelForFilter(chosen, isPortrait))
    }

    const val ASPECT_4_3 = 0
    const val ASPECT_16_9 = 1
    const val ASPECT_XPAN = 2

    private fun inferNeural(feats: FloatArray, aspectMode: Int = ASPECT_4_3): ScenePrediction {
        val w1 = when (aspectMode) { ASPECT_16_9 -> FrameNet16x9Weights.W1; ASPECT_XPAN -> FrameNetXpanWeights.W1; else -> FrameNet4x3Weights.W1 }
        val b1 = when (aspectMode) { ASPECT_16_9 -> FrameNet16x9Weights.B1; ASPECT_XPAN -> FrameNetXpanWeights.B1; else -> FrameNet4x3Weights.B1 }
        val w2 = when (aspectMode) { ASPECT_16_9 -> FrameNet16x9Weights.W2; ASPECT_XPAN -> FrameNetXpanWeights.W2; else -> FrameNet4x3Weights.W2 }
        val b2 = when (aspectMode) { ASPECT_16_9 -> FrameNet16x9Weights.B2; ASPECT_XPAN -> FrameNetXpanWeights.B2; else -> FrameNet4x3Weights.B2 }
        val w3 = when (aspectMode) { ASPECT_16_9 -> FrameNet16x9Weights.W3; ASPECT_XPAN -> FrameNetXpanWeights.W3; else -> FrameNet4x3Weights.W3 }
        val b3 = when (aspectMode) { ASPECT_16_9 -> FrameNet16x9Weights.B3; ASPECT_XPAN -> FrameNetXpanWeights.B3; else -> FrameNet4x3Weights.B3 }
        val h1 = FloatArray(40)
        for (j in 0 until 40) {
            var z = b1[j]
            for (i in 0 until 20) z += feats[i] * w1[i * 40 + j]
            h1[j] = if (z > 0f) z else 0f
        }
        val h2 = FloatArray(28)
        for (j in 0 until 28) {
            var z = b2[j]
            for (i in 0 until 40) {
                val hi = h1[i]
                if (hi > 0f) z += hi * w2[i * 28 + j]
            }
            h2[j] = if (z > 0f) z else 0f
        }
        val out = FloatArray(10)
        for (j in 0 until 10) {
            var z = b3[j]
            for (i in 0 until 28) {
                val hi = h2[i]
                if (hi > 0f) z += hi * w3[i * 10 + j]
            }
            out[j] = z
        }
        var bestC = 0
        var bestCv = out[0]
        for (i in 1 until 8) {
            if (out[i] > bestCv) { bestCv = out[i]; bestC = i }
        }
        val targetEqMm = (out[8] * 100f).coerceIn(13f, 125f)
        val optLogit = out[9].toDouble().coerceIn(-15.0, 15.0)
        val optimalProb = (1.0 / (1.0 + exp(-optLogit))).toFloat()
        return ScenePrediction(
            filterName = "Real Color",
            envLabel = tr("Ánh sáng tự nhiên"),
            compStrategy = bestC,
            targetEqMm = targetEqMm,
            optimalProb = optimalProb
        )
    }

    // Mạng nơ-ron OrientNet 18→32→20→2 huấn luyện trên 30 kịch bản (15 dọc + 15 ngang) cho X2D II (độ chính xác 100%)

    private fun rotateUpright(src: Bitmap, cwDeg: Int): Bitmap {
        val rot = ((cwDeg % 360) + 360) % 360
        if (rot == 0) return src
        return try {
            val mat = Matrix().apply { postRotate(rot.toFloat()) }
            Bitmap.createBitmap(src, 0, 0, src.width, src.height, mat, true)
        } catch (_: Throwable) {
            src
        }
    }

    private fun mapUprightToViewfinder(uX: Float, uY: Float, cwDeg: Int): Pair<Float, Float> = when (((cwDeg % 360) + 360) % 360) {
        90 -> Pair(uY, 1f - uX)
        180 -> Pair(1f - uX, 1f - uY)
        270 -> Pair(1f - uY, uX)
        else -> Pair(uX, uY)
    }

    /**
     * Bước 1 trên X2D II: Phân tích bối cảnh ở đúng chiều đứng thực tế (đa hướng) để quyết định
     * nên chụp NGANG hay DỌC trước khi bước vào dẫn hướng bố cục & chọn bộ lọc màu.
     */
    fun analyzeOrientation(src: Bitmap, pitchDeg: Float = 0f, uprightCwDeg: Int = 0): LunaOrientAdvice {
        val up = rotateUpright(src, uprightCwDeg)
        try {
            val maxSide = 96
            val scale = maxSide.toFloat() / max(up.width, up.height).coerceAtLeast(1)
            val w = max(32, (up.width * scale).toInt())
            val h = max(32, (up.height * scale).toInt())
            val bmp = if (up.width == w && up.height == h) up else Bitmap.createScaledBitmap(up, w, h, true)
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            if (bmp !== up) bmp.recycle()

            val luma = FloatArray(w * h)
            val sat = FloatArray(w * h)
            var sumL = 0f; var sumL2 = 0f; var sumSat = 0f; var sumWarm = 0f
            var topBlue = 0; var topOvercast = 0; var topCount = 0; var greenPts = 0
            var skinHits = 0; var centerPts = 0
            val rf = FloatArray(w * h); val gf = FloatArray(w * h); val bf = FloatArray(w * h)

            for (y in 0 until h) {
                val inTop = y < (h * 0.35f).toInt()
                val inCenterY = y in (h / 5)..(h * 4 / 5)
                val row = y * w
                for (x in 0 until w) {
                    val i = row + x
                    val c = px[i]
                    val r = Color.red(c) / 255f; val g = Color.green(c) / 255f; val b = Color.blue(c) / 255f
                    rf[i] = r; gf[i] = g; bf[i] = b
                    val l = 0.299f * r + 0.587f * g + 0.114f * b
                    luma[i] = l
                    val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
                    val sv = if (mx > 0.01f) (mx - mn) / mx else 0f
                    sat[i] = sv
                    sumL += l; sumL2 += l * l; sumSat += sv; sumWarm += (r - b)
                    if (inTop) {
                        topCount++
                        if (b > r + 0.07f && b > g - 0.02f && l > 0.34f) topBlue++
                        else if (l > 0.62f && sv < 0.14f) topOvercast++
                    }
                    if (g > r + 0.045f && g > b + 0.045f && sv > 0.15f && l in 0.12f..0.82f) greenPts++
                    if (inCenterY && x in (w / 5)..(w * 4 / 5)) {
                        centerPts++
                        val cb = (b - l) * 255f; val cr = (r - l) * 255f
                        val rgDiff = r - g; val gbDiff = g - b
                        val notYellowWall = rgDiff > 0.045f && (gbDiff / rgDiff.coerceAtLeast(0.01f)) < 2.2f
                        if (l in 0.24f..0.84f && cb in -26f..-4f && cr in 10f..34f && notYellowWall && sv in 0.12f..0.48f) skinHits++
                    }
                }
            }

            var vertHits = 0; var horizHits = 0; var diagHits = 0
            var fgEnergySum = 0f; var bgClutterSum = 0f
            val subjMap = FloatArray(w * h)
            val edge = FloatArray(w * h)
            for (y in 1 until h - 1) {
                val ny = y.toFloat() / h
                val row = y * w
                for (x in 1 until w - 1) {
                    val nx = x.toFloat() / w
                    val idx = row + x
                    val gx = abs(luma[idx + 1] - luma[idx - 1])
                    val gy = abs(luma[idx + w] - luma[idx - w])
                    val ed = min(1f, (gx + gy) * 1.9f)
                    edge[idx] = ed
                    if (gx > 0.11f && gy < 0.045f) vertHits++
                    if (gy > 0.11f && gx < 0.045f) horizHits++
                    if (gx > 0.08f && gy > 0.08f) diagHits++
                    if ((ny > 0.70f || nx < 0.18f || nx > 0.82f) && ed > 0.14f && luma[idx] < 0.65f) {
                        fgEnergySum += (ed * (1.1f - luma[idx])).coerceIn(0f, 1f)
                    }
                    val dxC = (nx - 0.5f) / 0.5f; val dyC = (ny - 0.48f) / 0.52f
                    val centerPrior = (1f - 0.35f * (dxC * dxC + dyC * dyC)).coerceIn(0.30f, 1f)
                    subjMap[idx] = (ed * 0.55f + sat[idx] * 0.45f) * centerPrior
                    bgClutterSum += ed
                }
            }

            val sorted = subjMap.clone().apply { sort() }
            val thresh = sorted[(sorted.size * 0.86f).toInt().coerceIn(0, sorted.lastIndex)].coerceAtLeast(0.08f)
            var sumW = 0f; var sumX = 0f; var sumY = 0f; var sumX2 = 0f; var sumY2 = 0f
            for (y in 2 until h - 2) {
                val row = y * w
                for (x in 2 until w - 2) {
                    val v = subjMap[row + x]
                    if (v >= thresh) {
                        val wt = v - thresh + 0.03f
                        val nx = x.toFloat() / w; val ny = y.toFloat() / h
                        sumW += wt; sumX += nx * wt; sumY += ny * wt
                        sumX2 += nx * nx * wt; sumY2 += ny * ny * wt
                    }
                }
            }
            val cx = if (sumW > 1e-3f) sumX / sumW else 0.5f
            val cy = if (sumW > 1e-3f) sumY / sumW else 0.5f
            val stdX = if (sumW > 1e-3f) sqrt(max(0.002f, sumX2 / sumW - cx * cx)) else 0.15f
            val stdY = if (sumW > 1e-3f) sqrt(max(0.002f, sumY2 / sumW - cy * cy)) else 0.15f

            val n = px.size.coerceAtLeast(1).toFloat()
            val meanL = sumL / n
            val stdL = sqrt(max(0f, sumL2 / n - meanL * meanL))
            val meanSat = sumSat / n
            val meanWarm = sumWarm / n
            val topBlueFrac = topBlue / topCount.coerceAtLeast(1).toFloat()
            val topOvercastFrac = topOvercast / topCount.coerceAtLeast(1).toFloat()
            val greenFrac = greenPts / n
            val rawSkin = skinHits / centerPts.coerceAtLeast(1).toFloat()
            val trueSkin = if (rawSkin > 0.55f) 0.02f else rawSkin
            val vertEdge = ((vertHits / n) * 6.5f).coerceIn(0f, 1f)
            val horizEdge = ((horizHits / n) * 6.5f).coerceIn(0f, 1f)
            val diagEdge = ((diagHits / n) * 5.8f).coerceIn(0f, 1f)
            val edgeRatioVH = vertEdge / (vertEdge + horizEdge + 0.01f)
            val subjAspect = stdY / (stdX + stdY + 0.01f)
            val fgDepth = ((fgEnergySum / (n * 0.35f)) * 2.4f).coerceIn(0f, 1f)
            val bgClutter = ((bgClutterSum / n) * 3.0f).coerceIn(0f, 1f)
            val pitchNorm = (pitchDeg / 45f).coerceIn(-1f, 1f)

            val f = floatArrayOf(
                meanL, stdL, meanSat, meanWarm,
                topBlueFrac, topOvercastFrac, greenFrac, trueSkin,
                vertEdge, horizEdge, diagEdge, edgeRatioVH,
                stdX, stdY, subjAspect, fgDepth, bgClutter, pitchNorm
            )
            val h1 = FloatArray(32)
            for (j in 0 until 32) {
                var z = OrientNetWeights.B1[j]
                for (i in 0 until 18) z += f[i] * OrientNetWeights.W1[i * 32 + j]
                h1[j] = if (z > 0f) z else 0f
            }
            val h2 = FloatArray(20)
            for (j in 0 until 20) {
                var z = OrientNetWeights.B2[j]
                for (i in 0 until 32) {
                    val hi = h1[i]
                    if (hi > 0f) z += hi * OrientNetWeights.W2[i * 20 + j]
                }
                h2[j] = if (z > 0f) z else 0f
            }
            var z0 = OrientNetWeights.B3[0]; var z1 = OrientNetWeights.B3[1]
            for (i in 0 until 20) {
                val hi = h2[i]
                if (hi > 0f) { z0 += hi * OrientNetWeights.W3[i * 2]; z1 += hi * OrientNetWeights.W3[i * 2 + 1] }
            }
            val mxZ = max(z0, z1)
            val e0 = exp((z0 - mxZ).toDouble()).toFloat()
            val e1 = exp((z1 - mxZ).toDouble()).toFloat()
            val pPort = e1 / (e0 + e1).coerceAtLeast(1e-6f)
            val recPort = pPort >= 0.5f
            val conf = if (recPort) pPort else (1f - pPort)
            val reason = if (recPort) {
                when {
                    trueSkin > 0.10f -> tr("Chân dung dáng đứng, chụp dọc nổi bật hơn")
                    vertEdge > horizEdge * 1.25f -> tr("Chủ thể vươn cao, chụp dọc lấy trọn chiều sâu")
                    else -> tr("Bố cục dọc gọn gàng, tôn chủ thể hơn")
                }
            } else {
                when {
                    horizEdge > vertEdge * 1.25f -> tr("Đường chân trời rộng, chụp ngang thoáng đãng hơn")
                    trueSkin > 0.10f -> tr("Khung ngang cân đối chủ thể và không gian")
                    else -> tr("Bối cảnh trải rộng, chụp ngang giàu chiều sâu hơn")
                }
            }
            return LunaOrientAdvice(recPort, conf, reason)
        } finally {
            if (up !== src) try { up.recycle() } catch (_: Throwable) {}
        }
    }

    fun analyze(
        bmp: Bitmap,
        currentZoom: Float,
        maxZoom: Float,
        currentEq35Mm: Float,
        geminiApiKey: String,
        langCode: String,
        candidateOffset: Int = 0,
        rollDeg: Float = 0f,
        pitchDeg: Float = 0f,
        uprightCwDeg: Int = 0,
        allowRecon: Boolean = true,
        hasTele: Boolean = false,
        teleBaseEqMm: Float = 0f
    ): List<LunaFrameProposal> {
        val upBmp = rotateUpright(bmp, uprightCwDeg)
        try {
            val offlineRaw = analyzeOffline(upBmp, currentZoom, maxZoom, currentEq35Mm, candidateOffset, rollDeg, pitchDeg, allowRecon, hasTele, teleBaseEqMm)
            val offline = if (uprightCwDeg % 360 == 0) offlineRaw else offlineRaw.map { p ->
                val (vx, vy) = mapUprightToViewfinder(p.normCx, p.normCy, uprightCwDeg)
                p.copy(normCx = vx, normCy = vy)
            }
            val fallback = offline.firstOrNull()
            val cloudRaw = if (geminiApiKey.isNotBlank() && fallback != null) {
                tryCloudGemini(upBmp, currentZoom, maxZoom, currentEq35Mm, geminiApiKey.trim(), langCode, fallback, hasTele, teleBaseEqMm)
            } else null
            val cloud = if (cloudRaw != null && uprightCwDeg % 360 != 0) {
                val (vx, vy) = mapUprightToViewfinder(cloudRaw.normCx, cloudRaw.normCy, uprightCwDeg)
                cloudRaw.copy(normCx = vx, normCy = vy)
            } else cloudRaw
            return if (cloud != null) listOf(cloud) + offline else offline
        } finally {
            if (upBmp !== bmp) try { upBmp.recycle() } catch (_: Throwable) {}
        }
    }

    // =========================================================================
    // 1. CLOUD VISION AI (Gemini 2.5 Flash — phân tích 3 lớp + nhảy đa ống kính)
    // =========================================================================
    private fun tryCloudGemini(
        src: Bitmap,
        currentZoom: Float,
        maxZoom: Float,
        currentEq35Mm: Float,
        apiKey: String,
        langCode: String,
        fallback: LunaFrameProposal,
        hasTele: Boolean = false,
        teleBaseEqMm: Float = 0f
    ): LunaFrameProposal? {
        var conn: HttpURLConnection? = null
        return try {
            val targetW = 384
            val targetH = max(96, (src.height.toFloat() * targetW / src.width.coerceAtLeast(1)).toInt())
            val small = Bitmap.createScaledBitmap(src, targetW, targetH, true)
            val baos = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 78, baos)
            if (small !== src) small.recycle()
            val b64 = android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP)

            val langHint = when (langCode) {
                "vi" -> "Vietnamese"
                "en" -> "English"
                "zh" -> "Chinese"
                "ja" -> "Japanese"
                "th" -> "Thai"
                "es" -> "Spanish"
                "ru" -> "Russian"
                "ar" -> "Arabic"
                "id" -> "Indonesian"
                "ms" -> "Malay"
                "fa" -> "Persian"
                "tr" -> "Turkish"
                else -> "Vietnamese"
            }

            val availMul = (maxZoom / currentZoom.coerceAtLeast(0.5f)).coerceAtLeast(1.15f)
            val noTeleMaxMul = (35f / currentEq35Mm.coerceAtLeast(12f)).coerceIn(1.15f, 2.45f)
            val maxRecZoom = if (hasTele) min(6.5f, availMul) else min(noTeleMaxMul, availMul)
            val curMmStr = String.format(java.util.Locale.US, "%.0f", currentEq35Mm)
            val telePromptLine = if (hasTele) {
                "This phone HAS a physical telephoto lens (${if (teleBaseEqMm >= 42f) "${teleBaseEqMm.toInt()}mm" else "tele"}). If the subject is distant (like a building, architecture, skyline, or person) or surrounded by clutter/trees, boldly recommend telephoto zoom (up to ${String.format(java.util.Locale.US, "%.1f", maxRecZoom)}x) so the camera switches directly to its optical telephoto lens!"
            } else {
                "This phone has NO telephoto lens (only 1x or 0.6x+1x). Keep zoom conservative (max ${String.format(java.util.Locale.US, "%.2f", maxRecZoom)}x) to avoid blurry digital zoom!"
            }
            val prompt = """
                You are a master Hasselblad photographer. Current lens is ${curMmStr}mm equivalent.
                Identify FOREGROUND, MAIN SUBJECT (person, building, architecture, landmark, object), and BACKGROUND.
                $telePromptLine
                Also choose the best matching color filter from: CineStill 800T, Hassle Cinema, Golden Hour, XPan Chrome, Portra 400, Portrait, Landscape, Fuji Film, Vibrant, Leica M9, Vivo Zeiss, Ektar 100, Velvia 50, Mono, Tri-X 400, Natural, Real Color. When shooting people/portraits, prioritize "Vivo Zeiss" for crisp, clear skin tones, unless moody/low-light/neon/sunset lighting calls for artistic cinematic color ("Hassle Cinema", "CineStill 800T", "Golden Hour", "Portra 400", or "Tri-X 400"). Use "Leica M9" sparingly, only for dramatic high-contrast outdoor street architecture.
                Return ONLY valid JSON:
                {"cx":0.5,"cy":0.48,"zoom":3.2,"note":"...","filter":"Leica M9"}
                - cx, cy: normalized target center (0.18 to 0.82)
                - zoom: factor relative to current frame (1.40 to ${String.format(java.util.Locale.US, "%.1f", maxRecZoom)})
                - note: concise photographic advice (max 10 words) in $langHint.
            """.trimIndent()

            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", prompt))
                        put(JSONObject().put("inline_data", JSONObject().apply {
                            put("mime_type", "image/jpeg")
                            put("data", b64)
                        }))
                    })
                }))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.2)
                    put("maxOutputTokens", 160)
                })
            }.toString()

            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2400
                readTimeout = 3000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null

            val respText = conn.inputStream.bufferedReader().use { it.readText() }
            val respJson = JSONObject(respText)
            val text = respJson
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text", "")
                .orEmpty()

            val jsonMatch = Regex("""\{[\s\S]*\}""").find(text)?.value ?: return null
            val obj = JSONObject(jsonMatch)
            val cx = obj.optDouble("cx", 0.5).toFloat().coerceIn(0.18f, 0.82f)
            val cy = obj.optDouble("cy", 0.5).toFloat().coerceIn(0.18f, 0.82f)
            val zMul = obj.optDouble("zoom", if (hasTele) 2.8 else 1.25).toFloat().coerceIn(if (hasTele) 1.30f else 1.05f, maxRecZoom)
            val note = obj.optString("note", "").trim().takeIf { it.isNotEmpty() }
                ?: tr("Tách chủ thể khỏi hậu cảnh, bố cục gọn gàng")
            val rawFilter = obj.optString("filter", "").trim()
            val filterName = if (rawFilter in ALLOWED_FILTERS) rawFilter else fallback.suggestedFilterName

            LunaFrameProposal(
                normCx = cx,
                normCy = cy,
                cropScale = (1f / zMul).coerceIn(0.16f, 0.72f),
                zoomMul = zMul,
                caption = note,
                isCloud = true,
                suggestedFilterName = filterName,
                envLabel = fallback.envLabel,
                rollMode = fallback.rollMode,
                targetRollDeg = fallback.targetRollDeg,
                elevMode = fallback.elevMode,
                poseHint = fallback.poseHint
            )
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // =========================================================================
    // 2. OFFLINE NEURAL ENGINE (16 đặc trưng + 3 lớp Tiền/Chủ thể/Hậu cảnh)
    // =========================================================================
    private fun analyzeOffline(
        src: Bitmap,
        currentZoom: Float,
        maxZoom: Float,
        currentEq35Mm: Float,
        candidateOffset: Int,
        rollDeg: Float = 0f,
        pitchDeg: Float = 0f,
        allowRecon: Boolean = true,
        hasTele: Boolean = false,
        teleBaseEqMm: Float = 0f
    ): List<LunaFrameProposal> {
        val w = 128
        val h = max(48, (src.height.toFloat() * w / src.width.coerceAtLeast(1)).toInt().coerceAtMost(128))
        val bmp = if (src.width == w && src.height == h) src else Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        if (bmp !== src) bmp.recycle()

        val rf = FloatArray(w * h)
        val gf = FloatArray(w * h)
        val bf = FloatArray(w * h)
        val luma = FloatArray(w * h)
        val sat = FloatArray(w * h)

        var sumL = 0f; var sumL2 = 0f; var sumSat = 0f; var sumSat2 = 0f
        var sumWarm = 0f; var sumTint = 0f
        var brightPts = 0; var darkPts = 0; var midPts = 0
        var hueRO = 0; var hueYG = 0; var hueGT = 0; var hueBC = 0; var huePP = 0
        var topBlue = 0; var topOvercast = 0; var topCount = 0
        var greenPts = 0

        for (y in 0 until h) {
            val inTop = y < (h * 0.35f).toInt()
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                val c = px[i]
                val r = Color.red(c) / 255f
                val g = Color.green(c) / 255f
                val b = Color.blue(c) / 255f
                rf[i] = r; gf[i] = g; bf[i] = b
                val l = 0.299f * r + 0.587f * g + 0.114f * b
                luma[i] = l
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                val s = if (mx > 0.01f) (mx - mn) / mx else 0f
                sat[i] = s

                sumL += l; sumL2 += l * l; sumSat += s; sumSat2 += s * s
                sumWarm += (r - b); sumTint += (g - 0.5f * (r + b))
                if (l > 0.84f) brightPts++
                if (l < 0.22f) darkPts++
                if (l in 0.30f..0.72f) midPts++
                if (s > 0.16f && l in 0.08f..0.92f) {
                    val deltaC = (mx - mn).coerceAtLeast(1e-4f)
                    val hDeg = when {
                        mx == r -> (((g - b) / deltaC) * 60f + 360f) % 360f
                        mx == g -> (((b - r) / deltaC) * 60f + 120f)
                        else -> (((r - g) / deltaC) * 60f + 240f)
                    }
                    when {
                        hDeg < 35f || hDeg >= 345f -> hueRO++
                        hDeg < 70f -> hueYG++
                        hDeg < 175f -> hueGT++
                        hDeg < 255f -> hueBC++
                        else -> huePP++
                    }
                }
                if (inTop) {
                    topCount++
                    if (b > r + 0.07f && b > g - 0.02f && l > 0.34f) topBlue++
                    else if (l > 0.62f && s < 0.14f) topOvercast++
                }
                if (g > r + 0.045f && g > b + 0.045f && s > 0.15f && l in 0.12f..0.82f) greenPts++
            }
        }

        // Bước A: Học màu Hậu cảnh từ dải trên (trời/trần), dải dưới (sàn/đất) và hai cạnh bên
        var topR = 0f; var topG = 0f; var topB = 0f; var topN = 0
        var botR = 0f; var botG = 0f; var botB = 0f; var botN = 0
        var sideR = 0f; var sideG = 0f; var sideB = 0f; var sideN = 0
        val stripY = max(4, h / 8)
        val stripX = max(4, w / 10)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val i = row + x
                if (y < stripY) { topR += rf[i]; topG += gf[i]; topB += bf[i]; topN++ }
                else if (y >= h - stripY) { botR += rf[i]; botG += gf[i]; botB += bf[i]; botN++ }
                if (x < stripX || x >= w - stripX) { sideR += rf[i]; sideG += gf[i]; sideB += bf[i]; sideN++ }
            }
        }
        topR /= topN.coerceAtLeast(1); topG /= topN.coerceAtLeast(1); topB /= topN.coerceAtLeast(1)
        botR /= botN.coerceAtLeast(1); botG /= botN.coerceAtLeast(1); botB /= botN.coerceAtLeast(1)
        sideR /= sideN.coerceAtLeast(1); sideG /= sideN.coerceAtLeast(1); sideB /= sideN.coerceAtLeast(1)

        // Bước B: Tính 3 bản đồ toàn khung (không còn ép chủ thể về giữa!) + Đường thẳng kiến trúc + Da người toàn khung
        val edge = FloatArray(w * h)
        val subjMap = FloatArray(w * h)
        val skinMap = FloatArray(w * h)
        val hairMap = FloatArray(w * h)
        val fgMap = FloatArray(w * h)
        val bgCleanMap = FloatArray(w * h)
        var archHits = 0
        var diagHits = 0
        var horizHits = 0
        var skinHits = 0
        var skinPts = 0
        var fgEnergySum = 0f

        for (y in 1 until h - 1) {
            val ny = y.toFloat() / h
            val row = y * w
            for (x in 1 until w - 1) {
                val nx = x.toFloat() / w
                val idx = row + x
                val gx = abs(luma[idx + 1] - luma[idx - 1])
                val gy = abs(luma[idx + w] - luma[idx - w])
                val ed = min(1f, (gx + gy) * 1.9f)
                edge[idx] = ed

                // Đường thẳng ngang/dọc đặc trưng của kiến trúc, tòa nhà, cửa sổ
                if ((gx > 0.14f && gy < 0.038f) || (gy > 0.14f && gx < 0.038f)) archHits++
                if (gx > 0.08f && gy > 0.08f) diagHits++
                if (gy > 0.11f && gx < 0.045f) horizHits++

                // Nhận diện tông da người chuẩn YCbCr (bao gồm da mịn em bé/chân dung, loại bỏ tường gạch đỏ bão hòa cao)
                skinPts++
                val r = rf[idx]; val g = gf[idx]; val b = bf[idx]; val l = luma[idx]
                val cb = (b - l) * 255f
                val cr = (r - l) * 255f
                val rgDiff = r - g
                val gbDiff = g - b
                val notYellowWall = rgDiff > 0.035f && (gbDiff / rgDiff.coerceAtLeast(0.01f)) < 2.2f
                val notRedBrick = !(sat[idx] > 0.56f || cr > 44f || (sat[idx] > 0.48f && ed > 0.28f))
                val isSkinPx = l in 0.18f..0.88f && cb in -30f..-2f && cr in 8f..42f && notYellowWall && notRedBrick && sat[idx] in 0.10f..0.52f
                if (isSkinPx) {
                    skinHits++
                    // Da mặt thật thường mịn (ed thấp đến trung bình), giảm trọng số ở vùng mép tường nhiễu mạnh
                    skinMap[idx] = if (ed < 0.34f) 1.0f else 0.35f
                }
                if (l < 0.24f && sat[idx] < 0.30f) {
                    hairMap[idx] = 1.0f
                }

                val dTop = sqrt((r - topR) * (r - topR) + (g - topG) * (g - topG) + (b - topB) * (b - topB))
                val dBot = sqrt((r - botR) * (r - botR) + (g - botG) * (g - botG) + (b - botB) * (b - botB))
                val dSide = sqrt((r - sideR) * (r - sideR) + (g - sideG) * (g - sideG) + (b - sideB) * (b - sideB))
                val bgDist = min(dTop, min(dBot, dSide))

                bgCleanMap[idx] = ((1f - min(1f, bgDist * 2.2f)) * (1f - ed)).coerceIn(0f, 1f)

                val inFgZone = (ny > 0.70f || nx < 0.18f || nx > 0.82f)
                val fgVal = if (inFgZone && ed > 0.14f && l < 0.65f) {
                    (ed * (1.1f - l)).coerceIn(0f, 1f)
                } else 0f
                fgMap[idx] = fgVal
                fgEnergySum += fgVal

                // Chỉ giảm nhẹ ở viền 4% sát mép ngoài cùng để không làm mờ chủ thể nổi bật ở các góc
                val borderDist = min(min(nx, 1f - nx), min(ny, 1f - ny))
                val edgeWeight = if (borderDist < 0.04f) 0.85f else 1.0f

                val skySuppress = if (ny < 0.24f && ed < 0.11f && dTop < 0.18f) 0.14f else 1f
                val floorSuppress = if (ny > 0.82f && ed < 0.14f && dBot < 0.20f) 0.18f else 1f
                val isBorderFoliage = (nx < 0.16f || nx > 0.84f || ny < 0.14f) &&
                    ((g > r + 0.025f && g > b + 0.02f && l < 0.50f) || (l < 0.22f && ed > 0.12f))
                val foliageBorderSuppress = if (isBorderFoliage) 0.35f else 1f
                // Ưu tiên mạnh da người/khuôn mặt (kể cả da mịn em bé có ed thấp!) thay vì để tường gạch/song sắt lấn át
                val skinBoost = if (isSkinPx) 0.52f else 0f
                val isBrickOrBar = (sat[idx] > 0.46f && r > g + 0.18f && ed > 0.22f)
                val colorPop = if (!isBrickOrBar && sat[idx] > 0.42f && bgDist > 0.18f) 0.12f else 0f

                val rawSubj = (bgDist * 0.46f + ed * 0.28f + sat[idx] * 0.16f + skinBoost + colorPop) * edgeWeight * skySuppress * floorSuppress * foliageBorderSuppress
                subjMap[idx] = rawSubj.coerceIn(0f, 1.55f)
            }
        }

        // Bước C: Quét toàn khung bằng lưới 5×4 cụm nổi bật để bắt chính xác chủ thể nổi bật nhất kể cả khi nằm ở GÓC
        val stride = w + 1
        fun makeIntegral(srcArr: FloatArray): FloatArray {
            val out = FloatArray((w + 1) * (h + 1))
            for (y in 1..h) {
                var rSum = 0f
                for (x in 1..w) {
                    rSum += srcArr[(y - 1) * w + (x - 1)]
                    out[y * stride + x] = out[(y - 1) * stride + x] + rSum
                }
            }
            return out
        }
        val subjInt = makeIntegral(subjMap)
        val skinInt = makeIntegral(skinMap)
        val hairInt = makeIntegral(hairMap)
        val fgInt = makeIntegral(fgMap)
        val bgInt = makeIntegral(bgCleanMap)
        val totalSubjEnergy = subjInt[h * stride + w].coerceAtLeast(1e-4f)

        fun boxMean(integ: FloatArray, x0: Int, y0: Int, x1: Int, y1: Int): Float {
            val ax = x0.coerceIn(0, w); val ay = y0.coerceIn(0, h)
            val bx = x1.coerceIn(ax, w); val by = y1.coerceIn(ay, h)
            val sum = integ[by * stride + bx] - integ[ay * stride + bx] - integ[by * stride + ax] + integ[ay * stride + ax]
            return sum / ((bx - ax) * (by - ay)).coerceAtLeast(1)
        }
        fun boxSum(integ: FloatArray, x0: Int, y0: Int, x1: Int, y1: Int): Float {
            val ax = x0.coerceIn(0, w); val ay = y0.coerceIn(0, h)
            val bx = x1.coerceIn(ax, w); val by = y1.coerceIn(ay, h)
            return integ[by * stride + bx] - integ[ay * stride + bx] - integ[by * stride + ax] + integ[ay * stride + ax]
        }

        val globalMeanSubj = totalSubjEnergy / (w * h).coerceAtLeast(1)
        var bestCellScore = -1f
        var bestCellX0 = w / 4; var bestCellY0 = h / 4
        var bestCellX1 = w * 3 / 4; var bestCellY1 = h * 3 / 4
        val gridCols = 5; val gridRows = 4
        val winW = max(14, (w * 0.28f).toInt())
        val winH = max(12, (h * 0.30f).toInt())
        for (gy in 0 until gridRows) {
            val cy0 = ((gy.toFloat() / (gridRows - 1)) * (h - winH)).toInt().coerceIn(0, h - winH)
            for (gx in 0 until gridCols) {
                val cx0 = ((gx.toFloat() / (gridCols - 1)) * (w - winW)).toInt().coerceIn(0, w - winW)
                val meanVal = boxMean(subjInt, cx0, cy0, cx0 + winW, cy0 + winH)
                if (meanVal > bestCellScore) {
                    bestCellScore = meanVal
                    bestCellX0 = cx0; bestCellY0 = cy0
                    bestCellX1 = cx0 + winW; bestCellY1 = cy0 + winH
                }
            }
        }

        // Tinh chỉnh tâm chủ thể quanh cụm nổi bật nhất + đo độ cắt mép toàn khung (borderClipScore)
        val sortedSubj = subjMap.clone().apply { sort() }
        val peakThresh = sortedSubj[(sortedSubj.size * 0.88f).toInt().coerceIn(0, sortedSubj.lastIndex)].coerceAtLeast(0.10f)

        // Mở rộng vùng tìm kiếm xung quanh cụm nổi bật nhất (38% khung) để khóa chuẩn vào chủ thể chính thay vì bị kéo về giữa
        val padX = (w * 0.14f).toInt()
        val padY = (h * 0.14f).toInt()
        val roiX0 = (bestCellX0 - padX).coerceIn(1, w - 2)
        val roiY0 = (bestCellY0 - padY).coerceIn(1, h - 2)
        val roiX1 = (bestCellX1 + padX).coerceIn(roiX0 + 1, w - 1)
        val roiY1 = (bestCellY1 + padY).coerceIn(roiY0 + 1, h - 1)

        var sumW = 0f; var sumX = 0f; var sumY = 0f
        var sumX2 = 0f; var sumY2 = 0f
        var allPeakCnt = 0; var borderPeakCnt = 0
        var bgClutterSum = 0f; var bgClutterCnt = 0

        for (y in 1 until h - 1) {
            val row = y * w
            val ny = y.toFloat() / h
            val onBorderY = ny < 0.085f || ny > 0.915f
            for (x in 1 until w - 1) {
                val idx = row + x
                val v = subjMap[idx]
                val nx = x.toFloat() / w
                if (v >= peakThresh) {
                    allPeakCnt++
                    if (onBorderY || nx < 0.085f || nx > 0.915f) {
                        val bR = rf[idx]; val bG = gf[idx]; val bB = bf[idx]; val bL = luma[idx]
                        val isDarkFoliageEdge = (bG > bR + 0.025f && bG > bB + 0.02f && bL < 0.50f) || bL < 0.22f
                        if (!isDarkFoliageEdge) borderPeakCnt++
                    }
                    if (x in roiX0..roiX1 && y in roiY0..roiY1) {
                        val wt = (v - peakThresh + 0.05f)
                        sumW += wt
                        sumX += nx * wt
                        sumY += ny * wt
                        sumX2 += nx * nx * wt
                        sumY2 += ny * ny * wt
                    }
                } else {
                    bgClutterSum += edge[idx]
                    bgClutterCnt++
                }
            }
        }

        // Quét đa tỉ lệ tìm cụm khuôn mặt / đầu-vai (da mịn + tóc/tương phản) để khóa chuẩn vào người/em bé thay vì tường gạch hoặc hậu cảnh rối
        var bestFaceScore = 0f
        var faceCx = 0.5f
        var faceCy = 0.45f
        var faceSpanEst = 0f
        val skinTotalFrac = skinInt[h * stride + w] / (w * h).coerceAtLeast(1).toFloat()
        if (skinTotalFrac in 0.008f..0.46f) {
            val faceScales = floatArrayOf(0.13f, 0.19f, 0.27f)
            for (fs in faceScales) {
                val fw = max(8, (w * fs).toInt())
                val fh = max(8, (h * fs * 1.15f).toInt().coerceAtMost(h - 2))
                val stepX = max(3, fw / 3)
                val stepY = max(3, fh / 3)
                var fy = 2
                while (fy + fh < h - 2) {
                    var fx = 2
                    while (fx + fw < w - 2) {
                        val sMean = boxMean(skinInt, fx, fy, fx + fw, fy + fh)
                        if (sMean >= 0.16f) {
                            // Kiểm tra vùng tóc/đỉnh đầu ngay phía trên cụm da mặt để phân biệt mặt người với nền gỗ/gạch
                            val crownY0 = (fy - (fh * 0.55f).toInt()).coerceAtLeast(0)
                            val hairAbove = if (fy > crownY0 + 2) boxMean(hairInt, fx, crownY0, fx + fw, fy) else 0f
                            val hairBonus = 1.0f + min(1.20f, hairAbove * 2.4f)
                            val candCy = (fy + fh * 0.5f) / h
                            val vertPrior = if (candCy > 0.76f) 0.38f else if (candCy in 0.16f..0.68f) 1.15f else 0.90f
                            val sizeBonus = 0.85f + fs * 0.8f
                            val score = sMean * hairBonus * vertPrior * sizeBonus
                            if (score > bestFaceScore) {
                                bestFaceScore = score
                                faceCx = ((fx + fw * 0.5f) / w).coerceIn(0.12f, 0.88f)
                                faceCy = ((fy + fh * 0.5f) / h).coerceIn(0.12f, 0.85f)
                                faceSpanEst = (fs * 1.55f).coerceIn(0.14f, 0.62f)
                            }
                        }
                        fx += stepX
                    }
                    fy += stepY
                }
            }
        }
        val hasPerson = bestFaceScore >= 0.21f && skinTotalFrac in 0.010f..0.45f

        // Nếu ROI không đủ điểm đỉnh, dự phòng bằng tâm cụm nổi bật nhất; khi phát hiện người/em bé -> khóa ưu tiên vào khuôn mặt + thân trên!
        val rawSubjCx = if (sumW > 1e-3f) (sumX / sumW).coerceIn(0.10f, 0.90f)
            else ((bestCellX0 + bestCellX1) * 0.5f / w).coerceIn(0.10f, 0.90f)
        val rawSubjCy = if (sumW > 1e-3f) (sumY / sumW).coerceIn(0.10f, 0.88f)
            else ((bestCellY0 + bestCellY1) * 0.5f / h).coerceIn(0.10f, 0.88f)
        val subjCx = if (hasPerson) faceCx else rawSubjCx
        // Với chân dung/em bé: đặt tâm khung hơi thấp hơn mặt một chút để mắt nằm đúng đường 1/3 trên & luôn có khoảng thở trên đầu
        val subjCy = if (hasPerson) (faceCy + faceSpanEst * 0.16f).coerceIn(0.18f, 0.82f) else rawSubjCy

        // Đo kích thước tổng thể của chủ thể trên toàn khung (để phát hiện ảnh quá chật / bị cắt mép)
        var gSumW = 0f; var gSumX = 0f; var gSumY = 0f; var gSumX2 = 0f; var gSumY2 = 0f
        for (y in 1 until h - 1) {
            val row = y * w; val ny = y.toFloat() / h
            for (x in 1 until w - 1) {
                val v = subjMap[row + x]
                if (v >= peakThresh) {
                    val wt = (v - peakThresh + 0.04f); val nx = x.toFloat() / w
                    gSumW += wt; gSumX += nx * wt; gSumY += ny * wt
                    gSumX2 += nx * nx * wt; gSumY2 += ny * ny * wt
                }
            }
        }
        val gCx = if (gSumW > 1e-3f) gSumX / gSumW else subjCx
        val gCy = if (gSumW > 1e-3f) gSumY / gSumW else subjCy
        val stdX = if (sumW > 1e-3f) sqrt(max(0.002f, sumX2 / sumW - subjCx * subjCx)) else 0.14f
        val stdY = if (sumW > 1e-3f) sqrt(max(0.002f, sumY2 / sumW - subjCy * subjCy)) else 0.14f
        val gStdX = if (gSumW > 1e-3f) sqrt(max(0.002f, gSumX2 / gSumW - gCx * gCx)) else stdX
        val gStdY = if (gSumW > 1e-3f) sqrt(max(0.002f, gSumY2 / gSumW - gCy * gCy)) else stdY

        val borderFrac = borderPeakCnt / allPeakCnt.coerceAtLeast(1).toFloat()
        val globalSpan = max(gStdX * 2.3f, gStdY * 2.3f).coerceIn(0.10f, 0.78f)
        val localSpan = max(stdX * 2.15f, stdY * 2.15f).coerceIn(0.08f, 0.72f)
        // Khi chủ thể chạm mép mạnh hoặc choán >60% khung -> dùng globalSpan để AI thấy rõ ảnh đang bị chật
        val subjPeakSpan = if (borderFrac > 0.24f) max(localSpan, globalSpan) else localSpan
        val rawBorderClip = (borderFrac * 2.2f + ((globalSpan - 0.52f).coerceAtLeast(0f) * 1.4f)).coerceIn(0f, 1f)
        val centerDistPrelim = sqrt((subjCx - 0.5f) * (subjCx - 0.5f) + (subjCy - 0.48f) * (subjCy - 0.48f))
        val borderClipScore = if (currentEq35Mm <= 24.5f && centerDistPrelim < 0.22f) rawBorderClip * 0.55f else rawBorderClip

        // Bước D: Trích xuất đủ 20 đặc trưng và suy luận mạng nơ-ron 70 kịch bản
        val n = px.size.coerceAtLeast(1).toFloat()
        val meanL = sumL / n
        val stdL = sqrt(max(0f, sumL2 / n - meanL * meanL))
        val meanSat = sumSat / n
        val meanWarm = sumWarm / n
        val brightFrac = brightPts / n
        val darkFrac = darkPts / n
        val topBlueFrac = topBlue / topCount.coerceAtLeast(1).toFloat()
        val topOvercastFrac = topOvercast / topCount.coerceAtLeast(1).toFloat()
        val greenFrac = greenPts / n
        val rawSkinFrac = skinHits / skinPts.coerceAtLeast(1).toFloat()
        val baseSkinFrac = if (rawSkinFrac > 0.55f) 0.02f else rawSkinFrac
        val trueSkinFrac = if (hasPerson) max(baseSkinFrac, (bestFaceScore * 0.36f).coerceIn(0.08f, 0.30f)) else baseSkinFrac
        val rawArchScore = ((archHits / n) * 4.2f).coerceIn(0f, 1f)
        // Khi đã phát hiện rõ người/em bé, giảm ảnh hưởng của tường gạch/song sắt phía sau để AI không nhầm sang Kiến trúc
        val archLineScore = if (hasPerson) rawArchScore * 0.35f else rawArchScore
        val diagLineScore = ((diagHits / n) * 5.8f).coerceIn(0f, 1f)
        val horizLineScore = ((horizHits / n) * 6.5f).coerceIn(0f, 1f)
        val subjCenterDist = sqrt((subjCx - 0.5f) * (subjCx - 0.5f) + (subjCy - 0.48f) * (subjCy - 0.48f)).coerceIn(0f, 0.65f)
        val peakContrast = ((bestCellScore / globalMeanSubj.coerceAtLeast(0.02f)) - 1f).coerceIn(0f, 2f) * 0.5f
        val cornerSalience = ((subjCenterDist / 0.42f).coerceIn(0f, 1f) * (0.55f + 0.45f * peakContrast)).coerceIn(0f, 1f)
        val fgDepthScore = ((fgEnergySum / (n * 0.35f)) * 2.4f).coerceIn(0f, 1f)
        val bgClutter = ((bgClutterSum / bgClutterCnt.coerceAtLeast(1)) * 3.2f).coerceIn(0f, 1f)
        val curEqNorm = (currentEq35Mm / 100f).coerceIn(0.10f, 1.50f)

        val feats = floatArrayOf(
            meanL, stdL, meanSat, meanWarm, brightFrac, darkFrac,
            topBlueFrac, topOvercastFrac, greenFrac, trueSkinFrac,
            archLineScore, subjPeakSpan, subjCenterDist, fgDepthScore,
            bgClutter, curEqNorm, borderClipScore, cornerSalience,
            diagLineScore, horizLineScore
        )
        val aspectMode = if (!Body.x2d) ASPECT_XPAN else if (Body.x2d169) ASPECT_16_9 else ASPECT_4_3
        val pred = inferNeural(feats, aspectMode)
        val poseFeats = floatArrayOf(
            meanL, stdL, meanSat, meanWarm, topBlueFrac, topOvercastFrac,
            greenFrac, trueSkinFrac, archLineScore, diagLineScore, horizLineScore,
            subjPeakSpan.coerceIn(0.10f, 0.55f), subjCy, fgDepthScore, bgClutter, curEqNorm,
            (rollDeg / 30f).coerceIn(-1f, 1f),
            (pitchDeg / 45f).coerceIn(-1f, 1f)
        )
        val pose = inferPose(poseFeats, rollDeg, pitchDeg)

        val satStd = sqrt(max(0f, sumSat2 / n - meanSat * meanSat))
        val meanTint = sumTint / n
        val midFrac = midPts / n
        val fRO = hueRO / n; val fYG = hueYG / n; val fGT = hueGT / n; val fBC = hueBC / n; val fPP = huePP / n
        val hueTotal = (hueRO + hueYG + hueGT + hueBC + huePP).toFloat()
        val colorDiversity = if (hueTotal > n * 0.04f) {
            var ent = 0f
            for (cnt in intArrayOf(hueRO, hueYG, hueGT, hueBC, huePP)) {
                if (cnt > 0) {
                    val p = cnt / hueTotal
                    ent -= p * ln(p.toDouble()).toFloat()
                }
            }
            (ent / 1.6094f).coerceIn(0f, 1f)
        } else 0f
        val colorFeats = floatArrayOf(
            meanL, stdL, meanSat, satStd, meanWarm, meanTint,
            brightFrac, darkFrac, midFrac,
            fRO, fYG, fGT, fBC, fPP,
            colorDiversity, topBlueFrac, topOvercastFrac, trueSkinFrac,
            archLineScore, diagLineScore, horizLineScore, bgClutter
        )
        val (chosenFilterName, chosenEnvLabel) = inferColorFilter(colorFeats, candidateOffset)

        // Bước D2: Mạng ReconNet (30 kịch bản) kiểm tra xem khung hiện tại có bị thiếu chi tiết / quá chật để cần lùi 1× hoặc mở 0.6× đọc bối cảnh trước khi gợi ý lại không
        var reconDecision = RECON_OK
        if (allowRecon && candidateOffset == 0) {
            var edgeSum = 0f; var edgeSum2 = 0f; var lowDetailCnt = 0
            var bgCleanSum = 0f
            for (k in edge.indices) {
                val e = edge[k]
                edgeSum += e; edgeSum2 += e * e
                if (e < 0.08f) lowDetailCnt++
                bgCleanSum += bgCleanMap[k]
            }
            val edgeMean = (edgeSum / n).coerceIn(0f, 1f)
            val edgeStd = sqrt(max(0f, edgeSum2 / n - edgeMean * edgeMean)).coerceIn(0f, 0.5f)
            val lowDetailFrac = (lowDetailCnt / n).coerceIn(0f, 1f)
            val bgCleanMean = (bgCleanSum / n).coerceIn(0f, 1f)
            val curZoomNorm = ((currentZoom - 1f) / 4f).coerceIn(0f, 1f)
            val reconFeats = floatArrayOf(
                meanL, stdL, meanSat, satStd,
                edgeMean, edgeStd, peakContrast, borderClipScore,
                subjPeakSpan, bgCleanMean, trueSkinFrac, archLineScore,
                colorDiversity, curEqNorm, curZoomNorm, lowDetailFrac
            )
            val (rMode, rConf) = inferRecon(reconFeats)
            if (rMode != RECON_OK && rConf >= 0.70f) {
                reconDecision = rMode
            }
        }

        if (reconDecision != RECON_OK) {
            return listOf(
                LunaFrameProposal(
                    normCx = 0.5f,
                    normCy = 0.5f,
                    cropScale = 1.0f,
                    zoomMul = if (reconDecision == RECON_STEP_TO_WIDE) 0.60f else 0.75f,
                    caption = tr("Mở rộng khung hình để lấy trọn chủ thể"),
                    isCloud = false,
                    suggestedFilterName = chosenFilterName,
                    envLabel = chosenEnvLabel,
                    rollMode = pose.rollMode,
                    targetRollDeg = pose.targetRollDeg,
                    elevMode = pose.elevMode,
                    poseHint = pose.poseHint,
                    alreadyOptimal = false,
                    needsZoomOut = true,
                    reconMode = reconDecision
                )
            )
        }

        // Kiểm tra bố cục hiện tại đã chuẩn chưa (chỉ báo ở lần quét đầu candidateOffset == 0; bấm Tái cấu trúc sẽ mở góc sáng tạo mới)
        val nearThirds = (abs(subjCx - 0.333f) < 0.09f || abs(subjCx - 0.667f) < 0.09f || abs(subjCx - 0.50f) < 0.09f) &&
            (abs(subjCy - 0.36f) < 0.12f || abs(subjCy - 0.50f) < 0.12f || abs(subjCy - 0.62f) < 0.12f)
        val rawEqRatio = pred.targetEqMm / currentEq35Mm.coerceAtLeast(12f)
        val frameLooksBalanced = nearThirds && borderClipScore < 0.22f && subjPeakSpan in 0.22f..0.48f &&
            bgClutter < 0.32f && rawEqRatio in 0.80f..1.25f && pose.rollMode == ROLL_OK
        val optThresh = if (aspectMode == ASPECT_XPAN) 0.56f else 0.62f
        if (candidateOffset == 0 && (pred.optimalProb >= optThresh || frameLooksBalanced) && borderClipScore < 0.28f) {
            return listOf(
                LunaFrameProposal(
                    normCx = 0.5f,
                    normCy = 0.5f,
                    cropScale = 1.0f,
                    zoomMul = 1.0f,
                    caption = tr("Bố cục hiện tại đã chuẩn, có thể bấm chụp ngay"),
                    isCloud = false,
                    suggestedFilterName = chosenFilterName,
                    envLabel = chosenEnvLabel,
                    rollMode = ROLL_OK,
                    targetRollDeg = 0f,
                    elevMode = ELEV_OK,
                    poseHint = "",
                    alreadyOptimal = true,
                    needsZoomOut = false
                )
            )
        }

        // Hỗ trợ cả ZOOM VÀO (tele > 1×) và ZOOM RA (góc rộng < 1× khi chủ thể bị chật hoặc cắt mép)
        // Bảo vệ chất lượng phần cứng: CHỈ zoom xa sang dải tele (60mm+) khi máy thực sự có ống kính tele vật lý (hasTele == true).
        // Máy chỉ có 1× hoặc 0.6× + 1× bị giới hạn chặt ở <= ~35mm (~1.48× trên 1×) để không zoom số mờ vỡ ảnh.
        val availMul = (maxZoom / currentZoom.coerceAtLeast(0.5f)).coerceAtLeast(1.15f)
        val noTeleEqCap = 35f
        val noTeleMaxMul = if (currentEq35Mm >= 20f) {
            min(1.48f, (noTeleEqCap / currentEq35Mm.coerceAtLeast(12f)).coerceIn(1.10f, 1.48f))
        } else {
            (noTeleEqCap / currentEq35Mm.coerceAtLeast(12f)).coerceIn(1.20f, 2.45f)
        }
        val rawMaxMul = if (hasTele) min(6.5f, availMul) else min(noTeleMaxMul, availMul)
        val maxAllowedMul = if (aspectMode == ASPECT_XPAN) {
            val xpanCap = if (hasTele && teleBaseEqMm >= 42f && pred.compStrategy == 1 && currentEq35Mm < teleBaseEqMm * 0.90f) {
                (teleBaseEqMm / currentEq35Mm.coerceAtLeast(12f)).coerceIn(1.35f, 4.4f)
            } else if (currentEq35Mm < 20f) 1.75f else 1.35f
            min(rawMaxMul, xpanCap)
        } else {
            rawMaxMul
        }
        val personTooClose = hasPerson && (faceSpanEst >= 0.36f || (borderClipScore >= 0.42f && currentEq35Mm >= 22f))
        val wantsZoomOut = pred.compStrategy == 4 || borderClipScore >= 0.48f || rawEqRatio < 0.80f || personTooClose
        // Khi chụp người/em bé ở cự ly gần-trung bình: giữ tiêu cự chân dung tự nhiên (35–60mm), tránh zoom tele 3.5×+ cắt mất đầu/dáng!
        val portraitAdjustedEq = if (hasPerson && !wantsZoomOut) {
            when {
                faceSpanEst >= 0.26f -> pred.targetEqMm.coerceIn(28f, 52f)
                faceSpanEst >= 0.18f -> pred.targetEqMm.coerceIn(34f, 62f)
                else -> pred.targetEqMm.coerceIn(42f, 85f)
            }
        } else {
            pred.targetEqMm
        }
        // Khi máy có cam tele thật & AI dự đoán tiêu cự tiến sát vùng tele (>= 74% tele gốc), kéo dứt khoát lên tiêu cự tele quang học
        val effectiveTargetEqMm = if (wantsZoomOut) {
            portraitAdjustedEq
        } else if (!hasTele) {
            min(portraitAdjustedEq, noTeleEqCap)
        } else if (teleBaseEqMm >= 42f && currentEq35Mm < teleBaseEqMm * 0.92f && !hasPerson &&
            (portraitAdjustedEq >= teleBaseEqMm * 0.74f || (pred.compStrategy == 1 && portraitAdjustedEq >= 46f))
        ) {
            max(portraitAdjustedEq, teleBaseEqMm * 1.03f)
        } else if (teleBaseEqMm >= 42f && hasPerson && faceSpanEst < 0.18f && currentEq35Mm < teleBaseEqMm * 0.92f && portraitAdjustedEq >= 52f) {
            max(portraitAdjustedEq, teleBaseEqMm * 1.02f)
        } else {
            portraitAdjustedEq
        }
        val effEqRatio = effectiveTargetEqMm / currentEq35Mm.coerceAtLeast(12f)
        val zoomOutMul = min(rawEqRatio, 0.66f).coerceIn(0.35f, 0.84f)
        val nnDesiredMul = if (wantsZoomOut) {
            zoomOutMul
        } else if (aspectMode == ASPECT_XPAN) {
            effEqRatio.coerceIn(1.04f, maxAllowedMul)
        } else {
            val minInMul = if (hasTele) 1.30f else 1.12f
            effEqRatio.coerceIn(minInMul, maxAllowedMul)
        }
        val minScale = if (aspectMode == ASPECT_XPAN) (1f / maxAllowedMul).coerceIn(0.58f, 0.78f) else (1f / maxAllowedMul).coerceIn(0.15f, 0.55f)
        val nnScale = if (wantsZoomOut) {
            if (aspectMode == ASPECT_XPAN) 0.94f else 0.92f
        } else if (aspectMode == ASPECT_XPAN) {
            (1f / nnDesiredMul).coerceIn(minScale, 0.95f)
        } else {
            (1f / nnDesiredMul).coerceIn(minScale, 0.72f)
        }
        val tightTeleScale = if (aspectMode == ASPECT_XPAN) (nnScale * 0.92f).coerceIn(minScale, 0.90f) else (nnScale * 0.78f).coerceIn(minScale, 0.52f)
        val balancedScale = if (aspectMode == ASPECT_XPAN) (nnScale * 1.06f).coerceIn(minScale, 0.96f) else (nnScale * 1.15f).coerceIn(minScale, 0.74f)
        val cornerScale = if (aspectMode == ASPECT_XPAN) (1f / max(1.12f, nnDesiredMul)).coerceIn(minScale, 0.92f) else (1f / max(1.65f, nnDesiredMul)).coerceIn(minScale, 0.60f)

        // Xây dựng lời khuyên chuyên gia thông minh (khoảng cách tiến/lùi + cao độ máy ngang tầm mắt/nâng góc + cân bằng chân trời)
        val expertParts = ArrayList<String>(2)
        if (pose.rollMode == ROLL_FIX_LEVEL) {
            val deg = abs(rollDeg).toInt().coerceAtLeast(3)
            expertParts.add(if (rollDeg > 0f) tr("Xoay phải {0}° cho thẳng", deg) else tr("Xoay trái {0}° cho thẳng", deg))
        } else if (pose.rollMode == ROLL_CREATIVE_RIGHT && !hasPerson) {
            expertParts.add(tr("Nghiêng +{0}° góc nghệ thuật", abs(pose.targetRollDeg).toInt()))
        } else if (pose.rollMode == ROLL_CREATIVE_LEFT && !hasPerson) {
            expertParts.add(tr("Nghiêng -{0}° góc nghệ thuật", abs(pose.targetRollDeg).toInt()))
        }

        val expertTip = when {
            // Ưu tiên lời khuyên chuyên gia cho người / chân dung / em bé
            hasPerson && personTooClose -> tr("Lùi ra xa 1–2 bước để lấy trọn dáng & không gian")
            hasPerson && (pitchDeg < -10f || faceCy > 0.56f) -> tr("Hạ máy ngang tầm mắt để góc chụp tự nhiên hơn")
            hasPerson && pitchDeg > 10f -> tr("Nâng góc máy lên nhẹ 10–15° cho gương mặt thanh thoát")
            hasPerson && faceSpanEst < 0.17f && !hasTele -> tr("Tiến lại gần 1–2 bước để chủ thể nổi bật hơn")
            hasPerson && bgClutter > 0.50f -> tr("Nâng nhẹ góc máy hoặc đổi hướng né hậu cảnh rối")
            hasPerson -> tr("Giữ ngang tầm mắt, chừa khoảng thở trên đầu")
            // Lời khuyên chuyên gia cho phong cảnh / kiến trúc / đời thường
            wantsZoomOut -> tr("Lùi ra xa 1–2 bước để mở rộng bố cục")
            !hasTele && subjPeakSpan < 0.16f && pred.targetEqMm > 48f -> tr("Tiến lại gần 2–3 bước để chủ thể rõ nét hơn")
            archLineScore > 0.36f && pitchDeg < 6f -> tr("Hạ thấp máy, hướng lên nhẹ để kiến trúc vươn cao")
            pose.elevMode == ELEV_RAISE -> tr("Nâng góc máy lên nhẹ để mở rộng góc nhìn")
            pose.elevMode == ELEV_LOWER -> tr("Hạ thấp máy, hướng lên nhẹ")
            pose.elevMode == ELEV_EYE_LEVEL -> tr("Giữ máy ngang tầm mắt")
            else -> ""
        }
        if (expertTip.isNotEmpty()) expertParts.add(expertTip)
        val finalPoseHint = expertParts.joinToString(" · ")

        val leftClean = boxMean(bgInt, 0, 0, w / 2, h)
        val rightClean = boxMean(bgInt, w / 2, 0, w, h)
        val thirdShiftX = if (leftClean >= rightClean) -nnScale * 0.14f else nnScale * 0.14f
        val negShiftX = if (leftClean >= rightClean) -balancedScale * 0.22f else balancedScale * 0.22f
        val diagShiftX = if (subjCx >= 0.5f) -nnScale * 0.10f else nnScale * 0.10f
        val diagShiftY = if (subjCy >= 0.5f) -nnScale * 0.08f else nnScale * 0.08f

        data class CandDef(
            val cx: Float,
            val cy: Float,
            val scale: Float,
            val stratIdx: Int,
            val caption: String,
            val explicitZoomMul: Float? = null,
            val isZoomOut: Boolean = false
        )

        val defs = mutableListOf(
            // 0: Quy tắc 1/3 có khoảng thở (với chân dung ưu tiên giữ mắt ở đường 1/3 trên & chừa khoảng thở trên đầu)
            CandDef(
                (subjCx + thirdShiftX * if (hasPerson) 0.65f else 1f).coerceIn(nnScale * 0.5f, 1f - nnScale * 0.5f),
                (if (hasPerson) (faceCy + nnScale * 0.11f) else (subjCy - nnScale * 0.04f)).coerceIn(nnScale * 0.5f, 1f - nnScale * 0.5f),
                nnScale,
                0,
                if (hasPerson) tr("Chân dung đặt điểm 1/3, chừa khoảng thở trên đầu") else tr("Chủ thể đặt điểm 1/3, hậu cảnh thoáng sạch")
            ),
            // 1: Tele cận tách nền (kéo sát tòa nhà / chân dung / chủ thể xa)
            CandDef(
                subjCx.coerceIn(tightTeleScale * 0.5f, 1f - tightTeleScale * 0.5f),
                (if (hasPerson) (faceCy + tightTeleScale * 0.10f) else subjCy).coerceIn(tightTeleScale * 0.5f, 1f - tightTeleScale * 0.5f),
                tightTeleScale,
                1,
                if (hasPerson) tr("Xóa phông nhẹ bằng tele, tách chủ thể khỏi nền rối") else tr("Kéo gần chủ thể bằng tele, loại bỏ chi tiết thừa")
            ),
            // 2: Tiền cảnh tạo chiều sâu
            CandDef(
                subjCx.coerceIn(balancedScale * 0.5f, 1f - balancedScale * 0.5f),
                (if (hasPerson) (faceCy + balancedScale * 0.12f) else (subjCy + balancedScale * 0.09f)).coerceIn(balancedScale * 0.5f, 1f - balancedScale * 0.5f),
                balancedScale,
                2,
                if (hasPerson) tr("Lồng tiền cảnh mờ nhẹ, tạo chiều sâu chân dung") else tr("Tiền cảnh tạo chiều sâu, chủ thể nổi bật")
            ),
            // 3: Cân đối kiến trúc / trung tâm
            CandDef(
                subjCx.coerceIn(nnScale * 0.5f, 1f - nnScale * 0.5f),
                (if (hasPerson) (faceCy + nnScale * 0.10f) else subjCy).coerceIn(nnScale * 0.5f, 1f - nnScale * 0.5f),
                nnScale,
                3,
                if (hasPerson) tr("Chân dung cân đối giữa khung, tập trung biểu cảm") else tr("Tách chủ thể khỏi hậu cảnh, bố cục cân đối")
            ),
            // 5: Bắt trọn chủ thể nổi bật ở góc / rìa khung hình
            CandDef(
                subjCx.coerceIn(cornerScale * 0.5f, 1f - cornerScale * 0.5f),
                (if (hasPerson) (faceCy + cornerScale * 0.10f) else subjCy).coerceIn(cornerScale * 0.5f, 1f - cornerScale * 0.5f),
                cornerScale,
                5,
                if (hasPerson) tr("Bắt trọn khoảnh khắc tự nhiên ở góc khung hình") else tr("Bắt trọn điểm nhấn nổi bật ở góc khung hình")
            ),
            // 6: Tối giản khoảng trống (Negative Space)
            CandDef(
                (subjCx + negShiftX * if (hasPerson) 0.7f else 1f).coerceIn(balancedScale * 0.5f, 1f - balancedScale * 0.5f),
                (if (hasPerson) (faceCy + balancedScale * 0.10f) else (subjCy + balancedScale * 0.05f)).coerceIn(balancedScale * 0.5f, 1f - balancedScale * 0.5f),
                balancedScale,
                6,
                if (hasPerson) tr("Chừa khoảng thở hướng nhìn, làm nổi bật chủ thể") else tr("Khoảng trống tối giản, làm nổi bật chủ thể")
            ),
            // 7: Góc chéo năng động (Leading Lines)
            CandDef(
                (subjCx + diagShiftX).coerceIn(nnScale * 0.5f, 1f - nnScale * 0.5f),
                (if (hasPerson) (faceCy + nnScale * 0.10f) else (subjCy + diagShiftY)).coerceIn(nnScale * 0.5f, 1f - nnScale * 0.5f),
                nnScale,
                7,
                if (hasPerson) tr("Tận dụng đường dẫn hướng ánh nhìn về chủ thể") else tr("Góc chéo năng động, dẫn mắt theo đường nét")
            )
        )

        // 4: Chủ động mở rộng khung hình (Zoom-Out) khi chủ thể bị chật hoặc cắt mép
        if (wantsZoomOut || borderClipScore >= 0.30f) {
            defs.add(
                CandDef(
                    subjCx.coerceIn(0.32f, 0.68f),
                    subjCy.coerceIn(0.32f, 0.68f),
                    0.94f,
                    4,
                    if (hasPerson) tr("Lùi ra xa hoặc mở rộng khung, tránh cắt đầu & tay chân") else tr("Mở rộng khung hình để lấy trọn chủ thể"),
                    explicitZoomMul = zoomOutMul,
                    isZoomOut = true
                )
            )
        }

        data class Scored(val score: Float, val prop: LunaFrameProposal)
        val scored = ArrayList<Scored>(defs.size)
        for (d in defs) {
            val cw = (w * d.scale).toInt().coerceIn(14, w)
            val ch = (h * d.scale).toInt().coerceIn(14, h)
            val x0 = ((d.cx * w) - cw * 0.5f).toInt().coerceIn(0, w - cw)
            val y0 = ((d.cy * h) - ch * 0.5f).toInt().coerceIn(0, h - ch)

            val subjRecall = (boxSum(subjInt, x0, y0, x0 + cw, y0 + ch) / totalSubjEnergy).coerceIn(0f, 1f)
            val subjDensity = boxMean(subjInt, x0, y0, x0 + cw, y0 + ch)
            val bgClean = boxMean(bgInt, x0, y0, x0 + cw, y0 + ch)
            val fgDepth = boxMean(fgInt, x0, y0 + (ch * 0.65f).toInt(), x0 + cw, y0 + ch)
            val nnBonus = if (d.stratIdx == pred.compStrategy) 0.56f else 0f
            val cornerBonus = if (d.stratIdx == 5 && cornerSalience > 0.52f) 0.32f else 0f
            val zoomOutBonus = if (d.isZoomOut && wantsZoomOut) 0.55f else 0f

            val score = nnBonus + cornerBonus + zoomOutBonus + subjRecall * 0.34f + subjDensity * 0.36f + bgClean * 0.16f + fgDepth * 0.12f
            val finalCx = (x0 + cw * 0.5f) / w
            val finalCy = (y0 + ch * 0.5f) / h
            val minZoomFloor = if (aspectMode == ASPECT_XPAN) 1.0f else if (hasTele) 1.25f else 1.08f
            val zoomMul = d.explicitZoomMul ?: (1f / d.scale).coerceIn(minZoomFloor, maxAllowedMul)
            scored.add(
                Scored(
                    score,
                    LunaFrameProposal(
                        normCx = finalCx,
                        normCy = finalCy,
                        cropScale = d.scale,
                        zoomMul = zoomMul,
                        caption = d.caption,
                        isCloud = false,
                        suggestedFilterName = chosenFilterName,
                        envLabel = chosenEnvLabel,
                        rollMode = pose.rollMode,
                        targetRollDeg = pose.targetRollDeg,
                        elevMode = pose.elevMode,
                        poseHint = finalPoseHint,
                        alreadyOptimal = false,
                        needsZoomOut = d.isZoomOut
                    )
                )
            )
        }

        scored.sortByDescending { it.score }
        val ordered = scored.map { it.prop }
        if (ordered.isEmpty()) return emptyList()
        val shift = ((candidateOffset % ordered.size) + ordered.size) % ordered.size
        return ordered.drop(shift) + ordered.take(shift)
    }
}
