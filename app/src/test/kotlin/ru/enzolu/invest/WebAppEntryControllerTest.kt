package ru.enzolu.invest

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import ru.enzolu.invest.config.WebAppEntryController

class WebAppEntryControllerTest {
    private val controller = WebAppEntryController()

    @Test
    fun `root redirects to the mini app shell`() {
        val response = controller.entry()

        response.statusCode.value() shouldBe 302
        response.headers.location.toString() shouldBe "/web/index.html"
    }
}
