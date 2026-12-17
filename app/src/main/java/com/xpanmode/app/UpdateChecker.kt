package com.xpanmode.app

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Kiểm tra bản phát hành mới nhất từ GitHub Releases (minhdat5122010-dev/XPAN-MODE).
 * - Chỉ phản hồi khi có bản Publish Release chính thức (/releases/latest); bỏ qua push test, Draft và Pre-release.
 * - Dùng thuần HttpURLConnection + JSONObject: không thêm thư viện ngoài, tương thích 100% R8 Full Mode.
 */
object UpdateChecker {
    private const val REPO = "minhdat5122010-dev/XPAN-MODE."
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private val checkedThisSession = AtomicBoolean(false)

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val inFlight = AtomicBoolean(false)
    @Volatile private var dialogShowing = false

    private data class ReleaseInfo(
        val key: String,
        val versionCode: Long?,
        val versionName: String,
        val changelog: String,
        val downloadUrl: String
    )

    fun checkAuto(activity: Activity) = check(activity, manual = false)

    fun checkManual(activity: Activity) {
        Toast.makeText(activity, tr("Đang kiểm tra cập nhật…"), Toast.LENGTH_SHORT).show()
        check(activity, manual = true)
    }

    private fun check(activity: Activity, manual: Boolean) {
        if (dialogShowing) return
        if (!manual && hasActiveIntro(activity)) return
        if (!manual && !checkedThisSession.compareAndSet(false, true)) return
        val sp = activity.getSharedPreferences("xpan_update", Activity.MODE_PRIVATE)
        if (!inFlight.compareAndSet(false, true)) return

        val pkgInfo = try {
            activity.packageManager.getPackageInfo(activity.packageName, 0)
        } catch (_: Throwable) {
            inFlight.set(false)
            return
        }
        val currentCode = pkgInfo.longVersionCode
        val currentName = (pkgInfo.versionName ?: "").trim()

        io.execute {
            val info = try {
                fetchLatestRelease()
            } finally {
                inFlight.set(false)
            }
            if (info == null) {
                if (!manual) checkedThisSession.set(false)
                if (manual) {
                    main.post {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            Toast.makeText(activity, tr("Không thể kiểm tra cập nhật lúc này"), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                return@execute
            }


            val isNewer = isRemoteNewer(info, currentCode, currentName)
            val skippedKey = sp.getString("skipped_key", null)

            main.postDelayed({
                if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                if (!manual && hasActiveIntro(activity)) return@postDelayed
                if (isNewer && (manual || info.key != skippedKey)) {
                    showUpdateDialog(activity, currentName, info) {
                        sp.edit().putString("skipped_key", info.key).apply()
                    }
                } else if (manual) {
                    Toast.makeText(activity, tr("Bạn đang dùng phiên bản mới nhất"), Toast.LENGTH_SHORT).show()
                }
            }, if (manual) 0L else 900L)
        }
    }

    private fun hasActiveIntro(activity: Activity): Boolean {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return false
        for (i in 0 until content.childCount) {
            val child = content.getChildAt(i)
            if (child is LaunchIntroView || child is LaunchIntroNoelView) return true
            if (child is ViewGroup) {
                for (j in 0 until child.childCount) {
                    val sub = child.getChildAt(j); if (sub is LaunchIntroView || sub is LaunchIntroNoelView) return true
                }
            }
        }
        return false
    }

    private fun isRemoteNewer(info: ReleaseInfo, currentCode: Long, currentName: String): Boolean {
        val rc = info.versionCode
        if (rc != null) return rc > currentCode
        val remoteNums = extractVersionTuple(info.key).ifEmpty { extractVersionTuple(info.versionName) }
        val localNums = extractVersionTuple(currentName)
        if (remoteNums.isEmpty() || localNums.isEmpty()) return false
        val len = maxOf(remoteNums.size, localNums.size)
        for (i in 0 until len) {
            val r = remoteNums.getOrElse(i) { 0 }
            val l = localNums.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun extractVersionTuple(text: String): List<Int> =
        Regex("""\d+""").findAll(text).mapNotNull { it.value.toIntOrNull() }.toList()

    private fun fetchLatestRelease(): ReleaseInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(API_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "HassleKam-Android")
            }
            if (conn.responseCode != 200) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) return null

            val tag = json.optString("tag_name", "").trim()
            if (tag.isEmpty()) return null
            val remoteCode = parseVersionCode(tag)
            val title = json.optString("name", tag).trim().ifEmpty { tag }
            val notes = json.optString("body", "").trim()
            val htmlUrl = json.optString("html_url", "https://github.com/$REPO/releases/latest")

            var apkUrl = htmlUrl
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.optJSONObject(i) ?: continue
                    val name = a.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        val dl = a.optString("browser_download_url", "")
                        if (dl.isNotEmpty()) {
                            apkUrl = dl
                            break
                        }
                    }
                }
            }
            ReleaseInfo(tag, remoteCode, title, notes, apkUrl)
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // Nhận diện versionCode ở cuối tag dạng "v7.0-beta5-66", "r66", "v66" (số >= 10)
    private fun parseVersionCode(tag: String): Long? {
        val m = Regex("""(?:^|[-_vVrR])(\d{2,})$""").find(tag.trim()) ?: return null
        return m.groupValues[1].toLongOrNull()
    }

