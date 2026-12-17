package com.xpanmode.app

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * LUT màu 3D (định dạng .cube của Adobe/Resolve). `data` xếp theo thứ tự file .cube: đỏ chạy nhanh nhất, rồi lục, rồi lam;
 * mỗi mục 3 số thực 0..1 (R, G, B). Áp lên ảnh bằng nội suy ba tuyến (trilinear); xem trước trực tiếp dùng ma trận màu 4×5
 * xấp xỉ (khớp bình phương tối thiểu) vì TextureView chỉ nhận ColorMatrix.
 */
class Lut3D(val size: Int, private val data: FloatArray, private val dMin: Float, private val dMax: Float) {
    private val idx = IntArray(256)
    private val idxR = IntArray(256)
    private val idxG = IntArray(256)
    private val idxB = IntArray(256)
    private val frac = FloatArray(256)
    @Volatile private var fit: FloatArray? = null

    init {
        val n = size
        val n1 = n - 1
        val sG = 3 * n
        val sB = 3 * n * n
        val span = if (dMax - dMin > 1e-6f) dMax - dMin else 1f
        for (v in 0..255) {
            val t = (((v / 255f) - dMin) / span).coerceIn(0f, 1f) * n1
            val i = min(t.toInt(), max(n1 - 1, 0))
            idx[v] = i
            idxR[v] = i * 3
            idxG[v] = i * sG
            idxB[v] = i * sB
            frac[v] = if (n1 == 0) 0f else t - i
        }
    }

    /** Màu ra (0..1) của một điểm ảnh 0..255 (ghi vào out[0..2]). */
    private fun sample(r: Int, g: Int, b: Int, out: FloatArray) {
        val n = size
        val sR = 3
        val sG = 3 * n
        val sB = 3 * n * n
        val ir = idx[r]; val ig = idx[g]; val ib = idx[b]
        val fr = frac[r]; val fg = frac[g]; val fb = frac[b]
        val base = ib * sB + ig * sG + ir * sR
        val dr = if (n > 1) sR else 0
        val dg = if (n > 1) sG else 0
        val db = if (n > 1) sB else 0
        for (c in 0..2) {
            val c000 = data[base + c]
            val c100 = data[base + dr + c]
            val c010 = data[base + dg + c]
            val c110 = data[base + dr + dg + c]
            val c001 = data[base + db + c]
            val c101 = data[base + dr + db + c]
            val c011 = data[base + dg + db + c]
            val c111 = data[base + dr + dg + db + c]
            val x00 = c000 + (c100 - c000) * fr
            val x10 = c010 + (c110 - c010) * fr
            val x01 = c001 + (c101 - c001) * fr
            val x11 = c011 + (c111 - c011) * fr
            val y0 = x00 + (x10 - x00) * fg
            val y1 = x01 + (x11 - x01) * fg
            out[c] = y0 + (y1 - y0) * fb
        }
    }

