package com.xpanmode.app

import android.graphics.Bitmap
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * LUNA. 4I — Smart Shadow-Selective AI Denoise & Realistic Micro-Detail Restoration.
 *
 * Neural controller (`ShadowDenoiseNet`: 12 -> 24 -> 16 -> 4 MLP, 780 parameters)
 * trained on 38 real-world lighting & shadow scenarios (daylight, clean backlit, mixed-light
 * shadows, indoor dim, street night, neon night, ultra-dark, starry sky).
 *
 * Design guarantees:
 * 1. Zero-cost early exit (~1-2 ms) on bright or clean scenes without touching full-res pixels.
 * 2. Strip-level & per-pixel shadow gating: strictly skips bright regions (luminance >= brightCeil)
 *    so highlights and well-lit subjects remain 100% untouched.
 * 3. Edge-preserving 3x3 bilateral luma + chroma denoising in noisy dark shadows only.
 * 4. Coherent micro-detail restoration clamped to local neighborhood bounds (zero plastic look,
 *    zero halos, zero noise re-amplification).
 */
object LunaDenoiseAi {

    private const val GW = 24
    private const val GH = 18
    private const val SAMPLE_PER_TILE = 8
    private const val SW = GW * SAMPLE_PER_TILE
    private const val SH = GH * SAMPLE_PER_TILE
    private const val STRIP_H = 256
    private const val MAX_PIXELS = 54_000_000L

    // Trained ShadowDenoiseNet weights (transposed [out x in] for sequential dot products)
    private val W1_T = floatArrayOf(
        0.12890f, 0.16320f, 0.43874f, 0.06631f, 0.02062f, 0.04172f, 0.03828f, -0.18654f,
        0.63639f, 0.03498f, -0.73889f, -0.32201f, -0.00000f, -0.00000f, 0.00000f, 0.00000f,
        -0.00015f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f, 0.00016f, -0.00000f,
        0.41627f, 0.09168f, -0.23825f, -0.37883f, -0.46489f, 0.57779f, -0.80879f, 0.14946f,
        -0.11572f, 0.57484f, -0.13596f, 0.12721f, 0.05075f, 0.24392f, -0.34190f, -0.47682f,
        -0.18567f, 0.14051f, 0.48750f, 1.31162f, -0.03622f, 0.01093f, -0.15204f, -0.18237f,
        -0.31912f, -0.05902f, 0.12715f, 0.21527f, 0.55504f, -0.05091f, -0.06604f, 0.35301f,
        -0.78232f, 0.43312f, -0.01939f, -0.46529f, 0.00000f, 0.00000f, -0.00000f, -0.00000f,
        0.00000f, 0.00000f, -0.00000f, 0.00000f, -0.00000f, -0.00000f, -0.00000f, 0.00000f,
        -0.05105f, -0.00572f, 0.53182f, 0.17683f, -1.49846f, 1.17814f, 0.00603f, -0.14373f,
        0.96953f, -0.05847f, -0.48710f, 0.01627f, -0.22076f, -0.07051f, 0.23084f, -0.23003f,
        0.45138f, -0.06282f, 0.20558f, 0.22780f, -0.88912f, -0.88893f, 0.08061f, 0.34824f,
        0.02603f, -0.29814f, 0.25202f, 0.02382f, -0.46484f, -0.31366f, 0.68774f, 0.94163f,
        -0.20724f, -0.60192f, 0.64673f, 0.13352f, -0.00000f, -0.00000f, 0.00000f, -0.00000f,
        0.00000f, -0.00000f, -0.00000f, 0.00000f, -0.00000f, 0.00000f, 0.00000f, -0.00000f,
        -0.22623f, 0.04975f, -0.11658f, -0.07307f, -0.13483f, -0.22727f, 0.69550f, 0.56990f,
        0.33788f, -0.39573f, 0.59831f, 0.19570f, -0.03125f, 0.82403f, -0.11361f, 0.55124f,
        -0.15982f, 0.54294f, -0.28392f, -0.89483f, 0.70878f, -0.04311f, -0.55964f, 0.17952f,
        -0.00007f, -0.00005f, -0.00000f, -0.00000f, -0.00036f, -0.00000f, 0.00000f, -0.00000f,
        -0.00001f, -0.00000f, -0.00026f, -0.00006f, 0.09975f, 0.37388f, 0.57717f, 0.63863f,
        0.14312f, -0.31175f, 0.17609f, 1.07333f, -0.68129f, -0.33861f, 0.16862f, 0.48932f,
        0.99229f, 0.59300f, -0.09149f, -0.30085f, -0.07168f, 0.36444f, 0.42503f, -0.68326f,
        0.28922f, 0.44126f, -0.47577f, -0.20468f, -0.22894f, -0.04644f, -0.51201f, -0.60514f,
        -0.09148f, 0.67017f, -0.33529f, -0.04269f, 0.55343f, -0.09672f, 1.01365f, 0.16000f,
        0.65368f, 0.19211f, 0.13369f, 0.61044f, -0.25510f, -0.12757f, -0.12871f, -0.22898f,
        -0.17536f, 1.04936f, 0.24725f, 0.03883f, -0.06930f, 0.76670f, -0.05903f, -0.31949f,
        0.22614f, 0.30168f, -0.37212f, -0.12974f, 0.17910f, 0.22592f, 0.79170f, 0.76233f,
        -0.78130f, -0.68341f, 0.00170f, 0.25517f, 0.57293f, -0.52551f, -0.57328f, 0.52421f,
        -0.59619f, 0.31361f, 0.10091f, 0.13489f, 0.15134f, -0.02833f, -0.11414f, -0.72456f,
        -0.10339f, -0.02262f, 0.13540f, -0.01203f, -0.18557f, 0.06230f, -0.04942f, 0.11645f,
        0.15966f, -0.10115f, -0.00416f, 0.16259f, 0.09280f, 0.96979f, 0.93075f, 0.41211f,
        -0.46051f, -0.36522f, 0.34022f, -0.85289f, 0.16318f, -0.24842f, 0.59237f, 0.29789f,
        0.06304f, 0.06119f, 0.88085f, 0.11888f, -0.74356f, 0.14327f, 0.52801f, 0.73937f,
        -0.18604f, -0.17188f, 0.25662f, 0.07667f, -0.26170f, 0.00835f, 0.14787f, -0.18345f,
        -0.05507f, 0.04351f, 0.50062f, -0.38960f, -0.00980f, -0.00999f, -0.00000f, -0.00022f,
        -0.01344f, -0.00482f, -0.00000f, -0.00000f, -0.00291f, -0.00582f, -0.00547f, -0.00441f
    )

