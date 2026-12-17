package com.xpanmode.app

import android.annotation.TargetApi
import android.graphics.BitmapShader
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import kotlin.math.pow

/**
 * Xem trước chính xác 1:1 bằng GPU (Android 13+): shader AGSL chạy ĐÚNG công thức toán học của ảnh lưu
 * cho cả LUT 3D (.cube), mọi bộ lọc thường (đường cong S, lift, bão hoà, split-toning) và bảng màu Palette
 * (gamma có neo điểm đen + vibrance). Bộ lọc AI Color không dùng shader này (giữ ma trận nhẹ).
 * Máy dưới Android 13 hoặc lỗi driver shader tự quay về ma trận ColorMatrix.
 */
object LutGpu {
    private const val COMMON_FN = """
uniform float useBase;
uniform float3 gain;
uniform float aCurve;
uniform float lift;
uniform float mono;
uniform float sat;
uniform float3 sh;
uniform float3 hi;
uniform float usePal;
uniform float palTone;
uniform float palGamma;
uniform float palSat;

float3 applyBase(float3 c) {
    float3 x = clamp(c * gain, 0.0, 1.0);
    float3 s = x * x * (3.0 - 2.0 * x);
    float3 hiU = clamp((x - 0.72) / 0.28, 0.0, 1.0);
    float3 hiKeep = (aCurve > 0.0) ? (1.0 - 0.55 * hiU * hiU) : float3(1.0);
    x = x + (s - x) * (aCurve * hiKeep);
    x = lift + x * (1.0 - lift);
    float l = dot(x, float3(0.2113, 0.7148, 0.0742));
    if (mono > 0.5) {
        x = float3(l);
    } else {
        x = clamp(float3(l) + (x - float3(l)) * sat, 0.0, 1.0);
    }
    float ws = (1.0 - l) * (1.0 - l);
    float wh = l * l;
    return clamp(x + ws * sh + wh * hi, 0.0, 1.0);
}

float3 applyPal(float3 c) {
    float3 x = clamp(c, 0.0, 1.0);
    float3 y = mix(float3(0.0), pow(max(x, float3(1e-5)), float3(palGamma)), step(float3(1e-5), x));
    if (palTone > 0.0) {
        float3 blk = clamp(x / 0.14, 0.0, 1.0);
        float3 sm = blk * blk * (3.0 - 2.0 * blk);
        y = x + (y - x) * (0.22 + 0.78 * sm);
    }
    y = clamp(y, 0.0, 1.0);
    if (palSat != 0.0) {
        float l = dot(y, float3(0.2113, 0.7148, 0.0742));
        float f = 1.0 + palSat;
        if (palSat > 0.0) {
            float mx = max(y.r, max(y.g, y.b));
            float mn = min(y.r, min(y.g, y.b));
            float sv = (mx > 0.004) ? (mx - mn) / mx : 0.0;
            f = 1.0 + palSat * (1.0 - 0.5 * sv);
        }
        f = max(f, 0.0);
        y = clamp(float3(l) + (y - float3(l)) * f, 0.0, 1.0);
    }
    return y;
}
"""

    private const val FILTER_AGSL = """
uniform shader image;
""" + COMMON_FN + """
half4 main(float2 xy) {
    half4 c = image.eval(xy);
    float3 rgb = float3(c.rgb);
    if (useBase > 0.5) rgb = applyBase(rgb);
    if (usePal > 0.5) rgb = applyPal(rgb);
    return half4(half3(clamp(rgb, 0.0, 1.0)), c.a);
}
"""

    private const val LUT_AGSL = """
uniform shader image;
uniform shader lut;
uniform float n;
uniform float cols;
uniform float2 dom;
uniform float amt;
""" + COMMON_FN + """
float3 slice(float b, float2 rg) {
    float2 o = float2(mod(b, cols), floor(b / cols)) * n;
    return lut.eval(o + rg + 0.5).rgb;
}

half4 main(float2 xy) {
    half4 c = image.eval(xy);
    float3 src = float3(c.rgb);
    float3 t = clamp((src - dom.x) * dom.y, 0.0, 1.0) * (n - 1.0);
    float b0 = floor(t.b);
    float b1 = min(b0 + 1.0, n - 1.0);
    float fb = t.b - b0;
    float3 res = mix(slice(b0, t.rg), slice(b1, t.rg), fb);
    res = mix(src, res, amt);
    if (useBase > 0.5) res = applyBase(res);
    if (usePal > 0.5) res = applyPal(res);
    return half4(half3(clamp(res, 0.0, 1.0)), c.a);
}
"""