    /** Áp LUT lên mảng ARGB (trải vòng lặp 3 kênh + bảng bước sẵn, giữ nguyên 100% độ chính xác nội suy 3 tuyến). */
    fun apply(buf: IntArray, from: Int, to: Int, amt: Float) {
        if (amt <= 0.002f) return
        val n = size
        val sG = 3 * n
        val sB = 3 * n * n
        val d = data
        val dr = if (n > 1) 3 else 0
        val dg = if (n > 1) sG else 0
        val db = if (n > 1) sB else 0
        val drg = dr + dg
        val drb = dr + db
        val dgb = dg + db
        val drgb = dr + dg + db
        val iR = idxR; val iG = idxG; val iB = idxB; val fTab = frac
        if (amt >= 0.998f) {
            for (i in from until to) {
                val p = buf[i]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val base = iB[b] + iG[g] + iR[r]
                val fr = fTab[r]; val fg = fTab[g]; val fb = fTab[b]

                val r000 = d[base]; val rx00 = r000 + (d[base + dr] - r000) * fr
                val r010 = d[base + dg]; val rx10 = r010 + (d[base + drg] - r010) * fr
                val r001 = d[base + db]; val rx01 = r001 + (d[base + drb] - r001) * fr
                val r011 = d[base + dgb]; val rx11 = r011 + (d[base + drgb] - r011) * fr
                val ry0 = rx00 + (rx10 - rx00) * fg
                val ry1 = rx01 + (rx11 - rx01) * fg
                var or = ((ry0 + (ry1 - ry0) * fb) * 255f + 0.5f).toInt()
                if (or < 0) or = 0 else if (or > 255) or = 255

                val b1 = base + 1
                val g000 = d[b1]; val gx00 = g000 + (d[b1 + dr] - g000) * fr
                val g010 = d[b1 + dg]; val gx10 = g010 + (d[b1 + drg] - g010) * fr
                val g001 = d[b1 + db]; val gx01 = g001 + (d[b1 + drb] - g001) * fr
                val g011 = d[b1 + dgb]; val gx11 = g011 + (d[b1 + drgb] - g011) * fr
                val gy0 = gx00 + (gx10 - gx00) * fg
                val gy1 = gx01 + (gx11 - gx01) * fg
                var og = ((gy0 + (gy1 - gy0) * fb) * 255f + 0.5f).toInt()
                if (og < 0) og = 0 else if (og > 255) og = 255

                val b2 = base + 2
                val b000 = d[b2]; val bx00 = b000 + (d[b2 + dr] - b000) * fr
                val b010 = d[b2 + dg]; val bx10 = b010 + (d[b2 + drg] - b010) * fr
                val b001 = d[b2 + db]; val bx01 = b001 + (d[b2 + drb] - b001) * fr
                val b011 = d[b2 + dgb]; val bx11 = b011 + (d[b2 + drgb] - b011) * fr
                val by0 = bx00 + (bx10 - bx00) * fg
                val by1 = bx01 + (bx11 - bx01) * fg
                var ob = ((by0 + (by1 - by0) * fb) * 255f + 0.5f).toInt()
                if (ob < 0) ob = 0 else if (ob > 255) ob = 255

                buf[i] = (p and 0xFF000000.toInt()) or (or shl 16) or (og shl 8) or ob
            }
        } else {
            val a256 = (amt * 256f).toInt()
            for (i in from until to) {
                val p = buf[i]
                val r = (p shr 16) and 255
                val g = (p shr 8) and 255
                val b = p and 255
                val base = iB[b] + iG[g] + iR[r]
                val fr = fTab[r]; val fg = fTab[g]; val fb = fTab[b]

                val r000 = d[base]; val rx00 = r000 + (d[base + dr] - r000) * fr
                val r010 = d[base + dg]; val rx10 = r010 + (d[base + drg] - r010) * fr
                val r001 = d[base + db]; val rx01 = r001 + (d[base + drb] - r001) * fr
                val r011 = d[base + dgb]; val rx11 = r011 + (d[base + drgb] - r011) * fr
                val ry0 = rx00 + (rx10 - rx00) * fg
                val ry1 = rx01 + (rx11 - rx01) * fg
                var or = ((ry0 + (ry1 - ry0) * fb) * 255f + 0.5f).toInt()
                if (or < 0) or = 0 else if (or > 255) or = 255
                or = r + (((or - r) * a256) shr 8)

                val b1 = base + 1
                val g000 = d[b1]; val gx00 = g000 + (d[b1 + dr] - g000) * fr
                val g010 = d[b1 + dg]; val gx10 = g010 + (d[b1 + drg] - g010) * fr
                val g001 = d[b1 + db]; val gx01 = g001 + (d[b1 + drb] - g001) * fr
                val g011 = d[b1 + dgb]; val gx11 = g011 + (d[b1 + drgb] - g011) * fr
                val gy0 = gx00 + (gx10 - gx00) * fg
                val gy1 = gx01 + (gx11 - gx01) * fg
                var og = ((gy0 + (gy1 - gy0) * fb) * 255f + 0.5f).toInt()
                if (og < 0) og = 0 else if (og > 255) og = 255
                og = g + (((og - g) * a256) shr 8)

                val b2 = base + 2
                val b000 = d[b2]; val bx00 = b000 + (d[b2 + dr] - b000) * fr
                val b010 = d[b2 + dg]; val bx10 = b010 + (d[b2 + drg] - b010) * fr
                val b001 = d[b2 + db]; val bx01 = b001 + (d[b2 + drb] - b001) * fr
                val b011 = d[b2 + dgb]; val bx11 = b011 + (d[b2 + drgb] - b011) * fr
                val by0 = bx00 + (bx10 - bx00) * fg
                val by1 = bx01 + (bx11 - bx01) * fg
                var ob = ((by0 + (by1 - by0) * fb) * 255f + 0.5f).toInt()
                if (ob < 0) ob = 0 else if (ob > 255) ob = 255
                ob = b + (((ob - b) * a256) shr 8)

                buf[i] = (p and 0xFF000000.toInt()) or (or shl 16) or (og shl 8) or ob
            }
        }
    }

