package com.wangzan101.mika.setup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.model.Capabilities
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.settings.ProviderConfig
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.RoleChoice
import com.wangzan101.mika.calls.CallVoiceProfile
import com.wangzan101.mika.calls.CallVoiceProfileStore
import com.wangzan101.mika.calls.VolcRealtimeCredentials
import com.wangzan101.mika.calls.VolcRealtimeProvider
import java.util.UUID

/**
 * 只给 ACS-2 用的配置桥:adb 广播直接写入主模型/看图模型,绕开界面(这台机器上 Compose 卡片不接受注入点击)。
 * 不导出 Key:接收方用应用自己的 Keystore 加密存储。
 */
class SetupBridgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 闸门放最前:这是"用 adb 广播直接改模型/通话配置"的调试入口,清单里是 exported 且无 permission,
        // 不校验调用方就等于让任意应用改走用户的模型与凭据
        if (BuildConfig.HARDENED) return
        val caller = android.os.Binder.getCallingUid()
        if (caller != 2000 && caller != 0 && caller != 1000 && caller != android.os.Process.myUid()) return
        if (!BuildConfig.WECHAT_CALL) return
        if (intent.action == ACTION_VOICE) {
            configureVoice(context, intent)
            return
        }
        if (intent.action == ACTION_CALL) {
            configureCall(context)
            return
        }
        if (intent.action == ACTION_ASR) {
            configureAsr(context, intent)
            return
        }
        if (intent.action != ACTION_CONFIGURE) return
        val store = ProviderStore.get(context)
        val apiKey = intent.getStringExtra("apiKey") ?: return
        val name = intent.getStringExtra("name") ?: "AGNES"
        val baseUrl = intent.getStringExtra("baseUrl") ?: "https://api.agnes-ai.cn/v1"
        val mainModel = intent.getStringExtra("model") ?: "agnes-3.0-flash"
        val visionModel = intent.getStringExtra("visionModel")
        val main = ProviderConfig(
            id = UUID.randomUUID().toString(),
            kind = ProviderConfig.Kind.OpenAiCompat,
            baseUrl = baseUrl,
            model = mainModel,
            capabilities = Capabilities(toolCalls = true, vision = false, contextTokens = 128_000, reasoning = false),
            name = name,
        )
        store.save(main, apiKey)
        store.choose(ModelRole.Main, RoleChoice.Model(main.id))
        store.choose(ModelRole.Light, RoleChoice.SameAsMain)
        if (!visionModel.isNullOrBlank()) {
            val vision = ProviderConfig(
                id = UUID.randomUUID().toString(),
                kind = ProviderConfig.Kind.OpenAiCompat,
                baseUrl = baseUrl,
                model = visionModel,
                capabilities = Capabilities(toolCalls = true, vision = true, contextTokens = 128_000, reasoning = false),
                name = name,
            )
            store.save(vision, null)
            store.choose(ModelRole.Vision, RoleChoice.Model(vision.id))
            store.choose(ModelRole.Grounding, RoleChoice.SameAsVision)
            store.choose(ModelRole.Picture, RoleChoice.SameAsVision)
        }
    }

    private fun configureVoice(context: Context, intent: Intent) {
        val apiKey = intent.getStringExtra("apiKey").orEmpty()
        val appId = intent.getStringExtra("appId").orEmpty()
        val accessKey = intent.getStringExtra("accessKey").orEmpty()
        val creds = VolcRealtimeCredentials(apiKey, appId, accessKey)
        if (!creds.valid) {
            log(context, "voice invalid apiKey=" + apiKey.isNotEmpty() + " appId=" + appId.isNotEmpty() + " accessKey=" + accessKey.isNotEmpty())
            return
        }
        val store = CallVoiceProfileStore.create(context.applicationContext)
        val profile = store.get(CallVoiceProfile.DEFAULT_ID)
            ?: CallVoiceProfile(id = CallVoiceProfile.DEFAULT_ID, name = "默认实时语音")
        val saved = store.save(profile, creds)
        log(context, "voice saved id=" + saved.id + " model=" + saved.model)
        Thread {
            val r = runCatching {
                kotlinx.coroutines.runBlocking {
                    VolcRealtimeProvider().connect(saved, creds, "连接测试。不要生成语音。").close()
                }
            }
            log(context, "voice test ok=" + r.isSuccess + " err=" + r.exceptionOrNull()?.javaClass?.simpleName + ":" + r.exceptionOrNull()?.message)
        }.start()
    }

    private fun configureCall(context: Context) {
        val settings = com.wangzan101.mika.calls.CallSettings.create(context.applicationContext)
        val cur = settings.state.value
        val next = cur.copy(
            enabled = true,
            autoAnswer = true,
            autoAnswerDelaySeconds = 3,
            activeVoiceProfileId = com.wangzan101.mika.calls.CallVoiceProfile.DEFAULT_ID,
            credentialsConfigured = true,
        )
        runCatching { settings.save(next) }
            .onSuccess { log(context, "call config saved enabled=" + it.enabled + " auto=" + it.autoAnswer + " verified=" + it.audioVerified) }
            .onFailure { log(context, "call config error " + it.javaClass.simpleName + ":" + it.message) }
    }

    private fun configureAsr(context: Context, intent: Intent) {
        val apiKey = intent.getStringExtra("apiKey").orEmpty()
        val appId = intent.getStringExtra("appId").orEmpty()
        val accessKey = intent.getStringExtra("accessKey").orEmpty()
        val creds = com.wangzan101.mika.voice.DoubaoCredentials(apiKey, appId, accessKey)
        if (!creds.valid) {
            log(context, "asr invalid apiKey=" + apiKey.isNotEmpty() + " appId=" + appId.isNotEmpty() + " accessKey=" + accessKey.isNotEmpty())
            return
        }
        val resource = intent.getStringExtra("resource") ?: "volc.seedasr.sauc.duration"
        runCatching {
            val settings = com.wangzan101.mika.voice.SpeechSettings.get(context.applicationContext)
            settings.saveDoubao(creds, resource)
        }.onSuccess { log(context, "asr saved resource=" + resource) }
            .onFailure { log(context, "asr error " + it.javaClass.simpleName + ":" + it.message) }
    }

    private fun log(context: Context, line: String) {
        android.util.Log.i("SetupBridge", line)
        runCatching {
            val dir = context.getExternalFilesDir(null) ?: context.filesDir
            java.io.File(dir, "setup-bridge.log").appendText(System.currentTimeMillis().toString() + " " + line + "\n")
        }
    }

    companion object {
        const val ACTION_CONFIGURE = "com.wangzan101.mika.CONFIGURE_MAIN"
        const val ACTION_VOICE = "com.wangzan101.mika.CONFIGURE_VOICE"
        const val ACTION_CALL = "com.wangzan101.mika.CONFIGURE_CALL"
        const val ACTION_ASR = "com.wangzan101.mika.CONFIGURE_ASR"
    }
}
