package io.github.csharphuang2024.bgeargaandroid.data

/** 向量库抽象，与 Python 版 `VectorStore` 协议对应。 */
interface VectorStore {

    fun listDocuments(): List<DocumentInfo>

    /** 原子替换某个来源的全部文本块与向量。 */
    fun replaceDocument(source: String, chunks: List<String>, vectors: List<FloatArray>)

    fun deleteDocument(source: String)

    fun search(vector: FloatArray, limit: Int, maxDistance: Double? = null): List<SearchResult>

    fun close()
}