    /**
     * Ma trận 4×5 (ColorMatrix, thang 0..255) xấp xỉ LUT bằng hồi quy tuyến tính trên lưới 7×7×7 màu: giữ được độ đậm / ấm lạnh /
     * tương phản tổng thể, KHÔNG giữ được biến đổi riêng từng dải màu. Dùng cho xem trước trực tiếp và màu đại diện ô LUT.
     */
    fun previewMatrix(): FloatArray {
        fit?.let { return it }
        val k = 7
        val pts = k * k * k
        val x = Array(pts) { DoubleArray(4) }
        val y = Array(3) { DoubleArray(pts) }
        val o = FloatArray(3)
        var n = 0
        for (bi in 0 until k) for (gi in 0 until k) for (ri in 0 until k) {
            val r = ri * 255 / (k - 1)
            val g = gi * 255 / (k - 1)
            val b = bi * 255 / (k - 1)
            sample(r, g, b, o)
            x[n][0] = r / 255.0; x[n][1] = g / 255.0; x[n][2] = b / 255.0; x[n][3] = 1.0
            for (c in 0..2) y[c][n] = o[c].toDouble()
            n++
        }
        // phương trình chuẩn 4×4: (XᵀX) w = Xᵀ y
        val a = Array(4) { DoubleArray(4) }
        for (i in 0 until pts) for (r in 0..3) for (c in 0..3) a[r][c] += x[i][r] * x[i][c]
        val m = FloatArray(20)
        for (c in 0..2) {
            val rhs = DoubleArray(4)
            for (i in 0 until pts) for (r in 0..3) rhs[r] += x[i][r] * y[c][i]
            val w = solve4(a, rhs)
            m[c * 5 + 0] = w[0].toFloat()
            m[c * 5 + 1] = w[1].toFloat()
            m[c * 5 + 2] = w[2].toFloat()
            m[c * 5 + 4] = (w[3] * 255.0).toFloat()
        }
        m[18] = 1f
        fit = m
        return m
    }

