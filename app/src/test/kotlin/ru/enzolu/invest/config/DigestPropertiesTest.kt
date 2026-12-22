package ru.enzolu.invest.config

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test

class DigestPropertiesTest {
    @Test
    fun `digest flags default disabled`() {
        DailyDigestProperties().automaticEnabled shouldBe false
        DailyDigestProperties().testEnabled shouldBe false
        DailyDigestProperties().manualCap shouldBe 3
        OmniRouteProperties().enabled shouldBe false
        OmniRouteProperties().ideasEnabled shouldBe false
        OmniRouteProperties().assistantRouterEnabled shouldBe false
    }

    @Test
    fun `ideas can select a separate model without changing digest or exposing identifiers`() {
        val defaults = OmniRouteProperties(model = "digest")
        defaults.effectiveIdeasModel shouldBe "digest"
        defaults.ideasReasoningEffort shouldBe "high"
        val route = defaults.copy(ideasModel = "other-route", ideasReasoningEffort = "high")
        route.effectiveIdeasModel shouldBe "other-route"
        route.model shouldBe "digest"
        route.toString() shouldNotContain "other-route"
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
