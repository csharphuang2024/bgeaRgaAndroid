package io.github.csharphuang2024.bgeargaandroid.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextSplitterTest {

    @Test
    fun splitsWithOverlap() {
        assertEquals(
            listOf("abcd", "defg", "ghij"),
            TextSplitter.split("abcdefghij", 4, 1),
        )
    }

    @Test
    fun trimsAndDropsEmptyChunks() {
        assertEquals(listOf("ab"), TextSplitter.split("  ab  ", 4, 1))
        assertTrue(TextSplitter.split("   \n  ").isEmpty())
    }

    @Test
    fun defaultChunkingLongText() {
        val text = "a".repeat(1000)
        val chunks = TextSplitter.split(text, 300, 50)
        assertEquals(4, chunks.size)
        assertEquals(300, chunks[0].length)
        assertEquals(1000, chunks.sumOf { it.length } - 3 * 50)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidOverlap() {
        TextSplitter.split("abc", 4, 4)
    }
}
