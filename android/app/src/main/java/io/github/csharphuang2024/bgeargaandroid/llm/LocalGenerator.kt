package io.github.csharphuang2024.bgeargaandroid.llm

/**
 * 一个已加载的本地生成模型会话。generate() 会阻塞，调用方应放在后台线程。
 */
class LocalGenerator(
    private val model: LocalModel,
    private val nCtx: Int = 2048,
    private val threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4),
) : AutoCloseable {

    private var handle = 0L
    private val lock = Any()

    val isLoaded: Boolean get() = handle != 0L

    fun ensureLoaded() {
        synchronized(lock) {
            if (handle != 0L) return
            if (!LlamaBridge.available) {
                throw IllegalStateException("llama.cpp 原生库不可用（当前 APK 只支持 arm64-v8a）")
            }
            if (!model.file.isFile) {
                throw IllegalStateException("模型文件不存在：${model.file.absolutePath}")
            }
            val loaded = LlamaBridge.nativeLoad(model.file.absolutePath, nCtx, threads)
            if (loaded == 0L) throw IllegalStateException("加载模型失败：${model.displayName}")
            handle = loaded
        }
    }

    fun generate(
        prompt: String,
        maxTokens: Int = 256,
        temperature: Float = 0.6f,
        topP: Float = 0.9f,
        topK: Int = 40,
        seed: Int = (System.currentTimeMillis() and 0x7FFFFFFF).toInt(),
        onText: ((String) -> Unit)? = null,
    ): String {
        ensureLoaded()
        val listener = onText?.let { callback -> LlamaBridge.TokenListener { text -> callback(text) } }
        return LlamaBridge.nativeGenerate(
            handle = handle,
            prompt = prompt,
            maxTokens = maxTokens,
            temperature = temperature,
            topP = topP,
            topK = topK,
            seed = seed,
            listener = listener,
        )
    }

    fun cancel() {
        if (handle != 0L) LlamaBridge.nativeCancel(handle)
    }

    val describe: String
        get() = if (handle == 0L) "" else runCatching { LlamaBridge.nativeDescribe(handle) }.getOrDefault("")

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                LlamaBridge.nativeFree(handle)
                handle = 0L
            }
        }
    }
}
