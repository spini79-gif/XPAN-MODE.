package com.xpanmode.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.*
import kotlin.random.Random

/**
 * Bộ phát và tổng hợp hiệu ứng âm thanh (SFX) chất lượng phòng thu cho hoạt ảnh khởi động Yume.
 * và chuỗi giới thiệu tính năng (44.1 kHz, 16-bit PCM).
 * - Hỗ trợ phát trực tiếp file WAV chất lượng cao từ `res/raw/` (sfx_letter_suck, sfx_dot_drop).
 * - Kênh phát độc quyền có crossfade mượt (nhỏ dần 75ms trước khi dừng) để mọi SFX không bao giờ
 *   bị chồng lên nhau hay bị cắt cụt đột ngột.
 */
object IntroSfx {
    private const val SR = 44100
    private val pool = Executors.newCachedThreadPool()
    private val introLock = Any()
    private val introGen = AtomicInteger(0)
    private var activeIntroTrack: AudioTrack? = null

    /** Giảm âm lượng mượt về 0 trong ~75ms rồi mới dừng và giải phóng track cũ (tránh cắt cụt âm). */
    private fun fadeOutAndReleaseAsync(prev: AudioTrack?) {
        if (prev == null) return
        pool.execute {
            try {
                val steps = 8
                for (k in 1..steps) {
                    val v = (1f - k.toFloat() / steps).coerceAtLeast(0f)
                    try { prev.setVolume(v * v) } catch (_: Throwable) {}
                    Thread.sleep(9L)
                }
            } catch (_: Throwable) {
            } finally {
                try { prev.pause() } catch (_: Throwable) {}
                try { prev.flush() } catch (_: Throwable) {}
                try { prev.stop() } catch (_: Throwable) {}
                try { prev.release() } catch (_: Throwable) {}
            }
        }
    }

    private fun swapActiveIntroLocked(next: AudioTrack?): AudioTrack? {
        val prev = activeIntroTrack
        activeIntroTrack = next
        return prev
    }

