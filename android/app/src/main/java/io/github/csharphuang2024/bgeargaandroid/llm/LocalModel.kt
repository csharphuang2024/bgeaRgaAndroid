package io.github.csharphuang2024.bgeargaandroid.llm

import java.io.File

/** 一个本地 GGUF 生成模型。 */
data class LocalModel(
    val id: String,
    val displayName: String,
    val file: File,
    val sizeBytes: Long,
    val builtin: Boolean,
) {
    val sizeMb: Long get() = sizeBytes / (1024L * 1024L)
}
