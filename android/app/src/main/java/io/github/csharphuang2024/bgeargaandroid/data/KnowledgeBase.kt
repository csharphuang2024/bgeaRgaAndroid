package io.github.csharphuang2024.bgeargaandroid.data

/**
 * 知识库门面：切块 -> 向量化 -> 原子替换；检索 -> 可选生成。
 * 与 Python 版 `KnowledgeBase` 的行为一致，不依赖具体的嵌入实现与向量库实现。
 */
class KnowledgeBase(
    private val embedder: Embedder,
    private val store: VectorStore,
) {

    fun ingest(
        source: String,
        text: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP,
    ): Int {
        val chunks = TextSplitter.split(text, chunkSize, overlap)
        if (chunks.isEmpty()) throw IllegalArgumentException("文档为空，未修改索引：$source")
        val vectors = embedder.embedDocuments(chunks)
        store.replaceDocument(source, chunks, vectors)
        return chunks.size
    }

    fun search(
        question: String,
        limit: Int = DEFAULT_TOP_K,
        maxDistance: Double? = null,
    ): List<SearchResult> {
        val trimmed = question.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("问题不能为空")
        return store.search(embedder.embedQuery(trimmed), limit, maxDistance)
    }
}
