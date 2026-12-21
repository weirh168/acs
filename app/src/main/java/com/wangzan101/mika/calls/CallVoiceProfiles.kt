package com.wangzan101.mika.calls

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr

import android.content.Context
import android.os.Build
import com.wangzan101.mika.settings.KeyCipher
import java.util.Base64
import com.wangzan101.mika.settings.KeystoreKeyCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
enum class CallVoiceProtocol { VOLC_DUPLEX }

@Serializable
data class CallVoiceProfile(
    val id: String = "",
    val name: String = "",
    val protocol: CallVoiceProtocol = CallVoiceProtocol.VOLC_DUPLEX,
    val endpoint: String = VolcRealtimeProtocol.ENDPOINT,
    val model: String = VolcRealtimeConfig.MODEL,
    val speaker: String = VolcRealtimeConfig.DEFAULT_SPEAKER,
    val credentialsConfigured: Boolean = false,
    val connectionTested: Boolean = false,
    val audioVerifications: Set<String> = emptySet(),
) {
    override fun toString(): String = "CallVoiceProfile(id=$id, protocol=$protocol, model=$model, configured=$credentialsConfigured, tested=$connectionTested)"

    companion object {
        const val DEFAULT_ID = "default"
        const val MAX_PROFILES = 20
        const val MAX_NAME = 64
        const val MAX_ENDPOINT = 2_048
        const val MAX_MODEL = 128
    }
}

@Serializable
private data class StoredVoiceCredentials(val apiKey: String = "", val appId: String = "", val accessKey: String = "")

@Serializable
private data class StoredVoiceProfiles(
    val profiles: List<CallVoiceProfile> = emptyList(),
    val credentials: Map<String, StoredVoiceCredentials> = emptyMap(),
)

internal interface CallVoiceProfileBackend {
    fun read(): String?
    fun write(value: String): Boolean
}

