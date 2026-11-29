package io.github.csharphuang2024.bgeargaandroid.llm

import android.util.Log

/**
 * llama.cpp 的 JNI 入口（libllamabge.so，随 APK 打包，仅 arm64-v8a）。
 * 生成过程完全在本机 CPU 上完成。
 */
object LlamaBridge {

    private const val TAG = "LlamaBridge"

    /** 生成过程中回调累计文本（UTF-8 解码后的完整字符串）。 */
    fun interface TokenListener {
        fun onText(text: String)
    }

    /** 原生库是否可用。 */
    val available: Boolean

    init {
        var loaded = false
        try {
            System.loadLibrary("llamabge")
            loaded = true
        } catch (t: Throwable) {
            Log.e(TAG, "无法加载 llama.cpp 原生库", t)
        }
        available = loaded
    }

    fun version(): String = if (available) {
        runCatching { nativeVersion() }.getOrDefault("unknown")
    } else {
        "unavailable"
    }

    external fun nativeVersion(): String

    external fun nativeLoad(path: String, nCtx: Int, nThreads: Int): Long

    external fun nativeGenerate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        seed: Int,
        listener: TokenListener?,
    ): String

    external fun nativeCancel(handle: Long)

    external fun nativeFree(handle: Long)

    external fun nativeDescribe(handle: Long): String
}
