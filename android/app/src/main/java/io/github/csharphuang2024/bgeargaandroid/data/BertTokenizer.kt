package io.github.csharphuang2024.bgeargaandroid.data

/**
 * BERT WordPiece 分词器，对齐 HuggingFace `tokenizers` 中 bge-small-zh-v1.5 的配置：
 *
 * - normalizer: BertNormalizer(clean_text=true, handle_chinese_chars=true, lowercase=false)
 * - pre_tokenizer: BertPreTokenizer（空格、标点、中日韩单字切分）
 * - model: WordPiece，未知词 [UNK]，续接前缀 "##"，单词最长 100 字符
 * - post_processor: [CLS] + tokens + [SEP]
 *
 * 纯 JVM 实现，不依赖 Android API，因此可以在单元测试中直接验证。
 */
class BertTokenizer private constructor(private val vocab: Map<String, Int>) {

    class Encoded(
        val ids: LongArray,
        val attentionMask: LongArray,
        val tokenTypeIds: LongArray,
    ) {
        val length: Int get() = ids.size
    }

    private val unkId: Int = vocab[UNK] ?: 100
    private val clsId: Int = vocab[CLS] ?: 101
    private val sepId: Int = vocab[SEP] ?: 102

    val vocabSize: Int get() = vocab.size

    fun encode(text: String, maxLength: Int = MAX_LENGTH): Encoded {
        require(maxLength >= 2) { "maxLength 必须至少为 2" }
        val ids = ArrayList<Int>(maxLength.coerceAtMost(text.length + 2))
        ids.add(clsId)

        var full = false
        for (token in basicTokens(normalize(text))) {
            for (id in wordPiece(token)) {
                // 预留末尾 [SEP] 的位置
                if (ids.size >= maxLength - 1) {
                    full = true
                    break
                }
                ids.add(id)
            }
            if (full) break
        }
        ids.add(sepId)

        val length = ids.size
        val outIds = LongArray(length)
        val mask = LongArray(length)
        val types = LongArray(length)
        for (index in 0 until length) {
            outIds[index] = ids[index].toLong()
            mask[index] = 1L
        }
        return Encoded(outIds, mask, types)
    }

    // ------------------------------------------------------------------
    // 规范化：清洗控制符、空白统一、汉字两侧补空格、保持大小写
    // ------------------------------------------------------------------
    private fun normalize(input: String): String {
        val builder = StringBuilder(input.length + 8)
        for (ch in input) {
            if (ch == '\u0000' || ch == '\uFFFD') continue
            if (Character.getType(ch) == Character.CONTROL.toInt()) continue
            val c = if (isWhitespace(ch)) ' ' else ch
            if (isChineseChar(c)) {
                builder.append(' ').append(c).append(' ')
            } else {
                builder.append(c)
            }
        }
        return builder.toString()
    }

    // ------------------------------------------------------------------
    // BertPreTokenizer
    // ------------------------------------------------------------------
    private fun basicTokens(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        for (ch in text) {
            when {
                isWhitespace(ch) -> {
                    if (current.isNotEmpty()) {
                        out.add(current.toString())
                        current.setLength(0)
                    }
                }
                isPunctuation(ch) || isChineseChar(ch) -> {
                    if (current.isNotEmpty()) {
                        out.add(current.toString())
                        current.setLength(0)
                    }
                    out.add(ch.toString())
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }

    // ------------------------------------------------------------------
    // WordPiece：最长匹配优先
    // ------------------------------------------------------------------
    private fun wordPiece(token: String): List<Int> {
        if (token.isEmpty()) return emptyList()
        if (token.length > MAX_INPUT_CHARS_PER_WORD) return listOf(unkId)
        val chars = token.toCharArray()
        val ids = ArrayList<Int>(chars.size)
        var start = 0
        while (start < chars.size) {
            var end = chars.size
            var found = -1
            val piece = StringBuilder()
            while (start < end) {
                piece.setLength(0)
                if (start > 0) piece.append("##")
                piece.append(chars, start, end - start)
                val id = vocab[piece.toString()]
                if (id != null) {
                    found = id
                    break
                }
                end--
            }
            if (found < 0) return listOf(unkId)
            ids.add(found)
            start = end
        }
        return ids
    }

    companion object {
        const val MAX_LENGTH = 512
        private const val MAX_INPUT_CHARS_PER_WORD = 100
        private const val UNK = "[UNK]"
        private const val CLS = "[CLS]"
        private const val SEP = "[SEP]"

        /** 按 vocab.txt 的行号（0 起）建立 token -> id 映射。 */
        fun fromLines(lines: List<String>): BertTokenizer {
            val vocab = HashMap<String, Int>(lines.size * 2)
            lines.forEachIndexed { index, raw -> vocab[raw.trimEnd('\r')] = index }
            return BertTokenizer(vocab)
        }

        fun fromVocabulary(vocab: Map<String, Int>): BertTokenizer = BertTokenizer(vocab)

        fun isWhitespace(ch: Char): Boolean =
            Character.isWhitespace(ch) || Character.isSpaceChar(ch)

        /** 与 transformers `_is_punctuation` 一致：ASCII 标点 + Unicode P 类。 */
        fun isPunctuation(ch: Char): Boolean {
            val code = ch.code
            if ((code in 33..47) || (code in 58..64) || (code in 91..96) || (code in 123..126)) return true
            return when (Character.getType(ch)) {
                Character.CONNECTOR_PUNCTUATION.toInt(),
                Character.DASH_PUNCTUATION.toInt(),
                Character.START_PUNCTUATION.toInt(),
                Character.END_PUNCTUATION.toInt(),
                Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
                Character.FINAL_QUOTE_PUNCTUATION.toInt(),
                Character.OTHER_PUNCTUATION.toInt() -> true
                else -> false
            }
        }

        /** 与 transformers `_is_chinese_char` 一致。 */
        fun isChineseChar(ch: Char): Boolean {
            val code = ch.code
            return (code in 0x4E00..0x9FFF) ||
                (code in 0x3400..0x4DBF) ||
                (code in 0x20000..0x2A6DF) ||
                (code in 0x2A700..0x2B73F) ||
                (code in 0x2B740..0x2B81F) ||
                (code in 0x2B820..0x2CEAF) ||
                (code in 0xF900..0xFAFF) ||
                (code in 0x2F800..0x2FA1F)
        }
    }
}
