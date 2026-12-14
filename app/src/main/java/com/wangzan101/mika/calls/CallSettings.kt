package com.wangzan101.mika.calls

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Base64
import com.wangzan101.mika.settings.KeyCipher
import com.wangzan101.mika.settings.KeystoreKeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Credentials are encrypted together; never put decrypted fields in a state flow or an error. */
class CallSettings(
    private val prefs: SharedPreferences,
    private val cipher: KeyCipher = KeystoreKeyCipher("mika-volc-realtime-calls"),
) {
    private val mutable = MutableStateFlow(read())
    val state = mutable.asStateFlow()
    internal val credentialsRevision = MutableStateFlow(0L)

    @Synchronized
    fun save(config: CallConfig): CallConfig {
        val defaults = CallConfig()
        val previous = mutable.value
        require(config.defaultOutgoingSimId == null || CallPolicy.isRememberedSimId(config.defaultOutgoingSimId)) {
            tr(R.string.calls_more_settings_sim_invalid)
        }
        require(config.allowedIncomingNumbers.size <= CallPolicy.MAX_ALLOWED_NUMBERS) { tr(R.string.calls_more_settings_allowed_max, CallPolicy.MAX_ALLOWED_NUMBERS) }
        val numbers = config.allowedIncomingNumbers.map {
            requireNotNull(CallPolicy.incomingNumber(it)) { tr(R.string.calls_more_settings_allowed_invalid) }
        }.distinctBy(CallPolicy::incomingMatchKey).toSet()
        require(config.blockedIncomingNumbers.size <= CallPolicy.MAX_ALLOWED_NUMBERS) { tr(R.string.calls_more_settings_blocked_max, CallPolicy.MAX_ALLOWED_NUMBERS) }
        val allowPrefixes = config.allowedPrefixes.mapNotNull(CallPolicy::normalisePrefix).toSet()
        val blockPrefixes = config.blockedPrefixes.mapNotNull(CallPolicy::normalisePrefix).toSet()
        require(config.allowedIncomingNumbers.none(CallPolicy::isIncompleteNumber) &&
            config.blockedIncomingNumbers.none(CallPolicy::isIncompleteNumber)) {
            tr(R.string.calls_more_settings_short_number)
        }
        val blocked = config.blockedIncomingNumbers.map {
            requireNotNull(CallPolicy.incomingNumber(it)) { tr(R.string.calls_more_settings_blocked_invalid) }
        }.distinctBy(CallPolicy::incomingMatchKey).toSet()
        require(config.bypassIncomingNumbers.size <= CallPolicy.MAX_ALLOWED_NUMBERS) { tr(R.string.calls_more_settings_bypass_max, CallPolicy.MAX_ALLOWED_NUMBERS) }
        val bypass = config.bypassIncomingNumbers.map {
            requireNotNull(CallPolicy.incomingNumber(it)) { tr(R.string.calls_more_settings_bypass_invalid) }
        }.distinctBy(CallPolicy::incomingMatchKey).toSet()
        require(config.greeting.length <= CallPolicy.MAX_GREETING_CHARS) { tr(R.string.calls_more_settings_greeting_too_long) }
        require(config.systemPrompt.length <= CallPolicy.MAX_PROMPT_CHARS) { tr(R.string.calls_more_settings_prompt_too_long) }
        require(Regex("[A-Za-z0-9_-]{1,100}").matches(config.activeVoiceProfileId)) { tr(R.string.calls_more_settings_profile_invalid) }
        val speaker = config.speaker.trim().ifBlank { defaults.speaker }
        require(speaker.length <= CallPolicy.MAX_SPEAKER_CHARS && speaker.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-" }) {
            tr(R.string.calls_more_settings_speaker_invalid)
        }
        // 换音频通道要重新实测:同时清掉"用户确认过"的记录,否则 guard 会把结论补回来,
        // 结果在从未测过的通道上自动接听(接了没声音)
        if (config.audioMode != previous.audioMode) {
            runCatching { prefs.edit().putBoolean("audio_confirmed", false).apply() }
        }
        // 用户重新打开开关(明确启用),就清掉"用户关过"的标记,自愈路径恢复正常工作
        if (config.enabled && config.autoAnswer) {
            runCatching { prefs.edit().putBoolean("user_disabled", false).apply() }
        }
        // 把"运行时算出来的凭据结论"落盘:read() 冷启动时先用它,避免 false 窗口让 guard 放弃授权
        runCatching { prefs.edit().putBoolean("credentials_configured_v2", config.credentialsConfigured).apply() }
        val audioVerified = config.audioVerified && config.audioMode == previous.audioMode
        val next = config.copy(
            allowedIncomingNumbers = numbers,
            bypassIncomingNumbers = bypass,
            blockedIncomingNumbers = blocked,
            allowedPrefixes = allowPrefixes,
            blockedPrefixes = blockPrefixes,
            autoAnswerPausedUntilMs = config.autoAnswerPausedUntilMs?.takeIf { it > System.currentTimeMillis() },
            audioVerified = audioVerified,
            // 用户开着就保持开着:音频没实测、助手没连上时由拦截原因说明,不能悄悄改用户的意图
            autoAnswer = config.enabled && config.autoAnswer,
            backgroundStandbyAuthorized = previous.backgroundStandbyAuthorized && config.enabled && audioVerified && config.autoAnswer,
            autoAnswerDelaySeconds = config.autoAnswerDelaySeconds.coerceIn(
                CallConfig.MIN_AUTO_ANSWER_DELAY_SECONDS, CallConfig.MAX_AUTO_ANSWER_DELAY_SECONDS,
            ),
            maxCallSeconds = config.maxCallSeconds.coerceIn(15, CallPolicy.MAX_SECONDS),
            greeting = config.greeting.trim(), // An explicitly empty greeting is different from a missing preference.
            systemPrompt = config.systemPrompt.trim(),
            speaker = speaker,
            credentialsConfigured = config.credentialsConfigured,
            contactsHumanIncoming = config.contactsHumanIncoming,
        )
        val committed = prefs.edit()
            .putBoolean("enabled", next.enabled)
            .putBoolean("summary_enabled", next.summaryEnabled)
            .putBoolean("auto_answer", next.autoAnswer)
            .putBoolean(BACKGROUND_AUTHORIZED, next.backgroundStandbyAuthorized)
            .putInt("auto_answer_delay_seconds", next.autoAnswerDelaySeconds)
            .putString("default_outgoing_sim_id", next.defaultOutgoingSimId)
            .putBoolean("allow_all", next.allowAllIncoming)
            .putStringSet("allowlist", numbers)
            .putStringSet("bypass_incoming", bypass)
            .putBoolean("contacts_human", next.contactsHumanIncoming)
            .putString("preset", next.preset.name)
            .putBoolean("answer_contacts", next.answerContacts)
            .putBoolean("answer_strangers", next.answerStrangers)
            .putBoolean("answer_hidden", next.answerHidden)
            .putBoolean("answer_spam", next.answerSpam)
            .putBoolean("answer_repeat", next.answerRepeat)
            .putBoolean("answer_international", next.answerInternational)
            .putStringSet("blocklist", blocked)
            .putStringSet("allow_prefixes", next.allowedPrefixes)
            .putStringSet("block_prefixes", next.blockedPrefixes)
            .putInt("active_start_minute", next.activeStartMinute)
            .putInt("active_end_minute", next.activeEndMinute)
            .putString("fallback", next.fallback.name)
            .putBoolean("institution_transfer", next.institutionTransfer)
            .putBoolean("answer_institution", next.answerInstitution)
            .putStringSet("auto_sim_ids", next.autoAnswerSimIds)
            .putLong("observe_until_ms", next.observeUntilMs)
            .putLong("auto_answer_paused_until_ms", next.autoAnswerPausedUntilMs ?: 0L)
            .putInt("max_seconds", next.maxCallSeconds)
            .putString("audio_mode", next.audioMode.name)
            .putString("audio_verified_build", Build.FINGERPRINT.takeIf { next.audioVerified })
            .putString("greeting", next.greeting)
            .putString("prompt", next.systemPrompt)
            .putString("speaker", next.speaker)
            .putString("active_voice_profile_id", next.activeVoiceProfileId)
            .commit()
        // 写失败就整份回退到上一版(设置本来就没生效),不要顺手把「自动接听」清零——
        // 那样用户刚打开的开关会在一次写盘失败后自己变成「已关闭」,看起来像功能坏了。
        mutable.value = if (committed) next else previous
        check(committed) { tr(R.string.calls_more_settings_save_failed) }
        return next
    }

    /** Called only by the foreground standby action. A live service is checked separately. */
    @Synchronized
    internal fun authorizeBackgroundStandby(): Boolean {
        val config = mutable.value
        if (!config.enabled || !config.autoAnswer || !config.credentialsConfigured) return false
        if (config.backgroundStandbyAuthorized) return true
        // 记下"用户确实点过这一下":之后即使授权位被配置变更清掉,自愈路径也能据此恢复,
        // 而不是每次重装/改配置都要用户再点一次
        if (!prefs.edit().putBoolean(BACKGROUND_AUTHORIZED, true).putBoolean("standby_authorized_by_user", true).commit()) return false
        mutable.value = config.copy(backgroundStandbyAuthorized = true)
        return true
    }

    @Synchronized
    fun saveCredentials(appId: String, accessKey: String, apiKey: String) {
        val legacyId = appId.trim()
        val legacyKey = accessKey.trim()
        val modern = apiKey.trim()
        require(listOf(legacyId, legacyKey, modern).all { value ->
            value.length <= 1_024 && value.all { it.code in 33..126 }
        }) { tr(R.string.calls_more_settings_credentials_format) }
        val clear = legacyId.isEmpty() && legacyKey.isEmpty() && modern.isEmpty()
        require(clear || (modern.isNotEmpty() && legacyId.isEmpty() && legacyKey.isEmpty()) ||
            (modern.isEmpty() && legacyId.isNotEmpty() && legacyKey.isNotEmpty())) {
            tr(R.string.calls_more_settings_credentials_apikey_only)
        }
        val edit = prefs.edit()
        if (clear) {
            edit.remove(CREDENTIALS).putBoolean("auto_answer", false).putBoolean(BACKGROUND_AUTHORIZED, false)
        } else {
            val bytes = "${modern}\n${legacyId}\n${legacyKey}".toByteArray()
            try {
                val encrypted = runCatching { cipher.encrypt(bytes) }.getOrElse { error(tr(R.string.calls_more_settings_credentials_encrypt_failed)) }
                edit.putString(CREDENTIALS, Base64.encodeToString(encrypted, Base64.NO_WRAP))
            } finally {
                bytes.fill(0)
            }
        }
        val committed = edit.commit()
        if (committed || clear) {
            mutable.value = mutable.value.copy(credentialsConfigured = !clear,
                autoAnswer = !clear && mutable.value.autoAnswer,
                backgroundStandbyAuthorized = !clear && mutable.value.backgroundStandbyAuthorized)
            credentialsRevision.value++
        }
        check(committed) { tr(R.string.calls_more_settings_credentials_save_failed) }
    }

    @Synchronized
    internal fun readLegacyCredentials(): VolcRealtimeCredentials? {
        val stored = prefs.getString(CREDENTIALS, null) ?: return null
        val bytes = cipher.decrypt(Base64.decode(stored, Base64.NO_WRAP))
        return try {
            val fields = bytes.toString(Charsets.UTF_8).split('\n')
            if (fields.size != 3) return null
            VolcRealtimeCredentials(apiKey = fields[0], appId = fields[1], accessKey = fields[2]).takeIf { it.valid }
        } finally {
            bytes.fill(0)
        }
    }

    private fun read(): CallConfig = runCatching {
        val defaults = CallConfig()
        // AI 电话与自动接听默认开:用户要求「装完、重启后都必须常开」(见 MikaApp 的常开保护)
        val enabled = prefs.getBoolean("enabled", true)
        val verified = prefs.getString("audio_verified_build", null)?.let { it == Build.FINGERPRINT } == true
        CallConfig(
            enabled = enabled,
            autoAnswer = enabled && prefs.getBoolean("auto_answer", true),
            backgroundStandbyAuthorized = enabled && verified && prefs.getBoolean("auto_answer", true) &&
                prefs.getBoolean(BACKGROUND_AUTHORIZED, false),
            autoAnswerDelaySeconds = prefs.getInt("auto_answer_delay_seconds", defaults.autoAnswerDelaySeconds)
                .coerceIn(CallConfig.MIN_AUTO_ANSWER_DELAY_SECONDS, CallConfig.MAX_AUTO_ANSWER_DELAY_SECONDS),
            defaultOutgoingSimId = prefs.getString("default_outgoing_sim_id", null),
            allowAllIncoming = prefs.getBoolean("allow_all", false),
            contactsHumanIncoming = prefs.getBoolean("contacts_human", false),
            preset = prefs.getString("preset", null)?.let { n -> CallPreset.entries.firstOrNull { it.name == n } }
                ?: if (prefs.getBoolean("allow_all", false)) CallPreset.ALL else CallPreset.SMART,
            answerContacts = prefs.getBoolean("answer_contacts", false),
            answerStrangers = prefs.getBoolean("answer_strangers", true),
            answerHidden = prefs.getBoolean("answer_hidden", false),
            answerSpam = prefs.getBoolean("answer_spam", false),
            answerRepeat = prefs.getBoolean("answer_repeat", true),
            answerInternational = prefs.getBoolean("answer_international", false),
            allowedPrefixes = prefs.getStringSet("allow_prefixes", emptySet()).orEmpty()
                .mapNotNull(CallPolicy::normalisePrefix).toSet(),
            blockedPrefixes = prefs.getStringSet("block_prefixes", emptySet()).orEmpty()
                .mapNotNull(CallPolicy::normalisePrefix).toSet(),
            activeStartMinute = prefs.getInt("active_start_minute", -1),
            activeEndMinute = prefs.getInt("active_end_minute", -1),
            fallback = prefs.getString("fallback", null)?.let { n -> CallFallback.entries.firstOrNull { it.name == n } }
                ?: CallFallback.WAIT_USER,
            institutionTransfer = prefs.getBoolean("institution_transfer", true),
            // 老用户可能只有 institution_transfer 这个键（旧快捷修正会把它置 false）：
            // 没有新键时按旧键推导，避免升级后机构号又被改回"自己接"
            answerInstitution = prefs.getBoolean(
                "answer_institution",
                !prefs.getBoolean("institution_transfer", true),
            ),
            autoAnswerSimIds = prefs.getStringSet("auto_sim_ids", emptySet()).orEmpty(),
            observeUntilMs = 0L,
            blockedIncomingNumbers = prefs.getStringSet("blocklist", emptySet()).orEmpty()
                .mapNotNull(CallPolicy::incomingNumber).distinctBy(CallPolicy::incomingMatchKey)
                .take(CallPolicy.MAX_ALLOWED_NUMBERS).toSet(),
            allowedIncomingNumbers = prefs.getStringSet("allowlist", emptySet()).orEmpty()
                .mapNotNull(CallPolicy::incomingNumber).distinctBy(CallPolicy::incomingMatchKey)
                .take(CallPolicy.MAX_ALLOWED_NUMBERS).toSet(),
            bypassIncomingNumbers = prefs.getStringSet("bypass_incoming", emptySet()).orEmpty()
                .mapNotNull(CallPolicy::incomingNumber).distinctBy(CallPolicy::incomingMatchKey)
                .take(CallPolicy.MAX_ALLOWED_NUMBERS).toSet(),
            autoAnswerPausedUntilMs = prefs.getLong("auto_answer_paused_until_ms", 0L)
                .takeIf { it > System.currentTimeMillis() },
            maxCallSeconds = prefs.getInt("max_seconds", CallPolicy.DEFAULT_SECONDS).coerceIn(15, CallPolicy.MAX_SECONDS),
            audioMode = prefs.getString("audio_mode", null)?.let(CallAudioMode::valueOf) ?: defaults.audioMode,
            audioVerified = verified,
            // 凭据是否已配置:旧版 blob 之外,还要认"运行时算出来的结论"(见 save 里落盘的 credentials_configured_v2),
            // 否则每次冷启动都有一段 false 窗口,guard 恰好在窗口里判成"没配置"而放弃授权
            credentialsConfigured = runCatching { readLegacyCredentials() }.getOrNull() != null ||
                prefs.getBoolean("credentials_configured_v2", false),
            summaryEnabled = prefs.getBoolean("summary_enabled", false),
            greeting = CallPolicy.migrateDefaultGreeting(prefs.getString("greeting", defaults.greeting).orEmpty())
                .take(CallPolicy.MAX_GREETING_CHARS),
            systemPrompt = prefs.getString("prompt", "").orEmpty().take(CallPolicy.MAX_PROMPT_CHARS),
            speaker = prefs.getString("speaker", defaults.speaker).orEmpty().take(CallPolicy.MAX_SPEAKER_CHARS),
            activeVoiceProfileId = prefs.getString("active_voice_profile_id", defaults.activeVoiceProfileId)
                .takeIf { it?.matches(Regex("[A-Za-z0-9_-]{1,100}")) == true } ?: defaults.activeVoiceProfileId,
        )
    }.getOrDefault(CallConfig())

    companion object {
        private const val CREDENTIALS = "volc_credentials_v1"
        internal const val BACKGROUND_AUTHORIZED = "background_standby_authorized"

        fun create(context: Context): CallSettings =
            CallSettings(context.getSharedPreferences("mika_call_settings", Context.MODE_PRIVATE))
    }
}


