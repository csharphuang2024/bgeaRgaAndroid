package io.github.csharphuang2024.bgeargaandroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 用仓库内真实的 vocab.txt 验证分词结果。
 * 期望的 token id 是直接在 vocab.txt 中按行号（从 0 开始）核对得到的。
 */
class BertTokenizerTest {

    private val tokenizer: BertTokenizer by lazy {
        val vocabFile = File("src/main/assets/model/vocab.txt")
        assertTrue("找不到词表：${vocabFile.absolutePath}", vocabFile.isFile)
        BertTokenizer.fromLines(vocabFile.readLines(Charsets.UTF_8))
    }

    @Test
    fun specialTokenIds() {
        assertEquals(21128, tokenizer.vocabSize)
        assertEquals(listOf(102L, 103L), tokenizer.encode("").ids.toList())
    }

    @Test
    fun chineseQuestionSplitsPerCharacter() {
        val encoded = tokenizer.encode("年假怎么申请？")
        // [CLS] 年 假 怎 么 申 请 ？ [SEP]
        assertEquals(
            listOf(102L, 2399L, 969L, 2582L, 720L, 4509L, 6435L, 8043L, 103L),
            encoded.ids.toList(),
        )
        assertTrue(encoded.attentionMask.all { it == 1L })
        assertTrue(encoded.tokenTypeIds.all { it == 0L })
    }

    @Test
    fun chinesePunctuationIsIsolated() {
        var encoded = tokenizer.encode("制度，年假")
        assertEquals(listOf(102L, 1169L, 2428L, 8024L, 2399L, 969L, 103L), encoded.ids.toList())

        encoded = tokenizer.encode("制度")
        assertEquals(listOf(102L, 1169L, 2428L, 103L), encoded.ids.toList())
    }

    @Test
    fun englishWordPiece() {
        assertEquals(listOf(102L, 8701L, 103L), tokenizer.encode("hello").ids.toList())
    }

    @Test
    fun truncationKeepsSpecialTokens() {
        val encoded = tokenizer.encode("年".repeat(600), 512)
        assertEquals(512, encoded.length)
        assertEquals(102L, encoded.ids.first())
        assertEquals(103L, encoded.ids.last())
    }
}
