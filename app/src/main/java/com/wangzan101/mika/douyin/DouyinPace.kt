package com.wangzan101.mika.douyin

import kotlinx.coroutines.delay
import kotlin.random.Random

/**
 * 拟人节奏:让自动化不像机器。
 *
 * 为什么要这一层:平台判断"是不是脚本"主要看节奏 —— 零点几秒连点、每次都一样的时间间隔、
 * 一小时发五条,这些都是机器特征。做法很简单但有用:每一步之间随机停顿、点之前先"看一会儿"、
 * 输入完不要立刻进下一步,再配合发布频率闸(见 [DouyinPublishGuard])。
 */
object DouyinPace {

    private val rnd = Random(System.currentTimeMillis())

    /** 开始前的"思考"停顿:1.6~4.2 秒。 */
    suspend fun beforeStart() = delay(rnd.nextLong(1600, 4200))

    /** 两步之间的停顿:0.7~1.9 秒。 */
    suspend fun betweenSteps() = delay(rnd.nextLong(700, 1900))

    /** 点之前先停一下:0.2~0.8 秒。 */
    suspend fun beforeTap() = delay(rnd.nextLong(200, 800))

    /** 填完标题后停一下(像人在检查):1.2~2.8 秒。 */
    suspend fun afterTyping() = delay(rnd.nextLong(1200, 2800))

    /** 点「发作品」之前的最后一次确认停顿:2.0~3.5 秒。 */
    suspend fun beforePublish() = delay(rnd.nextLong(2000, 3500))
}
