package io.github.csharphuang2024.bgeargaandroid.data

import android.content.Context
import java.util.Locale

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

    /** MCP 服务：默认开启，仅监听 127.0.0.1；可切换局域网并需 token。 */
    var mcpEnabled: Boolean
        get() = prefs.getBoolean(KEY_MCP_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_MCP_ENABLED, value).apply()
        }

    var mcpLan: Boolean
        get() = prefs.getBoolean(KEY_MCP_LAN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_MCP_LAN, value).apply()
        }

    var mcpPort: Int
        get() = prefs.getInt(KEY_MCP_PORT, 8765)
        set(value) {
            prefs.edit().putInt(KEY_MCP_PORT, value.coerceIn(1024, 65535)).apply()
        }

    val mcpToken: String
        get() = prefs.getString(KEY_MCP_TOKEN, null) ?: generateToken().also {
            prefs.edit().putString(KEY_MCP_TOKEN, it).apply()
        }

    fun resetMcpToken(): String {
        val token = generateToken()
        prefs.edit().putString(KEY_MCP_TOKEN, token).apply()
        return token
    }

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        java.security.SecureRandom().nextBytes(bytes)
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) builder.append(String.format(Locale.US, "%02x", byte.toInt() and 0xFF))
        return builder.toString()
    }

    companion object {
        private const val KEY_OLLAMA_URL = "ollama_url"
        private const val KEY_OLLAMA_MODEL = "ollama_model"
        private const val KEY_ANSWER_MODE = "answer_mode"
        const val DEFAULT_OLLAMA_URL = "http://127.0.0.1:11434"
        private const val KEY_MCP_ENABLED = "mcp_enabled"
        private const val KEY_MCP_LAN = "mcp_lan"
        private const val KEY_MCP_PORT = "mcp_port"
        private const val KEY_MCP_TOKEN = "mcp_token"
    }
}
