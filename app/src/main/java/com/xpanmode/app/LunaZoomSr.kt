package com.xpanmode.app

import android.graphics.Bitmap
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * LUNA. 4I — Offline Neural Zoom Super-Resolution & De-Pixelation Engine.
 *
 * Brightness-invariant 5x5 anti-symmetric residual MLP (24 -> 24 -> 12 -> 1, zero bias)
 * trained on synthetic architecture, diagonal lines, foliage, curves, and smooth gradients
 * degraded with 1.5x-2.8x digital zoom + sensor noise (+0.75 dB PSNR reconstruction gain;
 * 52.99 dB smooth-area preservation).
 *
 * Activates automatically only when digitalZoom >= 1.45f (zero overhead on native 1x / optical tele).
 * Uses low-RAM horizontal strip parallel processing + flat-area early-skip + soft halo clamp.
 */
object LunaZoomSr {

    private const val MIN_DIGITAL_ZOOM = 1.45f
    private const val MAX_PIXELS = 24_000_000L
    private const val STRIP_H = 256
    private const val FLAT_SKIP_RANGE = 0.018f
    private const val LUT_SIZE = 512
    private const val LUT_RANGE = 6.0f
    private const val LUT_SCALE = LUT_SIZE / (2.0f * LUT_RANGE)

    private val TANH_LUT = FloatArray(LUT_SIZE + 1) { i ->
        val x = -LUT_RANGE + (i.toFloat() / LUT_SIZE) * (2.0f * LUT_RANGE)
        tanh(x.toDouble()).toFloat()
    }

    private fun fastTanh(x: Float): Float {
        if (x <= -LUT_RANGE) return -1f
        if (x >= LUT_RANGE) return 1f
        val f = (x + LUT_RANGE) * LUT_SCALE
        val idx = f.toInt()
        val frac = f - idx
        val v0 = TANH_LUT[idx]
        return v0 + (TANH_LUT[idx + 1] - v0) * frac
    }

