package com.wangzan101.mika.settings

import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ModelRole
import java.util.UUID

/**
 * ACS-6 免费试用期内预置的 AGNES 服务商。
 *
 * Key 由构建时的 agnes.properties 注入 BuildConfig；只在当前没有服务商时写入一次。
 * 试用到期后 MainActivity 会清掉所有服务商，这个预置项也随之移除。
 */
object BuiltInAgnes {
    const val NAME = "AGNES"
    const val BASE_URL = "https://api.agnes-ai.cn/v1"
    const val MODEL = "agnes-3.0-flash"

    fun apiKey(): String = BuiltInSecrets.agnesKey().trim()
    fun hasKey(): Boolean = apiKey().isNotEmpty()

    fun ensure(store: ProviderStore) {
        val key = apiKey()
        if (key.isEmpty() || store.providers.value.isNotEmpty()) return
        val main = ProviderConfig(
            id = UUID.randomUUID().toString(),
            kind = ProviderConfig.Kind.OpenAiCompat,
            baseUrl = BASE_URL,
            model = MODEL,
            capabilities = Capabilities(
                toolCalls = true,
                vision = false,
                contextTokens = 128_000,
                reasoning = false,
            ),
            name = NAME,
        )
        store.save(main, key)
        store.choose(ModelRole.Main, RoleChoice.Model(main.id))
        store.choose(ModelRole.Light, RoleChoice.SameAsMain)
    }
}
