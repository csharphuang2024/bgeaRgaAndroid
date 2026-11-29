package io.github.csharphuang2024.bgeargaandroid.data

/**
 * 与 Python 版 `split_text` 等价的字符切块：按字符数切片，块之间保留 overlap 个字符重叠。
 */
object TextSplitter {

    fun split(
        text: String,
        chunkSize: Int = DEFAULT_CHUNK_SIZE,
        overlap: Int = DEFAULT_OVERLAP,
    ): List<String> {
        require(chunkSize > 0 && overlap >= 0 && overlap < chunkSize) {
            "要求 chunk_size > 0 且 0 <= overlap < chunk_size"
        }
        val content = text.trim()
        if (content.isEmpty()) return emptyList()
        val chunks = ArrayList<String>()
        var start = 0
        while (start < content.length) {
            val end = minOf(start + chunkSize, content.length)
            val chunk = content.substring(start, end).trim()
            if (chunk.isNotEmpty()) chunks.add(chunk)
            if (end == content.length) break
            start = end - overlap
        }
        return chunks
    }
}