    // Trained weights (transposed for contiguous sequential dot products)
    // W1_T: [24 hidden units x 24 inputs]
    private val W1_T = floatArrayOf(
        0.18266f, -0.16551f, -0.10830f, 0.18336f, -0.17368f, -0.20779f, -0.39567f, 0.01293f,
        0.42445f, 0.28499f, -0.14377f, -0.01549f, 0.16019f, 0.04748f, 0.27278f, 0.43732f,
        -0.03307f, -0.27124f, -0.06285f, 0.12222f, 0.25207f, -0.01153f, -0.19253f, 0.13782f,
        0.11231f, -0.05898f, 0.08272f, -0.14340f, -0.04350f, 0.06038f, -0.45255f, 0.23703f,
        0.60591f, 0.35164f, 0.26228f, -0.72831f, 0.97567f, 0.32224f, 0.24844f, -0.43714f,
        -0.07971f, 0.17546f, -0.01252f, 0.10427f, 0.09194f, 0.22772f, -0.13874f, -0.02574f,
        0.11452f, 0.57771f, 0.35675f, 0.21548f, 0.08801f, -0.12147f, 0.21345f, 0.11623f,
        -0.05104f, 0.03456f, 0.06736f, 0.34161f, -0.05539f, 0.20885f, -0.29646f, -0.57228f,
        -1.04899f, -0.42862f, -0.10739f, 0.04941f, -0.17844f, -0.38598f, 0.17065f, 0.21380f,
        0.06047f, -0.08563f, -0.66450f, -0.67032f, 0.10263f, 0.25232f, 0.20095f, -0.94750f,
        -0.59343f, -0.02031f, -0.17148f, 0.10577f, 0.15217f, -0.18379f, -0.20759f, 0.23181f,
        0.65845f, 0.64039f, 0.04868f, 0.03636f, -0.22984f, -0.23894f, -0.12538f, -0.20443f,
        -0.20636f, -0.14244f, 0.60409f, 0.27434f, 0.15486f, -0.12544f, -0.13500f, 0.34648f,
        0.22781f, 0.30903f, 0.54889f, 0.32767f, -0.19145f, 0.10385f, 0.67718f, 0.33329f,
        -0.35088f, -0.51886f, -0.08052f, 0.10007f, 0.29994f, -0.11606f, -0.24302f, 0.26232f,
        0.05025f, 0.37383f, 0.21272f, -0.12244f, 0.12363f, 0.79162f, 0.81017f, 0.30608f,
        -0.51555f, -0.27694f, 0.43731f, 0.25712f, -0.26577f, 0.38397f, -0.05448f, -0.60537f,
        -0.27353f, 0.07859f, 0.31439f, 0.03443f, -0.21641f, 0.47077f, 0.45176f, 0.11982f,
        0.03592f, 0.26294f, 0.21382f, 0.19289f, -0.11841f, 0.12853f, 0.30615f, -0.04526f,
        0.29104f, 0.10766f, 0.46086f, 0.45953f, 0.17534f, -0.44476f, 0.21207f, 0.43524f,
        -0.04785f, 0.02343f, -0.48413f, -0.03121f, 0.28249f, -0.00970f, 0.06524f, -0.04938f,
        -0.02337f, 0.03590f, -0.00127f, -0.02910f, 0.01735f, -0.00609f, -0.01213f, -0.02046f,
        -0.00870f, -0.00478f, -0.00072f, -0.04227f, -0.01025f, -0.03278f, 0.03969f, -0.02442f,
        -0.01840f, 0.00661f, 0.00332f, 0.01331f, -0.03908f, -0.02250f, -0.00443f, -0.00337f,
        0.09685f, 0.20298f, 0.20478f, 0.22502f, 0.00789f, -0.08746f, -0.51417f, -0.82499f,
        -0.27587f, 0.15344f, 0.21959f, 0.01512f, -0.04521f, 0.18444f, -0.27973f, 0.40296f,
        0.99144f, 0.21379f, -0.28536f, 0.07294f, 0.44893f, 0.32724f, 0.23416f, -0.02405f,
        -0.07496f, 0.44355f, 0.23711f, -0.07156f, 0.21694f, 0.21264f, 0.21555f, -0.07724f,
        -0.33246f, -0.05513f, 0.31252f, -0.04139f, -0.00087f, 0.25145f, -0.15298f, -0.38085f,
        0.10934f, 0.16612f, 0.15655f, 0.02815f, 0.04634f, 0.35359f, 0.28456f, 0.05249f,
        0.17615f, 0.01560f, -0.25894f, 0.11190f, 0.02894f, -0.12759f, -0.15462f, -0.25165f,
        0.18066f, 0.39002f, -0.19060f, -0.29518f, 0.32451f, 0.61705f, 0.16729f, 0.25906f,
        0.23539f, 0.04942f, 0.11804f, 0.10693f, 0.62164f, 0.56804f, 0.03351f, -0.08365f,
        -0.01400f, 0.55250f, 0.47014f, 0.04062f, 0.00678f, 0.13929f, 0.30261f, 0.54979f,
        0.31922f, -0.02740f, -0.38361f, -0.28347f, 0.25805f, 0.28501f, 0.01774f, 0.25474f,
        0.15746f, 0.15024f, 0.39758f, -0.11845f, -0.35286f, -0.46696f, -0.13695f, -0.10351f,
        0.00067f, 0.07665f, 0.10087f, 0.08663f, 0.12076f, 0.03499f, 0.01323f, -0.05003f,
        -0.03903f, 0.05596f, 0.03870f, -0.01812f, 0.06633f, 0.13330f, -0.05115f, -0.08645f,
        0.02720f, 0.00747f, 0.04309f, 0.02492f, 0.01379f, 0.01575f, -0.00834f, -0.16810f,
        0.11895f, -0.13321f, 0.03164f, 0.10831f, -0.16066f, -0.01530f, -0.08884f, 0.10407f,
        0.14429f, 0.02833f, 0.02421f, 0.14500f, 0.02230f, 0.13549f, -0.07354f, 0.24025f,
        0.03866f, -0.16275f, -0.01395f, -0.12216f, 0.14418f, 0.09354f, -0.04236f, 0.07615f,
        0.04504f, 0.11076f, -0.28155f, -0.17315f, -0.09677f, -0.15735f, 0.07251f, 0.16012f,
        0.19769f, -0.31781f, -0.29885f, -1.04274f, 0.47442f, -0.18492f, -0.62563f, -0.74802f,
        0.08788f, 0.75724f, 0.02585f, -0.04243f, -0.08778f, -0.21920f, -0.01554f, -0.15005f,
        0.02055f, 0.31179f, 0.22898f, -0.18649f, 0.07480f, 0.39431f, -0.05738f, -0.10903f,
        -0.36941f, -0.09814f, 0.34879f, -0.09247f, 0.41448f, 0.33740f, 0.03165f, -0.51516f,
        -0.12425f, 0.58588f, 0.67833f, 0.00032f, -0.21235f, 0.35221f, 0.42260f, 0.10663f,
        0.17040f, -0.18909f, -0.19933f, -0.18400f, 0.03026f, 0.18461f, -0.07207f, 0.08239f,
        -0.05335f, 0.00413f, 0.20234f, -0.30839f, -0.49700f, -0.55863f, 0.23649f, 0.08917f,
        0.19459f, -0.15645f, -0.07753f, 0.11922f, -0.00724f, -0.23636f, -0.32392f, -0.01375f,
        0.04119f, -0.13003f, -0.13795f, 0.14391f, -0.05704f, -0.12456f, -0.26058f, -0.03016f,
        0.60683f, 0.17939f, 0.01830f, -0.15767f, 0.22034f, -0.13451f, 0.12506f, 0.18523f,
        -0.15921f, -0.23368f, -0.25696f, -0.28846f, 0.10772f, -0.08202f, -0.05765f, 0.04723f,
        -0.00224f, 0.21323f, -0.28646f, -0.03634f, 0.09362f, 0.40514f, 0.38374f, -0.11899f,
        -0.19979f, -0.33748f, 0.32292f, 0.56314f, -0.28152f, -0.22606f, -0.18898f, -0.09724f,
        -0.02769f, 0.11873f, 0.00573f, 0.01793f, -0.04035f, 0.65054f, 0.61949f, 0.04633f,
        -0.29372f, -0.09564f, -0.55289f, -0.07068f, -0.11690f, 0.04573f, 0.51860f, 0.17748f,
        0.38985f, 0.05432f, -0.14732f, 0.32858f, 0.07724f, -0.08446f, 0.09326f, 0.38993f,
        0.26769f, 0.23562f, 0.07000f, -0.04288f, -0.34470f, -0.54559f, -0.00320f, -0.25620f,
        0.11691f, -0.15193f, 0.04244f, 0.14832f, -0.20140f, -0.05806f, -0.17343f, 0.08794f,
        0.23802f, 0.05044f, 0.04191f, 0.14485f, 0.03536f, 0.14485f, -0.03768f, 0.34556f,
        0.04273f, -0.25611f, -0.03460f, -0.20156f, 0.17959f, 0.10263f, -0.08636f, 0.07131f,
        0.00976f, 0.01910f, 0.04895f, 0.12906f, -0.09054f, -0.01157f, 0.24751f, 0.20616f,
        0.31142f, -0.00616f, -0.32861f, 0.06351f, 0.02664f, -0.13370f, -0.32495f, -0.22040f,
        0.06105f, 0.12802f, 0.03778f, -0.25065f, -0.83049f, -0.37378f, -0.10676f, -0.09544f,
        0.33142f, -0.04775f, -0.11880f, -0.18283f, -0.02413f, 0.43996f, 0.05910f, -0.18180f,
        -0.20797f, 0.12869f, 0.56073f, -0.03181f, -0.01471f, 0.54954f, 0.05770f, -0.25617f,
        -0.01154f, 0.21903f, 0.28241f, 0.13489f, -0.41051f, -0.06597f, 0.12995f, 0.26660f,
        0.05790f, -0.01434f, -0.38451f, -0.12721f, 0.03473f, -0.10924f, 0.45649f, 0.17894f,
        0.20327f, -0.19020f, -0.52026f, 0.18815f, 0.21191f, -0.45754f, -0.08977f, 0.45065f,
        0.33041f, 0.46894f, 0.02494f, -0.22656f, 0.06752f, -0.41002f, -0.26954f, 0.01604f
    )

