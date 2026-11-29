package io.github.csharphuang2024.bgeargaandroid.data

import android.content.Context

/** 只有可选的 Ollama 生成式问答需要配置；检索与向量化完全离线。 */
class AppSettings(context: Context) {

    private val prefs = context.getSharedPreferences("bgearga_settings", Context.MODE_PRIVATE)

    var ollamaUrl: String
        get() = prefs.getString(KEY_OLLAMA_URL, DEFAULT_OLLAMA_URL).orEmpty()
        set(value) {
            prefs.edit().putString(KEY_OLLAMA_URL, value.trim()).apply()
        }

    var ollamaModel: String
        get() = prefs.getString(KEY_OLLAMA_MODEL, "").orEmpty()
        set(value) {
            prefs.edit().putString(KEY_OLLAMA_MODEL, value.trim()).apply()
        }

    /** 回答方式：RETRIEVAL / LOCAL / OLLAMA；null 表示用户还没手动选过。 */
    var answerMode: String?
        get() = prefs.getString(KEY_ANSWER_MODE, null)
        set(value) {
            if (value == null) {
                prefs.edit().remove(KEY_ANSWER_MODE).apply()
            } else {
                prefs.edit().putString(KEY_ANSWER_MODE, value).apply()
            }
        }

    companion object {
        private const val KEY_OLLAMA_URL = "ollama_url"
        private const val KEY_OLLAMA_MODEL = "ollama_model"
        private const val KEY_ANSWER_MODE = "answer_mode"
        const val DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434"
    }
}