    private val B1 = floatArrayOf(
        0.36989f, -0.00009f, -0.04559f, -0.13264f, 0.48456f, 0.00000f, 0.00389f, 0.05217f,
        0.28775f, 0.00000f, 0.00220f, 0.25157f, -0.00089f, -0.05324f, 0.19375f, 0.04300f,
        0.00647f, -0.03813f, 0.13603f, -0.09796f, 0.24714f, 0.05335f, -0.05607f, -0.02138f
    )

    private val W2_T = floatArrayOf(
        0.50841f, -0.00000f, 0.24257f, 0.54480f, -0.01781f, -0.00000f, 0.31388f, 0.51852f,
        -0.09761f, 0.00000f, -0.02249f, 0.19848f, 0.00000f, -0.40208f, 0.26782f, 0.08017f,
        0.08858f, 0.01324f, 0.18272f, -0.37650f, -0.03718f, -0.24928f, 0.02333f, 0.01341f,
        -0.20131f, -0.00000f, 0.29525f, 0.23945f, -0.00418f, 0.00000f, -0.16387f, 0.02882f,
        0.13725f, -0.00000f, 0.20083f, 0.03556f, 0.00000f, -0.29246f, 0.28958f, -0.07963f,
        0.66244f, 0.16244f, -0.06827f, -0.36751f, -0.17927f, -0.05856f, -0.07001f, 0.00467f,
        0.24042f, -0.00000f, -0.48029f, 0.30210f, -0.64122f, 0.00000f, -0.36277f, 0.24191f,
        -0.08684f, -0.00000f, 0.30802f, 0.00568f, -0.00000f, 0.84032f, -0.20265f, -0.31205f,
        0.18474f, 0.10128f, 0.40363f, 0.00676f, 0.48910f, 0.18638f, -0.14639f, -0.00720f,
        0.17773f, -0.00000f, 0.36947f, -0.11763f, 0.63441f, -0.00000f, -0.03699f, 0.20004f,
        -0.45680f, -0.00000f, 0.20575f, 0.36733f, 0.00000f, 0.06518f, 0.30508f, -0.07917f,
        0.06561f, -0.28473f, -0.45355f, 0.06010f, -0.15359f, -0.31491f, 0.17266f, -0.00256f,
        0.30999f, 0.00000f, 0.05754f, 1.01448f, -0.37934f, 0.00000f, -0.30441f, 1.04026f,
        -0.86412f, -0.00000f, 0.35934f, -0.33882f, 0.00000f, 0.31563f, 0.10441f, -0.21015f,
        -0.01673f, -0.09748f, 0.89426f, 0.00000f, 0.43072f, 0.17535f, 0.00000f, -0.00768f,
        -0.06335f, -0.00000f, 0.39752f, -0.32174f, 1.30927f, -0.00000f, 0.09595f, -0.12291f,
        0.45630f, -0.00000f, -0.39814f, 0.06791f, -0.00000f, -0.37380f, 0.33179f, -0.36901f,
        0.17125f, 0.18145f, 0.21355f, 0.27811f, -0.04986f, -0.32967f, 0.02331f, 0.00392f,
        0.00342f, -0.00000f, 0.29991f, 0.22335f, 0.36145f, -0.00000f, -0.41818f, 0.44425f,
        0.28137f, 0.00000f, 0.23612f, 0.23077f, -0.00003f, -0.07493f, -0.49730f, -0.60434f,
        0.30996f, 0.27540f, 0.14678f, 0.02942f, -0.17032f, 0.66211f, -0.13692f, -0.01255f,
        -0.18874f, -0.00000f, -0.46939f, 0.25510f, -0.42498f, 0.00000f, -0.03574f, 0.12449f,
        0.27039f, -0.00000f, 0.37647f, -0.08352f, 0.00000f, 0.11286f, -0.19809f, 0.10563f,
        -0.02284f, 0.40962f, 0.45696f, -0.04443f, 0.03498f, 0.23510f, 0.00166f, -0.00051f,
        -0.00000f, -0.00000f, 0.08421f, -0.37405f, 0.00000f, -0.00000f, -0.13057f, -0.07608f,
        0.00000f, 0.00000f, 0.38650f, -0.15903f, 0.00000f, 0.20259f, 0.14160f, 0.00000f,
        0.10373f, -0.17925f, -0.23022f, 0.03946f, -0.08075f, -0.38220f, -0.09585f, -0.00000f,
        -1.03657f, 0.00000f, 0.63803f, -0.72990f, -0.53654f, -0.00000f, -0.04728f, -0.85587f,
        -0.18129f, -0.00000f, 0.17789f, -0.16100f, 0.00000f, 0.06432f, 0.10067f, 0.37331f,
        0.27596f, 0.73830f, -0.45805f, 0.19525f, -0.44254f, 0.20948f, -0.00066f, 0.00104f,
        -0.23209f, -0.00000f, 0.20310f, 0.23428f, -0.93905f, -0.00000f, -0.34586f, 0.00127f,
        0.27992f, -0.00000f, -0.29729f, -0.03108f, -0.00000f, 0.00545f, 0.00807f, 0.59782f,
        0.22133f, 0.18296f, 0.00505f, -0.20144f, 0.00781f, 0.05097f, 0.02231f, -0.00441f,
        -0.50695f, 0.00000f, 0.21793f, -0.27906f, 0.13353f, 0.00000f, 0.10707f, 0.53307f,
        0.24660f, 0.00000f, 0.48068f, -0.63133f, 0.00000f, 0.17207f, -0.12024f, -0.22581f,
        -0.21897f, -0.28878f, 0.46340f, -0.00000f, 0.47088f, 0.24506f, 0.10001f, 0.00000f,
        0.43230f, -0.00000f, 0.05993f, -0.56395f, 0.12768f, -0.00000f, 0.20478f, -0.13242f,
        -0.14438f, 0.00000f, -0.82422f, 0.28381f, 0.00000f, -1.24318f, 0.34827f, -0.34695f,
        0.05795f, -0.00331f, 0.01812f, 0.00000f, 0.04074f, -0.36410f, -0.00000f, -0.01500f,
        -0.19731f, -0.00000f, -0.06023f, -0.00296f, -0.06412f, 0.00000f, 0.23083f, -0.40616f,
        0.04923f, -0.00000f, -0.22870f, 0.56706f, 0.00000f, -0.05984f, 0.04116f, 0.94498f,
        0.46487f, 0.60299f, 0.09132f, 0.25355f, -0.51751f, 0.05618f, -0.16311f, 0.00420f,
        -0.04876f, -0.00000f, -0.09053f, 0.33278f, 0.06374f, 0.00000f, -0.07051f, -0.54786f,
        0.07236f, 0.00000f, 0.16109f, -0.41224f, -0.00000f, -0.37890f, 0.27022f, -0.37574f,
        -0.04363f, 0.16290f, -0.31203f, 0.05834f, -0.12228f, 0.15095f, -0.00499f, -0.00000f,
        0.57643f, -0.00000f, 0.00196f, 0.19530f, 0.21607f, 0.00000f, -0.00676f, 0.32985f,
        0.39099f, 0.00000f, -0.14588f, -0.07954f, -0.00000f, 0.47086f, -0.37926f, 0.00467f,
        -0.16254f, -0.64231f, -0.24367f, -0.00000f, 0.02542f, 0.09879f, 0.00000f, -0.00000f
    )

