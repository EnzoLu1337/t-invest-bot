package ru.enzolu.invest.telegram

import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MessageSplitterTest {

    @Test
    fun `short text is one message`() {
        splitMessage("a\nb", limit = 10) shouldContainExactly listOf("a\nb")
    }

    @Test
    fun `splits at line breaks without losing lines`() {
        splitMessage("aaaa\nbbbb\ncccc", limit = 9) shouldContainExactly listOf("aaaa\nbbbb", "cccc")
    }

    @Test
    fun `hard-cuts a line longer than the limit`() {
        splitMessage("abcdefg", limit = 3) shouldContainExactly listOf("abc", "def", "g")
    }

    @Test
    fun `never splits a surrogate pair`() {
        val parts = splitMessage("ab😀cd", limit = 3)

        parts shouldContainExactly listOf("ab", "😀c", "d")
        parts.joinToString("") shouldBe "ab😀cd"
    }

    @Test
    fun `blank lines between blocks survive`() {
        splitMessage("aaa\n\nbbb", limit = 4) shouldContainExactly listOf("aaa\n", "bbb")
    }
}
