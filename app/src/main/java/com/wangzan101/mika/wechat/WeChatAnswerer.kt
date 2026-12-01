package com.wangzan101.mika.wechat

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Point
import android.media.AudioManager
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import kotlinx.coroutines.runBlocking

/**
 * 微信接听。
 *
 * 实测(3.24,HONOR 70):微信通话页 VideoActivity 基本不暴露无障碍节点——整份 UI dump 里
 * 「接听」只出现 1 次、「挂断」0 次,根节点是 `null b=0,0,0,0`。所以节点点击只当快路径,
 * 可靠路径是:截屏找底部绿色「接听」圆钮 → 点它 → 用 AudioManager.mode 确认真的接通。
 */
object WeChatAnswerer {
    data class Result(val ok: Boolean, val code: String, val detail: String = "")

    private const val PKG = "com.tencent.mm"
    private val ANSWER = listOf("接听", "接听电话", "接听语音", "接听语音通话", "Answer")
    private val LIVE = listOf("挂断", "静音", "免提", "扬声器", "Hang up")

    /** 只在下 40% 找绿色按钮,避开头像/背景里的绿色。 */
    private const val BOTTOM_FROM = 0.60f

    fun answer(context: Context): Result {
        val svc = ScreenAccessibility.instance.value
            ?: return Result(false, "WX_A11Y_TREE_EMPTY", "无障碍服务未连接")

        // ① 快路径:等通话窗口就绪,能点到「接听」节点就直接点
        //    注意来电可能只显示左下角「等待接听」悬浮条(独立窗口),所以要遍历所有微信窗口
        val node = waitAnswerNode(svc, 1500)
        if (node != null) {
            log(context, "node found, click")
            val target = clickableAncestor(node) ?: node
            val clicked = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            if (clicked && waitLive(context, svc, 5_000)) return Result(true, "")
            log(context, "node click not confirmed")
        }

        // ② 先点实测可用的固定点
        val fixed = fixedAnswerPoint(context)
        log(context, "tap src=fixed x=" + fixed.x + " y=" + fixed.y)
        if (tap(svc, fixed.x, fixed.y) && waitLive(context, svc, 5_000)) return Result(true, "")
        log(context, "tap not confirmed src=fixed")

        // ③ 固定点没成,再截屏按微信绿找接听圆钮
        val vision = greenAnswerPoint(context)
        if (vision != null) {
            log(context, "tap src=vision x=" + vision.x + " y=" + vision.y)
            if (tap(svc, vision.x, vision.y) && waitLive(context, svc, 5_000)) return Result(true, "")
            log(context, "tap not confirmed src=vision")
        }
        dumpWindows(svc, context)
        return Result(false, "WX_ANSWER_UNCONFIRMED", "点击后没进入通话态")
    }