    private fun solve4(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray {
        val a = Array(4) { a0[it].copyOf() }
        val b = b0.copyOf()
        for (i in 0 until 4) {
            var piv = i
            for (r in i + 1 until 4) if (Math.abs(a[r][i]) > Math.abs(a[piv][i])) piv = r
            val t = a[i]; a[i] = a[piv]; a[piv] = t
            val tb = b[i]; b[i] = b[piv]; b[piv] = tb
            val d = if (Math.abs(a[i][i]) < 1e-9) 1e-9 else a[i][i]
            for (r in i + 1 until 4) {
                val f = a[r][i] / d
                for (c in i until 4) a[r][c] -= f * a[i][c]
                b[r] -= f * b[i]
            }
        }
        val x = DoubleArray(4)
        for (i in 3 downTo 0) {
            var s = b[i]
            for (c in i + 1 until 4) s -= a[i][c] * x[c]
            x[i] = s / (if (Math.abs(a[i][i]) < 1e-9) 1e-9 else a[i][i])
        }
        return x
    }

    /**
     * Xếp LUT thành một ảnh phẳng (mỗi lát lam là một ô size×size, các ô xếp lưới) để GPU lấy mẫu trong shader xem trước.
     * Đây là LUT thật (nội suy ba tuyến trong shader), không phải ma trận xấp xỉ.
     */
    fun toStrip(): LutStrip {
        val n = size
        val cols = Math.ceil(Math.sqrt(n.toDouble())).toInt()
        val rows = (n + cols - 1) / cols
        val w = cols * n
        val h = rows * n
        val px = IntArray(w * h)
        for (b in 0 until n) {
            val ox = (b % cols) * n
            val oy = (b / cols) * n
            for (g in 0 until n) for (r in 0 until n) {
                val i = ((b * n + g) * n + r) * 3
                val rr = (data[i] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val gg = (data[i + 1] * 255f + 0.5f).toInt().coerceIn(0, 255)
                val bb = (data[i + 2] * 255f + 0.5f).toInt().coerceIn(0, 255)
                px[(oy + g) * w + ox + r] = (255 shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        val span = if (dMax - dMin > 1e-6f) dMax - dMin else 1f
        return LutStrip(bmp, n, cols, dMin, 1f / span)
    }

    /** Ghi dạng nhị phân gọn (đọc lại gần như tức thì, không phải phân tích lại file .cube dạng chữ). */
    fun writeBin(f: File) {
        val tmp = File(f.parentFile, f.name + ".tmp")
        val bb = ByteBuffer.allocate(16 + data.size * 4)
        bb.putInt(MAGIC).putInt(size).putFloat(dMin).putFloat(dMax)
        bb.asFloatBuffer().put(data)
        tmp.outputStream().use { it.write(bb.array()) }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    companion object {
        const val MAX_SIZE = 65
        private const val MAGIC = 0x4C555433 // "LUT3"
        private val P10 = DoubleArray(19).also { var v = 1.0; for (i in 0..18) { it[i] = v; v *= 10.0 } }

        fun readBin(f: File): Lut3D {
            val bytes = f.readBytes()
            val bb = ByteBuffer.wrap(bytes)
            if (bytes.size < 16 || bb.getInt() != MAGIC) throw IllegalArgumentException("bad bin")
            val size = bb.getInt()
            if (size < 2 || size > MAX_SIZE) throw IllegalArgumentException("bad size")
            val dMin = bb.getFloat()
            val dMax = bb.getFloat()
            val n = size * size * size * 3
            if (bytes.size != 16 + n * 4) throw IllegalArgumentException("bad length")
            val arr = FloatArray(n)
            bb.asFloatBuffer().get(arr)
            return Lut3D(size, arr, dMin, dMax)
        }

        /** Đọc số thực nhanh, không tạo chuỗi con (file LUT 65³ có ~820 nghìn số). Gặp dạng lạ (1e-3, nhiều chữ số…) thì dùng toFloat(). */
        private fun fastFloat(s: String, from: Int, to: Int): Float {
            var i = from
            var neg = false
            if (i < to && (s[i] == '-' || s[i] == '+')) { neg = s[i] == '-'; i++ }
            var m = 0L
            var digits = 0
            var frac = 0
            var dot = false
            var any = false
            while (i < to) {
                val ch = s[i]
                if (ch in '0'..'9') {
                    if (digits >= 17) return s.substring(from, to).toFloat()
                    m = m * 10 + (ch - '0')
                    if (m > 0) digits++
                    if (dot) frac++
                    any = true
                } else if (ch == '.' && !dot) {
                    dot = true
                } else return s.substring(from, to).toFloat()
                i++
            }
            if (!any || frac > 18) return s.substring(from, to).toFloat()
            val v = m / P10[frac]
            return (if (neg) -v else v).toFloat()
        }

        fun parse(text: String): Pair<Lut3D, String?> = parse(BufferedReader(java.io.StringReader(text)))

        /**
         * Đọc nội dung file .cube theo từng dòng (không nạp cả file vào bộ nhớ, không dùng Regex cho dòng dữ liệu).
         * Ném IllegalArgumentException (thông báo tiếng Việt) nếu không hợp lệ / không hỗ trợ.
         */
        fun parse(r: BufferedReader): Pair<Lut3D, String?> {
            var size = 0
            var title: String? = null
            var dMin = 0f
            var dMax = 1f
            var arr: FloatArray? = null
            var n = 0
            try {
                while (true) {
                    val raw = r.readLine() ?: break
                    val len = raw.length
                    var s = 0
                    while (s < len && (raw[s] <= ' ' || raw[s] == '\uFEFF')) s++
                    if (s >= len) continue
                    val c0 = raw[s]
                    if (c0 == '#') continue
                    if (c0.isLetter()) {
                        val line = raw.trim()
                        val parts = line.split(Regex("\\s+"))
                        when (parts[0].uppercase()) {
                            "TITLE" -> title = line.substringAfter(' ', "").trim().trim('"').ifBlank { null }
                            "LUT_3D_SIZE" -> {
                                size = parts.getOrNull(1)?.toIntOrNull() ?: 0
                                if (size < 2 || size > MAX_SIZE) throw IllegalArgumentException(tr("Kích thước LUT không hợp lệ ({0})", size))
                                arr = FloatArray(size * size * size * 3)
                            }
                            "LUT_1D_SIZE" -> throw IllegalArgumentException(tr("Chỉ hỗ trợ LUT 3D (LUT_3D_SIZE), không hỗ trợ LUT 1D"))
                            "DOMAIN_MIN" -> dMin = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
                            "DOMAIN_MAX" -> dMax = parts.getOrNull(1)?.toFloatOrNull() ?: 1f
                        }
                        continue
                    }
                    val a = arr ?: throw IllegalArgumentException(tr("Thiếu dòng LUT_3D_SIZE"))
                    var i = s
                    var k = 0
                    var v0 = 0f; var v1 = 0f; var v2 = 0f
                    while (k < 3) {
                        while (i < len && raw[i] <= ' ') i++
                        if (i >= len) break
                        val st = i
                        while (i < len && raw[i] > ' ') i++
                        val v = fastFloat(raw, st, i)
                        when (k) { 0 -> v0 = v; 1 -> v1 = v; else -> v2 = v }
                        k++
                    }
                    if (k < 3) continue
                    if (n + 3 > a.size) throw IllegalArgumentException(tr("LUT có nhiều dữ liệu hơn khai báo"))
                    a[n] = if (v0.isFinite()) v0 else 0f
                    a[n + 1] = if (v1.isFinite()) v1 else 0f
                    a[n + 2] = if (v2.isFinite()) v2 else 0f
                    n += 3
                }
            } catch (e: NumberFormatException) {
                throw IllegalArgumentException(tr("File LUT có số không hợp lệ"))
            } catch (e: OutOfMemoryError) {
                throw IllegalArgumentException(tr("Không đủ bộ nhớ để đọc file LUT này"))
            }
            val a = arr ?: throw IllegalArgumentException(tr("Không phải file LUT .cube"))
            if (n != a.size) throw IllegalArgumentException(tr("LUT thiếu dữ liệu ({0}/{1} điểm)", n / 3, a.size / 3))
            val safeMin = if (dMin.isFinite()) dMin else 0f
            val safeMax = if (dMax.isFinite() && dMax > safeMin + 1e-6f) dMax else safeMin + 1f
            return Pair(Lut3D(size, a, safeMin, safeMax), title)
        }
    }
}

/** LUT dạng ảnh phẳng cho GPU (xem [Lut3D.toStrip]). */
class LutStrip(val bmp: Bitmap, val n: Int, val cols: Int, val dMin: Float, val inv: Float)

/**
 * Kho LUT của người dùng. Mỗi LUT được đổi sang file nhị phân gọn `<id>.lut` trong bộ nhớ riêng của app (file .cube cũ vẫn đọc được
 * và tự đổi sang dạng mới). Danh sách (id, tên, ma trận xem trước) lưu trong SharedPreferences và được giữ trong RAM,
 * nên giao diện (luồng chính) KHÔNG bao giờ phải đọc / phân tích file LUT hay chờ khoá của luồng đang nhập LUT.
 */
object LutStore {
    class Entry(val id: String, val name: String, val pm: FloatArray? = null)

    /** Giới hạn dung lượng một file .cube nhập vào (65³ dạng chữ chỉ khoảng 8 MB). */
    const val MAX_BYTES = 25L * 1024 * 1024
    private const val CACHE_MAX = 4

    private var dir: File? = null
    private var sp: android.content.SharedPreferences? = null

    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, Lut3D>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lut3D>?): Boolean = size > CACHE_MAX
    }

    private val listLock = Any()
    @Volatile private var entries: List<Entry>? = null

    fun init(ctx: Context) {
        if (dir != null) return
        dir = File(ctx.applicationContext.filesDir, "luts").also { it.mkdirs() }
        sp = ctx.applicationContext.getSharedPreferences("luts", Context.MODE_PRIVATE)
    }

    /** Danh sách LUT (đọc từ RAM, gọi được trên luồng chính). */
    fun list(): List<Entry> =
        entries ?: synchronized(listLock) { entries ?: loadList().also { entries = it } }

    private fun loadList(): List<Entry> {
        val s = sp?.getString("list", null) ?: return emptyList()
        return try {
            val a = JSONArray(s)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                val pa = o.optJSONArray("pm")
                val pm = if (pa != null && pa.length() == 20) FloatArray(20) { k -> pa.getDouble(k).toFloat() } else null
                Entry(o.getString("id"), o.getString("name"), pm)
            }
        } catch (t: Throwable) { emptyList() }
    }

    private fun save(l: List<Entry>) {
        entries = l
        val a = JSONArray()
        for (e in l) {
            val o = JSONObject().put("id", e.id).put("name", e.name)
            e.pm?.let { pm -> o.put("pm", JSONArray().also { ja -> for (v in pm) ja.put(v.toDouble()) }) }
            a.put(o)
        }
        sp?.edit()?.putString("list", a.toString())?.apply()
    }

    fun entry(id: String): Entry? = list().firstOrNull { it.id == id }

    /** Ma trận xem trước (4×5) của LUT, lấy từ RAM; null nếu chưa có (LUT cũ chưa được `ensurePreview`). Không bao giờ đọc file. */
    fun previewOf(id: String): FloatArray? {
        entry(id)?.pm?.let { return it }
        val l = synchronized(cacheLock) { cache[id] } ?: return null
        return l.previewMatrix()
    }

    /** Tính và lưu ma trận xem trước cho LUT chưa có (chạy ở luồng nền). Trả về true nếu LUT đã có ma trận. */
    fun ensurePreview(id: String): Boolean {
        if (entry(id)?.pm != null) return true
        val lut = get(id) ?: return false
        val pm = lut.previewMatrix()
        synchronized(listLock) { save(list().map { if (it.id == id) Entry(it.id, it.name, pm) else it }) }
        return true
    }

    /** LUT đã nạp (có nhớ đệm); null nếu id không còn / file hỏng. Đọc file nhị phân rất nhanh, nhưng vẫn nên gọi ở luồng nền. */
    fun get(id: String): Lut3D? {
        synchronized(cacheLock) { cache[id]?.let { return it } }
        val d = dir ?: return null
        val bin = File(d, "$id.lut")
        val cube = File(d, "$id.cube")
        var lut: Lut3D? = null
        if (bin.exists()) lut = try { Lut3D.readBin(bin) } catch (t: Throwable) { null }
        if (lut == null && cube.exists()) {
            lut = try {
                BufferedReader(InputStreamReader(cube.inputStream(), Charsets.UTF_8), 1 shl 16).use { Lut3D.parse(it).first }
            } catch (t: Throwable) { null }
            if (lut != null) try { lut.writeBin(bin); cube.delete() } catch (_: Throwable) {}
        }
        if (lut != null) synchronized(cacheLock) { cache[id] = lut }
        return lut
    }

    private class Limited(s: InputStream, private val max: Long) : FilterInputStream(s) {
        private var n = 0L
        private fun add(k: Int) { n += k; if (n > max) throw IllegalArgumentException(tr("File quá lớn (tối đa 25 MB)")) }
        override fun read(): Int { val r = super.read(); if (r >= 0) add(1); return r }
        override fun read(b: ByteArray, off: Int, len: Int): Int { val r = super.read(b, off, len); if (r > 0) add(r); return r }
    }

    /**
     * Nhập một file .cube từ Uri (hộp thoại chọn file). CHỈ gọi ở luồng nền. Đọc từng dòng, phân tích đúng một lần,
     * lưu dạng nhị phân + ma trận xem trước, nạp luôn vào nhớ đệm. Không giữ khoá trong lúc xử lý nặng.
     * Trả về mục mới; ném lỗi có thông báo tiếng Việt.
     */
    fun import(ctx: Context, uri: Uri): Entry {
        val d = dir ?: throw IllegalStateException("LutStore chưa khởi tạo")
        var disp: String? = null
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    disp = c.getString(0)
                    val sz = if (c.isNull(1)) -1L else c.getLong(1)
                    if (sz > MAX_BYTES) throw IllegalArgumentException(tr("File quá lớn (tối đa 25 MB)"))
                }
            }
        } catch (e: IllegalArgumentException) { throw e } catch (_: Throwable) {}
        val stream = ctx.contentResolver.openInputStream(uri) ?: throw IllegalArgumentException(tr("Không đọc được file"))
        val (lut, title) = stream.use {
            Lut3D.parse(BufferedReader(InputStreamReader(Limited(it, MAX_BYTES), Charsets.UTF_8), 1 shl 16))
        }
        val base = (disp ?: title ?: "LUT").substringBeforeLast('.').ifBlank { title ?: "LUT" }
        val id = java.util.UUID.randomUUID().toString()
        lut.writeBin(File(d, "$id.lut"))
        val e = Entry(id, base.trim(), lut.previewMatrix())
        synchronized(cacheLock) { cache[id] = lut }
        synchronized(listLock) { save(list() + e) }
        return e
    }

    fun rename(id: String, name: String) = synchronized(listLock) {
        save(list().map { if (it.id == id) Entry(id, name, it.pm) else it })
    }

    fun remove(id: String) {
        synchronized(listLock) { save(list().filter { it.id != id }) }
        synchronized(cacheLock) { cache.remove(id) }
        try {
            val d = dir ?: return
            File(d, "$id.lut").delete()
            File(d, "$id.cube").delete()
        } catch (_: Throwable) {}
    }
}