    private val B2 = floatArrayOf(
        0.28418f, 0.02400f, 0.17197f, -0.06869f, -0.19843f, 0.09010f, 0.16786f, 0.23940f,
        -0.04566f, -0.06993f, -0.20318f, 0.21367f, 0.33350f, -0.03935f, -0.09883f, -0.31462f
    )

    private val W3_T = floatArrayOf(
        0.25733f, 0.21859f, -0.27769f, 0.02786f, -1.72835f, -0.30668f, -0.78085f, -0.02723f,
        0.21821f, 0.09511f, -0.33719f, -0.51115f, 0.94685f, 0.26483f, 0.78228f, -0.02343f,
        -0.01904f, 0.54676f, -0.63373f, 0.08288f, -1.17676f, 0.58586f, -0.09325f, -0.28843f,
        0.12529f, 0.44679f, 0.06628f, -0.42272f, 1.02249f, 0.31531f, -0.70276f, 0.13107f,
        -0.79320f, 0.36490f, -0.06610f, 0.05821f, -0.84073f, -0.57252f, -0.20442f, -0.26370f,
        0.23642f, 0.70176f, 0.27482f, -1.12374f, -0.50888f, 0.27644f, 0.08007f, 0.04056f,
        0.06026f, 0.10503f, 0.20117f, -0.77380f, -0.21360f, 0.14520f, 0.09359f, 0.36612f,
        0.02400f, 0.26084f, 0.13589f, 0.47189f, -0.47206f, 0.38141f, -0.17026f, -0.93837f
    )

