package com.wangzan101.mika.wechat

import com.wangzan101.mika.compat.AndroidCompat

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
 * 实测(3.24/3.25,HONOR 70):微信通话页 VideoActivity 基本不暴露无障碍节点——整份 UI dump 里
 * 「接听」只出现 1 次、「挂断」0 次,根节点是 `null b=0,0,0,0`。所以节点点击只当快路径,
 * 可靠路径依然是「点屏幕」。
 *
 * 3.25 的兜底是写死的 (0.79w,0.83h);这里改成候选序列:截屏认出来的绿钮 → 这台机器上次
 * 点成功的位置 → 默认相对位置,并记住成功点([WeChatAnswerPlan]/[WeChatCallPrefs])。
 */
object WeChatAnswerer {
    data class Result(
        val ok: Boolean,
        val code: String,
        val detail: String = "",
        val source: TapSource? = null,
        /** 这通是不是视频来电:视频要用听筒播报,否则扬声器会被微信的 AEC 抹掉。 */
        val video: Boolean = false,
    )

    private const val PKG = "com.tencent.mm"
    private val ANSWER = listOf("接听", "接听电话", "接听语音", "接听语音通话", "Answer")
    private val LIVE = listOf("挂断", "静音", "免提", "扬声器", "Hang up")

    /** 来电页出现这些字,基本可以认定是视频来电。 */
    private val VIDEO_INVITE = listOf("视频通话", "视频来电", "邀请你视频")

    /** 视频通话页上的摄像头控件(真机没实测过,先按常见文案认,认不到就把节点落盘再改)。 */
    private val CAMERA_OFF = listOf("关闭摄像头", "关闭视频", "关摄像头", "关闭相机", "摄像头关闭", "视频已关闭")

    /** 可能是摄像头开关的按钮文案(点一下会切换状态)。 */
    private val CAMERA_TOGGLE = listOf("摄像头", "切换摄像头", "相机")

    /** 这些绝不能点:挂断、接听、静音、免提之类。 */
    private val CALL_DENY = listOf("挂断", "接听", "静音", "免提", "扬声器", "结束", "退出", "Answer", "Hang up")

    /** 截屏抽样的步长:4 像素一格,1080 宽即 270 列,够认出圆钮又不太慢。 */
    private const val SAMPLE_STEP = 4

    fun answer(context: Context): Result {
        val svc = ScreenAccessibility.instance.value
            ?: return Result(false, "WX_A11Y_TREE_EMPTY", "无障碍服务未连接")
        // 视频来电:用户关掉「视频也代接」时原样响铃,不去碰它
        val prefs = WeChatCallPrefs.forContext(context)
        val videoInvite = videoInvitePresent(svc)
        if (!prefs.answerVideo && videoInvite) {
            // 视频不代接:直接挂断,并按设置回一句文字(见 WeChatVideoDecline)
            val result = WeChatVideoDecline.handle(context, prefs.videoReplyText)
            return Result(false, "WX_VIDEO_DECLINED", "已挂断：" + result.replied)
        }

        // ① 快路径:等通话窗口就绪,能点到「接听」节点就直接点
        //    注意来电可能只显示左下角「等待接听」悬浮条(独立窗口),所以要遍历所有微信窗口
        val node = waitAnswerNode(svc, 1500)
        if (node != null) {
            log(context, "node found, click")
            val target = clickableAncestor(node) ?: node
            val clicked = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
            if (clicked && waitLive(context, svc, 5_000)) {
                val videoSeen = videoInvite || afterAnswered(context, svc)
                return Result(true, "", video = videoSeen)
            }
            log(context, "node click not confirmed")
        }

        // ② 按候选顺序点:认出来的绿钮 → 学到的位置 → 默认位置
        val size = realScreenSize(context)
        val vision = greenAnswerPoint(context, size)?.let { TapPoint(it.x, it.y) }
        val plan = WeChatAnswerPlan.candidates(
            ScreenSize(size.x, size.y),
            prefs.learnedPoint,
            vision,
        )
        log(context, "plan size=${size.x}x${size.y} vision=$vision learned=${prefs.learnedPoint} n=${plan.size}")
        for (candidate in plan) {
            val p = candidate.point
            log(context, "tap src=${candidate.source} x=${p.x} y=${p.y}")
            if (tap(svc, p.x, p.y) && waitLive(context, svc, 5_000)) {
                // 成功就记住:下次即便截屏被挡也能一次点中
                prefs.rememberAnswer(ScreenSize(size.x, size.y), p)
                log(context, "answered src=${candidate.source}")
                val videoSeen = videoInvite || afterAnswered(context, svc)
                return Result(true, "", source = candidate.source, video = videoSeen)
            }
            log(context, "tap not confirmed src=${candidate.source}")
        }
        dumpWindows(svc, context)
        return Result(false, "WX_ANSWER_UNCONFIRMED", "候选点都点过,仍未进入通话态")
    }