    /** Phát file WAV Stereo/Mono 16-bit từ res/raw với kênh chống chồng tiếng và đuôi nhỏ dần mượt mà. */
    private fun playRawWav(ctx: Context, rawResId: Int, gain: Float = 1f, exclusiveIntro: Boolean = true) {
        val appCtx = ctx.applicationContext
        val myGen = if (exclusiveIntro) introGen.incrementAndGet() else 0
        pool.execute {
            var track: AudioTrack? = null
            try {
                if (exclusiveIntro && myGen != introGen.get()) return@execute
                val bytes = appCtx.resources.openRawResource(rawResId).use { it.readBytes() }
                if (bytes.size < 44) return@execute

                // Đọc header RIFF/WAVE để lấy đúng số kênh, tần số lấy mẫu và vị trí chunk "data"
                var channels = 2
                var sampleRate = SR
                var dataOffset = 44
                var dataLen = bytes.size - 44
                var pos = 12
                while (pos + 8 <= bytes.size) {
                    val id = String(bytes, pos, 4, Charsets.US_ASCII)
                    val sz = (bytes[pos + 4].toInt() and 0xFF) or
                        ((bytes[pos + 5].toInt() and 0xFF) shl 8) or
                        ((bytes[pos + 6].toInt() and 0xFF) shl 16) or
                        ((bytes[pos + 7].toInt() and 0xFF) shl 24)
                    val chunkStart = pos + 8
                    if (id == "fmt " && chunkStart + 16 <= bytes.size) {
                        channels = (bytes[chunkStart + 2].toInt() and 0xFF) or
                            ((bytes[chunkStart + 3].toInt() and 0xFF) shl 8)
                        sampleRate = (bytes[chunkStart + 4].toInt() and 0xFF) or
                            ((bytes[chunkStart + 5].toInt() and 0xFF) shl 8) or
                            ((bytes[chunkStart + 6].toInt() and 0xFF) shl 16) or
                            ((bytes[chunkStart + 7].toInt() and 0xFF) shl 24)
                    } else if (id == "data") {
                        dataOffset = chunkStart
                        dataLen = min(sz, bytes.size - chunkStart)
                        break
                    }
                    if (sz < 0) break
                    pos = chunkStart + sz + (sz and 1)
                }
                if (dataLen <= 0) return@execute

                val chMask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(chMask)
                    .build()
                val built = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(dataLen)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                built.write(bytes, dataOffset, dataLen)
                built.setVolume(gain.coerceIn(0f, 1f))

                if (exclusiveIntro) {
                    var prevToFade: AudioTrack? = null
                    synchronized(introLock) {
                        if (myGen != introGen.get()) {
                            try { built.release() } catch (_: Throwable) {}
                            return@execute
                        }
                        prevToFade = swapActiveIntroLocked(built)
                        track = built
                        built.play()
                    }
                    fadeOutAndReleaseAsync(prevToFade)
                } else {
                    track = built
                    built.play()
                }

                val bytesPerSec = max(1, sampleRate * max(1, channels) * 2)
                val durMs = (dataLen.toLong() * 1000L) / bytesPerSec
                Thread.sleep(durMs + 90L)
            } catch (_: Throwable) {
            } finally {
                if (exclusiveIntro) {
                    var toRelease: AudioTrack? = null
                    synchronized(introLock) {
                        if (activeIntroTrack === track) {
                            toRelease = swapActiveIntroLocked(null)
                        }
                    }
                    if (toRelease != null) {
                        try { toRelease?.stop() } catch (_: Throwable) {}
                        try { toRelease?.release() } catch (_: Throwable) {}
                    }
                } else {
                    try {
                        track?.stop()
                        track?.release()
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun playAsync(
        durMs: Int,
        gain: Double = 0.85,
        exclusiveIntro: Boolean = false,
        generator: (Int, Double, Double) -> Double
    ) {
        val myGen = if (exclusiveIntro) introGen.incrementAndGet() else 0
        pool.execute {
            var track: AudioTrack? = null
            try {
                if (exclusiveIntro && myGen != introGen.get()) return@execute
                val n = max(1, (SR * durMs) / 1000)
                val pcm = ShortArray(n)
                val durSec = durMs / 1000.0
                // Đuôi nhỏ dần tự nhiên (raised-cosine) ở 32% cuối cùng (>= 110ms cho âm dài) để âm luôn tan êm, không cắt cụt
                val tailSec = if (durMs >= 200) max(0.110, durSec * 0.34) else min(0.014, durSec * 0.35)
                for (i in 0 until n) {
                    val t = i.toDouble() / SR
                    val u = (t / durSec).coerceIn(0.0, 1.0)
                    val edgeIn = (t / 0.004).coerceIn(0.0, 1.0)
                    val rem = durSec - t
                    val edgeOut = if (rem < tailSec) {
                        val r = (rem / tailSec).coerceIn(0.0, 1.0)
                        0.5 - 0.5 * cos(r * PI)
                    } else 1.0
                    val raw = generator(i, t, u) * gain * edgeIn * edgeOut
                    val soft = tanh(raw)
                    pcm[i] = (soft * 32767.0).toInt().coerceIn(-32767, 32767).toShort()
                }
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val fmt = AudioFormat.Builder()
                    .setSampleRate(SR)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                val built = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(n * 2)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()
                built.write(pcm, 0, n)
                if (exclusiveIntro) {
                    var prevToFade: AudioTrack? = null
                    synchronized(introLock) {
                        if (myGen != introGen.get()) {
                            try { built.release() } catch (_: Throwable) {}
                            return@execute
                        }
                        prevToFade = swapActiveIntroLocked(built)
                        track = built
                        built.play()
                    }
                    fadeOutAndReleaseAsync(prevToFade)
                } else {
                    track = built
                    built.play()
                }
                Thread.sleep((durMs + 80).toLong())
            } catch (_: Throwable) {
            } finally {
                if (exclusiveIntro) {
                    var toRelease: AudioTrack? = null
                    synchronized(introLock) {
                        if (activeIntroTrack === track) {
                            toRelease = swapActiveIntroLocked(null)
                        }
                    }
                    if (toRelease != null) {
                        try { toRelease?.stop() } catch (_: Throwable) {}
                        try { toRelease?.release() } catch (_: Throwable) {}
                    }
                } else {
                    try {
                        track?.stop()
                        track?.release()
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    /** 0a. Tiếng cạch cơ học gọn sắc khi nhấn xuống nút đỏ "Giữ để khởi động". */
    fun playHoldPress() = playAsync(32, 0.72) { _, t, _ ->
        val envHi = exp(-t * 420.0)
        val envLo = exp(-t * 145.0)
        val hi = sin(2.0 * PI * 2650.0 * t) * 0.55 + sin(2.0 * PI * 4400.0 * t) * 0.35
        val lo = sin(2.0 * PI * 310.0 * t) * 0.55
        hi * envHi + lo * envLo
    }

    /** 0b. Tiếng khóa cơ học kép + âm trầm khởi nguồn khi giữ đủ 100%. */
    fun playHoldComplete() = playAsync(380, 0.78, exclusiveIntro = true) { _, t, _ ->
        val c1 = (sin(2.0 * PI * 2800.0 * t) * 0.5 + sin(2.0 * PI * 360.0 * t) * 0.5) * exp(-t * 320.0)
        val t2 = t - 0.028
        val c2 = if (t2 > 0) (sin(2.0 * PI * 3600.0 * t2) * 0.45 + sin(2.0 * PI * 520.0 * t2) * 0.45) * exp(-t2 * 260.0) else 0.0
        val subFreq = 105.0 + 55.0 * (1.0 - exp(-t * 8.0))
        val sub = sin(2.0 * PI * subFreq * t) * (1.0 - exp(-t * 45.0)) * exp(-t * 7.5) * 0.48
        c1 + c2 + sub
    }

    /** 1. Âm nền ấm áp nở ra rồi tan nhẹ khi logo "Yume." hiện dần trên nền đen. */
    fun playLogoBloom() = playAsync(940, 0.52, exclusiveIntro = true) { _, t, u ->
        val env = sin(u * PI).pow(1.45) * (1.0 - 0.25 * u)
        val s1 = sin(2.0 * PI * 130.81 * t) * 0.40
        val s2 = sin(2.0 * PI * 196.00 * t) * 0.30
        val s3 = sin(2.0 * PI * 293.66 * t) * 0.20
        val s4 = sin(2.0 * PI * 329.63 * t) * 0.14 * (0.6 + 0.4 * sin(2.0 * PI * 2.5 * t))
        (s1 + s2 + s3 + s4) * env
    }

    /** 2. Hiệu ứng hút từ tính chữ Y-u-m-e vào chấm đỏ kèm đuôi vang sóng tan dần (res/raw/sfx_letter_suck.wav). */
    fun playLetterSuck(ctx: Context) = playRawWav(ctx, R.raw.sfx_letter_suck, gain = 0.96f, exclusiveIntro = true)

    /** Phản hồi rung tinh tế cho mọi thao tác vuốt / chạm trong hoạt ảnh khởi động. */
    fun hapticTick(ctx: Context) = vibrateOneShot(ctx, 14L, 125)

    /** Phản hồi rung xác nhận gọn chắc cho các nút hành động chính (Xong / Chọn chế độ / Bắt đầu chụp). */
    fun hapticConfirm(ctx: Context) = vibrateOneShot(ctx, 22L, 185)

    /** Phản hồi rung va chạm đầm tay khi số 4 ngã xuống biến thành chữ A kèm bùng sáng đỏ. */
    @Suppress("DEPRECATION")
    fun hapticImpact(ctx: Context) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                val timings = longArrayOf(0L, 42L, 24L, 26L)
                val amps = intArrayOf(0, 255, 0, 145)
                vib.vibrate(VibrationEffect.createWaveform(timings, amps, -1))
            }
        } catch (_: Throwable) {
            vibrateOneShot(ctx, 48L, 255)
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrateOneShot(ctx: Context, ms: Long, amp: Int) {
        try {
            val vib = if (Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                vib.vibrate(VibrationEffect.createOneShot(ms, amp))
            }
        } catch (_: Throwable) {}
    }

    /** 4. Tiếng chấm đỏ rơi & gợn sóng từ file âm thanh tùy chỉnh của Operator (res/raw/sfx_dot_drop.wav). */
    fun playDotDropImpact(ctx: Context) = playRawWav(ctx, R.raw.sfx_dot_drop, gain = 1.0f, exclusiveIntro = true)

    /** 5. Chuông kính 2 nốt thanh lịch tan dần êm ái khi lời chào hiện lên. */
    fun playGreetingReveal() = playAsync(760, 0.54, exclusiveIntro = true) { _, t, _ ->
        val n1 = (sin(2.0 * PI * 659.25 * t) * 0.52 + sin(2.0 * PI * 1318.5 * t) * 0.16) * exp(-t * 6.2)
        val t2 = t - 0.11
        val n2 = if (t2 > 0) {
            (sin(2.0 * PI * 987.77 * t2) * 0.48 + sin(2.0 * PI * 1975.5 * t2) * 0.14) * exp(-t2 * 4.8)
        } else 0.0
        n1 + n2
    }

    /** 6. Tiếng tích tinh tế như xoay vòng khẩu độ khi chạm chọn ngôn ngữ. */
    fun playLangTick() = playAsync(38, 0.48) { _, t, _ ->
        (sin(2.0 * PI * 1480.0 * t) * 0.52 + sin(2.0 * PI * 2960.0 * t) * 0.20) * exp(-t * 175.0)
    }

    /** 7. Tiếng lướt mượt + nốt chuông êm tan dần khi chuyển giữa các màn giới thiệu tính năng (chống chồng tiếng). */
    fun playSlideWhoosh(slideIndex: Int) = playAsync(460, 0.52, exclusiveIntro = true) { i, t, u ->
        val whoosh = ((Random(i * 23 + slideIndex).nextDouble() * 2.0 - 1.0) * 0.08) * sin(u * PI).pow(1.6)
        val notes = doubleArrayOf(523.25, 587.33, 659.25, 783.99, 880.00)
        val f0 = notes[slideIndex.coerceIn(0, notes.lastIndex)]
        val f1 = f0 * 1.25
        val chime1 = sin(2.0 * PI * f0 * t) * exp(-t * 8.5) * 0.34
        val t2 = t - 0.052
        val chime2 = if (t2 > 0) sin(2.0 * PI * f1 * t2) * exp(-t2 * 6.8) * 0.28 else 0.0
        whoosh + chime1 + chime2
    }

    /** 8. Tiếng lật thẻ ảnh mượt + chuông sáng nhẹ tan dần khi vuốt chồng 3 bộ lọc màu AI (chống chồng tiếng). */
    fun playCardSwipe(cardIndex: Int) = playAsync(380, 0.54, exclusiveIntro = true) { i, t, u ->
        val flick = ((Random(i * 19 + cardIndex).nextDouble() * 2.0 - 1.0) * 0.12) * exp(-t * 36.0)
        val freqs = doubleArrayOf(523.25, 659.25, 783.99)
        val f = freqs[cardIndex % 3]
        val bell = (sin(2.0 * PI * f * t) * 0.46 + sin(2.0 * PI * f * 2.0 * t) * 0.12) * exp(-t * 8.8) * (1.0 - 0.18 * u)
        flick + bell
    }

    /** 9. Hợp âm kết ấm áp, tan dần êm ái ở màn hình đen lời chúc trước khi vào camera. */
    fun playClosingChord() = playAsync(1450, 0.56, exclusiveIntro = true) { _, t, u ->
        val env = (1.0 - exp(-t * 6.5)) * exp(-t * 1.85) * (1.0 - 0.12 * u)
        val a = sin(2.0 * PI * 220.00 * t) * 0.28
        val e = sin(2.0 * PI * 329.63 * t) * 0.24
        val gs = sin(2.0 * PI * 415.30 * t) * 0.18
        val b = sin(2.0 * PI * 493.88 * t) * 0.16
        val e5 = sin(2.0 * PI * 659.25 * t) * 0.11
        (a + e + gs + b + e5) * env
    }

    /** 10. Âm báo nhẹ thân thiện tan dần khi mở bước Nhận cập nhật (QR). */
    fun playUpdatePopup() = playAsync(520, 0.50, exclusiveIntro = true) { _, t, _ ->
        val n1 = sin(2.0 * PI * 587.33 * t) * exp(-t * 8.8) * 0.38
        val t2 = t - 0.080
        val n2 = if (t2 > 0) sin(2.0 * PI * 880.00 * t2) * exp(-t2 * 6.5) * 0.42 else 0.0
        n1 + n2
    }

    /** 11. Tiếng màn trập cơ khí Hasselblad giòn đầm + đuôi ngân tan dần khi chọn chế độ XPan / X2D. */
    fun playModeSelect() = playAsync(560, 0.72, exclusiveIntro = true) { i, t, _ ->
        val click1 = (sin(2.0 * PI * 1950.0 * t) * 0.5 + sin(2.0 * PI * 360.0 * t) * 0.5) * exp(-t * 240.0)
        val t2 = t - 0.036
        val click2 = if (t2 > 0) (sin(2.0 * PI * 2400.0 * t2) * 0.42 + ((Random(i * 13).nextDouble() * 2.0 - 1.0) * 0.22)) * exp(-t2 * 190.0) else 0.0
        val ring = (sin(2.0 * PI * 440.0 * t) * 0.26 + sin(2.0 * PI * 659.25 * t) * 0.20) * (1.0 - exp(-t * 24.0)) * exp(-t * 5.2)
        click1 + click2 + ring
    }

    /** 12. Âm trầm va chạm + tia sáng đỏ bùng nở khi 4I biến hình thành AI trong mục Đáng chú ý. */
    fun playAiMorphImpact() = playAsync(880, 0.80, exclusiveIntro = true) { _, t, u ->
        val thudFreq = 118.0 * exp(-t * 9.5) + 46.0
        val thud = sin(2.0 * PI * thudFreq * t) * exp(-t * 8.2) * 0.72
        val snap = (sin(2.0 * PI * 1850.0 * t) * 0.32 + sin(2.0 * PI * 3200.0 * t) * 0.18) * exp(-t * 95.0)
        val bloomEnv = (1.0 - exp(-t * 14.0)) * exp(-t * 3.1) * (1.0 - 0.18 * u)
        val shimmer = (
            sin(2.0 * PI * 293.66 * t) * 0.24 +
            sin(2.0 * PI * 440.00 * t) * 0.20 +
            sin(2.0 * PI * 587.33 * t) * 0.14
        ) * bloomEnv
        thud + snap + shimmer
    }
}
