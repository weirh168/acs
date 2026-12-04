package com.wangzan101.mika.core.douyin

/**
 * 抖音账号能力的出口。
 *
 * 实现在 App 侧(见 app 的 DouyinRuntime):官方 CLI 只有电脑版,所以这里实际是
 * 「手机指挥电脑上的 douyin-open-cli」。核心层只认这个接口,不关心桥怎么连。
 */
interface DouyinPort {

    /** 桥和登录态现在能不能用。 */
    suspend fun status(): DouyinStatus

    /** 我的资料(昵称/粉丝/作品数/签名)。 */
    suspend fun profile(): String

    /** 我最近的作品列表,带作品 ID(后面查评论要用)。 */
    suspend fun works(count: Int): String

    /** 某个作品下的评论。 */
    suspend fun comments(itemId: String, count: Int): String
}

data class DouyinStatus(
    val reachable: Boolean,
    val loggedIn: Boolean,
    val expiresAt: String? = null,
    val detail: String = "",
) {
    fun describe(): String = when {
        !reachable -> "连不上电脑上的抖音桥:" + detail
        !loggedIn -> "抖音还没授权(或授权已过期),需要在电脑上重新扫码"
        else -> "抖音已授权" + (expiresAt?.let { ",有效到 " + it } ?: "")
    }
}