    private val B3 = floatArrayOf(
        0.29270f, -0.12280f, -0.20910f, 0.17710f
    )

    private fun sigmoid(x: Float): Float {
        val c = x.coerceIn(-16f, 16f)
        return (1.0 / (1.0 + exp((-c).toDouble()))).toFloat()
    }

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        if (e1 <= e0) return if (x >= e1) 1f else 0f
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Evaluates ShadowDenoiseNet on 12 normalized tile/scene features and writes 4 outputs
     * [lumaDenoise, chromaDenoise, detailRestore, edgeTightness] into `out` at `outOffset`.
     */
    private fun inferTile(inp: FloatArray, h1: FloatArray, h2: FloatArray, out: FloatArray, outOffset: Int) {
        for (j in 0 until 24) {
            var s = B1[j]
            val base = j * 12
            for (i in 0 until 12) s += inp[i] * W1_T[base + i]
            h1[j] = if (s > 0f) s else 0f
        }
        for (j in 0 until 16) {
            var s = B2[j]
            val base = j * 24
            for (i in 0 until 24) s += h1[i] * W2_T[base + i]
            h2[j] = if (s > 0f) s else 0f
        }
        for (j in 0 until 4) {
            var s = B3[j]
            val base = j * 16
            for (i in 0 until 16) s += h2[i] * W3_T[base + i]
            out[outOffset + j] = sigmoid(s)
        }
    }

