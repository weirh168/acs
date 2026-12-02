package com.wangzan101.mika.wechat

import android.content.Context
import android.content.SharedPreferences

/** 偏好存储的最小接口:生产用 SharedPreferences,单测用内存实现。 */
interface WeChatPrefsStore {
    fun getString(key: String): String?

    fun getBoolean(key: String, def: Boolean): Boolean

    fun putString(key: String, value: String)

    fun putBoolean(key: String, value: Boolean)
}

/** 开场白的播出方式。 */
enum class GreetingMode {
    /** 轻音:走听筒 + 软件增益压小声,本地基本听不到,对方多半还能听到。 */
    SOFT,

    /** 扬声器 + 音量顶满:对方最清楚,本地也最响(3.25 的原有行为)。 */
    LOUD,

    /** 静默:完全不发声;对方也听不到 AI 的开场白,只把来电接起来。 */
    SILENT,
}

/**
 * 微信代接的用户设置与学习结果。
 *
 * 3.25 里「是否自动代接」是编译期常量、接听点是硬编码,用户改不了也换不了机型。这里落成偏好:
 * - [autoAnswer]:关掉时只弹「让 AI 接」通知,不再自动接管;
 * - [greetingText]:开场白,空值回落到 [DEFAULT_GREETING];
 * - [greetingMode]:开场白怎么放(默认轻音);
 * - [learnedPoint]:上次点成功的接听位置,按相对坐标存。
 */
class WeChatCallPrefs(private val store: WeChatPrefsStore) {
    var autoAnswer: Boolean
        get() = store.getBoolean(KEY_AUTO, true)
        set(value) = store.putBoolean(KEY_AUTO, value)

    /**
     * 视频通话要不要也交给 AI 代接。
     *
     * 默认关:视频通话里微信的回声消除会把手机扬声器放出的 AI 声音从上行扣掉(实测对方听不到),
     * 所以视频来电改成「自动挂断 + 回一句在忙,请留言」。想让 AI 接视频音乐可以打开这个开关。
     */
    var answerVideo: Boolean
        get() = store.getBoolean(KEY_VIDEO_ANSWER, false)
        set(value) = store.putBoolean(KEY_VIDEO_ANSWER, value)

    /**
     * 代接视频通话后立刻关掉摄像头。
     *
     * 默认开:AI 代接是为了「听见」,不是为了把手机放哪儿都给对方看;接起来后马上把摄像头关掉,
     * 对方听到声音、看不到画面。
     */
    var cameraOffOnVideo: Boolean
        get() = store.getBoolean(KEY_VIDEO_CAMERA_OFF, true)
        set(value) = store.putBoolean(KEY_VIDEO_CAMERA_OFF, value)

    /** 视频来电不代接时回给对方的文字。 */
    var videoReplyText: String
        get() = store.getString(KEY_VIDEO_REPLY)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_VIDEO_REPLY
        set(value) = store.putString(KEY_VIDEO_REPLY, value.trim())

    var greetingMode: GreetingMode
        get() = store.getString(KEY_MODE)
            ?.let { raw -> GreetingMode.entries.firstOrNull { it.name == raw } }
            ?: GreetingMode.SOFT
        set(value) = store.putString(KEY_MODE, value.name)

    /** AI 代接前等几秒(0 = 立即)。只接受 [DELAY_OPTIONS] 里的值,给自己接电话留机会。 */
    var answerDelaySeconds: Int
        get() = store.getString(KEY_DELAY)?.toIntOrNull()?.takeIf { it in DELAY_OPTIONS } ?: 0
        set(value) = store.putString(KEY_DELAY, (if (value in DELAY_OPTIONS) value else 0).toString())

    var greetingText: String
        get() = store.getString(KEY_GREETING)?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_GREETING
        set(value) = store.putString(KEY_GREETING, value.trim())

    /** 上一次代接的结果:`ok|failed|<code>|<时间戳>`,设置页回看用。 */
    var lastResult: String
        get() = store.getString(KEY_LAST).orEmpty()
        set(value) = store.putString(KEY_LAST, value)

    var learnedPoint
        get() = store.getString(KEY_POINT)?.let(::parse)
        set(value) = store.putString(KEY_POINT, value?.let { "${it.first},${it.second}" }.orEmpty())

    /**
     * 一次成功的接听之后调用:记住这个位置,下次不依赖截屏。
     * 返回 true 表示真的学进去了(点越界/尺寸异常时不写)。
     */
    fun rememberAnswer(size: ScreenSize, point: TapPoint): Boolean {
        val rel = WeChatAnswerPlan.relativeOf(size, point) ?: return false
        learnedPoint = rel
        return true
    }

    private fun parse(raw: String): Pair<Float, Float>? {
        val parts = raw.split(',')
        if (parts.size != 2) return null
        val x = parts[0].trim().toFloatOrNull() ?: return null
        val y = parts[1].trim().toFloatOrNull() ?: return null
        if (x !in 0.02f..0.98f || y !in 0.55f..0.99f) return null
        return x to y
    }

    companion object {
        /** 可选的代接延迟(秒):0 立即,其余给用户自己接的机会。 */
        val DELAY_OPTIONS = listOf(0, 2, 5, 10)

    /** 视频来电不代接时默认回的话。 */
    const val DEFAULT_VIDEO_REPLY = "在忙，请留言"

        const val DEFAULT_GREETING =
            "您好，我是 AI 助手，这通电话会被记录。机主现在不方便接听，您方便说一句要办的事吗？我会转达。"

        private const val PREFS = "wechat_call"
        private const val KEY_AUTO = "auto_answer"
        private const val KEY_GREETING = "greeting_text"
        private const val KEY_MODE = "greeting_mode"
    private const val KEY_VIDEO_ANSWER = "video_answer"
    private const val KEY_VIDEO_CAMERA_OFF = "video_camera_off"
    private const val KEY_VIDEO_REPLY = "video_reply_text"
        private const val KEY_DELAY = "answer_delay_seconds"
        private const val KEY_POINT = "answer_point"
    private const val KEY_LAST = "last_result"

        fun forContext(context: Context): WeChatCallPrefs {
            val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return WeChatCallPrefs(SharedPrefsStore(sp))
        }
    }
}

class SharedPrefsStore(private val prefs: SharedPreferences) : WeChatPrefsStore {
    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun getBoolean(key: String, def: Boolean): Boolean = prefs.getBoolean(key, def)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }
}
