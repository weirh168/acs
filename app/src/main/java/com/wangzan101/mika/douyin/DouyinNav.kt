package com.wangzan101.mika.douyin

import android.content.Context
import android.graphics.Rect
import com.wangzan101.mika.cap.phone.a11y.PhoneOcr
import com.wangzan101.mika.cap.phone.a11y.ScreenAccessibility
import com.wangzan101.mika.cap.phone.a11y.ScreenGeo
import com.wangzan101.mika.task.ReminderLog
import kotlinx.coroutines.delay

/**
 * 抖音里"点一个写着某字的地方":节点优先,读不到就 OCR 找字的位置再点。
 *
 * 为什么需要:抖音把底部页签、作品格这类东西全画在自绘视图里,无障碍树经常一片空白
 * (实测「我」页只暴露两三个节点)。节点找不到时,OCR 至少能认出"我""作品"这几个字在屏幕的哪里,
 * 点字的位置比按屏幕比例猜靠谱 —— 也和机型无关,因为跟的是字。
 *
 * 绝不凭空点:节点和 OCR 都没有就返回 false,由调用方决定下一步。
 */
object DouyinNav {

    /** 点一个文字标签;节点 → OCR → false。 */
    suspend fun tapLabel(a11y: ScreenAccessibility, app: Context, label: String, timeoutMs: Long = 4_000): Boolean {
        // 不在抖音就别动手,免得点到别的东西上
        if (currentPkg(a11y) != DOUYIN_PKG) {
            ReminderLog.append(app, "douyin nav: 放弃点击『" + label + "』——当前不在抖音")
            return false
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            // 1) 节点
            val node = ScreenGeo.findText(a11y, label)
            if (node != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    runCatching { a11y.taps(0, r.centerX().toFloat(), r.centerY().toFloat(), 1, 60, 0) }
                    return true
                }
            }
            // 2) OCR
            val hit = ocrFind(a11y, app, ScreenGeo.of(app), label)
            if (hit != null) {
                runCatching { a11y.taps(0, hit.first.toFloat(), hit.second.toFloat(), 1, 60, 0) }
                return true
            }
            delay(500)
        }
        return false
    }

    /** 只判断某个字在不在屏幕上(不动手):节点 → OCR。 */
    suspend fun visible(a11y: ScreenAccessibility, app: Context, label: String): Boolean {
        if (ScreenGeo.findText(a11y, label) != null) return true
        return ocrFind(a11y, app, ScreenGeo.of(app), label) != null
    }

    /**
     * OCR 找字,返回屏幕坐标中心。
     * 多个命中时取**最靠下**的那个:底部页签是这种场景最常点的,而正文/菜单里的同名小字多半在上面。
     */
    /**
     * 确保抖音在前台。返回 false 时**绝对不能继续** —— 否则会在别的界面上截图和点击。
     *
     * 实测教训:某次 抖音 没到前台,OCR 把 ACS 自己的首页认了出来,还准备按"我"去点,
     * 那就是在乱点。所以每一步动手前都先过这一关。
     */
    /**
     * 把当前页面滑到顶。
     *
     * 为什么需要:抖音「我」页的结构会跟着滚动量变(简介、横幅、作品格的位置都在动),
     * 同一个"作品"标签在不同滚动位置对应不同的纵坐标。先滑到顶让结构固定,再去找标签,
     * 定位才稳定;代价是多两秒左右。
     */
    suspend fun scrollToTop(a11y: ScreenAccessibility, app: Context, rounds: Int = 3): Boolean {
        if (currentPkg(a11y) != DOUYIN_PKG) return false
        val geo = ScreenGeo.of(app)
        val cx = geo.at(0.5f, 0f).first.toFloat()
        val fromY = geo.at(0f, 0.32f).second.toFloat()
        val toY = geo.at(0f, 0.78f).second.toFloat()
        repeat(rounds) {
            val path = android.graphics.Path().apply {
                moveTo(cx, fromY)
                lineTo(cx, toY)
            }
            runCatching { a11y.gesture(0, path, 260) }
            delay(520)
        }
        delay(700)
        return true
    }
    suspend fun ensureForeground(a11y: ScreenAccessibility, app: Context, timeoutMs: Long = 9_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastLaunch = 0L
        var lastBack = 0L
        while (System.currentTimeMillis() < deadline) {
            if (currentPkg(a11y) == DOUYIN_PKG) return true
            val now = System.currentTimeMillis()
            // 挡在前面的若是别的 App / 系统弹窗(实测遇到过应用市场开屏广告),先退出它
            val front = currentPkg(a11y)
            if (front != null && front != DOUYIN_PKG && front != app.packageName && now - lastBack > 1_200) {
                lastBack = now
                runCatching {
                    a11y.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                }
            }
            if (now - lastLaunch > 2_500) {
                lastLaunch = now
                runCatching {
                    app.packageManager.getLaunchIntentForPackage(DOUYIN_PKG)?.let {
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        app.startActivity(it)
                    }
                }
            }
            delay(400)
        }
        ReminderLog.append(app, "douyin nav: 抖音没到前台(当前=" + (currentPkg(a11y) ?: "?") + ")")
        return currentPkg(a11y) == DOUYIN_PKG
    }

    private fun currentPkg(a11y: ScreenAccessibility): String? =
        runCatching { a11y.rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /**
     * 用**截图 OCR** 二次确认屏幕上真的是抖音。
     *
     * 为什么需要:无障碍根节点会**滞后于实际屏幕** —— 实测用户切到淘宝后,
     * 根节点仍报 com.ss.android.ugc.aweme,脚本于是"以为在抖音"继续操作。
     * 截图是当前画面的真值,所以拿抖音底部导航的字(首页/朋友/消息/我)核对。
     */
    suspend fun confirmOnDouyinScreen(a11y: ScreenAccessibility, app: Context): Boolean {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull() ?: return false
        if (shot !is ScreenAccessibility.MainShot.Ok) return false
        val bmp = shot.bitmap
        val lines = runCatching { PhoneOcr.read(bmp) }.getOrNull()
        runCatching { bmp.recycle() }
        val texts = lines.orEmpty().map { it.text.replace(" ", "").replace("\u00a0", "") }
        val hasHome = texts.any { it == "首页" || it.contains("首页") }
        val hasTab = texts.any { it.contains("朋友") || it.contains("消息") || it.trim() == "我" }
        // 开屏页没有底部导航,但会有「抖音」字样 —— 那也算在抖音(下一步会等它加载完)
        if (hasHome && hasTab) return true
        return texts.any { it.contains("抖音") }
    }

    private const val DOUYIN_PKG = "com.ss.android.ugc.aweme"
    private suspend fun ocrFind(
        a11y: ScreenAccessibility,
        app: Context,
        geo: ScreenGeo.Geo,
        label: String,
    ): Pair<Int, Int>? {
        val shot = runCatching { a11y.takeMainScreenshot() }.getOrNull()
        if (shot !is ScreenAccessibility.MainShot.Ok) {
            ReminderLog.append(app, "douyin nav: 截图拿不到(" + (shot?.javaClass?.simpleName ?: "null") + ")")
            return null
        }
        val bitmap = shot.bitmap
        val lines = try {
            PhoneOcr.read(bitmap)
        } catch (e: Throwable) {
            runCatching { bitmap.recycle() }
            ReminderLog.append(app, "douyin nav: OCR 失败 " + (e.message ?: ""))
            return null
        }
        val w = bitmap.width.toFloat().takeIf { it > 0 } ?: geo.width.toFloat()
        val h = bitmap.height.toFloat().takeIf { it > 0 } ?: geo.height.toFloat()
        runCatching { bitmap.recycle() }
        fun px(v: Int, dim: Float) = (v.coerceIn(0, 999) / 999f * dim).toInt()
        val all = lines.mapNotNull { line ->
            val b = line.bounds
            if (b.size < 4) return@mapNotNull null
            line.text.trim() to Rect(px(b[0], w), px(b[1], h), px(b[2], w), px(b[3], h))
        }
        val hits = all.filter { (text, _) ->
            val ok = text.contains(label)
            // 短标签(1-2 字)容易被长句误命中,要求整行基本就是这个字
            ok && (label.length > 2 || text.length <= label.length + 2)
        }
        ReminderLog.append(
            app,
            "douyin nav: OCR " + all.size + " 行,找『" + label + "』命中 " + hits.size +
                ";" + all.take(12).joinToString("|") { it.first.take(8) },
        )
        val best = hits.maxByOrNull { it.second.centerY() }?.second ?: return null
        if (best.width() <= 0 || best.height() <= 0) return null
        return best.centerX() to best.centerY()
    }
}