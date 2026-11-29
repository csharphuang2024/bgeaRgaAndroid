package io.github.csharphuang2024.bgeargaandroid.data

import java.util.Locale

/** 与 Python 版 `BAAI/bge-small-zh-v1.5` 的嵌入模型约定保持一致。 */
const val MODEL_NAME: String = "BAAI/bge-small-zh-v1.5"
const val DIMENSIONS: Int = 512
const val QUERY_PREFIX: String = "为这个句子生成表示以用于检索相关文章："
const val DEFAULT_CHUNK_SIZE: Int = 300
const val DEFAULT_OVERLAP: Int = 50
const val DEFAULT_TOP_K: Int = 3

/** 一条检索结果：来源、文本块序号、原文、L2 距离（归一化向量，越小越相近）。 */
data class SearchResult(
    val source: String,
    val chunkIndex: Int,
    val text: String,
    val distance: Double,
    val documentId: Long = 0L,
    val kind: String = "TEXT",
)

/** 知识库里的一个文档来源（Android 上为「导入：文件名」）。 */
data class DocumentInfo(val source: String, val chunks: Int)

/** 问答记录。 */
data class ChatMessage(
    val question: String,
    val answer: String? = null,
    val results: List<SearchResult> = emptyList(),
    val error: String? = null,
)

fun formatDistance(distance: Double): String = String.format(Locale.US, "%.4f", distance)

/** 与 Python 版 `format_sources` 相同的参考资料格式。 */
fun formatSources(results: List<SearchResult>): String = results.mapIndexed { index, result ->
    "[${index + 1}] ${result.source}（块 ${result.chunkIndex}，距离 ${formatDistance(result.distance)}）\n${result.text}"
}.joinToString("\n\n")
