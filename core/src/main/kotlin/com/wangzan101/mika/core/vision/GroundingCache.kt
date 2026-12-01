package com.wangzan101.mika.core.vision

/**
 * 接地缓存：同一张屏（aHash 相同）+ 同一个规范化目标 → 直接复用上次的框。
 * 重复目标（评测里 6 个目标 × 3 次、设置页反复进出）第二次起不再调模型。
 *
 * 失效条件只有两个：屏幕哈希变了，或 App 重启（内存缓存）。
 */
internal object GroundingCache {
    private const val CAPACITY = 96
    private val map = object : LinkedHashMap<Long, IntArray>(CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, IntArray>?): Boolean = size > CAPACITY
    }

    /** 规范化目标：去空白/标点、小写，只留文字与数字，避免「蓝色的水域。」和「蓝色的水域」算两条。 */
    fun normalize(target: String): String =
        target.lowercase().replace(Regex("[\\s\\p{Punct}，。、；：「」『』（）()【】]+"), "")

    fun key(screenHash: Long, target: String): Long =
        screenHash * 31 + normalize(target).hashCode().toLong()

    @Synchronized
    fun get(screenHash: Long, target: String): IntArray? = map[key(screenHash, target)]?.copyOf()

    @Synchronized
    fun put(screenHash: Long, target: String, box: IntArray) {
        map[key(screenHash, target)] = box.copyOf()
    }

    @Synchronized
    fun clear() = map.clear()

    @Synchronized
    fun size(): Int = map.size
}