    private val cache = object : LinkedHashMap<String, LutStrip>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LutStrip>?): Boolean = size > 3
    }
    @Volatile private var broken = false

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 33 && !broken

    /** Dựng ảnh LUT cho GPU. CHỈ gọi ở luồng nền. Trả về true nếu đã sẵn sàng. */
    fun prepare(id: String): Boolean {
        if (!supported) return false
        synchronized(cache) { if (cache.containsKey(id)) return true }
        val lut = LutStore.get(id) ?: return false
        val strip = try { lut.toStrip() } catch (t: Throwable) { return false }
        synchronized(cache) { cache[id] = strip }
        return true
    }

    fun isReady(id: String): Boolean = synchronized(cache) { cache.containsKey(id) }

    fun forget(id: String) { synchronized(cache) { cache.remove(id) } }

    @TargetApi(33)
    private fun bindFilterUniforms(rt: RuntimeShader, f: XpanFilter) {
        val useBase = !f.baseNeutral
        rt.setFloatUniform("useBase", if (useBase) 1f else 0f)
        rt.setFloatUniform("gain", f.er, f.eg, f.eb)
        rt.setFloatUniform("aCurve", f.sCurveA)
        rt.setFloatUniform("lift", f.lift)
        rt.setFloatUniform("mono", if (f.mono) 1f else 0f)
        rt.setFloatUniform("sat", f.sat)
        rt.setFloatUniform("sh", f.shR / 255f, f.shG / 255f, f.shB / 255f)
        rt.setFloatUniform("hi", f.hiR / 255f, f.hiG / 255f, f.hiB / 255f)
        val pal = f.palette?.takeIf { !it.isNeutral }
        if (pal != null) {
            val t = pal.tone / 100f
            val palGamma = 2f.pow(-0.42f * t)
            val palSat = pal.color / 100f * 0.5f + (if (t > 0f) 0.08f * t else 0f)
            rt.setFloatUniform("usePal", 1f)
            rt.setFloatUniform("palTone", t)
            rt.setFloatUniform("palGamma", palGamma)
            rt.setFloatUniform("palSat", palSat)
        } else {
            rt.setFloatUniform("usePal", 0f)
            rt.setFloatUniform("palTone", 0f)
            rt.setFloatUniform("palGamma", 1f)
            rt.setFloatUniform("palSat", 0f)
        }
    }

    /**
     * Trả về RenderEffect AGSL khớp 1:1 với ảnh lưu cho mọi bộ lọc thường và LUT 3D (kèm Adjust + Palette).
     * Trả về null cho bộ lọc AI Color, ảnh gốc trung tính, máy dưới Android 13, hoặc khi LUT chưa nạp xong.
     */
    @TargetApi(33)
    fun effectFor(f: XpanFilter): RenderEffect? {
        if (!supported || f.aiMode != LunaAi.MODE_NONE || f.isIdentity) return null
        val id = f.lutId
        return if (id != null) {
            val t = synchronized(cache) { cache[id] } ?: return null
            try {
                val rt = RuntimeShader(LUT_AGSL)
                val bs = BitmapShader(t.bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                bs.setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
                rt.setInputShader("lut", bs)
                rt.setFloatUniform("n", t.n.toFloat())
                rt.setFloatUniform("cols", t.cols.toFloat())
                rt.setFloatUniform("dom", t.dMin, t.inv)
                rt.setFloatUniform("amt", f.lutAmt.coerceIn(0f, 1f))
                bindFilterUniforms(rt, f)
                RenderEffect.createRuntimeShaderEffect(rt, "image")
            } catch (e: Throwable) {
                broken = true
                null
            }
        } else {
            try {
                val rt = RuntimeShader(FILTER_AGSL)
                bindFilterUniforms(rt, f)
                RenderEffect.createRuntimeShaderEffect(rt, "image")
            } catch (e: Throwable) {
                broken = true
                null
            }
        }
    }
}
