package ru.enzolu.invest.config

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class InvestPropertiesTest {

    @Test
    fun `toString never shows tokens`() {
        TinvestProperties(token = "t.SECRET").toString() shouldNotContain "SECRET"
        TelegramProperties(botToken = "123:SECRET", chatId = 42).toString().let {
            it shouldNotContain "SECRET"
            it shouldContain "chatId=42"
        }
    }
}
