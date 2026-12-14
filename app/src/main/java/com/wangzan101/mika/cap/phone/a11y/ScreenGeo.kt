package com.wangzan101.mika.cap.phone.a11y

import com.wangzan101.mika.compat.AndroidCompat

import android.content.Context
import android.graphics.Rect
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 屏幕几何:跨机型定位的唯一来源。
 *
 * 为什么要有这个类:自动化最容易在这里翻车 ——
 * - `resources.displayMetrics` 不含系统栏(本机 2196 而不是 2400),按它算比例必然偏;
 * - 无障碍根节点有时只是一个小窗(本机测到过 986 高),拿它当屏幕更离谱;
 * - 不同机型状态栏高度、手势条高度、刘海完全不同。
 *
 * 所以统一走 [WindowManager.currentWindowMetrics](含系统栏的真实尺寸),
 * 再单独取状态栏/导航栏 inset,给出"可用区域"。按比例定位时只在可用区域内算,
 * 这样刘海机、手势机、三键导航机算出来的位置都落在同一相对位置。
 */
object ScreenGeo {

    data class Geo(
        /** 含系统栏的整屏宽高。 */
        val width: Int,
        val height: Int,
        /** 状态栏高度(px)。 */
        val topInset: Int,
        /** 导航栏/手势条高度(px)。 */
        val bottomInset: Int,
    ) {
        val usableWidth: Int get() = width
        val usableHeight: Int get() = (height - topInset - bottomInset).coerceAtLeast(1)

        /**
         * 可用区域内的相对位置 → 屏幕绝对坐标。
         * [fx]、[fy] 取值 0..1:0 是内容区最左/最上,1 是最右/最下(不含系统栏)。
         */
        fun at(fx: Float, fy: Float): Pair<Int, Int> {
            val x = (width * fx.coerceIn(0f, 1f)).toInt()
            val y = (topInset + usableHeight * fy.coerceIn(0f, 1f)).toInt()
            return x to y
        }

        override fun toString(): String = width.toString() + "x" + height + " inset " + topInset + "/" + bottomInset
    }

    /** 取当前屏幕几何。拿不到 WindowMetrics 时退回 displayMetrics(会少系统栏,但至少不是 0)。 */
    fun of(context: Context): Geo {
        val app = context.applicationContext
        val dm = app.resources.displayMetrics
        val real = runCatching {
            val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (AndroidCompat.supportsWindowMetrics()) {
                val b = wm.currentWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val d = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(d)
                d.widthPixels to d.heightPixels
            }
        }.getOrNull()
        val w = real?.first?.takeIf { it > 0 } ?: dm.widthPixels
        val h = real?.second?.takeIf { it > 0 } ?: dm.heightPixels
        // 系统栏高度优先问 WindowInsets(刘海机、手势机、三键机各不相同,读资源值会错);
        // 拿不到才退回 android 的 dimen 资源。
        val insets = runCatching {
            if (AndroidCompat.supportsWindowMetrics()) {
                val wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val wi = wm.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.systemBars())
                wi.top to wi.bottom
            } else null
        }.getOrNull()
        val top = insets?.first ?: runCatching {
            val id = app.resources.getIdentifier("status_bar_height", "dimen", "android")
            if (id > 0) app.resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0)
        val bottom = insets?.second ?: runCatching {
            val id = app.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (id > 0) app.resources.getDimensionPixelSize(id) else 0
        }.getOrDefault(0)
        return Geo(w, h, top.coerceIn(0, h / 6), bottom.coerceIn(0, h / 8))
    }

    /** 找文字完全一致的节点(含 contentDescription)。 */
    fun findText(
        a11y: ScreenAccessibility,
        text: String,
        contains: Boolean = false,
    ): AccessibilityNodeInfo? {
        val root = runCatching { a11y.rootInActiveWindow }.getOrNull() ?: return null
        return find(root, text, contains, 0)
    }

    private fun find(node: AccessibilityNodeInfo, text: String, contains: Boolean, depth: Int): AccessibilityNodeInfo? {
        if (depth > 40) return null
        val t = node.text?.toString()?.trim().orEmpty()
        val d = node.contentDescription?.toString()?.trim().orEmpty()
        val hit = if (contains) {
            (t.isNotEmpty() && t.contains(text)) || (d.isNotEmpty() && d.contains(text))
        } else {
            t == text || d == text
        }
        if (hit && node.isVisibleToUser) return node
        for (i in 0 until node.childCount) {
            val c = runCatching { node.getChild(i) }.getOrNull() ?: continue
            find(c, text, contains, depth + 1)?.let { return it }
        }
        return null
    }

    /** 节点的屏幕中心(拿不到就 null)。 */
    fun centerOf(node: AccessibilityNodeInfo): Pair<Int, Int>? {
        val r = Rect()
        node.getBoundsInScreen(r)
        if (r.width() <= 0 || r.height() <= 0) return null
        return r.centerX() to r.centerY()
    }
}