    /** 轮询等「接听」节点出现;遍历所有微信窗口(全屏通话页 / 聊天里的「等待接听」悬浮条)。 */
    private fun waitAnswerNode(svc: AccessibilityService, timeoutMs: Long): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            for (root in wechatRoots(svc)) {
                find(root, ANSWER)?.let { return it }
            }
            Thread.sleep(150)
        }
        return null
    }

    private fun wechatRoots(svc: AccessibilityService): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        for (w in svc.windows) {
            val r = runCatching { w.root }.getOrNull() ?: continue
            if (r.packageName?.toString() != PKG) continue
            if (r.childCount > 0 || r.className != null) out.add(r)
        }
        if (out.isEmpty()) {
            runCatching { svc.rootInActiveWindow }.getOrNull()
                ?.takeIf { it.packageName?.toString() == PKG }?.let { out.add(it) }
        }
        return out
    }

    /**
     * 截一张屏,在下 40% 里找微信绿(#07C160 附近)像素,取质心当接听键中心。
     * 防截屏窗口或截不到时返回 null,由固定点兜底。
     */
    private fun greenAnswerPoint(context: Context): Point? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val svc = ScreenAccessibility.instance.value ?: return null
        val shot = runCatching { runBlocking { svc.takeMainScreenshot() } }.getOrNull()
        if (shot !is ScreenAccessibility.MainShot.Ok) {
            log(context, "vision shot unavailable: " + shot?.javaClass?.simpleName)
            return null
        }
        val bmp: Bitmap = shot.bitmap
        return try {
            val w = bmp.width
            val h = bmp.height
            val y0 = (h * BOTTOM_FROM).toInt()
            var sumX = 0L
            var sumY = 0L
            var n = 0
            var y = y0
            while (y < h) {
                var x = 0
                while (x < w) {
                    val c = bmp.getPixel(x, y)
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (g >= 140 && g - r >= 55 && g - b >= 40 && r <= 130) {
                        sumX += x
                        sumY += y
                        n++
                    }
                    x += 4
                }
                y += 4
            }
            if (n < 120) {
                log(context, "vision green too few n=" + n)
                return null
            }
            Point((sumX / n).toInt(), (sumY / n).toInt()).also {
                log(context, "vision green x=" + it.x + " y=" + it.y + " n=" + n)
            }
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    /**
     * 固定兜底点:微信来电「接听」在 HONOR 70 上实测约 (0.79w, 0.83h)。
     * 必须用「真实屏幕」尺寸:resources.displayMetrics 给的是应用窗口(1080x2195),
     * 比整屏(1080x2400)矮——按它算会点偏约 180px,这正是以前「手势兜底也失败」的原因。
     */
    private fun fixedAnswerPoint(context: Context): Point {
        val p = realScreenSize(context)
        return Point((p.x * 0.79f).toInt(), (p.y * 0.83f).toInt())
    }

    @Suppress("DEPRECATION")
    private fun realScreenSize(context: Context): Point {
        val dm = android.util.DisplayMetrics()
        val wm = context.getSystemService(android.view.WindowManager::class.java)
        wm?.defaultDisplay?.getRealMetrics(dm)
        if (dm.widthPixels > 0 && dm.heightPixels > 0) return Point(dm.widthPixels, dm.heightPixels)
        val m = context.resources.displayMetrics
        return Point(m.widthPixels, m.heightPixels)
    }

    private fun tap(svc: AccessibilityService, x: Int, y: Int): Boolean {
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        return runCatching { svc.dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    /** 接通判据:AudioManager 进入通话模式,或通话页出现挂断/静音/免提。 */
    private fun waitLive(context: Context, svc: AccessibilityService, timeoutMs: Long): Boolean {
        val am = context.getSystemService(AudioManager::class.java)
        val end = System.currentTimeMillis() + timeoutMs
        var mode = -1
        while (System.currentTimeMillis() < end) {
            mode = am?.mode ?: -1
            if (mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL) {
                log(context, "live mode=" + mode)
                return true
            }
            val root = runCatching { svc.rootInActiveWindow }.getOrNull()
            if (root != null && find(root, LIVE) != null) {
                log(context, "live by node mode=" + mode)
                return true
            }
            Thread.sleep(120)
        }
        log(context, "live timeout mode=" + mode)
        return false
    }

    private fun find(root: AccessibilityNodeInfo, words: List<String>): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var guard = 0
        while (queue.isNotEmpty() && guard < 3000) {
            guard++
            val n = queue.removeFirst()
            val text = (n.text?.toString().orEmpty()) + " " + (n.contentDescription?.toString().orEmpty())
            if (words.any { text.contains(it) }) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    /** 失败时把无障碍能看到的所有窗口树落盘,便于按真实节点改规则。 */
    private fun dumpWindows(svc: AccessibilityService, context: Context) {
        runCatching {
            val sb = StringBuilder()
            for (w in svc.windows) {
                val r = w.root ?: continue
                val pkg = r.packageName?.toString().orEmpty()
                if (!pkg.contains("tencent") && !pkg.contains("hihonor") && !pkg.contains("systemui")) continue
                sb.append("WINDOW pkg=").append(pkg).append(" type=").append(w.type).append(" title=").append(w.title).append('\n')
                fun walk(n: AccessibilityNodeInfo, d: Int) {
                    if (sb.length > 80_000 || d > 20) return
                    val b = android.graphics.Rect(); n.getBoundsInScreen(b)
                    sb.append("  ".repeat(d)).append(n.className?.toString()?.substringAfterLast('.')).append(" b=").append(b.left).append(',').append(b.top).append(',').append(b.right).append(',').append(b.bottom)
                    if (n.isClickable) sb.append(" click=1")
                    n.text?.toString()?.takeIf { it.isNotEmpty() }?.let { sb.append(" text=").append(it.take(40)) }
                    n.contentDescription?.toString()?.takeIf { it.isNotEmpty() }?.let { sb.append(" desc=").append(it.take(40)) }
                    sb.append('\n')
                    for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, d + 1) }
                }
                walk(r, 0)
            }
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-ui.log").appendText("=== answer-dump " + System.currentTimeMillis() + " ===\n" + sb + "\n")
        }
    }

    private fun clickableAncestor(start: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var n: AccessibilityNodeInfo? = start
        var depth = 0
        while (n != null && depth < 6) {
            if (n.isClickable) return n
            n = n.parent
            depth++
        }
        return null
    }

    private fun log(context: Context, line: String) {
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "wechat-call.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }
}
