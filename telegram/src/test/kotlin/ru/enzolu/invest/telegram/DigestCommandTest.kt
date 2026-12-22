package ru.enzolu.invest.telegram

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.digest.run.RunReply

class DigestCommandTest {
    @Test
    fun `debug returns the explicit diagnostic`() {
        val command = DigestCommand("owner", debug = { "<b>unverified</b>" }) { RunReply.Delivered }

        command.debug() shouldBe "<b>unverified</b>"
    }
}