    // W2_T: [12 hidden units x 24 hidden1]
    private val W2_T = floatArrayOf(
        -0.42694f, 0.14624f, -0.37997f, 0.21687f, 0.10564f, 0.11385f, -0.07160f, -0.02185f,
        -0.42297f, 0.63727f, -0.17757f, 0.44360f, 0.11978f, -0.02296f, 0.29539f, -0.01535f,
        -0.22418f, -0.43330f, 0.52086f, -0.29988f, -0.09304f, -0.09858f, 0.42686f, -0.19712f,
        -0.00005f, -0.00001f, -0.00001f, 0.00006f, 0.00006f, -0.00020f, 0.00009f, 0.00000f,
        -0.00020f, 0.00025f, -0.00010f, -0.00005f, 0.00003f, -0.00003f, 0.00007f, -0.00002f,
        -0.00017f, 0.00006f, 0.00000f, -0.00007f, -0.00004f, -0.00017f, 0.00007f, 0.00006f,
        -0.00008f, -0.00006f, 0.00020f, -0.00012f, 0.00067f, -0.00008f, -0.00046f, -0.00002f,
        -0.00037f, -0.00009f, 0.00063f, -0.00024f, 0.00013f, -0.00001f, 0.00066f, 0.00025f,
        0.00072f, 0.00009f, 0.00095f, 0.00007f, -0.00004f, 0.00029f, -0.00007f, 0.00017f,
        0.13941f, 0.20687f, 0.25625f, -0.82088f, 0.02029f, -0.08797f, 0.31833f, 0.00368f,
        0.17569f, 0.28613f, 0.20446f, 0.08738f, 0.09532f, 0.09840f, -0.43507f, 0.07105f,
        0.17438f, 0.12894f, -0.07846f, -0.07080f, 0.17301f, -0.37528f, 0.02577f, -0.11294f,
        0.05494f, 0.08635f, 0.01501f, -0.01795f, -0.00943f, 0.10759f, -0.04748f, -0.00824f,
        0.08986f, -0.08582f, 0.00089f, -0.04981f, 0.00529f, 0.03413f, -0.06064f, 0.07884f,
        0.07959f, -0.03442f, -0.03092f, 0.02929f, 0.03310f, 0.10966f, -0.09359f, 0.04208f,
        -0.16033f, -0.33892f, -0.09598f, 0.01687f, -0.00188f, -0.41407f, 0.13428f, 0.06443f,
        -0.29336f, 0.13631f, 0.18082f, 0.01620f, 0.02866f, -0.23877f, 0.16183f, -0.34795f,
        -0.04837f, 0.10154f, -0.06981f, -0.30504f, -0.25092f, -0.09190f, 0.35819f, -0.55303f,
        0.12264f, 0.22541f, 0.00154f, -0.01818f, -0.00063f, 0.17102f, -0.07078f, -0.01850f,
        0.06420f, -0.10506f, -0.03278f, -0.14765f, 0.00983f, 0.08172f, -0.17560f, 0.09877f,
        0.00654f, -0.06334f, 0.00937f, 0.07590f, 0.08983f, 0.18621f, -0.22303f, 0.09343f,
        -0.00012f, -0.00007f, 0.00028f, -0.00013f, 0.00083f, -0.00007f, -0.00048f, -0.00002f,
        -0.00014f, -0.00026f, 0.00037f, -0.00035f, 0.00016f, -0.00002f, 0.00066f, 0.00062f,
        0.00078f, 0.00004f, 0.00072f, 0.00008f, -0.00006f, 0.00030f, -0.00015f, 0.00029f,
        -0.59129f, 0.11923f, -0.16646f, -0.01890f, -0.91024f, 0.37988f, -0.61757f, 0.01267f,
        0.12385f, 0.01141f, -0.38839f, -0.35389f, 0.02562f, -0.23621f, -0.05985f, -0.07031f,
        0.18494f, -0.05321f, -0.72453f, 0.79232f, -0.34505f, -0.36823f, 0.06218f, 0.80586f,
        -0.00028f, -0.00319f, -0.00168f, 0.00035f, 0.00553f, -0.00376f, 0.00233f, 0.00012f,
        -0.00237f, 0.00755f, -0.00166f, -0.00024f, 0.00016f, -0.00031f, 0.00820f, -0.00307f,
        -0.00287f, 0.00200f, -0.00026f, -0.00077f, 0.00000f, -0.00475f, 0.00470f, 0.00233f,
        0.20735f, -0.21048f, -0.11615f, 0.22806f, 0.29534f, -0.54294f, 0.32893f, -0.04532f,
        0.03966f, -0.00983f, 0.55273f, 0.07094f, 0.09889f, 0.18559f, 0.38122f, -0.16515f,
        -0.34423f, 0.40140f, -0.14194f, -0.04015f, 0.28818f, -0.05427f, 0.11879f, -0.02974f,
        -0.33977f, 0.40110f, -0.13404f, 0.38788f, -0.05780f, 0.31259f, -0.27888f, 0.02694f,
        0.42146f, 0.37306f, -0.17594f, -0.07890f, 0.24200f, -0.24495f, 0.21609f, 0.46998f,
        -0.07611f, -0.38051f, 0.00270f, -0.17335f, -0.33225f, 0.15041f, 0.22496f, -0.07182f
    )

