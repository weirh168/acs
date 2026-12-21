package com.wangzan101.mika.settings

import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ListedModel
import com.wangzan101.mika.core.model.ModelRole
import java.io.File

/**
 * ACS-8 管理员版首次启动时预置 ACS-3 的全部模型参数，免去重新配置。
 *
 * 对应 ACS-3（com.wangzan101.mika.mod.a3）的模型页：
 * - 服务商 AGNES（OpenAI 兼容）：https://api.agnes-ai.cn/v1，8 个模型
 * - 主模型 agnes-3.0-flash、看图模型 agnes-3.0-flash、轻量模型 agnes-2.5-flash
 * - 生图模型 agnes-image-2.5-flash、生视频模型 agnes-video-2.5-flash
 * - 主模型可看图（vision=true），上下文 64K，工具调用可用
 *
 * 只在管理员版构建（ACS3_MODELS_SEED=true）且标记文件不存在时写入一次；
 * 已存在用户配置或用户之后删掉模型时不会覆盖/回填。
 */
object BuiltInAcs3Models {
    const val NAME = "AGNES"
    const val BASE_URL = "https://api.agnes-ai.cn/v1"

    private val MODELS = listOf(
        "agnes-2.5-flash",
        "agnes-2.5-pro",
        "agnes-2.5-pro-beta",
        "agnes-3.0-flash",
        "agnes-image-2.1-flash",
        "agnes-image-2.5-flash",
        "agnes-video-2.5",
        "agnes-video-2.5-flash",
    )

    private fun capabilities(model: String) = Capabilities(
        toolCalls = true,
        vision = model == "agnes-3.0-flash",
        contextTokens = 64_000,
        reasoning = false,
    )

    fun ensure(store: ProviderStore, marker: File) {
        if (!BuildConfig.ACS3_MODELS_SEED) return
        if (marker.exists()) return
        val key = BuiltInSecrets.acs3AgnesKey().trim()
        if (key.isEmpty()) return

        if (store.providers.value.isEmpty() && store.roles.value.main == null) {
            val models = MODELS.map { id ->
                val caps = capabilities(id)
                ListedModel(
                    id = id,
                    toolCalls = caps.toolCalls,
                    vision = caps.vision,
                    contextTokens = caps.contextTokens,
                    reasoning = caps.reasoning,
                )
            }
            val provider = store.connect(
                name = NAME,
                kind = ProviderConfig.Kind.OpenAiCompat,
                baseUrl = BASE_URL,
                apiKey = key,
                models = models,
                verified = setOf(
                    "agnes-3.0-flash",
                    "agnes-2.5-flash",
                    "agnes-image-2.5-flash",
                    "agnes-video-2.5-flash",
                ),
            )
            store.use(ModelRole.Main, provider.id, "agnes-3.0-flash", capabilities("agnes-3.0-flash"))
            store.use(ModelRole.Vision, provider.id, "agnes-3.0-flash", capabilities("agnes-3.0-flash"))
            store.use(ModelRole.Light, provider.id, "agnes-2.5-flash", capabilities("agnes-2.5-flash"))
            store.use(ModelRole.Image, provider.id, "agnes-image-2.5-flash", capabilities("agnes-image-2.5-flash"))
            store.use(ModelRole.Video, provider.id, "agnes-video-2.5-flash", capabilities("agnes-video-2.5-flash"))
        }
        marker.parentFile?.mkdirs()
        runCatching { marker.writeText("1") }
    }
}