    private fun showUpdateDialog(
        activity: Activity,
        currentName: String,
        info: ReleaseInfo,
        onSkip: () -> Unit
    ) {
        if (dialogShowing) return
        dialogShowing = true
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()

        val dlg = Dialog(activity)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.setOnDismissListener { dialogShowing = false }

        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(20f), dp(22f), dp(18f))
            background = GradientDrawable().apply {
                setColor(0xFF141518.toInt())
                cornerRadius = 22f * d
                setStroke(dp(1f), 0xFF2E3036.toInt())
            }
        }

        val badge = TextView(activity).apply {
            text = tr("Có bản cập nhật mới").uppercase()
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.12f
            setTextColor(0xFFF47B20.toInt())
        }
        card.addView(badge)

        val title = TextView(activity).apply {
            text = info.versionName
            textSize = 19f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            setPadding(0, dp(4f), 0, dp(2f))
        }
        card.addView(title)

        if (currentName.isNotEmpty()) {
            val verRow = TextView(activity).apply {
                text = "$currentName  →  ${info.versionName}"
                textSize = 12f
                setTextColor(0xFF9AA0A6.toInt())
                setPadding(0, 0, 0, dp(12f))
            }
            card.addView(verRow)
        }

        val notesBox = ScrollView(activity).apply {
            background = GradientDrawable().apply {
                setColor(0xFF1B1D22.toInt())
                cornerRadius = 14f * d
                setStroke(dp(1f), 0xFF282B32.toInt())
            }
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
        }
        val notesTv = TextView(activity).apply {
            text = info.changelog.ifEmpty { tr("Đã có bản phát hành mới trên GitHub.") }
            textSize = 13f
            setLineSpacing(dp(2f).toFloat(), 1.15f)
            setTextColor(0xFFD8DCE2.toInt())
        }
        notesBox.addView(notesTv)
        val maxNotesH = (activity.resources.displayMetrics.heightPixels * 0.36f).toInt().coerceAtLeast(dp(80f))
        card.addView(notesBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxNotesH))

        val btnRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(16f), 0, 0)
        }

        val laterBtn = TextView(activity).apply {
            text = tr("Để sau")
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFFB5BAC2.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            background = GradientDrawable().apply {
                setColor(0xFF22252B.toInt())
                cornerRadius = 20f * d
            }
            setOnClickListener {
                onSkip()
                dlg.dismiss()
            }
        }
        btnRow.addView(laterBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(10f)
        })

        val updateBtn = TextView(activity).apply {
            text = tr("Cập nhật ngay")
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(20f), dp(10f), dp(20f), dp(10f))
            background = GradientDrawable().apply {
                setColor(0xFFF47B20.toInt())
                cornerRadius = 20f * d
            }
            setOnClickListener {
                dlg.dismiss()
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.downloadUrl)))
                }
            }
        }
        btnRow.addView(updateBtn)
        card.addView(btnRow)

        val dlgW = (activity.resources.displayMetrics.widthPixels * 0.62f).toInt()
            .coerceIn(dp(300f), dp(460f))
        dlg.setContentView(card, ViewGroup.LayoutParams(dlgW, ViewGroup.LayoutParams.WRAP_CONTENT))
        dlg.show()
    }
}
