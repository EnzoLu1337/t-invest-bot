package ru.enzolu.invest.config

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class DigestPropertiesTest {
    @Test
    fun `digest flags default disabled`() {
        DailyDigestProperties().automaticEnabled shouldBe false
        OmniRouteProperties().enabled shouldBe false
    }

    @Test
    fun `OmniRoute diagnostics redact endpoint key and model`() {
        OmniRouteProperties(true, "https://router.example/v1", "model-secret", "private-model").toString().let {
            it shouldNotContain "router.example"
            it shouldNotContain "model-secret"
            it shouldNotContain "private-model"
        }
    }
}
