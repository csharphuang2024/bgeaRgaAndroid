package io.github.csharphuang2024.bgeargaandroid.data

/**
 * 嵌入模型抽象，与 Python 版 `Embedder` 协议对应。
 * 替换模型时必须匹配维度与查询前缀，并重建索引。
 */
interface Embedder {
    /** 模型标识，写入数据库 metadata，防止混用不同向量空间。 */
    val identity: String

    /** 向量维度。 */
    val dimensions: Int

    fun embedDocuments(texts: List<String>): List<FloatArray>

    fun embedQuery(text: String): FloatArray
}
