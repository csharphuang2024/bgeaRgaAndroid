package io.github.csharphuang2024.bgeargaandroid.llm

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 本地生成模型仓库：扫描 files/llm_models 下的 .gguf 文件，
 * 用 SharedPreferences 记录显示名与当前选中的模型。
 */
class ModelRepository(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("llm_models", Context.MODE_PRIVATE)

    val modelsDir: File = File(context.applicationContext.filesDir, "llm_models").apply { mkdirs() }

    fun list(): List<LocalModel> {
        val names = readNames()
        val files = modelsDir.listFiles { file ->
            file.isFile && file.name.endsWith(".gguf", ignoreCase = true)
        } ?: return emptyList()
        return files.map { file ->
            val id = file.name.removeSuffix(".gguf")
            LocalModel(
                id = id,
                displayName = names[id] ?: defaultDisplayName(id),
                file = file,
                sizeBytes = file.length(),
                builtin = id == BUILTIN_ID,
            )
        }.sortedWith(compareByDescending<LocalModel> { it.builtin }.thenBy { it.displayName })
    }

    fun selected(): LocalModel? {
        val models = list()
        val selectedId = prefs.getString(KEY_SELECTED, null)
        return models.firstOrNull { it.id == selectedId } ?: models.firstOrNull()
    }

    fun select(id: String) {
        prefs.edit().putString(KEY_SELECTED, id).apply()
    }

    fun registerName(id: String, name: String) {
        val map = readNames().toMutableMap()
        map[id] = name.take(80)
        val json = JSONObject()
        for ((key, value) in map) json.put(key, value)
        prefs.edit().putString(KEY_NAMES, json.toString()).apply()
    }

    fun delete(model: LocalModel): Boolean {
        val deleted = model.file.delete()
        val map = readNames().toMutableMap()
        map.remove(model.id)
        val json = JSONObject()
        for ((key, value) in map) json.put(key, value)
        val editor = prefs.edit().putString(KEY_NAMES, json.toString())
        if (prefs.getString(KEY_SELECTED, null) == model.id) editor.remove(KEY_SELECTED)
        editor.apply()
        return deleted
    }

    private fun readNames(): Map<String, String> {
        val raw = prefs.getString(KEY_NAMES, "{}") ?: "{}"
        val json = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        val map = HashMap<String, String>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            map[key] = json.optString(key)
        }
        return map
    }

    private fun defaultDisplayName(id: String): String =
        if (id == BUILTIN_ID) BUILTIN_DISPLAY_NAME else id

    companion object {
        const val BUILTIN_ID = "qwen2.5-0.5b-instruct-q4_k_m"
        const val BUILTIN_FILENAME = "$BUILTIN_ID.gguf"
        const val BUILTIN_DISPLAY_NAME = "Qwen2.5-0.5B-Instruct Q4_K_M（默认）"
        const val BUILTIN_URL =
            "https://github.com/csharphuang2024/bgeaRgaAndroid/releases/download/models-v1/" +
                "qwen2.5-0.5b-instruct-q4_k_m.gguf"
        const val BUILTIN_SIZE = 491_400_032L
        const val BUILTIN_SHA256 = "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"

        private const val KEY_NAMES = "model_names"
        private const val KEY_SELECTED = "selected_model"
    }
}
