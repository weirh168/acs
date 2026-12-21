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

    /** 评论草稿:只预览不发送(dry-run)。 */
    suspend fun commentDraft(videoId: String, text: String): String

    /** 真发评论;调用前必须已经让用户确认过内容。 */
    suspend fun commentSend(videoId: String, text: String): String

    /** 电脑上可用的视频文件(投稿要用),给用户挑。 */
    suspend fun localVideos(): String

    /** 投稿方案:上传+预览,不真发。 */
    suspend fun publishPlan(file: String, title: String): String

    /** 真发投稿;调用前必须已经让用户确认过标题与文件。 */
    suspend fun publishConfirm(file: String, title: String): String

    /** 手机上有哪些视频可发(路径 + 大小 + 时长)。 */
    suspend fun phoneVideos(): String

    /** 手机视频投稿方案:先把视频传到电脑,再出方案(不真发)。 */
    suspend fun phonePublishPlan(phonePath: String, title: String): String

    /** 发布前的文案素材:账号定位 + 抖音给这条视频推荐的话题。 */
    suspend fun copyHints(videoPath: String?): String

    /** 手机视频真投稿;调用前必须已经让用户确认过。 */
    suspend fun phonePublishConfirm(phonePath: String, title: String): String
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