    /** 现在还有微信通话页吗:延迟等待之后、真要动手之前用它确认一遍。 */
    /**
     * 等微信通话页出现再决定要不要代接:来电弹出来到页面渲染完常常要一两秒,只查一次会误判成「没有通话页」而跳过。
     * 等待期间一旦进了通话态(用户自己接了),立刻停下返回 false,不再去点。
     */
    fun waitCallPage(am: android.media.AudioManager?, timeoutMs: Long = 3_500): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val mode = am?.mode ?: -1
            if (mode == android.media.AudioManager.MODE_IN_CALL ||
                mode == android.media.AudioManager.MODE_IN_COMMUNICATION
            ) {
                return false
            }
            if (callPagePresent()) return true
            Thread.sleep(120)
        }
        return callPagePresent()
    }

    fun callPagePresent(): Boolean {
        val svc = ScreenAccessibility.instance.value ?: return false
        for (root in wechatRoots(svc)) {
            if (find(root, ANSWER) != null || find(root, LIVE) != null) return true
        }
        return false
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
     * 截一张屏,按连通域找微信绿(#07C160 附近)的接听圆钮,取这一块的中心。
     * 防截屏窗口或截不到时返回 null,由学到的/默认的点兜底。
     */
    private fun greenAnswerPoint(context: Context, size: Point): Point? {
        if (!AndroidCompat.supportsAccessibilityScreenshot()) return null
        val svc = ScreenAccessibility.instance.value ?: return null
        val shot = runCatching { runBlocking { svc.takeMainScreenshot() } }.getOrNull()
        if (shot !is ScreenAccessibility.MainShot.Ok) {
            log(context, "vision shot unavailable: " + shot?.javaClass?.simpleName)
            return null
        }
        val bmp: Bitmap = shot.bitmap
        return try {
            val grid = WeChatGrid(bmp.width / SAMPLE_STEP, bmp.height / SAMPLE_STEP)
            val blob = WeChatGreenFinder.find(grid) { gx, gy ->
                isWeChatGreen(bmp.getPixel(gx * SAMPLE_STEP, gy * SAMPLE_STEP))
            }
            if (blob == null) {
                log(context, "vision no blob")
                return null
            }
            Point(blob.centerX * SAMPLE_STEP, blob.centerY * SAMPLE_STEP).also {
                log(context, "vision blob x=${it.x} y=${it.y} n=${blob.count} aspect=${blob.aspect} fill=${blob.fill}")
            }
        } finally {
            runCatching { bmp.recycle() }
        }
    }

    /** 微信绿 #07C160 及其抗锯齿/阴影版本。 */
    private fun isWeChatGreen(color: Int): Boolean {
        val r = (color shr 16) and 0xFF
        val g = (color shr 8) and 0xFF
        val b = color and 0xFF
        return g >= 140 && g - r >= 55 && g - b >= 40 && r <= 130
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

    /**
     * 按像素关摄像头:截屏 → 在按钮那一排找最右边的白色圆钮 → 点它 → 再截屏复查自拍画面是不是黑掉了。
     *
     * 只点这一排的白色圆钮,红色挂断在更下面一行,不会误触;三颗钮(麦克风/扬声器/摄像头)里
     * 就算猜错也是把麦克风或扬声器切了,不会挂断。
     */
    private fun turnCameraOffByPixels(context: Context, svc: AccessibilityService): Boolean {
        val a11y = ScreenAccessibility.instance.value ?: return false

        fun shot(): android.graphics.Bitmap? {
            val s = runCatching { runBlocking { a11y.takeMainScreenshot() } }.getOrNull()
            return (s as? ScreenAccessibility.MainShot.Ok)?.bitmap
        }

        fun bright(bmp: android.graphics.Bitmap, x: Int, y: Int): Float {
            val p = bmp.getPixel(x, y)
            return (android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p)) / (3f * 255f)
        }

        // ① 等响铃页过去(底部不再有绿色接听)
        var frame = shot()
        val waitUntil = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < waitUntil) {
            val f = frame
            if (f != null && !hasAnswerButton(f)) break
            Thread.sleep(250)
            frame = shot()
        }
        val settled = frame
        if (settled == null) {
            log(context, "camera vision: no frame")
            return false
        }

        // ② 接通后是全屏视频、控件条是隐藏的:先点屏幕中间把控件唤出来
        log(context, "camera vision: reveal controls")
        tap(svc, settled.width / 2, (settled.height * 0.45f).toInt())
        Thread.sleep(600)
        var shown = shot() ?: return false

        // ③ 控件出来后在按钮那一排找最右侧的白圆钮(摄像头),找不到就用实测固定点
        val hit = WeChatVideoControls.cameraPoint(shown.width, shown.height) { x, y ->
            val p = shown.getPixel(x, y)
            WeChatVideoControls.isButtonWhite(
                android.graphics.Color.red(p),
                android.graphics.Color.green(p),
                android.graphics.Color.blue(p),
            )
        } ?: WeChatVideoControls.cameraPointFixed(shown.width, shown.height)
        val circleBefore = WeChatVideoControls.circleBrightness(shown.width, shown.height) { x, y -> bright(shown, x, y) }
        log(context, "camera vision src=" + hit.source + " x=" + hit.x.toInt() + " y=" + hit.y.toInt() + " circle-before=" + circleBefore)

        repeat(2) { attempt ->
            if (!tap(svc, hit.x.toInt(), hit.y.toInt())) {
                log(context, "camera vision: tap failed attempt=" + (attempt + 1))
                return false
            }
            Thread.sleep(900)
            val after = shot() ?: return true
            val circleAfter = WeChatVideoControls.circleBrightness(after.width, after.height) { x, y -> bright(after, x, y) }
            val off = circleAfter < circleBefore - 0.12f
            log(context, "camera vision circle-after=" + circleAfter + " off=" + off + " attempt=" + (attempt + 1))
            if (off) return true
            // 控件可能又被自动收起了,再唤一次
            tap(svc, after.width / 2, (after.height * 0.45f).toInt())
            Thread.sleep(400)
        }
        captureCallScreen(context)
        return false
    }

    /** 还在响铃页吗:底部有微信绿(接听键)。 */
    private fun hasAnswerButton(bmp: android.graphics.Bitmap): Boolean {
        val top = (bmp.height * 0.63f).toInt()
        val bottom = (bmp.height * 0.72f).toInt()
        var y = top
        while (y < bottom) {
            var x = 0
            while (x < bmp.width) {
                if (isWeChatGreen(bmp.getPixel(x, y))) return true
                x += 10
            }
            y += 10
        }
        return false
    }

    /** 右上角自拍预览区里「亮点」占比:关摄像头后应明显下降。 */

    /** 右上角自拍预览区里「亮点」占比:关摄像头后应明显下降。 */
    private fun brightRatio(bmp: android.graphics.Bitmap, width: Int, height: Int): Float {
        val left = (width * 0.66f).toInt()
        val right = (width * 0.99f).toInt()
        val top = (height * 0.10f).toInt()
        val bottom = (height * 0.28f).toInt()
        var bright = 0
        var total = 0
        var x = left
        while (x < right) {
            var y = top
            while (y < bottom) {
                val p = bmp.getPixel(x, y)
                if (android.graphics.Color.red(p) + android.graphics.Color.green(p) + android.graphics.Color.blue(p) > 360) bright++
                total++
                y += 8
            }
            x += 8
        }
        return if (total == 0) 0f else bright.toFloat() / total
    }

    /** 把当前通话页截图存到 files 目录,给「按像素定位摄像头按钮」做依据。 */
    private fun captureCallScreen(context: Context) {
        runCatching {
            val svc = ScreenAccessibility.instance.value ?: return
            val a11y = ScreenAccessibility.instance.value ?: return
            val shot = runBlocking { a11y.takeMainScreenshot() }
            if (shot !is ScreenAccessibility.MainShot.Ok) {
                log(context, "screen capture unavailable: " + shot.javaClass.simpleName)
                return
            }
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            val file = java.io.File(dir, "videocall-" + System.currentTimeMillis() + ".png")
            java.io.FileOutputStream(file).use { out ->
                shot.bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, out)
            }
            log(context, "screen saved=" + file.name + " " + shot.bitmap.width + "x" + shot.bitmap.height)
        }.onFailure { log(context, "screen capture failed: " + it.javaClass.simpleName) }
    }

    /** 给会话层用:现在响铃页是不是视频来电(视频要走「挂断+回复」)。 */
    fun videoInviteNow(): Boolean {
        val svc = ScreenAccessibility.instance.value ?: return false
        return videoInvitePresent(svc)
    }

    /** 来电页是不是视频:视频来电页会有「视频通话」这类字。 */
    private fun videoInvitePresent(svc: AccessibilityService): Boolean {
        for (root in wechatRoots(svc)) {
            if (find(root, VIDEO_INVITE) != null) return true
        }
        return false
    }

    /**
     * 接起来之后:如果是视频通话,把摄像头关掉。
     *
     * 判定靠「通话页上有没有摄像头控件」——语音通话页没有,所以不会误伤。
     * 微信的控件文案会随版本变,认不到就只落盘节点(wechat-ui.log),下次照着改候选词,
     * 绝不瞎点:挂断/接听/静音/免提这些词一律跳过。
     */
    /**
     * 接起来之后:如果是视频通话,把摄像头关掉;顺便告诉调用方这通是不是视频。
     *
     * 判定不靠通知文字(有时只拿到「窗口检测」),而是看**通话页上那颗摄像头圆钮亮不亮**:
     * 视频页在这一排有白底圆钮,语音页没有。认不到就当语音处理,不乱点。
     */
    private fun afterAnswered(context: Context, svc: AccessibilityService): Boolean {
        val prefs = WeChatCallPrefs.forContext(context)
        val roots = wechatRoots(svc)
        val camera = ArrayList<Pair<String, AccessibilityNodeInfo>>()
        for (root in roots) collectCameraCandidates(root, camera, 0)
        val byNodes = camera.isNotEmpty()
        log(context, "after answer camera-candidates=" + camera.size)
        if (byNodes) for ((label, _) in camera) log(context, "camera candidate=" + label)
        val offByPixels = when {
            !prefs.cameraOffOnVideo -> {
                log(context, "camera off disabled by user")
                byNodes
            }
            byNodes -> {
                // 无障碍能读到摄像头控件时按文案点(个别机型/版本会暴露)
                val ordered = camera.sortedBy { (label, _) ->
                    when {
                        CAMERA_OFF.any { label.contains(it) } -> 0
                        CAMERA_TOGGLE.any { label.contains(it) } -> 1
                        else -> 2
                    }
                }
                var handled = false
                for ((label, node) in ordered) {
                    if (CALL_DENY.any { label.contains(it) }) continue
                    if (CAMERA_OFF.any { label.contains(it) }) {
                        log(context, "camera already off (" + label + ")")
                        handled = true
                        break
                    }
                    val target = clickableAncestor(node) ?: node
                    val clicked = runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CLICK) }.getOrDefault(false)
                    log(context, "camera tap label=" + label + " clicked=" + clicked)
                    if (clicked && cameraLooksOff(svc)) {
                        log(context, "camera off confirmed")
                        handled = true
                        break
                    }
                }
                handled
            }
            else -> turnCameraOffByPixels(context, svc)
        }
        if (!byNodes && !offByPixels) captureCallScreen(context)
        return byNodes || offByPixels
    }

    /** 把像摄像头开关的节点收集起来(label, node),label = text 或 desc。 */
    private fun collectCameraCandidates(n: AccessibilityNodeInfo, out: MutableList<Pair<String, AccessibilityNodeInfo>>, depth: Int) {
        if (depth > 20 || out.size >= 24) return
        val text = n.text?.toString()?.trim().orEmpty()
        val desc = n.contentDescription?.toString()?.trim().orEmpty()
        val label = text.ifEmpty { desc }
        if (label.isNotEmpty() && (CAMERA_OFF.any { label.contains(it) } || CAMERA_TOGGLE.any { label.contains(it) })) {
            out.add(label to n)
        }
        for (i in 0 until n.childCount) {
            val child = runCatching { n.getChild(i) }.getOrNull() ?: continue
            collectCameraCandidates(child, out, depth + 1)
        }
    }

    /** 复查:通话页上出现「已关闭」类文案,或摄像头控件消失,就算关掉了。 */
    private fun cameraLooksOff(svc: AccessibilityService): Boolean {
        val end = System.currentTimeMillis() + 1_200
        while (System.currentTimeMillis() < end) {
            var off = false
            var any = false
            for (root in wechatRoots(svc)) {
                val list = ArrayList<Pair<String, AccessibilityNodeInfo>>()
                collectCameraCandidates(root, list, 0)
                if (list.isNotEmpty()) any = true
                if (list.any { (label, _) -> CAMERA_OFF.any { label.contains(it) } }) off = true
            }
            if (off) return true
            if (!any) return false
            Thread.sleep(150)
        }
        return false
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
            WeChatCallLog.appendDump(context, "wechat-ui.log", "=== answer-dump " + System.currentTimeMillis() + " ===\n" + sb + "\n")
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
        WeChatCallLog.append(context, "wechat-call.log", line)
    }
}