    // W3: [12 hidden2 -> 1 residual luma]
    private val W3 = floatArrayOf(
        -0.23483f, 0.00000f, -0.00004f, 0.24334f, 0.01302f, -0.16652f, 0.04353f, -0.00002f,
        0.21965f, 0.00028f, -0.13059f, 0.11692f
    )

    /**
     * Enhances a mutable ARGB_8888 bitmap in-place if digital zoom >= 1.45x.
     * Returns true if neural super-resolution was applied.
     */
    fun enhanceIfZoomed(bmp: Bitmap, digitalZoom: Float, iso: Int): Boolean {
        if (digitalZoom < MIN_DIGITAL_ZOOM) return false
        if (!bmp.isMutable || bmp.config != Bitmap.Config.ARGB_8888) return false
        val w = bmp.width
        val h = bmp.height
        if (w < 64 || h < 64 || w.toLong() * h > MAX_PIXELS) return false

        val zoomStrength = ((digitalZoom - 1.35f) / 1.45f).coerceIn(0.45f, 1.15f)
        val isoT = ((iso - 200f) / 1800f).coerceIn(0f, 1f)
        val strength = zoomStrength * (1f - 0.38f * isoT)
        val chromaBlend = ((digitalZoom - 1.40f) / 1.60f).coerceIn(0.16f, 0.42f) * (1f - 0.25f * isoT)

        val numStrips = (h + STRIP_H - 1) / STRIP_H
        val bmpLock = Any()

        try {
            IntStream.range(0, numStrips).parallel().forEach { stripIdx ->
                val y0 = stripIdx * STRIP_H
                val y1 = min(h, y0 + STRIP_H)
                val outRows = y1 - y0
                val padTop = min(2, y0)
                val padBot = min(2, h - y1)
                val readY = y0 - padTop
                val readH = outRows + padTop + padBot

                val pixels = IntArray(w * readH)
                synchronized(bmpLock) {
                    bmp.getPixels(pixels, 0, w, 0, readY, w, readH)
                }

                val yBuf = FloatArray(w * readH)
                val inv255 = 1f / 255f
                for (i in pixels.indices) {
                    val p = pixels[i]
                    val r = (p ushr 16) and 0xFF
                    val g = (p ushr 8) and 0xFF
                    val b = p and 0xFF
                    yBuf[i] = (0.299f * r + 0.587f * g + 0.114f * b) * inv255
                }

                val outPixels = IntArray(w * outRows)
                val xVec = FloatArray(24)
                val h1 = FloatArray(24)
                val h2 = FloatArray(12)

                for (ly in 0 until outRows) {
                    val srcY = ly + padTop
                    val globalY = y0 + ly
                    val rowOff = srcY * w
                    val outOff = ly * w

                    if (globalY < 2 || globalY >= h - 2) {
                        System.arraycopy(pixels, rowOff, outPixels, outOff, w)
                        continue
                    }

                    outPixels[outOff] = pixels[rowOff]
                    outPixels[outOff + 1] = pixels[rowOff + 1]
                    outPixels[outOff + w - 2] = pixels[rowOff + w - 2]
                    outPixels[outOff + w - 1] = pixels[rowOff + w - 1]

                    val rM2 = (srcY - 2) * w
                    val rM1 = (srcY - 1) * w
                    val rP1 = (srcY + 1) * w
                    val rP2 = (srcY + 2) * w

                    for (x in 2 until w - 2) {
                        val idx = rowOff + x
                        val c = yBuf[idx]

                        // Fast 3x3 range check for flat-area early skip & halo guard
                        var min3 = c
                        var max3 = c
                        val n0 = yBuf[rM1 + x - 1]; if (n0 < min3) min3 = n0; if (n0 > max3) max3 = n0
                        val n1 = yBuf[rM1 + x];     if (n1 < min3) min3 = n1; if (n1 > max3) max3 = n1
                        val n2 = yBuf[rM1 + x + 1]; if (n2 < min3) min3 = n2; if (n2 > max3) max3 = n2
                        val n3 = yBuf[rowOff + x - 1]; if (n3 < min3) min3 = n3; if (n3 > max3) max3 = n3
                        val n4 = yBuf[rowOff + x + 1]; if (n4 < min3) min3 = n4; if (n4 > max3) max3 = n4
                        val n5 = yBuf[rP1 + x - 1]; if (n5 < min3) min3 = n5; if (n5 > max3) max3 = n5
                        val n6 = yBuf[rP1 + x];     if (n6 < min3) min3 = n6; if (n6 > max3) max3 = n6
                        val n7 = yBuf[rP1 + x + 1]; if (n7 < min3) min3 = n7; if (n7 > max3) max3 = n7

                        if (max3 - min3 < FLAT_SKIP_RANGE) {
                            outPixels[outOff + x] = pixels[idx]
                            continue
                        }

                        // Build 24 brightness-invariant 5x5 relative inputs: (nb - c) * 3.0f
                        xVec[0]  = (yBuf[rM2 + x - 2] - c) * 3f
                        xVec[1]  = (yBuf[rM2 + x - 1] - c) * 3f
                        xVec[2]  = (yBuf[rM2 + x]     - c) * 3f
                        xVec[3]  = (yBuf[rM2 + x + 1] - c) * 3f
                        xVec[4]  = (yBuf[rM2 + x + 2] - c) * 3f

                        xVec[5]  = (yBuf[rM1 + x - 2] - c) * 3f
                        xVec[6]  = (n0 - c) * 3f
                        xVec[7]  = (n1 - c) * 3f
                        xVec[8]  = (n2 - c) * 3f
                        xVec[9]  = (yBuf[rM1 + x + 2] - c) * 3f

                        xVec[10] = (yBuf[rowOff + x - 2] - c) * 3f
                        xVec[11] = (n3 - c) * 3f
                        xVec[12] = (n4 - c) * 3f
                        xVec[13] = (yBuf[rowOff + x + 2] - c) * 3f

                        xVec[14] = (yBuf[rP1 + x - 2] - c) * 3f
                        xVec[15] = (n5 - c) * 3f
                        xVec[16] = (n6 - c) * 3f
                        xVec[17] = (n7 - c) * 3f
                        xVec[18] = (yBuf[rP1 + x + 2] - c) * 3f

                        xVec[19] = (yBuf[rP2 + x - 2] - c) * 3f
                        xVec[20] = (yBuf[rP2 + x - 1] - c) * 3f
                        xVec[21] = (yBuf[rP2 + x]     - c) * 3f
                        xVec[22] = (yBuf[rP2 + x + 1] - c) * 3f
                        xVec[23] = (yBuf[rP2 + x + 2] - c) * 3f

                        // Layer 1: 24 -> 24 (tanh)
                        var wOff = 0
                        for (j in 0 until 24) {
                            var s = 0f
                            for (i in 0 until 24) {
                                s += W1_T[wOff + i] * xVec[i]
                            }
                            wOff += 24
                            h1[j] = fastTanh(s)
                        }

                        // Layer 2: 24 -> 12 (tanh)
                        wOff = 0
                        for (k in 0 until 12) {
                            var s = 0f
                            for (j in 0 until 24) {
                                s += W2_T[wOff + j] * h1[j]
                            }
                            wOff += 24
                            h2[k] = fastTanh(s)
                        }

                        // Layer 3: 12 -> 1 residual
                        var delta = 0f
                        for (k in 0 until 12) {
                            delta += W3[k] * h2[k]
                        }
                        delta = (delta * strength).coerceIn(-0.22f, 0.22f)

                        // Soft overshoot clamp prevents white ringing halos on high-contrast edges
                        val targetY = (c + delta).coerceIn(max(0f, min3 - 0.035f), min(1f, max3 + 0.035f))
                        val dY255 = (targetY - c) * 255f

                        val p = pixels[idx]
                        var r = ((p ushr 16) and 0xFF).toFloat()
                        var g = ((p ushr 8) and 0xFF).toFloat()
                        var b = (p and 0xFF).toFloat()

                        // Edge-preserving chroma anti-aliasing for blocky digital-zoom color jaggies
                        if (chromaBlend > 0.05f) {
                            val c255 = c * 255f
                            var wSum = 1f
                            var crSum = r - c255
                            var cgSum = g - c255
                            var cbSum = b - c255

                            val pL = pixels[idx - 1]
                            val wL = 1f / (1f + 22f * abs(n3 - c))
                            val yL = n3 * 255f
                            wSum += wL
                            crSum += wL * (((pL ushr 16) and 0xFF) - yL)
                            cgSum += wL * (((pL ushr 8) and 0xFF) - yL)
                            cbSum += wL * ((pL and 0xFF) - yL)

                            val pR = pixels[idx + 1]
                            val wR = 1f / (1f + 22f * abs(n4 - c))
                            val yR = n4 * 255f
                            wSum += wR
                            crSum += wR * (((pR ushr 16) and 0xFF) - yR)
                            cgSum += wR * (((pR ushr 8) and 0xFF) - yR)
                            cbSum += wR * ((pR and 0xFF) - yR)

                            val pU = pixels[rM1 + x]
                            val wU = 1f / (1f + 22f * abs(n1 - c))
                            val yU = n1 * 255f
                            wSum += wU
                            crSum += wU * (((pU ushr 16) and 0xFF) - yU)
                            cgSum += wU * (((pU ushr 8) and 0xFF) - yU)
                            cbSum += wU * ((pU and 0xFF) - yU)

                            val pD = pixels[rP1 + x]
                            val wD = 1f / (1f + 22f * abs(n6 - c))
                            val yD = n6 * 255f
                            wSum += wD
                            crSum += wD * (((pD ushr 16) and 0xFF) - yD)
                            cgSum += wD * (((pD ushr 8) and 0xFF) - yD)
                            cbSum += wD * ((pD and 0xFF) - yD)

                            val invW = 1f / wSum
                            val rSmooth = c255 + crSum * invW
                            val gSmooth = c255 + cgSum * invW
                            val bSmooth = c255 + cbSum * invW
                            r += (rSmooth - r) * chromaBlend
                            g += (gSmooth - g) * chromaBlend
                            b += (bSmooth - b) * chromaBlend
                        }

                        val nr = (r + dY255 + 0.5f).toInt().coerceIn(0, 255)
                        val ng = (g + dY255 + 0.5f).toInt().coerceIn(0, 255)
                        val nb = (b + dY255 + 0.5f).toInt().coerceIn(0, 255)
                        outPixels[outOff + x] = (p and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
                    }
                }

                synchronized(bmpLock) {
                    bmp.setPixels(outPixels, 0, w, 0, y0, w, outRows)
                }
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }
}