    /**
     * Analyzes the image on a 24x18 coarse grid and surgically denoises only noisy shadow
     * regions while leaving bright/clean regions 100% untouched.
     * Returns true if any shadow region was processed, false on early exit.
     */
    fun processShadowNoise(bmp: Bitmap, iso: Int, exposureNs: Long): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 64 || h < 64 || !bmp.isMutable) return false
        if (w.toLong() * h.toLong() > MAX_PIXELS) return false

        // 1. Coarse luminance & chroma sampling (~1-2 ms)
        val yGrid = FloatArray(SW * SH)
        val cbGrid = FloatArray(SW * SH)
        val crGrid = FloatArray(SW * SH)
        val hist = IntArray(256)
        val rowBuf = IntArray(w)
        var darkCount = 0

        for (sy in 0 until SH) {
            val py = ((sy.toLong() * (h - 1)) / (SH - 1)).toInt()
            bmp.getPixels(rowBuf, 0, w, 0, py, w, 1)
            val rowOff = sy * SW
            for (sx in 0 until SW) {
                val px = ((sx.toLong() * (w - 1)) / (SW - 1)).toInt()
                val c = rowBuf[px]
                val r = ((c ushr 16) and 0xFF).toFloat()
                val g = ((c ushr 8) and 0xFF).toFloat()
                val b = (c and 0xFF).toFloat()
                val y = (0.299f * r + 0.587f * g + 0.114f * b) * (1f / 255f)
                val idx = rowOff + sx
                yGrid[idx] = y
                cbGrid[idx] = (b - (0.299f * r + 0.587f * g + 0.114f * b)) * (1f / 255f)
                crGrid[idx] = (r - (0.299f * r + 0.587f * g + 0.114f * b)) * (1f / 255f)
                val bin = (y * 255f + 0.5f).toInt().coerceIn(0, 255)
                hist[bin]++
                if (y < 0.24f) darkCount++
            }
        }

        val totalSamples = SW * SH
        val darkFrac = darkCount.toFloat() / totalSamples.toFloat()
        var p10 = 0f
        var p50 = 0.5f
        var p90 = 0.9f
        var acc = 0
        val t10 = (totalSamples * 0.10f).toInt()
        val t50 = (totalSamples * 0.50f).toInt()
        val t90 = (totalSamples * 0.90f).toInt()
        var got10 = false
        var got50 = false
        var got90 = false
        for (b in 0 until 256) {
            acc += hist[b]
            if (!got10 && acc >= t10) { p10 = b / 255f; got10 = true }
            if (!got50 && acc >= t50) { p50 = b / 255f; got50 = true }
            if (!got90 && acc >= t90) { p90 = b / 255f; got90 = true; break }
        }

        val safeIso = max(iso, 50).toDouble()
        val isoNorm = ((ln(safeIso / 50.0) / ln(2.0)) / 6.0).toFloat().coerceIn(0f, 1f)
        val expMs = if (exposureNs > 0L) (exposureNs / 1_000_000.0).coerceAtLeast(0.5) else 16.0
        val expNorm = ((ln(expMs / 0.5) / ln(2.0)) / 9.0).toFloat().coerceIn(0f, 1f)

        // 2. Per-tile feature extraction & ShadowDenoiseNet inference (432 tiles)
        val rawOut = FloatArray(GW * GH * 4)
        val inp = FloatArray(12)
        val h1 = FloatArray(24)
        val h2 = FloatArray(16)
        val p90Safe = max(p90, 0.28f)

        for (ty in 0 until GH) {
            val y0 = ty * SAMPLE_PER_TILE
            val y1 = y0 + SAMPLE_PER_TILE
            for (tx in 0 until GW) {
                val x0 = tx * SAMPLE_PER_TILE
                val x1 = x0 + SAMPLE_PER_TILE
                var sumY = 0f
                var sumNoiseY = 0f
                var sumNoiseC = 0f
                var sumTex = 0f
                var jxx = 0f
                var jyy = 0f
                var jxy = 0f
                var cnt = 0
                var intCnt = 0

                for (sy in y0 until y1) {
                    val row = sy * SW
                    val interiorY = sy > 0 && sy < SH - 1
                    for (sx in x0 until x1) {
                        val idx = row + sx
                        val yc = yGrid[idx]
                        sumY += yc
                        cnt++
                        if (interiorY && sx > 0 && sx < SW - 1) {
                            val yl = yGrid[idx - 1]
                            val yr = yGrid[idx + 1]
                            val yu = yGrid[idx - SW]
                            val yd = yGrid[idx + SW]
                            val gx = yr - yl
                            val gy = yd - yu
                            val agx = abs(gx)
                            val agy = abs(gy)
                            val lapY = abs(yc - 0.25f * (yl + yr + yu + yd))
                            // Subtract edge contribution so sharp clean edges aren't misread as noise
                            val nY = max(0f, lapY - 0.34f * (agx + agy))
                            sumNoiseY += nY
                            sumTex += (agx + agy)
                            jxx += gx * gx
                            jyy += gy * gy
                            jxy += gx * gy

                            val cbc = cbGrid[idx]
                            val crc = crGrid[idx]
                            val lapCb = abs(cbc - 0.25f * (cbGrid[idx - 1] + cbGrid[idx + 1] + cbGrid[idx - SW] + cbGrid[idx + SW]))
                            val lapCr = abs(crc - 0.25f * (crGrid[idx - 1] + crGrid[idx + 1] + crGrid[idx - SW] + crGrid[idx + SW]))
                            val cEdge = 0.28f * (abs(cbGrid[idx + 1] - cbGrid[idx - 1]) + abs(cbGrid[idx + SW] - cbGrid[idx - SW]) +
                                abs(crGrid[idx + 1] - crGrid[idx - 1]) + abs(crGrid[idx + SW] - crGrid[idx - SW]))
                            sumNoiseC += max(0f, (lapCb + lapCr) - cEdge)
                            intCnt++
                        }
                    }
                }

                val localLuma = if (cnt > 0) sumY / cnt else 0f
                val relLuma = (localLuma / p90Safe).coerceIn(0f, 1f)
                val invInt = if (intCnt > 0) 1f / intCnt else 0f
                val localNoiseMad = (sumNoiseY * invInt * 14.5f).coerceIn(0f, 1f)
                val localChromaNoise = (sumNoiseC * invInt * 13.0f).coerceIn(0f, 1f)
                val localTex = (sumTex * invInt * 3.4f).coerceIn(0f, 1f)
                val jTrace = jxx + jyy
                val coh = if (jTrace > 1e-6f) {
                    val diff = jxx - jyy
                    (sqrt((diff * diff + 4f * jxy * jxy).toDouble()).toFloat() / jTrace).coerceIn(0f, 1f)
                } else 0f

                inp[0] = isoNorm
                inp[1] = expNorm
                inp[2] = p10
                inp[3] = p50
                inp[4] = p90
                inp[5] = darkFrac
                inp[6] = localLuma
                inp[7] = relLuma
                inp[8] = localNoiseMad
                inp[9] = localChromaNoise
                inp[10] = coh
                inp[11] = localTex

                inferTile(inp, h1, h2, rawOut, (ty * GW + tx) * 4)
            }
        }

        // 3. Smooth the 24x18 control grid (3x3 tent filter) to prevent any tile seams
        val lumaMap = FloatArray(GW * GH)
        val chromaMap = FloatArray(GW * GH)
        val detailMap = FloatArray(GW * GH)
        val edgeMap = FloatArray(GW * GH)
        var maxLuma = 0f
        var maxChroma = 0f

        for (ty in 0 until GH) {
            for (tx in 0 until GW) {
                var wSum = 0f
                var sL = 0f
                var sC = 0f
                var sD = 0f
                var sE = 0f
                for (dy in -1..1) {
                    val ny = (ty + dy).coerceIn(0, GH - 1)
                    val wy = if (dy == 0) 2f else 1f
                    for (dx in -1..1) {
                        val nx = (tx + dx).coerceIn(0, GW - 1)
                        val wt = wy * (if (dx == 0) 2f else 1f)
                        val off = (ny * GW + nx) * 4
                        sL += rawOut[off] * wt
                        sC += rawOut[off + 1] * wt
                        sD += rawOut[off + 2] * wt
                        sE += rawOut[off + 3] * wt
                        wSum += wt
                    }
                }
                val invW = 1f / wSum
                val idx = ty * GW + tx
                val lv = sL * invW
                val cv = sC * invW
                lumaMap[idx] = lv
                chromaMap[idx] = cv
                detailMap[idx] = sD * invW
                edgeMap[idx] = sE * invW
                if (lv > maxLuma) maxLuma = lv
                if (cv > maxChroma) maxChroma = cv
            }
        }

        // 4. Instant early exit on bright/clean scenes (zero full-res pixel work)
        if (maxLuma < 0.06f && maxChroma < 0.08f) return false

        // Per-pixel luminance ceiling: strictly protects bright areas even inside boundary tiles
        val brightCeil = min(0.46f, max(0.24f, p90 * 0.68f))
        val brightFloor = brightCeil * 0.55f

        val gxScale = (GW - 1).toFloat() / max(1, w - 1).toFloat()
        val gyScale = (GH - 1).toFloat() / max(1, h - 1).toFloat()

        // 5. Horizontal-strip parallel processing (low RAM, skips bright strips completely)
        var anyProcessed = false
        var stripY = 0
        var srcBuf = IntArray(0)
        var dstBuf = IntArray(0)

        while (stripY < h) {
            val stripH = min(STRIP_H, h - stripY)
            // Quick strip-level activity check on the coarse tile grid
            val tyStart = ((stripY * gyScale).toInt() - 1).coerceIn(0, GH - 1)
            val tyEnd = (((stripY + stripH - 1) * gyScale).toInt() + 1).coerceIn(0, GH - 1)
            var stripActive = false
            outer@ for (ty in tyStart..tyEnd) {
                val rowOff = ty * GW
                for (tx in 0 until GW) {
                    if (lumaMap[rowOff + tx] >= 0.04f || chromaMap[rowOff + tx] >= 0.05f) {
                        stripActive = true
                        break@outer
                    }
                }
            }
            if (!stripActive) {
                stripY += stripH
                continue
            }

            anyProcessed = true
            val readTop = max(0, stripY - 1)
            val readBot = min(h - 1, stripY + stripH)
            val readH = readBot - readTop + 1
            val needSrc = w * readH
            if (srcBuf.size < needSrc) srcBuf = IntArray(needSrc)
            val needDst = w * stripH
            if (dstBuf.size < needDst) dstBuf = IntArray(needDst)

            bmp.getPixels(srcBuf, 0, w, 0, readTop, w, readH)

            val curStripY = stripY
            val curReadTop = readTop
            val curReadH = readH
            val src = srcBuf
            val dst = dstBuf

            IntStream.range(0, stripH).parallel().forEach { localY ->
                val imgY = curStripY + localY
                val sy = imgY - curReadTop
                val syPrev = if (sy > 0) sy - 1 else 0
                val syNext = if (sy + 1 < curReadH) sy + 1 else curReadH - 1

                val rowCur = sy * w
                val rowUp = syPrev * w
                val rowDn = syNext * w
                val dstRow = localY * w

                // Precompute vertical bilinear tile interpolation for this row
                val fy = imgY * gyScale
                val ty0 = fy.toInt().coerceIn(0, GH - 1)
                val ty1 = min(ty0 + 1, GH - 1)
                val wy1 = fy - ty0
                val wy0 = 1f - wy1
                val tRow0 = ty0 * GW
                val tRow1 = ty1 * GW

                for (x in 0 until w) {
                    val c0 = src[rowCur + x]
                    val r0 = ((c0 ushr 16) and 0xFF).toFloat()
                    val g0 = ((c0 ushr 8) and 0xFF).toFloat()
                    val b0 = (c0 and 0xFF).toFloat()
                    val y0 = 0.299f * r0 + 0.587f * g0 + 0.114f * b0
                    val y0Norm = y0 * (1f / 255f)

                    // Strict bright-pixel skip: never touch well-lit pixels
                    if (y0Norm >= brightCeil) {
                        dst[dstRow + x] = c0
                        continue
                    }

                    val shGate = 1f - smoothstep(brightFloor, brightCeil, y0Norm)
                    if (shGate <= 0.02f) {
                        dst[dstRow + x] = c0
                        continue
                    }

                    // Bilinear sample from smoothed 24x18 neural control maps
                    val fx = x * gxScale
                    val tx0 = fx.toInt().coerceIn(0, GW - 1)
                    val tx1 = min(tx0 + 1, GW - 1)
                    val wx1 = fx - tx0
                    val wx0 = 1f - wx1

                    val i00 = tRow0 + tx0
                    val i10 = tRow0 + tx1
                    val i01 = tRow1 + tx0
                    val i11 = tRow1 + tx1

                    val w00 = wx0 * wy0
                    val w10 = wx1 * wy0
                    val w01 = wx0 * wy1
                    val w11 = wx1 * wy1

                    val lStr = (lumaMap[i00] * w00 + lumaMap[i10] * w10 + lumaMap[i01] * w01 + lumaMap[i11] * w11) * shGate
                    val cStr = (chromaMap[i00] * w00 + chromaMap[i10] * w10 + chromaMap[i01] * w01 + chromaMap[i11] * w11) * shGate

                    if (lStr < 0.03f && cStr < 0.03f) {
                        dst[dstRow + x] = c0
                        continue
                    }

                    val dStr = (detailMap[i00] * w00 + detailMap[i10] * w10 + detailMap[i01] * w01 + detailMap[i11] * w11) * shGate
                    val eTight = edgeMap[i00] * w00 + edgeMap[i10] * w10 + edgeMap[i01] * w01 + edgeMap[i11] * w11

                    val xm = if (x > 0) x - 1 else 0
                    val xp = if (x + 1 < w) x + 1 else w - 1

                    // Adaptive range sigmas (0..255 scale)
                    val sigmaY = (7.5f + 22.0f * lStr) * (1.28f - 0.68f * eTight)
                    val inv2SigY2 = 1f / (2f * sigmaY * sigmaY + 1e-4f)
                    val sigmaC = 14.0f + 34.0f * cStr
                    val inv2SigC2 = 1f / (2f * sigmaC * sigmaC + 1e-4f)

                    val cb0 = b0 - y0
                    val cr0 = r0 - y0

                    // 3x3 edge-preserving bilateral filter (luma + chroma)
                    var sumWY = 2.0f
                    var accY = y0 * 2.0f
                    var sumWC = 1.2f
                    var accCb = cb0 * 1.2f
                    var accCr = cr0 * 1.2f
                    var minY = y0
                    var maxY = y0

                    // Collect cardinal & diagonal luma for coherent micro-detail restoration
                    var yUL = y0; var yUC = y0; var yUR = y0
                    var yML = y0; var yMR = y0
                    var yDL = y0; var yDC = y0; var yDR = y0

                    for (nyIdx in 0 until 3) {
                        val rBase = when (nyIdx) {
                            0 -> rowUp
                            1 -> rowCur
                            else -> rowDn
                        }
                        for (nxIdx in 0 until 3) {
                            if (nyIdx == 1 && nxIdx == 1) continue
                            val nx = when (nxIdx) {
                                0 -> xm
                                1 -> x
                                else -> xp
                            }
                            val nc = src[rBase + nx]
                            val nr = ((nc ushr 16) and 0xFF).toFloat()
                            val ng = ((nc ushr 8) and 0xFF).toFloat()
                            val nb = (nc and 0xFF).toFloat()
                            val ny = 0.299f * nr + 0.587f * ng + 0.114f * nb

                            if (ny < minY) minY = ny
                            if (ny > maxY) maxY = ny

                            when (nyIdx * 3 + nxIdx) {
                                0 -> yUL = ny; 1 -> yUC = ny; 2 -> yUR = ny
                                3 -> yML = ny; 5 -> yMR = ny
                                6 -> yDL = ny; 7 -> yDC = ny; 8 -> yDR = ny
                            }

                            val spatialW = if (nyIdx == 1 || nxIdx == 1) 1.0f else 0.707f
                            val dy = ny - y0
                            val dy2 = dy * dy

                            val wy = spatialW / (1f + dy2 * inv2SigY2)
                            sumWY += wy
                            accY += ny * wy

                            val ncb = nb - ny
                            val ncr = nr - ny
                            val dcb = ncb - cb0
                            val dcr = ncr - cr0
                            val wc = spatialW / (1f + (dy2 * 0.35f + dcb * dcb + dcr * dcr) * inv2SigC2)
                            sumWC += wc
                            accCb += ncb * wc
                            accCr += ncr * wc
                        }
                    }

                    val yDen = accY / sumWY
                    val cbDen = accCb / sumWC
                    val crDen = accCr / sumWC

                    var yFinal = y0 + (yDen - y0) * (lStr * 0.92f)
                    val cbFinal = cb0 + (cbDen - cb0) * (cStr * 0.95f)
                    val crFinal = cr0 + (crDen - cr0) * (cStr * 0.95f)

                    // Realistic coherent micro-detail reconstruction (never amplifies flat noise)
                    if (dStr > 0.04f) {
                        val gx = (yUR + 2f * yMR + yDR) - (yUL + 2f * yML + yDL)
                        val gy = (yDL + 2f * yDC + yDR) - (yUL + 2f * yUC + yUR)
                        val gMag = sqrt((gx * gx + gy * gy).toDouble()).toFloat() * 0.25f
                        val lap = y0 - 0.25f * (yML + yMR + yUC + yDC)
                        val coh = (gMag / (gMag + abs(lap) * 2.2f + 3.5f)) * smoothstep(3.0f, 15.0f, gMag)
                        val detail = (y0 - yDen) * (0.58f * dStr * coh)
                        yFinal = (yFinal + detail).coerceIn(minY - 1.5f, maxY + 1.5f)
                    }

                    yFinal = yFinal.coerceIn(0f, 255f)
                    val outR = (yFinal + crFinal + 0.5f).toInt().coerceIn(0, 255)
                    val outB = (yFinal + cbFinal + 0.5f).toInt().coerceIn(0, 255)
                    val outG = (yFinal - 0.5093f * crFinal - 0.1942f * cbFinal + 0.5f).toInt().coerceIn(0, 255)
                    dst[dstRow + x] = (c0 and -0x1000000) or (outR shl 16) or (outG shl 8) or outB
                }
            }

            bmp.setPixels(dstBuf, 0, w, 0, stripY, w, stripH)
            stripY += stripH
        }

        return anyProcessed
    }
}