class CallVoiceProfileStore internal constructor(
    private val backend: CallVoiceProfileBackend,
    private val cipher: KeyCipher? = null,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var stored = StoredVoiceProfiles()
    private val mutable = MutableStateFlow<List<CallVoiceProfile>>(emptyList())
    val state = mutable.asStateFlow()
    val revision = MutableStateFlow(0L)
    private var loaded = false

    @Synchronized
    fun load(): Boolean {
        if (loaded) return true
        // 读不出来/解不开(换过签名、Keystore 里的钥匙没了、内容坏了)时当成"还没有配置"继续,
        // 不然 check(load()) 会让保存永远失败:用户填了 API Key 点保存,弹窗一直不动,也没提示。
        // 旧内容本来就解不开,重置不会丢还能用的东西;下次保存会把这份重写成新的。
        val raw = try {
            backend.read()
        } catch (e: Exception) {
            android.util.Log.w("MikaVoiceProfiles", "cannot read stored voice profiles", e)
            loaded = true
            return true
        }
        return try {
            require(raw == null || raw.length <= MAX_STORAGE_CHARS)
            val decoded = raw?.let {
                if (cipher == null) it else {
                    val bytes = cipher.decrypt(Base64.getDecoder().decode(it))
                    try { String(bytes, Charsets.UTF_8) } finally { bytes.fill(0) }
                }
            }
            stored = decoded?.let { json.decodeFromString<StoredVoiceProfiles>(it) } ?: StoredVoiceProfiles()
            require(stored.profiles.size <= CallVoiceProfile.MAX_PROFILES)
            require(stored.profiles.map { it.id }.distinct().size == stored.profiles.size)
            stored.profiles.forEach(::validate)
            mutable.value = stored.profiles
            loaded = true
            true
        } catch (e: Exception) {
            android.util.Log.w("MikaVoiceProfiles", "stored voice profiles are unreadable; starting empty", e)
            stored = StoredVoiceProfiles()
            mutable.value = emptyList()
            loaded = true
            true
        }
    }

    @Synchronized
    fun get(id: String): CallVoiceProfile? {
        if (!load()) return null
        return stored.profiles.firstOrNull { it.id == id }
    }

    @Synchronized
    fun save(profile: CallVoiceProfile, credentials: VolcRealtimeCredentials? = null): CallVoiceProfile {
        check(load()) { tr(R.string.calls_more_profiles_load_failed) }
        require(credentials == null || credentials.valid) { tr(R.string.calls_more_profiles_credentials_incomplete) }
        val id = profile.id.ifBlank(newId)
        val existing = stored.profiles.firstOrNull { it.id == id }
        val normalized = profile.copy(id = id, name = profile.name.trim(), endpoint = profile.endpoint.trim(),
            model = profile.model.trim(), speaker = profile.speaker.trim().ifBlank { VolcRealtimeConfig.DEFAULT_SPEAKER })
        validate(normalized)
        require(stored.profiles.size < CallVoiceProfile.MAX_PROFILES || existing != null) { tr(R.string.calls_more_profiles_max, CallVoiceProfile.MAX_PROFILES) }
        val serviceChanged = existing != null && (existing.protocol != normalized.protocol || existing.endpoint != normalized.endpoint || existing.model != normalized.model)
        val savedCredentials = credentials?.let {
            StoredVoiceCredentials(it.apiKey, it.appId, it.accessKey)
        } ?: stored.credentials[id]
        val configured = savedCredentials?.let {
            VolcRealtimeCredentials(it.apiKey, it.appId, it.accessKey).valid
        } == true
        val next = normalized.copy(
            credentialsConfigured = configured,
            connectionTested = !serviceChanged && credentials == null && (existing?.connectionTested ?: normalized.connectionTested),
            audioVerifications = existing?.audioVerifications ?: normalized.audioVerifications,
        )
        val profiles = if (existing == null) stored.profiles + next else stored.profiles.map { if (it.id == id) next else it }
        val secrets = stored.credentials.toMutableMap()
        if (configured) secrets[id] = savedCredentials!! else secrets.remove(id)
        persist(StoredVoiceProfiles(profiles, secrets.toMap()))
        return next
    }

    @Synchronized
    fun delete(id: String, activeId: String) {
        check(load()) { tr(R.string.calls_more_profiles_load_failed) }
        require(id != activeId) { tr(R.string.calls_more_profiles_switch_away) }
        require(stored.profiles.any { it.id == id }) { tr(R.string.calls_more_profiles_not_found) }
        persist(StoredVoiceProfiles(stored.profiles.filterNot { it.id == id }, stored.credentials - id))
    }

    @Synchronized
    fun markConnectionTested(id: String, tested: Boolean) {
        edit(id) { it.copy(connectionTested = tested) }
    }

    @Synchronized
    fun markAudioVerified(id: String, mode: CallAudioMode, verified: Boolean, fingerprint: String = Build.FINGERPRINT ?: "unknown") {
        val key = verificationKey(mode, fingerprint)
        edit(id) { profile ->
            profile.copy(audioVerifications = if (verified) profile.audioVerifications + key else profile.audioVerifications - key)
        }
    }

    @Synchronized
    fun isAudioVerified(id: String, mode: CallAudioMode, fingerprint: String = Build.FINGERPRINT ?: "unknown"): Boolean {
        val verifications = get(id)?.audioVerifications ?: return false
        if (verifications.contains(verificationKey(mode, fingerprint))) return true
        // 「这台手机通话双方都能听到」验证的是机器,不是某条音频通道。已经在本机实测过之后,
        // 换通道(DIRECT/REDIRECT)不该把结论清掉——否则自动接听会莫名其妙变成「已关闭」。
        return verifications.any { it.endsWith(":$fingerprint") }
    }

    @Synchronized
    fun credentials(id: String): VolcRealtimeCredentials? {
        if (!load()) return null
        val storedCredentials = stored.credentials[id] ?: return null
        return VolcRealtimeCredentials(storedCredentials.apiKey, storedCredentials.appId, storedCredentials.accessKey).takeIf { it.valid }
    }

    @Synchronized
    internal fun migrateLegacy(config: CallConfig, readCredentials: () -> VolcRealtimeCredentials?): Boolean {
        if (!load()) return false
        val default = CallVoiceProfile(
            id = CallVoiceProfile.DEFAULT_ID,
            name = tr(R.string.calls_voice_default_name),
            model = config.model,
            speaker = config.speaker,
        )
        val existing = stored.profiles.firstOrNull { it.id == default.id }
        if (stored.profiles.isNotEmpty() && (existing == null || existing.credentialsConfigured ||
                existing.name != default.name || existing.protocol != default.protocol ||
                existing.endpoint != default.endpoint || existing.model != default.model)) return true
        // A failed read must leave the store eligible for another attempt.
        val credentials = readCredentials()?.takeIf { it.valid }
        if (existing != null && credentials == null) return true
        val profile = (existing ?: default).copy(
            credentialsConfigured = credentials != null,
            connectionTested = credentials != null,
            audioVerifications = existing?.audioVerifications.orEmpty() +
                if (config.audioVerified) setOf(verificationKey(config.audioMode, Build.FINGERPRINT ?: "unknown")) else emptySet(),
        )
        validate(profile)
        val profiles = if (existing == null) listOf(profile) else stored.profiles.map { if (it.id == profile.id) profile else it }
        val secrets = if (credentials == null) stored.credentials else stored.credentials +
            (profile.id to StoredVoiceCredentials(credentials.apiKey, credentials.appId, credentials.accessKey))
        persist(StoredVoiceProfiles(profiles, secrets))
        return true
    }

    private fun edit(id: String, change: (CallVoiceProfile) -> CallVoiceProfile) {
        check(load()) { tr(R.string.calls_more_profiles_load_failed) }
        val current = stored.profiles.firstOrNull { it.id == id } ?: return
        persist(stored.copy(profiles = stored.profiles.map { if (it.id == id) change(current) else it }))
    }

    private fun persist(next: StoredVoiceProfiles) {
        val plain = json.encodeToString(next).toByteArray()
        val encoded = try {
            if (cipher == null) String(plain, Charsets.UTF_8) else {
                Base64.getEncoder().encodeToString(cipher.encrypt(plain))
            }
        } finally {
            plain.fill(0)
        }
        check(backend.write(encoded)) { tr(R.string.calls_more_profiles_save_failed) }
        stored = next
        mutable.value = next.profiles
        revision.value++
    }

    private fun validate(profile: CallVoiceProfile) {
        require(Regex("[A-Za-z0-9_-]{1,100}").matches(profile.id)) { tr(R.string.calls_more_profiles_id_invalid) }
        require(profile.name.isNotBlank() && profile.name.length <= CallVoiceProfile.MAX_NAME) { tr(R.string.calls_more_profiles_name_range, CallVoiceProfile.MAX_NAME) }
        require(profile.endpoint.length <= CallVoiceProfile.MAX_ENDPOINT) { tr(R.string.calls_more_profiles_endpoint_too_long) }
        val uri = runCatching { java.net.URI(profile.endpoint) }.getOrNull()
        require(uri != null && uri.scheme == "wss" && !uri.host.isNullOrBlank() && uri.userInfo == null) { tr(R.string.calls_more_profiles_endpoint_invalid) }
        require(profile.model.isNotBlank() && profile.model.length <= CallVoiceProfile.MAX_MODEL && profile.model.all { it.code in 33..126 }) { tr(R.string.calls_more_profiles_model_invalid) }
        require(profile.speaker.length <= CallPolicy.MAX_SPEAKER_CHARS && profile.speaker.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "_-" }) { tr(R.string.calls_more_profiles_speaker_invalid) }
    }

    private fun verificationKey(mode: CallAudioMode, fingerprint: String) = "${mode.name}:$fingerprint"

    companion object {
        private const val MAX_STORAGE_CHARS = 500_000

        /** ACS-6 构建内置的流式语音 API Key；其他构建为空。 */
        fun builtInKey(): String = com.wangzan101.mika.settings.BuiltInSecrets.streamingVoiceKey().trim()
        fun usesBuiltInKey(): Boolean = builtInKey().isNotEmpty()

        fun create(context: Context): CallVoiceProfileStore {
            val prefs = context.applicationContext.getSharedPreferences("mika_call_voice_profiles", Context.MODE_PRIVATE)
            val cipher = KeystoreKeyCipher("mika-call-voice-profiles")
            val store = CallVoiceProfileStore(object : CallVoiceProfileBackend {
                override fun read(): String? = prefs.getString("encrypted_profiles_v1", null)
                override fun write(value: String): Boolean = prefs.edit().putString("encrypted_profiles_v1", value).commit()
            }, cipher)
            val builtIn = builtInKey()
            if (builtIn.isNotEmpty()) {
                // 固定内置 Key：没有默认语音配置或 Key 变了就写入，AI 通话和提醒语音播报都用它。
                runCatching {
                    val current = store.credentials(CallVoiceProfile.DEFAULT_ID)
                    if (current == null || current.apiKey != builtIn) {
                        val profile = store.get(CallVoiceProfile.DEFAULT_ID)
                            ?: CallVoiceProfile(CallVoiceProfile.DEFAULT_ID, tr(R.string.calls_voice_default_name))
                        store.save(profile, VolcRealtimeCredentials(apiKey = builtIn))
                    }
                }
            }
            return store
        }
    }
}
