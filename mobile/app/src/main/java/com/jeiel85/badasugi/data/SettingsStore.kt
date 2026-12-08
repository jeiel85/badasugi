package com.jeiel85.badasugi.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** 녹음이 끝나면 */
enum class AfterRecord { ASK, PHONE, PC }

/** 화면 밝기 — 휴대폰 설정(다크 모드)을 따르거나 앱에서 정한다 */
enum class ThemeMode {
    SYSTEM, LIGHT, DARK;

    /** [systemDark] = 지금 휴대폰이 다크 모드인지 */
    fun dark(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }
}

/** 휴대폰에서 받아 적을 때 쓰는 엔진 */
enum class Engine { LOCAL, GROQ, OPENAI }

data class Settings(
    val afterRecord: AfterRecord = AfterRecord.ASK,
    val engine: Engine = Engine.LOCAL,
    val localModel: String = WhisperModelIds.DEFAULT,
    val koreanOnly: Boolean = true,
    val openAiModel: String = OPENAI_MODELS.first(),
    val pcSummarize: Boolean = true,
    /** 마지막으로 고른 녹음 종류(PC 요약 틀 id · 이름) — 다음에 보낼 때 먼저 고른다. null = PC 의 기본 틀 */
    val lastTemplate: String? = null,
    val lastTemplateName: String? = null,
    /** 이 휴대폰에서 녹음을 시작 · 마치면 연결한 PC 에 알린다 (PC 에 Windows 알림) */
    val tellPc: Boolean = true,
    val theme: ThemeMode = ThemeMode.SYSTEM,
) {
    val language: String get() = if (koreanOnly) "ko" else "auto"

    companion object {
        val OPENAI_MODELS = listOf("gpt-4o-mini-transcribe", "whisper-1")
    }
}

/** 모델 id 기본값 — engine.WhisperModel 과 같은 문자열 */
object WhisperModelIds {
    const val DEFAULT = "base-q5_1"
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _flow = MutableStateFlow(read())
    val flow: StateFlow<Settings> = _flow.asStateFlow()
    val current: Settings get() = _flow.value

    /** PC 에 등록할 때 쓰는 이 휴대폰의 번호 — 한 번 만들면 바꾸지 않는다 */
    val deviceId: String
        get() = prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("deviceId", it).apply()
        }

    private fun read(): Settings {
        val d = Settings()
        return Settings(
            afterRecord = enumOr(prefs.getString("afterRecord", null), d.afterRecord),
            engine = enumOr(prefs.getString("engine", null), d.engine),
            localModel = prefs.getString("localModel", null) ?: d.localModel,
            koreanOnly = prefs.getBoolean("koreanOnly", d.koreanOnly),
            openAiModel = prefs.getString("openAiModel", null)?.takeIf { it in Settings.OPENAI_MODELS } ?: d.openAiModel,
            pcSummarize = prefs.getBoolean("pcSummarize", d.pcSummarize),
            lastTemplate = prefs.getString("lastTemplate", null),
            lastTemplateName = prefs.getString("lastTemplateName", null),
            tellPc = prefs.getBoolean("tellPc", d.tellPc),
            theme = enumOr(prefs.getString("theme", null), d.theme),
        )
    }

    @Synchronized
    fun update(change: (Settings) -> Settings) {
        val s = change(_flow.value)
        prefs.edit()
            .putString("afterRecord", s.afterRecord.name)
            .putString("engine", s.engine.name)
            .putString("localModel", s.localModel)
            .putBoolean("koreanOnly", s.koreanOnly)
            .putString("openAiModel", s.openAiModel)
            .putBoolean("pcSummarize", s.pcSummarize)
            .putString("lastTemplate", s.lastTemplate)
            .putString("lastTemplateName", s.lastTemplateName)
            .putBoolean("tellPc", s.tellPc)
            .putString("theme", s.theme.name)
            .apply()
        _flow.value = s
    }

    private inline fun <reified T : Enum<T>> enumOr(raw: String?, fallback: T): T =
        raw?.let { r -> enumValues<T>().firstOrNull { it.name == r } } ?: fallback
}

/** API 키 — Keystore 로 감싸 저장한다. 화면에는 있는지 없는지만 보인다 */
class SecretStore(context: Context) {
    private val prefs = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
    private val cipher = KeystoreCipher("badasugi.secrets")
    private val _present = MutableStateFlow(Engine.entries.associateWith { has(it) })
    val present: StateFlow<Map<Engine, Boolean>> = _present.asStateFlow()

    private fun has(e: Engine) = prefs.contains(e.name)

    fun apiKey(engine: Engine): String? = prefs.getString(engine.name, null)?.let(cipher::decrypt)

    fun setApiKey(engine: Engine, key: String?) {
        val k = key?.trim().orEmpty()
        if (k.isEmpty()) prefs.edit().remove(engine.name).apply() else prefs.edit().putString(engine.name, cipher.encrypt(k)).apply()
        _present.value = Engine.entries.associateWith { has(it) }
    }
}
